package hub

import "strings"

// Stable non-speech event ids shared by the Python ASR worker
// (engine/local_asr/worker.py), the Android SenseVoiceTags vocabulary and the
// caption UI (contract C-T24). Raw SenseVoice tags (<|Laughter|>) and legacy
// aliases (bgm/aed/event_unk) are normalized to this set at every ingress.
const (
	EventLaughter   = "laughter"
	EventApplause   = "applause"
	EventMusic      = "music"
	EventCough      = "cough"
	EventCry        = "cry"
	EventBreath     = "breath"
	EventAudioEvent = "audio_event"
	EventOther      = "other"
)

// stableEventIDs is the accepted wire vocabulary; values already in this set
// pass through unchanged.
var stableEventIDs = map[string]bool{
	EventLaughter:   true,
	EventApplause:   true,
	EventMusic:      true,
	EventCough:      true,
	EventCry:        true,
	EventBreath:     true,
	EventAudioEvent: true,
	EventOther:      true,
}

// normalizeOneEvent maps a single raw event token to a stable id. It accepts
// stable ids, bare lowercase tag names and wrapped SenseVoice tags such as
// "<|Applause|>". Unknown/blank tokens return "".
func normalizeOneEvent(raw string) string {
	token := strings.ToLower(strings.TrimSpace(raw))
	token = strings.TrimSpace(strings.TrimSuffix(strings.TrimPrefix(token, "<|"), "|>"))
	if token == "" {
		return ""
	}
	if stableEventIDs[token] {
		return token
	}
	switch token {
	case "bgm":
		return EventMusic
	case "aed":
		return EventAudioEvent
	case "event_unk":
		return EventOther
	default:
		return ""
	}
}

// NormalizeEventIDs maps raw event values (array elements and/or a legacy single
// `event` field) to the stable wire vocabulary, dropping blanks and unknown
// tags and de-duplicating while preserving first-seen order.
func NormalizeEventIDs(values ...string) []string {
	seen := make(map[string]bool)
	out := make([]string, 0, len(values))
	for _, value := range values {
		id := normalizeOneEvent(value)
		if id == "" || seen[id] {
			continue
		}
		seen[id] = true
		out = append(out, id)
	}
	return out
}
