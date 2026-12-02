package providers

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/gorilla/websocket"
)

const (
	DefaultOpenAIRealtimeBaseURL = "wss://api.openai.com/v1/realtime"
	DefaultOpenAITranscribeModel = "gpt-4o-transcribe"
	OpenAIRealtimeSampleRate     = 24000
)

// OpenAIConfig configures the OpenAI Realtime / Transcription API (GPT Live API) adapter.
// Secrets are strictly supplied from OPENAI_API_KEY env var or runtime struct injection (never hardcoded).
type OpenAIConfig struct {
	APIKey           string
	BaseURL          string // e.g. wss://api.openai.com/v1/realtime or self-hosted speaches ws://127.0.0.1:8000/v1/realtime
	Model            string // gpt-4o-transcribe | gpt-4o-mini-transcribe | gpt-live-transcribe | gpt-realtime
	Protocol         string // "ga" (default, omits OpenAI-Beta) or "beta" (adds OpenAI-Beta: realtime=v1)
	VADMode          string // "semantic_vad" | "server_vad" | "client"
	Language         string // Optional ISO-639-1 hint (e.g., "zh", "en", "ja")
	TargetLang       string // Optional live translation language when Bilingual is true
	Bilingual        bool
	ClientVADThresh  float64 // dBFS threshold when Model == gpt-live-transcribe or VADMode == client
	ClientSilenceMs  int64   // Silence duration before sending input_audio_buffer.commit
	Dialer           *websocket.Dialer
}

// OpenAIConfigFromEnv constructs OpenAIConfig strictly from environment variables.
func OpenAIConfigFromEnv() OpenAIConfig {
	baseURL := strings.TrimSpace(os.Getenv("OPENAI_REALTIME_BASE_URL"))
	if baseURL == "" {
		baseURL = strings.TrimSpace(os.Getenv("OPENAI_REALTIME_URL"))
	}
	if baseURL == "" {
		baseURL = DefaultOpenAIRealtimeBaseURL
	}
	model := strings.TrimSpace(os.Getenv("OPENAI_TRANSCRIBE_MODEL"))
	if model == "" {
		model = strings.TrimSpace(os.Getenv("OPENAI_REALTIME_MODEL"))
	}
	if model == "" {
		model = DefaultOpenAITranscribeModel
	}
	proto := strings.TrimSpace(strings.ToLower(os.Getenv("OPENAI_REALTIME_PROTOCOL")))
	if proto == "" {
		proto = "ga"
	}
	vad := strings.TrimSpace(os.Getenv("OPENAI_VAD_MODE"))
	if vad == "" {
		vad = "semantic_vad"
	}
	return OpenAIConfig{
		APIKey:          strings.TrimSpace(os.Getenv("OPENAI_API_KEY")),
		BaseURL:         baseURL,
		Model:           model,
		Protocol:        proto,
		VADMode:         vad,
		Language:        strings.TrimSpace(os.Getenv("OPENAI_TRANSCRIBE_LANG")),
		TargetLang:      "en",
		Bilingual:       true,
		ClientVADThresh: -34.0,
		ClientSilenceMs: 450,
	}
}

// OpenAIProvider streams PCM16 24kHz audio to OpenAI Realtime / Transcription API (or compatible servers like speaches).
type OpenAIProvider struct {
	mu      sync.Mutex
	writeMu sync.Mutex
	cfg     OpenAIConfig
	conn    *websocket.Conn
	cancel  context.CancelFunc
	doneCh  chan struct{}

	// Rolling buffers for assembling delta captions & attaching local acoustic embeddings.
	partialByItem map[string]string
	transByItem   map[string]string
	lastItemID    string
	recentPCM     []byte
	lastEnergyDB  float64
	lastSpeechMs  int64
	hasPendingPCM bool
	seq           atomic.Uint64
}

