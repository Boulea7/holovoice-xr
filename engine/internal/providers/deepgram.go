package providers

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/gorilla/websocket"
)

const (
	DefaultDeepgramWSURL = "wss://api.deepgram.com/v1/listen"
	DefaultDeepgramModel = "nova-3"
)

// DeepgramConfig configures Deepgram Nova-3 Streaming WebSocket ASR.
// Secrets are strictly supplied from DEEPGRAM_API_KEY env var or caller injection.
type DeepgramConfig struct {
	APIKey           string
	BaseURL          string
	Model            string
	Language         string // "multi" (default for Nova-3 multilingual) or ISO code
	SampleRateHz     int
	ReconnectBackoff time.Duration
	Embedder         diarize.EmbeddingExtractor
	Dialer           *websocket.Dialer
}

// DeepgramConfigFromEnv builds DeepgramConfig strictly from environment variables.
func DeepgramConfigFromEnv() DeepgramConfig {
	base := strings.TrimSpace(os.Getenv("DEEPGRAM_WS_URL"))
	if base == "" {
		base = DefaultDeepgramWSURL
	}
	model := strings.TrimSpace(os.Getenv("DEEPGRAM_MODEL"))
	if model == "" {
		model = DefaultDeepgramModel
	}
	lang := strings.TrimSpace(os.Getenv("DEEPGRAM_LANGUAGE"))
	if lang == "" {
		lang = "multi"
	}
	return DeepgramConfig{
		APIKey:           strings.TrimSpace(os.Getenv("DEEPGRAM_API_KEY")),
		BaseURL:          base,
		Model:            model,
		Language:         lang,
		SampleRateHz:     16000,
		ReconnectBackoff: 500 * time.Millisecond,
	}
}

// DeepgramProvider implements Provider for Deepgram Nova-3 live WebSocket streaming ASR
// with automatic WS reconnect, stereo ChannelHint preservation, and segment-timestamp PCM alignment.
type DeepgramProvider struct {
	mu          sync.Mutex
	writeMu     sync.Mutex
	cfg         DeepgramConfig
	conn        *websocket.Conn
	cancel      context.CancelFunc
	doneCh      chan struct{}
	audioBuf    *TimestampedAudioBuffer
	activeUttID string
	uttSeq      atomic.Uint64
}

// NewDeepgramProvider creates a Deepgram Nova-3 streaming ASR provider.
func NewDeepgramProvider(cfg DeepgramConfig) *DeepgramProvider {
	if cfg.BaseURL == "" {
		cfg.BaseURL = DefaultDeepgramWSURL
	}
	if cfg.Model == "" {
		cfg.Model = DefaultDeepgramModel
	}
	if cfg.Language == "" {
		cfg.Language = "multi"
	}
	if cfg.SampleRateHz <= 0 {
		cfg.SampleRateHz = 16000
	}
	if cfg.ReconnectBackoff <= 0 {
		cfg.ReconnectBackoff = 500 * time.Millisecond
	}
	return &DeepgramProvider{
		cfg:      cfg,
		audioBuf: NewTimestampedAudioBuffer(30000),
	}
}

func (p *DeepgramProvider) Name() string { return "deepgram" }

func (p *DeepgramProvider) Ready() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return strings.TrimSpace(p.cfg.APIKey) != ""
}

// EndpointURL builds the Deepgram streaming listen URL with Nova-3 linear16 parameters.
func (p *DeepgramProvider) EndpointURL() (string, error) {
	p.mu.Lock()
	cfg := p.cfg
	p.mu.Unlock()

	u, err := url.Parse(cfg.BaseURL)
	if err != nil {
		return "", fmt.Errorf("invalid deepgram ws url: %w", err)
	}
	q := u.Query()
	q.Set("model", cfg.Model)
	q.Set("encoding", "linear16")
	q.Set("sample_rate", strconv.Itoa(cfg.SampleRateHz))
	q.Set("channels", "1")
	q.Set("interim_results", "true")
	q.Set("punctuate", "true")
	q.Set("smart_format", "true")
	q.Set("diarize", "true")
	q.Set("utterance_end_ms", "1000")
	q.Set("vad_events", "true")
	if cfg.Language != "" {
		q.Set("language", cfg.Language)
	}
	u.RawQuery = q.Encode()
	return u.String(), nil
}

// RequestHeaders builds Deepgram Token authentication headers.
func (p *DeepgramProvider) RequestHeaders() http.Header {
	p.mu.Lock()
	key := p.cfg.APIKey
	p.mu.Unlock()
	hdr := http.Header{}
	if key != "" {
		hdr.Set("Authorization", "Token "+key)
	}
	return hdr
}

