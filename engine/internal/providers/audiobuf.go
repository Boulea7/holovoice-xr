package providers

import (
	"context"
	"sync"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
)

type audioFrame struct {
	streamStartMs int64
	streamEndMs   int64
	wallStartMs   int64
	wallEndMs     int64
	pcm16k        []byte
	diarize16k    []byte
	energyDB      float64
	channelHint   string
	sourceRole    string
	speakerHint   string
	speakerName   string
}

// AudioSlice holds timestamp-aligned 16kHz PCM and source metadata for a recognized utterance.
type AudioSlice struct {
	PCM         []byte
	EnergyDB    float64
	ChannelHint string
	SourceRole  string
	SpeakerHint string
	SpeakerName string
	WallStartMs int64
	WallEndMs   int64
	DurationMs  int
}

// TimestampedAudioBuffer maintains a rolling ring of 16kHz PCM frames indexed by both stream time
// (milliseconds sent since WS session start) and wall-clock time so cloud ASR segment timestamps
// align precisely to the original utterance PCM and stereo/companion ChannelHint.
type TimestampedAudioBuffer struct {
	mu            sync.Mutex
	maxWindowMs   int64
	streamClockMs int64
	frames        []audioFrame
}

// NewTimestampedAudioBuffer creates a rolling buffer retaining up to maxWindowMs of 16kHz PCM.
func NewTimestampedAudioBuffer(maxWindowMs int64) *TimestampedAudioBuffer {
	if maxWindowMs <= 0 {
		maxWindowMs = 30000
	}
	return &TimestampedAudioBuffer{
		maxWindowMs: maxWindowMs,
	}
}

// ResetStreamClock resets the cumulative stream timeline on WS reconnect while keeping wall timestamps valid.
func (b *TimestampedAudioBuffer) ResetStreamClock() {
	b.mu.Lock()
	b.streamClockMs = 0
	b.frames = nil
	b.mu.Unlock()
}

// StreamClockMs returns the current cumulative audio stream position in milliseconds.
func (b *TimestampedAudioBuffer) StreamClockMs() int64 {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.streamClockMs
}

// Append records a 16kHz mono PCM chunk (plus optional channel-isolated diarizePCM) with its metadata.
func (b *TimestampedAudioBuffer) Append(
	pcm16k []byte,
	diarize16k []byte,
	wallMs int64,
	channelHint string,
	sourceRole string,
	speakerHint string,
	speakerName string,
) (streamStartMs int64, streamEndMs int64, energyDB float64) {
	if len(pcm16k) < 2 {
		return b.StreamClockMs(), b.StreamClockMs(), -96.0
	}
	if wallMs <= 0 {
		wallMs = time.Now().UnixMilli()
	}
	durMs := int64(len(pcm16k)/2) * 1000 / 16000
	if durMs <= 0 {
		durMs = 1
	}

	metricPCM := pcm16k
	if len(diarize16k) >= 2 {
		metricPCM = diarize16k
	}
	feats := diarize.ExtractPCM16Features(metricPCM, 16000)

	pcmCopy := make([]byte, len(pcm16k))
	copy(pcmCopy, pcm16k)
	var diarCopy []byte
	if len(diarize16k) >= 2 {
		diarCopy = make([]byte, len(diarize16k))
		copy(diarCopy, diarize16k)
	}

	b.mu.Lock()
	defer b.mu.Unlock()

	streamStartMs = b.streamClockMs
	streamEndMs = streamStartMs + durMs
	b.streamClockMs = streamEndMs

	b.frames = append(b.frames, audioFrame{
		streamStartMs: streamStartMs,
		streamEndMs:   streamEndMs,
		wallStartMs:   wallMs,
		wallEndMs:     wallMs + durMs,
		pcm16k:        pcmCopy,
		diarize16k:    diarCopy,
		energyDB:      feats.EnergyDB,
		channelHint:   channelHint,
		sourceRole:    sourceRole,
		speakerHint:   speakerHint,
		speakerName:   speakerName,
	})

	// Prune frames older than maxWindowMs.
	cutoff := streamEndMs - b.maxWindowMs
	drop := 0
	for drop < len(b.frames) && b.frames[drop].streamEndMs < cutoff {
		drop++
	}
	if drop > 0 {
		b.frames = append([]audioFrame(nil), b.frames[drop:]...)
	}

	return streamStartMs, streamEndMs, feats.EnergyDB
}

// SliceByStreamMs returns the exact PCM bytes and dominant metadata overlapping [startMs, endMs]
// on the provider stream timeline.
func (b *TimestampedAudioBuffer) SliceByStreamMs(startMs, endMs int64) AudioSlice {
	b.mu.Lock()
	defer b.mu.Unlock()

	if len(b.frames) == 0 {
		return AudioSlice{EnergyDB: -96.0}
	}
	if endMs <= startMs {
		endMs = b.streamClockMs
	}
	if startMs < 0 {
		startMs = 0
	}

	var matched []audioFrame
	for _, f := range b.frames {
		if f.streamEndMs <= startMs || f.streamStartMs >= endMs {
			continue
		}
		matched = append(matched, f)
	}
	if len(matched) == 0 {
		return AudioSlice{EnergyDB: -96.0}
	}
	return buildAudioSlice(matched, startMs, endMs)
}