// NewOpenAIProvider creates a new OpenAI Realtime provider.
func NewOpenAIProvider(cfg OpenAIConfig) *OpenAIProvider {
	if cfg.BaseURL == "" {
		cfg.BaseURL = DefaultOpenAIRealtimeBaseURL
	}
	if cfg.Model == "" {
		cfg.Model = DefaultOpenAITranscribeModel
	}
	if cfg.Protocol == "" {
		cfg.Protocol = "ga"
	}
	if cfg.VADMode == "" {
		cfg.VADMode = "semantic_vad"
	}
	if cfg.ClientVADThresh == 0 {
		cfg.ClientVADThresh = -34.0
	}
	if cfg.ClientSilenceMs <= 0 {
		cfg.ClientSilenceMs = 450
	}
	return &OpenAIProvider{
		cfg:           cfg,
		partialByItem: make(map[string]string),
		transByItem:   make(map[string]string),
	}
}

func (p *OpenAIProvider) Name() string { return "openai" }

func (p *OpenAIProvider) Ready() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.cfg.APIKey != "" {
		return true
	}
	// Self-hosted OpenAI-compatible realtime endpoints (e.g. speaches on localhost) may omit API key.
	u, err := url.Parse(p.cfg.BaseURL)
	if err == nil && (u.Hostname() == "127.0.0.1" || u.Hostname() == "localhost") {
		return true
	}
	return false
}

// EndpointURL returns the normalized GA transcription WebSocket URL without ?model= query parameters.
func (p *OpenAIProvider) EndpointURL() (string, error) {
	p.mu.Lock()
	base := p.cfg.BaseURL
	model := p.cfg.Model
	p.mu.Unlock()

	u, err := url.Parse(base)
	if err != nil {
		return "", fmt.Errorf("invalid openai realtime base url: %w", err)
	}
	q := u.Query()
	// Per OpenAI Realtime GA transcription spec, do NOT include ?model= in the WS URL;
	// pass model inside session.update instead.
	q.Del("model")
	if model != "gpt-realtime" && q.Get("intent") == "" {
		q.Set("intent", "transcription")
	}
	u.RawQuery = q.Encode()
	return u.String(), nil
}

// RequestHeaders constructs WebSocket handshake headers adhering to GA vs Beta protocol rules.
func (p *OpenAIProvider) RequestHeaders() http.Header {
	p.mu.Lock()
	apiKey := p.cfg.APIKey
	proto := p.cfg.Protocol
	p.mu.Unlock()

	hdr := http.Header{}
	if apiKey != "" {
		hdr.Set("Authorization", "Bearer "+apiKey)
	}
	// GA mode intentionally omits OpenAI-Beta; opt-in beta toggle enables legacy header.
	if strings.EqualFold(proto, "beta") {
		hdr.Set("OpenAI-Beta", "realtime=v1")
	}
	return hdr
}

// BuildSessionUpdate produces the GA session.update frame for transcription or live realtime translation.
func (p *OpenAIProvider) BuildSessionUpdate() map[string]any {
	p.mu.Lock()
	cfg := p.cfg
	p.mu.Unlock()

	useClientVAD := strings.EqualFold(cfg.Model, "gpt-live-transcribe") || strings.EqualFold(cfg.VADMode, "client")
	var turnDetection any
	if useClientVAD {
		// gpt-live-transcribe requires turn_detection: null + explicit input_audio_buffer.commit.
		turnDetection = nil
	} else {
		vadType := cfg.VADMode
		if vadType != "server_vad" && vadType != "semantic_vad" {
			vadType = "semantic_vad"
		}
		td := map[string]any{
			"type": vadType,
		}
		if vadType == "server_vad" {
			td["threshold"] = 0.5
			td["prefix_padding_ms"] = 300
			td["silence_duration_ms"] = 450
		} else {
			td["eagerness"] = "medium"
		}
		turnDetection = td
	}

	transcription := map[string]any{
		"model": cfg.Model,
	}
	if cfg.Language != "" {
		transcription["language"] = cfg.Language
	}

	if strings.EqualFold(cfg.Model, "gpt-realtime") {
		instructions := "Transcribe user speech accurately."
		if cfg.Bilingual && cfg.TargetLang != "" {
			instructions = fmt.Sprintf("You are a live interpreter. Provide a concise, natural translation into %s for each utterance without commentary.", cfg.TargetLang)
		}
		return map[string]any{
			"type": "session.update",
			"session": map[string]any{
				"type":         "realtime",
				"model":        cfg.Model,
				"instructions": instructions,
				"audio": map[string]any{
					"input": map[string]any{
						"format": map[string]any{
							"type": "audio/pcm",
							"rate": OpenAIRealtimeSampleRate,
						},
						"transcription":  transcription,
						"turn_detection": turnDetection,
					},
				},
			},
		}
	}

	// GA Realtime Transcription session payload.
	return map[string]any{
		"type": "session.update",
		"session": map[string]any{
			"type": "transcription",
			"audio": map[string]any{
				"input": map[string]any{
					"format": map[string]any{
						"type": "audio/pcm",
						"rate": OpenAIRealtimeSampleRate,
					},
					"transcription":  transcription,
					"turn_detection": turnDetection,
				},
			},
		},
	}
}