// Start connects to Deepgram Nova-3 WebSocket and maintains automatic WS reconnection + keepalive.
func (p *DeepgramProvider) Start(ctx context.Context, emit EmitFunc, onStatus StatusFunc) error {
	if !p.Ready() {
		if onStatus != nil {
			onStatus("error", "DEEPGRAM_API_KEY is not set")
		}
		return errors.New("deepgram provider requires DEEPGRAM_API_KEY")
	}
	endpoint, err := p.EndpointURL()
	if err != nil {
		return err
	}

	p.mu.Lock()
	dialer := p.cfg.Dialer
	if dialer == nil {
		dialer = websocket.DefaultDialer
	}
	baseBackoff := p.cfg.ReconnectBackoff
	p.mu.Unlock()

	if onStatus != nil {
		onStatus("connecting", "Connecting to Deepgram Nova-3 streaming ASR")
	}

	conn, _, err := dialer.DialContext(ctx, endpoint, p.RequestHeaders())
	if err != nil {
		if onStatus != nil {
			onStatus("error", fmt.Sprintf("Deepgram dial failed: %v", err))
		}
		return fmt.Errorf("deepgram dial: %w", err)
	}

	runCtx, cancel := context.WithCancel(ctx)
	doneCh := make(chan struct{})

	p.mu.Lock()
	p.conn = conn
	p.cancel = cancel
	p.doneCh = doneCh
	p.audioBuf.ResetStreamClock()
	p.mu.Unlock()

	if onStatus != nil {
		onStatus("streaming", "Deepgram Nova-3 streaming ASR active")
	}

	go func() {
		keepalive := time.NewTicker(8 * time.Second)
		defer keepalive.Stop()
		for {
			select {
			case <-runCtx.Done():
				return
			case <-keepalive.C:
				_ = p.writeJSON(map[string]any{"type": "KeepAlive"})
			}
		}
	}()

	go func() {
		defer func() {
			p.mu.Lock()
			c := p.conn
			p.conn = nil
			p.mu.Unlock()
			if c != nil {
				_ = c.Close()
			}
			close(doneCh)
		}()

		backoff := baseBackoff
		current := conn
		for {
			if runCtx.Err() != nil {
				return
			}
			if current == nil {
				select {
				case <-runCtx.Done():
					return
				case <-time.After(backoff):
				}
				nextConn, _, dialErr := dialer.DialContext(runCtx, endpoint, p.RequestHeaders())
				if dialErr != nil {
					if onStatus != nil && runCtx.Err() == nil {
						onStatus("reconnecting", fmt.Sprintf("Deepgram reconnect failed (%v); retrying...", dialErr))
					}
					backoff = minDuration(backoff*2, 10*time.Second)
					continue
				}
				p.mu.Lock()
				p.conn = nextConn
				p.activeUttID = ""
				p.audioBuf.ResetStreamClock()
				p.mu.Unlock()
				current = nextConn
				backoff = baseBackoff
				if onStatus != nil {
					onStatus("streaming", "Deepgram Nova-3 reconnected")
				}
			}

			for {
				if runCtx.Err() != nil {
					return
				}
				_, raw, readErr := current.ReadMessage()
				if readErr != nil {
					_ = current.Close()
					current = nil
					p.mu.Lock()
					p.conn = nil
					p.mu.Unlock()
					if runCtx.Err() == nil && onStatus != nil {
						onStatus("reconnecting", fmt.Sprintf("Deepgram stream closed (%v); reconnecting...", readErr))
					}
					break
				}
				if capEv, ok := p.ParseServerEvent(raw); ok {
					emit(capEv)
				}
			}
		}
	}()
	return nil
}

// SendAudio records timestamped 16kHz PCM + stereo ChannelHint and writes linear16 binary audio to Deepgram.
func (p *DeepgramProvider) SendAudio(_ context.Context, chunk AudioChunk) error {
	if len(chunk.PCM) == 0 {
		return nil
	}
	sr := chunk.SampleRateHz
	if sr <= 0 {
		sr = 16000
	}

	p.mu.Lock()
	targetSR := p.cfg.SampleRateHz
	conn := p.conn
	p.mu.Unlock()

	if conn == nil {
		return errors.New("deepgram websocket not connected")
	}

	pcm16k := diarize.ResamplePCM16Mono(chunk.PCM, sr, 16000)
	var diarize16k []byte
	if len(chunk.DiarizePCM) >= 2 {
		diarize16k = diarize.ResamplePCM16Mono(chunk.DiarizePCM, sr, 16000)
	}
	nowMs := chunk.TimestampMs
	if nowMs <= 0 {
		nowMs = time.Now().UnixMilli()
	}
	p.audioBuf.Append(pcm16k, diarize16k, nowMs, chunk.ChannelHint, chunk.SourceRole, chunk.SpeakerHint, chunk.SpeakerName)

	pcmOut := diarize.ResamplePCM16Mono(chunk.PCM, sr, targetSR)
	p.writeMu.Lock()
	defer p.writeMu.Unlock()
	return conn.WriteMessage(websocket.BinaryMessage, pcmOut)
}