// SliceRecent returns the most recent durationMs of audio (fallback only when a provider omits timestamps).
func (b *TimestampedAudioBuffer) SliceRecent(durationMs int64) AudioSlice {
	b.mu.Lock()
	defer b.mu.Unlock()

	if len(b.frames) == 0 {
		return AudioSlice{EnergyDB: -96.0}
	}
	if durationMs <= 0 {
		durationMs = 1500
	}
	endMs := b.streamClockMs
	startMs := endMs - durationMs
	if startMs < 0 {
		startMs = 0
	}
	var matched []audioFrame
	for _, f := range b.frames {
		if f.streamEndMs <= startMs {
			continue
		}
		matched = append(matched, f)
	}
	if len(matched) == 0 {
		return AudioSlice{EnergyDB: -96.0}
	}
	return buildAudioSlice(matched, startMs, endMs)
}

func buildAudioSlice(frames []audioFrame, startMs, endMs int64) AudioSlice {
	var pcmOut []byte
	channelCounts := make(map[string]int64)
	roleCounts := make(map[string]int64)
	speakerHintCounts := make(map[string]int64)
	speakerNameByHint := make(map[string]string)

	var wallStart, wallEnd int64
	for idx, f := range frames {
		src := f.pcm16k
		if len(f.diarize16k) >= 2 {
			src = f.diarize16k
		}
		// Compute exact sample-aligned sub-slice within this frame.
		ovStart := max64(startMs, f.streamStartMs)
		ovEnd := min64(endMs, f.streamEndMs)
		if ovEnd <= ovStart {
			continue
		}
		frameDur := max64(1, f.streamEndMs-f.streamStartMs)
		totalSamples := len(src) / 2
		s0 := int(float64(ovStart-f.streamStartMs) / float64(frameDur) * float64(totalSamples))
		s1 := int(float64(ovEnd-f.streamStartMs) / float64(frameDur) * float64(totalSamples))
		if s0 < 0 {
			s0 = 0
		}
		if s1 > totalSamples {
			s1 = totalSamples
		}
		if s1 > s0 {
			pcmOut = append(pcmOut, src[s0*2:s1*2]...)
		}

		ovDur := ovEnd - ovStart
		if idx == 0 || wallStart == 0 {
			wallStart = f.wallStartMs + (ovStart - f.streamStartMs)
		}
		wallEnd = f.wallStartMs + (ovEnd - f.streamStartMs)

		if f.channelHint != "" {
			channelCounts[f.channelHint] += ovDur
		}
		if f.sourceRole != "" {
			roleCounts[f.sourceRole] += ovDur
		}
		if f.speakerHint != "" {
			speakerHintCounts[f.speakerHint] += ovDur
			if f.speakerName != "" {
				speakerNameByHint[f.speakerHint] = f.speakerName
			}
		}
	}

	feats := diarize.ExtractPCM16Features(pcmOut, 16000)
	dominantHint := pickDominantKey(speakerHintCounts)
	return AudioSlice{
		PCM:         pcmOut,
		EnergyDB:    feats.EnergyDB,
		ChannelHint: pickDominantKey(channelCounts),
		SourceRole:  pickDominantKey(roleCounts),
		SpeakerHint: dominantHint,
		SpeakerName: speakerNameByHint[dominantHint],
		WallStartMs: wallStart,
		WallEndMs:   wallEnd,
		DurationMs:  feats.DurationMs,
	}
}

func pickDominantKey(counts map[string]int64) string {
	var best string
	var bestDur int64
	for k, dur := range counts {
		if dur > bestDur || (dur == bestDur && k < best) {
			best = k
			bestDur = dur
		}
	}
	return best
}

func min64(a, b int64) int64 {
	if a < b {
		return a
	}
	return b
}

// extractCAMEmbedding calls the unified 192-dim CAM++ extractor when available and audio >= 400ms.
func extractCAMEmbedding(ext diarize.EmbeddingExtractor, slice AudioSlice) []float32 {
	if ext == nil || len(slice.PCM) < 16000*2*4/10 { // >= 400ms @ 16kHz
		return nil
	}
	ctx, cancel := context.WithTimeout(context.Background(), 1500*time.Millisecond)
	defer cancel()
	emb, err := ext.ExtractEmbedding(ctx, slice.PCM, 16000)
	if err != nil {
		return nil
	}
	valid, err := diarize.ValidateCAMPlusPlusEmbedding(emb)
	if err != nil {
		return nil
	}
	return valid
}