// BuildAudioAppend encodes a PCM16 chunk (resampled to 24kHz mono) as input_audio_buffer.append.
func BuildAudioAppend(pcm []byte, sampleRateHz int) map[string]any {
	if sampleRateHz <= 0 {
		sampleRateHz = 16000
	}
	pcm24k := diarize.ResamplePCM16Mono(pcm, sampleRateHz, OpenAIRealtimeSampleRate)
	return map[string]any{
		"type":  "input_audio_buffer.append",
		"audio": base64.StdEncoding.EncodeToString(pcm24k),
	}
}

// Start connects to OpenAI Realtime WebSocket, configures the session, and reads streaming caption events.
func (p *OpenAIProvider) Start(ctx context.Context, emit EmitFunc, onStatus StatusFunc) error {
	if !p.Ready() {
		if onStatus != nil {
			onStatus("error", "OPENAI_API_KEY is not set; configure env var or switch to --provider demo")
		}
		return errors.New("openai provider requires OPENAI_API_KEY")
	}

	endpoint, err := p.EndpointURL()
	if err != nil {
		return err
	}
	headers := p.RequestHeaders()

	p.mu.Lock()
	dialer := p.cfg.Dialer
	if dialer == nil {
		dialer = websocket.DefaultDialer
	}
	p.mu.Unlock()

	if onStatus != nil {
		onStatus("connecting", "Connecting to OpenAI Realtime API")
	}

	conn, _, err := dialer.DialContext(ctx, endpoint, headers)
	if err != nil {
		if onStatus != nil {
			onStatus("error", fmt.Sprintf("OpenAI Realtime dial failed: %v", err))
		}
		return fmt.Errorf("openai realtime dial: %w", err)
	}

	runCtx, cancel := context.WithCancel(ctx)
	doneCh := make(chan struct{})

	p.mu.Lock()
	p.conn = conn
	p.cancel = cancel
	p.doneCh = doneCh
	p.mu.Unlock()

	if err := p.writeJSON(p.BuildSessionUpdate()); err != nil {
		_ = conn.Close()
		cancel()
		close(doneCh)
		return fmt.Errorf("openai session.update: %w", err)
	}

	if onStatus != nil {
		onStatus("streaming", "OpenAI Realtime session active")
	}

	go func() {
		defer func() {
			_ = conn.Close()
			close(doneCh)
		}()
		for {
			select {
			case <-runCtx.Done():
				return
			default:
			}
			_, raw, err := conn.ReadMessage()
			if err != nil {
				if runCtx.Err() == nil && onStatus != nil {
					onStatus("error", fmt.Sprintf("OpenAI Realtime stream closed: %v", err))
				}
				return
			}
			if capEv, statusMsg, ok := p.ParseServerEvent(raw); ok {
				emit(capEv)
			} else if statusMsg != "" && onStatus != nil {
				onStatus("info", statusMsg)
			}
		}
	}()
	return nil
}

