package hub

import (
	"fmt"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
)

// Hub manages session transcript state, speaker registry synchronization, and real-time subscriber fanout.
type Hub struct {
	mu           sync.RWMutex
	registry     *diarize.Registry
	segments     []CaptionSegment
	uttIndex     map[string]int
	maxSegments  int
	provider     string
	subscribers  map[uint64]chan Event
	nextSubID    uint64
	seqCounter   atomic.Uint64
	sessionStart int64
}

// New creates a new Hub backed by the given speaker Registry.
func New(registry *diarize.Registry, initialProvider string) *Hub {
	if registry == nil {
		registry = diarize.NewRegistry(diarize.DefaultOptions())
	}
	if initialProvider == "" {
		initialProvider = "local"
	}
	return &Hub{
		registry:     registry,
		uttIndex:     make(map[string]int),
		maxSegments:  2000,
		provider:     initialProvider,
		subscribers:  make(map[uint64]chan Event),
		sessionStart: time.Now().UnixMilli(),
	}
}

// Registry returns the underlying speaker diarization registry.
func (h *Hub) Registry() *diarize.Registry {
	return h.registry
}

// SetProvider updates the active provider label reported in snapshots.
func (h *Hub) SetProvider(name string) {
	h.mu.Lock()
	h.provider = name
	h.mu.Unlock()
}

// Provider returns the current provider name.
func (h *Hub) Provider() string {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return h.provider
}

// Subscribe registers a buffered event stream listener and returns a channel plus an unsubscribe func.
func (h *Hub) Subscribe(bufferSize int) (<-chan Event, func()) {
	if bufferSize <= 0 {
		bufferSize = 64
	}
	h.mu.Lock()
	h.nextSubID++
	id := h.nextSubID
	ch := make(chan Event, bufferSize)
	h.subscribers[id] = ch
	h.mu.Unlock()

	var once sync.Once
	unsub := func() {
		once.Do(func() {
			h.mu.Lock()
			if existing, ok := h.subscribers[id]; ok {
				delete(h.subscribers, id)
				close(existing)
			}
			h.mu.Unlock()
		})
	}
	return ch, unsub
}

// SubscriberCount returns the number of active fanout subscribers (WS/SSE connections).
// It is used by heartbeat/cleanup tests and operational diagnostics to detect subscription leaks.
func (h *Hub) SubscriberCount() int {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return len(h.subscribers)
}

// SnapshotEvent captures the full current speakers and transcript segments for new subscribers.
func (h *Hub) SnapshotEvent() Event {
	h.mu.RLock()
	provider := h.provider
	segs := make([]CaptionSegment, len(h.segments))
	copy(segs, h.segments)
	h.mu.RUnlock()

	return Event{
		Type:     EventSnapshot,
		TsMs:     time.Now().UnixMilli(),
		Provider: provider,
		Speakers: h.registry.List(),
		Segments: segs,
	}
}

// SegmentCount returns the number of segments stored in the current session.
func (h *Hub) SegmentCount() int {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return len(h.segments)
}

// PublishCaption stores or updates a partial/final caption segment by utterance_id and broadcasts it.
func (h *Hub) PublishCaption(seg CaptionSegment) CaptionSegment {
	now := time.Now().UnixMilli()
	if seg.UtteranceID == "" {
		seg.UtteranceID = fmt.Sprintf("utt-%d", h.seqCounter.Add(1))
	}
	if seg.ID == "" {
		seg.ID = fmt.Sprintf("seg-%d", h.seqCounter.Add(1))
	}
	if seg.StartMs <= 0 {
		seg.StartMs = now
	}
	if seg.EndMs < seg.StartMs {
		seg.EndMs = now
	}
	if seg.Anchor == nil {
		if sp, ok := h.registry.Get(seg.SpeakerID); ok {
			a := sp.Anchor
			seg.Anchor = &a
		}
	}

	h.mu.Lock()
	if idx, ok := h.uttIndex[seg.UtteranceID]; ok && idx < len(h.segments) {
		// Preserve original segment ID and start timestamp when refining partial -> final.
		seg.ID = h.segments[idx].ID
		if h.segments[idx].StartMs > 0 {
			seg.StartMs = h.segments[idx].StartMs
		}
		if seg.Translation == "" && h.segments[idx].Translation != "" {
			seg.Translation = h.segments[idx].Translation
		}
		h.segments[idx] = seg
	} else {
		if len(h.segments) >= h.maxSegments {
			// Drop oldest 10% and rebuild index cleanly.
			drop := h.maxSegments / 10
			if drop < 1 {
				drop = 1
			}
			h.segments = append([]CaptionSegment(nil), h.segments[drop:]...)
			h.uttIndex = make(map[string]int, len(h.segments))
			for i, s := range h.segments {
				h.uttIndex[s.UtteranceID] = i
			}
		}
		h.uttIndex[seg.UtteranceID] = len(h.segments)
		h.segments = append(h.segments, seg)
	}
	h.mu.Unlock()

	evType := EventCaptionPartial
	if seg.IsFinal {
		evType = EventCaptionFinal
	}
	segCopy := seg
	h.broadcast(Event{
		Type:    evType,
		TsMs:    now,
		Segment: &segCopy,
	})
	return seg
}

