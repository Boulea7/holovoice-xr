package providers

import (
	"context"
	"os"
	"strings"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
)

// AudioChunk represents a raw PCM16 LE audio frame ingested from WS /ws/captions or microphone capture.
type AudioChunk struct {
	PCM          []byte
	SampleRateHz int
	Channels     int
	TimestampMs  int64
	ChannelHint  string // "", "left" (self), "right" (interlocutor)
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
	StartMs     int64
	EndMs       int64
	SpeakerHint string
	SpeakerName string
	IsSelfHint  *bool
	Embedding   []float32
	EnergyDB    float64
	ChannelHint string
	Anchor      *diarize.Anchor3D
}

// EmitFunc delivers recognized captions from a Provider to the engine router.
type EmitFunc func(RawCaption)

// StatusFunc reports provider lifecycle state ("connecting", "ready", "streaming", "error", "stopped").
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

// EnvStatus inspects environment variables (and optional local ASR URL) and returns strictly
// boolean readiness indicators without ever exposing secret values.
func EnvStatus(localASRURL string) map[string]bool {
	openAIReady := strings.TrimSpace(os.Getenv("OPENAI_API_KEY")) != ""
	doubaoReady := strings.TrimSpace(os.Getenv("DOUBAO_API_KEY")) != "" ||
		(strings.TrimSpace(os.Getenv("DOUBAO_APP_KEY")) != "" && strings.TrimSpace(os.Getenv("DOUBAO_ACCESS_KEY")) != "")
	localReady := strings.TrimSpace(localASRURL) != "" || strings.TrimSpace(os.Getenv("LOCAL_ASR_URL")) != ""

	return map[string]bool{
		"demo":   true,
		"openai": openAIReady,
		"doubao": doubaoReady,
		"local":  localReady,
	}
}