// SendAudio resamples incoming PCM16 audio to 24kHz and streams input_audio_buffer.append frames.
// When using client-side VAD (e.g. gpt-live-transcribe), commits automatically after silence.
func (p *OpenAIProvider) SendAudio(_ context.Context, chunk AudioChunk) error {
	if len(chunk.PCM) == 0 {
		return nil
	}
	sr := chunk.SampleRateHz
	if sr <= 0 {
		sr = 16000
	}
	feats := diarize.ExtractPCM16Features(chunk.PCM, sr)

	p.mu.Lock()
	conn := p.conn
	cfg := p.cfg
	p.lastEnergyDB = feats.EnergyDB
	// Keep up to 1.5s of rolling 16kHz PCM for local voiceprint embedding extraction.
	pcm16k := diarize.ResamplePCM16Mono(chunk.PCM, sr, 16000)
	p.recentPCM = append(p.recentPCM, pcm16k...)
	const maxBufBytes = 16000 * 2 * 2 // 2 seconds
	if len(p.recentPCM) > maxBufBytes {
		p.recentPCM = append([]byte(nil), p.recentPCM[len(p.recentPCM)-maxBufBytes:]...)
	}
	nowMs := chunk.TimestampMs
	if nowMs <= 0 {
		nowMs = time.Now().UnixMilli()
	}
	useClientVAD := strings.EqualFold(cfg.Model, "gpt-live-transcribe") || strings.EqualFold(cfg.VADMode, "client")
	shouldCommit := false
	if useClientVAD {
		if feats.EnergyDB >= cfg.ClientVADThresh {
			p.lastSpeechMs = nowMs
			p.hasPendingPCM = true
		} else if p.hasPendingPCM && nowMs-p.lastSpeechMs >= cfg.ClientSilenceMs {
			shouldCommit = true
			p.hasPendingPCM = false
		}
	}
	p.mu.Unlock()

	if conn == nil {
		return errors.New("openai realtime not connected")
	}
	if err := p.writeJSON(BuildAudioAppend(chunk.PCM, sr)); err != nil {
		return err
	}
	if shouldCommit {
		return p.writeJSON(map[string]any{"type": "input_audio_buffer.commit"})
	}
	return nil
}

// ParseServerEvent decodes an OpenAI Realtime JSON server frame into a normalized RawCaption.
func (p *OpenAIProvider) ParseServerEvent(raw []byte) (RawCaption, string, bool) {
	var msg struct {
		Type       string `json:"type"`
		ItemID     string `json:"item_id"`
		ResponseID string `json:"response_id"`
		Delta      string `json:"delta"`
		Transcript string `json:"transcript"`
		Text       string `json:"text"`
		Error      *struct {
			Message string `json:"message"`
			Code    string `json:"code"`
		} `json:"error"`
	}
	if err := json.Unmarshal(raw, &msg); err != nil {
		return RawCaption{}, "", false
	}

	p.mu.Lock()
	defer p.mu.Unlock()

	now := time.Now().UnixMilli()
	itemID := msg.ItemID
	if itemID == "" {
		if p.lastItemID != "" {
			itemID = p.lastItemID
		} else {
			itemID = fmt.Sprintf("oai-%d", p.seq.Add(1))
		}
	}

	switch msg.Type {
	case "conversation.item.input_audio_transcription.delta":
		p.lastItemID = itemID
		p.partialByItem[itemID] += msg.Delta
		emb, energy := p.snapshotAcousticsLocked()
		return RawCaption{
			UtteranceID: itemID,
			Text:        strings.TrimSpace(p.partialByItem[itemID]),
			Translation: p.transByItem[itemID],
			Lang:        p.inferLangLocked(p.partialByItem[itemID]),
			TargetLang:  p.cfg.TargetLang,
			IsFinal:     false,
			Confidence:  0.86,
			StartMs:     now,
			EndMs:       now,
			Embedding:   emb,
			EnergyDB:    energy,
		}, "", true

	case "conversation.item.input_audio_transcription.completed":
		p.lastItemID = itemID
		finalText := strings.TrimSpace(msg.Transcript)
		if finalText == "" {
			finalText = strings.TrimSpace(p.partialByItem[itemID])
		}
		p.partialByItem[itemID] = finalText
		emb, energy := p.snapshotAcousticsLocked()
		p.recentPCM = nil
		return RawCaption{
			UtteranceID: itemID,
			Text:        finalText,
			Translation: p.transByItem[itemID],
			Lang:        p.inferLangLocked(finalText),
			TargetLang:  p.cfg.TargetLang,
			IsFinal:     true,
			Confidence:  0.94,
			StartMs:     now,
			EndMs:       now,
			Embedding:   emb,
			EnergyDB:    energy,
		}, "", true

	case "response.audio_transcript.delta", "response.text.delta", "response.output_text.delta":
		if !p.cfg.Bilingual {
			return RawCaption{}, "", false
		}
		targetItem := p.lastItemID
		if targetItem == "" {
			targetItem = itemID
		}
		p.transByItem[targetItem] += msg.Delta
		baseText := p.partialByItem[targetItem]
		if baseText == "" {
			return RawCaption{}, "", false
		}
		return RawCaption{
			UtteranceID: targetItem,
			Text:        baseText,
			Translation: strings.TrimSpace(p.transByItem[targetItem]),
			Lang:        p.inferLangLocked(baseText),
			TargetLang:  p.cfg.TargetLang,
			IsFinal:     false,
			Confidence:  0.90,
			StartMs:     now,
			EndMs:       now,
		}, "", true

	case "response.audio_transcript.done", "response.text.done", "response.output_text.done":
		if !p.cfg.Bilingual {
			return RawCaption{}, "", false
		}
		targetItem := p.lastItemID
		if targetItem == "" {
			targetItem = itemID
		}
		trans := strings.TrimSpace(msg.Transcript)
		if trans == "" {
			trans = strings.TrimSpace(msg.Text)
		}
		if trans == "" {
			trans = strings.TrimSpace(p.transByItem[targetItem])
		}
		p.transByItem[targetItem] = trans
		baseText := p.partialByItem[targetItem]
		if baseText == "" {
			return RawCaption{}, "", false
		}
		return RawCaption{
			UtteranceID: targetItem,
			Text:        baseText,
			Translation: trans,
			Lang:        p.inferLangLocked(baseText),
			TargetLang:  p.cfg.TargetLang,
			IsFinal:     true,
			Confidence:  0.95,
			StartMs:     now,
			EndMs:       now,
		}, "", true

	case "error":
		if msg.Error != nil {
			return RawCaption{}, fmt.Sprintf("OpenAI error (%s): %s", msg.Error.Code, msg.Error.Message), false
		}
		return RawCaption{}, "OpenAI realtime error event", false

	case "session.created", "session.updated":
		return RawCaption{}, fmt.Sprintf("OpenAI %s", msg.Type), false
	}

	return RawCaption{}, "", false
}