// PublishSpeakerUpdate broadcasts an updated speaker record (after enrollment, rename, merge, or anchor pin).
func (h *Hub) PublishSpeakerUpdate(sp diarize.Speaker) {
	spCopy := sp
	h.broadcast(Event{
		Type:    EventSpeakerUpdated,
		TsMs:    time.Now().UnixMilli(),
		Speaker: &spCopy,
	})
}

// PublishProviderStatus broadcasts provider connection/state transitions.
func (h *Hub) PublishProviderStatus(provider, status, message string) {
	h.broadcast(Event{
		Type:     EventProviderStatus,
		TsMs:     time.Now().UnixMilli(),
		Provider: provider,
		Status:   status,
		Message:  message,
	})
}

// SyncSpeakerMetadata updates speaker_name, is_self, and anchor on existing transcript segments
// when a speaker is renamed, role-changed, or merged into another speaker.
func (h *Hub) SyncSpeakerMetadata(fromID string, target diarize.Speaker) int {
	h.mu.Lock()
	updated := 0
	for i := range h.segments {
		if h.segments[i].SpeakerID == fromID {
			h.segments[i].SpeakerID = target.ID
			h.segments[i].SpeakerName = target.Name
			h.segments[i].IsSelf = target.Role == diarize.RoleSelf
			a := target.Anchor
			h.segments[i].Anchor = &a
			updated++
		}
	}
	h.mu.Unlock()
	return updated
}

// SearchTranscript returns stored segments matching the given filter.
func (h *Hub) SearchTranscript(filter TranscriptFilter) []CaptionSegment {
	h.mu.RLock()
	defer h.mu.RUnlock()

	q := strings.ToLower(strings.TrimSpace(filter.Query))
	spk := strings.TrimSpace(filter.SpeakerID)

	out := make([]CaptionSegment, 0, len(h.segments))
	for _, s := range h.segments {
		if filter.FinalsOnly && !s.IsFinal {
			continue
		}
		if spk != "" && s.SpeakerID != spk {
			continue
		}
		if filter.SelfOnly != nil && s.IsSelf != *filter.SelfOnly {
			continue
		}
		if q != "" {
			haystack := strings.ToLower(s.Text + " " + s.Translation + " " + s.SpeakerName)
			if !strings.Contains(haystack, q) {
				continue
			}
		}
		out = append(out, s)
	}
	return out
}

// ClearTranscript resets the rolling session transcript without dropping enrolled speakers.
func (h *Hub) ClearTranscript() {
	h.mu.Lock()
	h.segments = nil
	h.uttIndex = make(map[string]int)
	h.sessionStart = time.Now().UnixMilli()
	h.mu.Unlock()
}

// LoadSegments hydrates persisted transcript segments (from SQLite) into the Hub on startup.
func (h *Hub) LoadSegments(segs []CaptionSegment) {
	if len(segs) == 0 {
		return
	}
	h.mu.Lock()
	defer h.mu.Unlock()
	if len(segs) > h.maxSegments {
		segs = segs[len(segs)-h.maxSegments:]
	}
	h.segments = make([]CaptionSegment, 0, len(segs))
	h.uttIndex = make(map[string]int, len(segs))
	for _, s := range segs {
		if s.UtteranceID == "" {
			continue
		}
		h.uttIndex[s.UtteranceID] = len(h.segments)
		h.segments = append(h.segments, s)
	}
}

// GetSegmentByUtterance returns the stored caption segment for a given utterance_id.
func (h *Hub) GetSegmentByUtterance(utteranceID string) (CaptionSegment, bool) {
	h.mu.RLock()
	defer h.mu.RUnlock()
	idx, ok := h.uttIndex[utteranceID]
	if !ok || idx < 0 || idx >= len(h.segments) {
		return CaptionSegment{}, false
	}
	return h.segments[idx], true
}

func (h *Hub) broadcast(ev Event) {
	h.mu.RLock()
	subs := make([]chan Event, 0, len(h.subscribers))
	for _, ch := range h.subscribers {
		subs = append(subs, ch)
	}
	h.mu.RUnlock()

	for _, ch := range subs {
		select {
		case ch <- ev:
		default:
			// Drop oldest buffered event to favor latest live caption over backpressure stalls.
			select {
			case <-ch:
			default:
			}
			select {
			case ch <- ev:
			default:
			}
		}
	}
}
