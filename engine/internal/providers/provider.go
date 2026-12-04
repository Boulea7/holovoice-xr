package providers

import (
	"context"
	"os"
	"strings"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
)

// AudioChunk represents a raw PCM16 LE audio frame ingested from WS /ws/captions, /ws/companion, or mic capture.
type AudioChunk struct {
	PCM          []byte
	DiarizePCM   []byte // Optional channel-isolated PCM for CAM++ diarization when stereo was downmixed for cloud ASR
	SampleRateHz int
	Channels     int
	TimestampMs  int64
	ChannelHint  string // "", "left" (self), "right" (interlocutor)
	SourceRole   string // "", "wearer_mic", "interlocutor_mic"
	SpeakerHint  string
	SpeakerName  string
	StreamID     string // Isolates concurrent VAD streams (e.g. headset vs phone companion)
}

// RawCaption is a provider-level recognition output before final speaker-registry routing.
type RawCaption struct {
	UtteranceID string
	Text        string
	Translation string
	Lang        string
	TargetLang  string
	IsFinal     bool
	Confidence  float64
	Emotion     string
	Events      []string
	StartMs     int64
	EndMs       int64
	DurationMs  int
	SpeakerHint string
	SpeakerName string
	IsSelfHint  *bool
	Embedding   []float32
	EnergyDB    float64
	ChannelHint string
	SourceRole  string
	ComputeTier string
	Anchor      *diarize.Anchor3D
}

// EmitFunc delivers recognized captions from a Provider to the engine router.
type EmitFunc func(RawCaption)

// StatusFunc reports provider lifecycle state ("connecting", "waiting_worker", "reconnecting", "ready", "streaming", "error", "stopped").
type StatusFunc func(status, message string)

// Provider defines the pluggable ASR / Realtime Voice backend interface.
type Provider interface {
	Name() string
	Ready() bool
	Start(ctx context.Context, emit EmitFunc, onStatus StatusFunc) error
	SendAudio(ctx context.Context, chunk AudioChunk) error
	UpdateConfig(cfg hub.RuntimeConfig) error
	Close() error
}

// MultiChannelProvider is optionally implemented by providers that run independent VAD/ASR
// streams per channel/stream_id (e.g. LocalProvider).
type MultiChannelProvider interface {
	SupportsMultiChannel() bool
}

// EnvStatus inspects environment variables (and optional local ASR URL) and returns strictly
// boolean readiness indicators without ever exposing secret values.
func EnvStatus(localASRURL string) map[string]bool {
	openAIReady := strings.TrimSpace(os.Getenv("OPENAI_API_KEY")) != ""
	doubaoReady := strings.TrimSpace(os.Getenv("DOUBAO_API_KEY")) != "" ||
		(strings.TrimSpace(os.Getenv("DOUBAO_APP_KEY")) != "" && strings.TrimSpace(os.Getenv("DOUBAO_ACCESS_KEY")) != "")
	deepgramReady := strings.TrimSpace(os.Getenv("DEEPGRAM_API_KEY")) != ""
	localReady := strings.TrimSpace(localASRURL) != "" || strings.TrimSpace(os.Getenv("LOCAL_ASR_URL")) != ""

	return map[string]bool{
		"local":    localReady,
		"openai":   openAIReady,
		"doubao":   doubaoReady,
		"deepgram": deepgramReady,
	}
}