// UpdateConfig pushes updated VAD or bilingual translation config to an active session.
func (p *OpenAIProvider) UpdateConfig(cfg hub.RuntimeConfig) error {
	p.mu.Lock()
	p.cfg.Bilingual = cfg.Bilingual
	if cfg.TargetLang != "" {
		p.cfg.TargetLang = cfg.TargetLang
	}
	if cfg.VADMode != "" {
		p.cfg.VADMode = cfg.VADMode
	}
	connected := p.conn != nil
	p.mu.Unlock()

	if connected {
		return p.writeJSON(p.BuildSessionUpdate())
	}
	return nil
}

// Close terminates the OpenAI Realtime WebSocket cleanly.
func (p *OpenAIProvider) Close() error {
	p.mu.Lock()
	cancel := p.cancel
	conn := p.conn
	done := p.doneCh
	p.conn = nil
	p.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	if conn != nil {
		_ = conn.Close()
	}
	if done != nil {
		select {
		case <-done:
		case <-time.After(2 * time.Second):
		}
	}
	return nil
}

func (p *OpenAIProvider) writeJSON(payload any) error {
	p.writeMu.Lock()
	defer p.writeMu.Unlock()

	p.mu.Lock()
	conn := p.conn
	p.mu.Unlock()
	if conn == nil {
		return errors.New("openai realtime websocket closed")
	}
	return conn.WriteJSON(payload)
}

func (p *OpenAIProvider) snapshotAcousticsLocked() ([]float32, float64) {
	if len(p.recentPCM) < 320 {
		return nil, p.lastEnergyDB
	}
	feats := diarize.ExtractPCM16Features(p.recentPCM, 16000)
	return feats.Embedding, feats.EnergyDB
}

func (p *OpenAIProvider) inferLangLocked(text string) string {
	if p.cfg.Language != "" {
		return p.cfg.Language
	}
	return detectScriptLang(text)
}

func detectScriptLang(s string) string {
	var hasHan, hasKana bool
	for _, r := range s {
		if (r >= 0x3040 && r <= 0x30FF) || (r >= 0x31F0 && r <= 0x31FF) {
			hasKana = true
		} else if r >= 0x4E00 && r <= 0x9FFF {
			hasHan = true
		}
	}
	if hasKana {
		return "ja"
	}
	if hasHan {
		return "zh"
	}
	return "en"
}
