package hub

import "github.com/Boulea7/holovoice-xr/engine/internal/diarize"

// EventType enumerates real-time caption and control event types shared across WS, SSE, and NDJSON.
type EventType string

const (
	EventSnapshot       EventType = "snapshot"
	EventCaptionPartial EventType = "caption.partial"
	EventCaptionFinal   EventType = "caption.final"
	EventSpeakerUpdated EventType = "speaker.updated"
	EventProviderStatus EventType = "provider.status"
	EventPong           EventType = "pong"
	EventError          EventType = "error"
)

// CaptionSegment represents a live partial hypothesis or finalized utterance bound to a speaker.
type CaptionSegment struct {
	ID          string  `json:"id"`
	UtteranceID string  `json:"utterance_id"`
	SpeakerID   string  `json:"speaker_id"`
	SpeakerName string  `json:"speaker_name"`
	IsSelf      bool    `json:"is_self"`
	SourceRole  string  `json:"source_role,omitempty"`
	ComputeTier string  `json:"compute_tier,omitempty"`
	Text        string  `json:"text"`
	Translation string  `json:"translation,omitempty"`
	Lang        string  `json:"lang"`
	TargetLang  string  `json:"target_lang,omitempty"`
	IsFinal     bool    `json:"is_final"`
	Confidence  float64 `json:"confidence"`
	Emotion     string  `json:"emotion,omitempty"`
	// Events carries the stable non-speech event ids (laughter/applause/music/
	// cough/cry/breath/audio_event/other) normalized from the SenseVoice tag
	// vocabulary by the ASR worker and/or the provider/api layers (contract C-T24).
	Events  []string          `json:"events,omitempty"`
	StartMs int64             `json:"start_ms"`
	EndMs   int64             `json:"end_ms"`
	Anchor  *diarize.Anchor3D `json:"anchor,omitempty"`
}

// Event is the canonical JSON wire envelope pushed over WS /ws/captions, SSE /api/v1/events, and --ndjson.
type Event struct {
	Type     EventType         `json:"type"`
	TsMs     int64             `json:"ts_ms"`
	Provider string            `json:"provider,omitempty"`
	Status   string            `json:"status,omitempty"`
	Message  string            `json:"message,omitempty"`
	Speakers []diarize.Speaker `json:"speakers,omitempty"`
	Segments []CaptionSegment  `json:"segments,omitempty"`
	Segment  *CaptionSegment   `json:"segment,omitempty"`
	Speaker  *diarize.Speaker  `json:"speaker,omitempty"`
}

// RuntimeConfig holds live non-secret daemon configuration.
type RuntimeConfig struct {
	Provider       string `json:"provider"`
	TargetLang     string `json:"target_lang"`
	Bilingual      bool   `json:"bilingual"`
	VADMode        string `json:"vad_mode"`
	SampleRateHz   int    `json:"sample_rate_hz"`
	Translator     string `json:"translator,omitempty"`
	TranslateURL   string `json:"translate_url,omitempty"`
	TranslateModel string `json:"translate_model,omitempty"`
}

// TranscriptFilter filters stored transcript segments for search and export.
type TranscriptFilter struct {
	SpeakerID  string
	Query      string
	SelfOnly   *bool
	FinalsOnly bool
}