// ParseServerEvent decodes Deepgram streaming Results frames with timestamp-aligned PCM slicing.
func (p *DeepgramProvider) ParseServerEvent(raw []byte) (RawCaption, bool) {
	var msg struct {
		Type        string  `json:"type"`
		IsFinal     bool    `json:"is_final"`
		SpeechFinal bool    `json:"speech_final"`
		Start       float64 `json:"start"`
		Duration    float64 `json:"duration"`
		Channel     struct {
			Alternatives []struct {
				Transcript string  `json:"transcript"`
				Confidence float64 `json:"confidence"`
				Languages  []string `json:"languages"`
				Words      []struct {
					Speaker *int `json:"speaker"`
				} `json:"words"`
			} `json:"alternatives"`
		} `json:"channel"`
	}
	if err := json.Unmarshal(raw, &msg); err != nil || msg.Type != "Results" {
		return RawCaption{}, false
	}
	if len(msg.Channel.Alternatives) == 0 {
		return RawCaption{}, false
	}
	alt := msg.Channel.Alternatives[0]
	text := strings.TrimSpace(alt.Transcript)
	if text == "" {
		return RawCaption{}, false
	}

	startStreamMs := int64(msg.Start * 1000)
	endStreamMs := int64((msg.Start + msg.Duration) * 1000)

	p.mu.Lock()
	embedder := p.cfg.Embedder
	if p.activeUttID == "" {
		p.activeUttID = fmt.Sprintf("dg-utt-%d", p.uttSeq.Add(1))
	}
	uttID := p.activeUttID
	final := msg.IsFinal || msg.SpeechFinal
	if final {
		p.activeUttID = ""
	}
	p.mu.Unlock()

	var slice AudioSlice
	if endStreamMs > startStreamMs {
		slice = p.audioBuf.SliceByStreamMs(startStreamMs, endStreamMs)
	}
	if len(slice.PCM) == 0 {
		slice = p.audioBuf.SliceRecent(2000)
	}

	var emb []float32
	if final {
		emb = extractCAMEmbedding(embedder, slice)
	}

	speakerHint := slice.SpeakerHint
	if speakerHint == "" {
		for _, w := range alt.Words {
			if w.Speaker != nil {
				speakerHint = fmt.Sprintf("dg-spk-%d", *w.Speaker)
				break
			}
		}
	}
	lang := ""
	if len(alt.Languages) > 0 {
		lang = alt.Languages[0]
	}
	if lang == "" {
		lang = detectScriptLang(text)
	}
	conf := alt.Confidence
	if conf <= 0 {
		conf = 0.90
	}
	now := time.Now().UnixMilli()
	startMs, endMs := sliceTimestamps(slice, now)
	return RawCaption{
		UtteranceID: uttID,
		Text:        text,
		Lang:        lang,
		IsFinal:     final,
		Confidence:  conf,
		StartMs:     startMs,
		EndMs:       endMs,
		DurationMs:  slice.DurationMs,
		SpeakerHint: speakerHint,
		SpeakerName: slice.SpeakerName,
		Embedding:   emb,
		EnergyDB:    slice.EnergyDB,
		ChannelHint: slice.ChannelHint,
		SourceRole:  slice.SourceRole,
		ComputeTier: computeTierForCloud(slice.SourceRole),
	}, true
}

func (p *DeepgramProvider) UpdateConfig(cfg hub.RuntimeConfig) error {
	p.mu.Lock()
	if cfg.SampleRateHz > 0 {
		p.cfg.SampleRateHz = cfg.SampleRateHz
	}
	p.mu.Unlock()
	return nil
}

func (p *DeepgramProvider) Close() error {
	p.mu.Lock()
	cancel := p.cancel
	conn := p.conn
	done := p.doneCh
	p.conn = nil
	p.mu.Unlock()

	if conn != nil {
		p.writeMu.Lock()
		_ = conn.WriteJSON(map[string]any{"type": "CloseStream"})
		p.writeMu.Unlock()
	}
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

func (p *DeepgramProvider) writeJSON(payload any) error {
	p.writeMu.Lock()
	defer p.writeMu.Unlock()
	p.mu.Lock()
	conn := p.conn
	p.mu.Unlock()
	if conn == nil {
		return errors.New("deepgram websocket closed")
	}
	return conn.WriteJSON(payload)
}
