package providers

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime/multipart"
	"net"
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
	DefaultLocalASRURL        = "ws://127.0.0.1:9490/ws/asr"
	defaultLocalASRHTTPBase   = "http://127.0.0.1:9489"
	DefaultLocalASRHTTPHealth = defaultLocalASRHTTPBase + "/health"
	DefaultLocalSetupGuide    = "Download models into ~/.cache/holovoice-models/ (SenseVoice/Zipformer + Silero/TEN VAD + 3dspeaker CAM++) and run: python3 engine/local_asr/worker.py --backend auto --model-dir ~/.cache/holovoice-models --http-port 9489 --ws-port 9490 (or set LOCAL_ASR_URL)"
)

// LocalWorkerStatus captures live readiness details from the local Python ASR/CAM++ worker.
type LocalWorkerStatus struct {
	URL                   string `json:"url"`
	Connected             bool   `json:"connected"`
	Backend               string `json:"backend,omitempty"`
	NeuralSpeakerEmbedder bool   `json:"neural_speaker_embedder"`
	EmbeddingDim          int    `json:"embedding_dim"`
	VADModel              string `json:"vad_model,omitempty"`
	SetupGuide            string `json:"setup_guide,omitempty"`
	Error                 string `json:"error,omitempty"`
}

// LocalASRConfig configures the local open-source small-model worker bridge.
type LocalASRConfig struct {
	EndpointURL      string
	HTTPBaseURL      string // Optional explicit HTTP base for /health & /v1/embed when EndpointURL uses a separate WS port
	SampleRateHz     int
	Language         string
	ReconnectBackoff time.Duration
	HTTPClient       *http.Client
	Dialer           *websocket.Dialer
}

// LocalASRConfigFromEnv builds LocalASRConfig from LOCAL_ASR_URL or defaults.
func LocalASRConfigFromEnv(overrideURL string) LocalASRConfig {
	ep := strings.TrimSpace(overrideURL)
	if ep == "" {
		ep = strings.TrimSpace(os.Getenv("LOCAL_ASR_URL"))
	}
	httpBase := strings.TrimSpace(os.Getenv("LOCAL_ASR_HTTP_URL"))
	if ep == "" {
		ep = DefaultLocalASRURL
		if httpBase == "" {
			httpBase = defaultLocalASRHTTPBase
		}
	}
	return LocalASRConfig{
		EndpointURL:      ep,
		HTTPBaseURL:      httpBase,
		SampleRateHz:     16000,
		ReconnectBackoff: 1 * time.Second,
	}
}

type localWorkerResponse struct {
	UtteranceID string    `json:"utterance_id"`
	Text        string    `json:"text"`
	Translation string    `json:"translation"`
	Lang        string    `json:"lang"`
	Language    string    `json:"language"`
	IsFinal     *bool     `json:"is_final"`
	Confidence  float64   `json:"confidence"`
	Emotion     string    `json:"emotion"`
	Events      []string  `json:"events"`
	Event       string    `json:"event"`
	SpeakerID   string    `json:"speaker_id"`
	SpeakerName string    `json:"speaker_name"`
	IsSelf      *bool     `json:"is_self"`
	Embedding   []float32 `json:"embedding"`
	EnergyDB    float64   `json:"energy_db"`
	ChannelHint string    `json:"channel_hint"`
	SourceRole  string    `json:"source_role"`
	DurationMs  int       `json:"duration_ms"`
	StartMs     int64     `json:"start_ms"`
	EndMs       int64     `json:"end_ms"`
}

// LocalProvider bridges Go holovoice-daemon to engine/local_asr (sherpa-onnx / faster-whisper / mlx-whisper / whisper.cpp)
// over local WebSocket, UNIX domain socket, or HTTP with automatic background reconnect and unified 192-dim CAM++ embedding extraction.
type LocalProvider struct {
	mu        sync.Mutex
	writeMu   sync.Mutex
	cfg       LocalASRConfig
	emit      EmitFunc
	onStatus  StatusFunc
	wsConn    *websocket.Conn
	unix      net.Conn
	connected atomic.Bool
	lastErr   string
	cancel    context.CancelFunc
	doneCh    chan struct{}
	seq       atomic.Uint64
}

// NewLocalProvider creates a LocalProvider for the given endpoint URL.
func NewLocalProvider(cfg LocalASRConfig) *LocalProvider {
	if cfg.EndpointURL == "" {
		cfg.EndpointURL = DefaultLocalASRURL
		if cfg.HTTPBaseURL == "" {
			cfg.HTTPBaseURL = defaultLocalASRHTTPBase
		}
	}
	if cfg.SampleRateHz <= 0 {
		cfg.SampleRateHz = 16000
	}
	if cfg.ReconnectBackoff <= 0 {
		cfg.ReconnectBackoff = 1 * time.Second
	}
	if cfg.HTTPClient == nil {
		cfg.HTTPClient = &http.Client{Timeout: 10 * time.Second}
	}
	return &LocalProvider{cfg: cfg}
}

func (p *LocalProvider) Name() string { return "local" }

// SupportsMultiChannel reports that LocalProvider isolates per-channel VAD/ASR streams (left/right/interlocutor_mic).
func (p *LocalProvider) SupportsMultiChannel() bool { return true }

func (p *LocalProvider) Ready() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return strings.TrimSpace(p.cfg.EndpointURL) != ""
}

// IsConnected reports whether the local ASR transport is actively connected (or HTTP reachable).
func (p *LocalProvider) IsConnected() bool {
	return p.connected.Load()
}

// Start establishes the configured transport (WS, UNIX socket, or stateless HTTP bridge).
// If the local worker is not running yet, WS/UNIX modes enter waiting_worker cleanly with
// an explicit setup guide and auto-reconnect in the background instead of crashing the daemon.
func (p *LocalProvider) Start(ctx context.Context, emit EmitFunc, onStatus StatusFunc) error {
	p.mu.Lock()
	ep := p.cfg.EndpointURL
	p.emit = emit
	p.onStatus = onStatus
	p.mu.Unlock()

	switch {
	case strings.HasPrefix(ep, "ws://") || strings.HasPrefix(ep, "wss://"):
		return p.startWS(ctx, ep, emit, onStatus)
	case strings.HasPrefix(ep, "unix://"):
		return p.startUnix(ctx, strings.TrimPrefix(ep, "unix://"), emit, onStatus)
	case strings.HasPrefix(ep, "http://") || strings.HasPrefix(ep, "https://"):
		p.connected.Store(true)
		if onStatus != nil {
			onStatus("streaming", fmt.Sprintf("Local ASR HTTP bridge ready (%s)", ep))
		}
		return nil
	default:
		return fmt.Errorf("unsupported local ASR endpoint scheme: %s", ep)
	}
}

func (p *LocalProvider) startWS(ctx context.Context, ep string, emit EmitFunc, onStatus StatusFunc) error {
	p.mu.Lock()
	dialer := p.cfg.Dialer
	if dialer == nil {
		dialer = &websocket.Dialer{HandshakeTimeout: 2 * time.Second}
	}
	baseBackoff := p.cfg.ReconnectBackoff
	p.mu.Unlock()

	runCtx, cancel := context.WithCancel(ctx)
	doneCh := make(chan struct{})

	// Try an immediate first dial so active workers are ready synchronously (important for tests & fast startup).
	dialCtx, dialCancel := context.WithTimeout(runCtx, 2*time.Second)
	conn, _, err := dialer.DialContext(dialCtx, ep, nil)
	dialCancel()

	p.mu.Lock()
	p.cancel = cancel
	p.doneCh = doneCh
	if err == nil {
		p.wsConn = conn
		p.lastErr = ""
		p.connected.Store(true)
	} else {
		p.lastErr = err.Error()
		p.connected.Store(false)
	}
	p.mu.Unlock()

	if err == nil {
		if onStatus != nil {
			onStatus("streaming", fmt.Sprintf("Local ASR worker connected (%s)", ep))
		}
	} else if onStatus != nil {
		onStatus("waiting_worker", fmt.Sprintf("Local ASR worker not reachable at %s; auto-reconnecting. %s", ep, DefaultLocalSetupGuide))
	}

	go func() {
		defer func() {
			p.mu.Lock()
			c := p.wsConn
			p.wsConn = nil
			p.mu.Unlock()
			p.connected.Store(false)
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
				dCtx, dCancel := context.WithTimeout(runCtx, 3*time.Second)
				nextConn, _, dialErr := dialer.DialContext(dCtx, ep, nil)
				dCancel()
				if dialErr != nil {
					p.mu.Lock()
					p.lastErr = dialErr.Error()
					p.mu.Unlock()
					backoff = minDuration(backoff*2, 8*time.Second)
					continue
				}
				current = nextConn
				backoff = baseBackoff
				p.mu.Lock()
				p.wsConn = current
				p.lastErr = ""
				p.mu.Unlock()
				p.connected.Store(true)
				if onStatus != nil {
					onStatus("streaming", fmt.Sprintf("Local ASR worker connected (%s)", ep))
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
					if p.wsConn != nil {
						p.wsConn = nil
					}
					p.lastErr = readErr.Error()
					p.mu.Unlock()
					p.connected.Store(false)
					if runCtx.Err() == nil && onStatus != nil {
						onStatus("reconnecting", fmt.Sprintf("Local ASR WS disconnected (%v); reconnecting...", readErr))
					}
					break
				}
				if c, ok := p.decodeWorkerCaption(raw, 0); ok {
					emit(c)
				}
			}
		}
	}()
	return nil
}

func (p *LocalProvider) startUnix(ctx context.Context, sockPath string, emit EmitFunc, onStatus StatusFunc) error {
	p.mu.Lock()
	baseBackoff := p.cfg.ReconnectBackoff
	p.mu.Unlock()

	runCtx, cancel := context.WithCancel(ctx)
	doneCh := make(chan struct{})

	var d net.Dialer
	dCtx, dCancel := context.WithTimeout(runCtx, 2*time.Second)
	conn, err := d.DialContext(dCtx, "unix", sockPath)
	dCancel()

	p.mu.Lock()
	p.cancel = cancel
	p.doneCh = doneCh
	if err == nil {
		p.unix = conn
		p.lastErr = ""
		p.connected.Store(true)
	} else {
		p.lastErr = err.Error()
		p.connected.Store(false)
	}
	p.mu.Unlock()

	if err == nil {
		if onStatus != nil {
			onStatus("streaming", fmt.Sprintf("Local ASR UNIX worker active (%s)", sockPath))
		}
	} else if onStatus != nil {
		onStatus("waiting_worker", fmt.Sprintf("Local ASR UNIX socket %s not ready; auto-reconnecting. %s", sockPath, DefaultLocalSetupGuide))
	}

	go func() {
		defer func() {
			p.mu.Lock()
			u := p.unix
			p.unix = nil
			p.mu.Unlock()
			p.connected.Store(false)
			if u != nil {
				_ = u.Close()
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
				cCtx, cCancel := context.WithTimeout(runCtx, 2*time.Second)
				nextConn, dialErr := d.DialContext(cCtx, "unix", sockPath)
				cCancel()
				if dialErr != nil {
					p.mu.Lock()
					p.lastErr = dialErr.Error()
					p.mu.Unlock()
					backoff = minDuration(backoff*2, 8*time.Second)
					continue
				}
				current = nextConn
				backoff = baseBackoff
				p.mu.Lock()
				p.unix = current
				p.lastErr = ""
				p.mu.Unlock()
				p.connected.Store(true)
				if onStatus != nil {
					onStatus("streaming", fmt.Sprintf("Local ASR UNIX worker active (%s)", sockPath))
				}
			}

			scanner := bufio.NewScanner(current)
			scanner.Buffer(make([]byte, 0, 64*1024), 2*1024*1024)
			for scanner.Scan() {
				if runCtx.Err() != nil {
					return
				}
				if c, ok := p.decodeWorkerCaption(scanner.Bytes(), 0); ok {
					emit(c)
				}
			}
			_ = current.Close()
			current = nil
			p.mu.Lock()
			p.unix = nil
			p.mu.Unlock()
			p.connected.Store(false)
			if runCtx.Err() == nil && onStatus != nil {
				onStatus("reconnecting", "Local ASR UNIX worker disconnected; reconnecting...")
			}
		}
	}()
	return nil
}

// SendAudio forwards a PCM16 chunk over WS, UNIX socket, or HTTP (/v1/transcribe or whisper.cpp /inference).
func (p *LocalProvider) SendAudio(ctx context.Context, chunk AudioChunk) error {
	if len(chunk.PCM) == 0 {
		return nil
	}
	sr := chunk.SampleRateHz
	if sr <= 0 {
		sr = 16000
	}
	pcm16k := diarize.ResamplePCM16Mono(chunk.PCM, sr, 16000)
	feats := diarize.ExtractPCM16Features(pcm16k, 16000)

	p.mu.Lock()
	ep := p.cfg.EndpointURL
	wsConn := p.wsConn
	unixConn := p.unix
	emit := p.emit
	client := p.cfg.HTTPClient
	p.mu.Unlock()

	if wsConn != nil {
		payload := map[string]any{
			"type":           "audio.chunk",
			"pcm_b64":        base64.StdEncoding.EncodeToString(pcm16k),
			"sample_rate_hz": 16000,
			"channel_hint":   chunk.ChannelHint,
			"source_role":    chunk.SourceRole,
			"speaker_id":     chunk.SpeakerHint,
			"speaker_name":   chunk.SpeakerName,
			"stream_id":      chunk.StreamID,
		}
		p.writeMu.Lock()
		err := wsConn.WriteJSON(payload)
		p.writeMu.Unlock()
		return err
	}

	if unixConn != nil {
		line, err := json.Marshal(map[string]any{
			"type":           "audio.chunk",
			"pcm_b64":        base64.StdEncoding.EncodeToString(pcm16k),
			"sample_rate_hz": 16000,
			"channel_hint":   chunk.ChannelHint,
			"source_role":    chunk.SourceRole,
			"speaker_id":     chunk.SpeakerHint,
			"speaker_name":   chunk.SpeakerName,
			"stream_id":      chunk.StreamID,
		})
		if err != nil {
			return err
		}
		p.writeMu.Lock()
		_, err = unixConn.Write(append(line, '\n'))
		p.writeMu.Unlock()
		return err
	}

	if strings.HasPrefix(ep, "http://") || strings.HasPrefix(ep, "https://") {
		return p.sendHTTP(ctx, client, ep, pcm16k, feats, chunk, emit)
	}
	return errors.New("local ASR worker not connected yet")
}

// ExtractEmbedding implements diarize.EmbeddingExtractor by forwarding real PCM16 audio to
// the local Python ONNX worker (/v1/embed) to obtain a unified 192-dim CAM++ speaker vector.
func (p *LocalProvider) ExtractEmbedding(ctx context.Context, pcm []byte, sampleRateHz int) ([]float32, error) {
	if len(pcm) == 0 {
		return nil, diarize.ErrEmptyEnrollmentAudio
	}
	if sampleRateHz <= 0 {
		sampleRateHz = 16000
	}
	pcm16k := diarize.ResamplePCM16Mono(pcm, sampleRateHz, 16000)

	p.mu.Lock()
	ep := p.cfg.EndpointURL
	httpBase := p.cfg.HTTPBaseURL
	client := p.cfg.HTTPClient
	p.mu.Unlock()

	if strings.HasPrefix(ep, "unix://") && httpBase == "" {
		return p.extractEmbeddingUnix(ctx, strings.TrimPrefix(ep, "unix://"), pcm16k)
	}

	embedURL, err := deriveLocalWorkerURL(ep, httpBase, "/v1/embed")
	if err != nil {
		return nil, err
	}
	body, err := json.Marshal(map[string]any{
		"pcm_b64":        base64.StdEncoding.EncodeToString(pcm16k),
		"sample_rate_hz": 16000,
	})
	if err != nil {
		return nil, err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, embedURL, bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")

	resp, err := client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("local CAM++ worker /v1/embed unreachable (%s): %w", embedURL, err)
	}
	defer resp.Body.Close()

	raw, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode >= 300 {
		return nil, fmt.Errorf("local CAM++ worker /v1/embed HTTP %d: %s", resp.StatusCode, strings.TrimSpace(string(raw)))
	}
	var parsed struct {
		OK        bool      `json:"ok"`
		Error     string    `json:"error"`
		Embedding []float32 `json:"embedding"`
	}
	if err := json.Unmarshal(raw, &parsed); err != nil {
		return nil, fmt.Errorf("decode /v1/embed response: %w", err)
	}
	if !parsed.OK && parsed.Error != "" {
		return nil, errors.New(parsed.Error)
	}
	return diarize.ValidateCAMPlusPlusEmbedding(parsed.Embedding)
}

func (p *LocalProvider) extractEmbeddingUnix(ctx context.Context, sockPath string, pcm16k []byte) ([]float32, error) {
	var d net.Dialer
	conn, err := d.DialContext(ctx, "unix", sockPath)
	if err != nil {
		return nil, fmt.Errorf("dial local CAM++ unix socket: %w", err)
	}
	defer conn.Close()
	if dl, ok := ctx.Deadline(); ok {
		_ = conn.SetDeadline(dl)
	} else {
		_ = conn.SetDeadline(time.Now().Add(5 * time.Second))
	}
	line, err := json.Marshal(map[string]any{
		"type":           "embed",
		"pcm_b64":        base64.StdEncoding.EncodeToString(pcm16k),
		"sample_rate_hz": 16000,
	})
	if err != nil {
		return nil, err
	}
	if _, err := conn.Write(append(line, '\n')); err != nil {
		return nil, err
	}
	scanner := bufio.NewScanner(conn)
	scanner.Buffer(make([]byte, 0, 64*1024), 1<<20)
	if !scanner.Scan() {
		return nil, errors.New("no response from local CAM++ unix worker")
	}
	var parsed struct {
		OK        bool      `json:"ok"`
		Error     string    `json:"error"`
		Embedding []float32 `json:"embedding"`
	}
	if err := json.Unmarshal(scanner.Bytes(), &parsed); err != nil {
		return nil, err
	}
	if !parsed.OK && parsed.Error != "" {
		return nil, errors.New(parsed.Error)
	}
	return diarize.ValidateCAMPlusPlusEmbedding(parsed.Embedding)
}

// ProbeHealth queries the local worker's /health endpoint with a short timeout and returns structured readiness.
func (p *LocalProvider) ProbeHealth(ctx context.Context) LocalWorkerStatus {
	p.mu.Lock()
	ep := p.cfg.EndpointURL
	httpBase := p.cfg.HTTPBaseURL
	lastErr := p.lastErr
	p.mu.Unlock()

	httpAudio := strings.HasPrefix(ep, "http://") || strings.HasPrefix(ep, "https://")
	status := LocalWorkerStatus{
		URL:          ep,
		Connected:    !httpAudio && p.connected.Load(),
		EmbeddingDim: diarize.CAMPlusPlusEmbeddingDim,
		SetupGuide:   DefaultLocalSetupGuide,
		Error:        lastErr,
	}

	healthURL, err := deriveLocalWorkerURL(ep, httpBase, "/health")
	if err != nil {
		return status
	}
	probeCtx, cancel := context.WithTimeout(ctx, 600*time.Millisecond)
	defer cancel()

	req, err := http.NewRequestWithContext(probeCtx, http.MethodGet, healthURL, nil)
	if err != nil {
		return status
	}
	probeClient := &http.Client{Timeout: 600 * time.Millisecond}
	resp, err := probeClient.Do(req)
	if err != nil {
		if status.Error == "" {
			status.Error = "local worker not running"
		}
		return status
	}
	defer resp.Body.Close()

	raw, err := io.ReadAll(io.LimitReader(resp.Body, 256*1024))
	if err != nil || resp.StatusCode >= 300 {
		return status
	}
	var h struct {
		OK                    bool   `json:"ok"`
		Backend               string `json:"backend"`
		NeuralSpeakerEmbedder bool   `json:"neural_speaker_embedder"`
		EmbeddingDim          int    `json:"embedding_dim"`
		VADModel              string `json:"vad_model"`
	}
	if err := json.Unmarshal(raw, &h); err == nil && h.OK {
		// The Python worker serves HTTP metadata and streaming audio on separate ports.
		status.Connected = httpAudio || p.connected.Load()
		status.Backend = h.Backend
		status.NeuralSpeakerEmbedder = h.NeuralSpeakerEmbedder
		if h.EmbeddingDim > 0 {
			status.EmbeddingDim = h.EmbeddingDim
		}
		status.VADModel = h.VADModel
		if status.Connected {
			status.Error = ""
		} else if status.Error == "" {
			status.Error = "local audio stream is not connected"
		}
		if status.Connected && status.NeuralSpeakerEmbedder {
			status.SetupGuide = ""
		}
	}
	return status
}

func deriveLocalWorkerURL(endpointURL, httpBase, targetPath string) (string, error) {
	if strings.TrimSpace(httpBase) != "" {
		return strings.TrimRight(strings.TrimSpace(httpBase), "/") + targetPath, nil
	}
	u, err := url.Parse(strings.TrimSpace(endpointURL))
	if err != nil || u.Host == "" {
		return "", fmt.Errorf("cannot derive HTTP URL from local ASR endpoint %q", endpointURL)
	}
	scheme := "http"
	if u.Scheme == "https" || u.Scheme == "wss" {
		scheme = "https"
	}
	return fmt.Sprintf("%s://%s%s", scheme, u.Host, targetPath), nil
}

func (p *LocalProvider) sendHTTP(
	ctx context.Context,
	client *http.Client,
	ep string,
	pcm16k []byte,
	feats diarize.AudioFeatures,
	chunk AudioChunk,
	emit EmitFunc,
) error {
	var req *http.Request
	var err error

	if strings.HasSuffix(ep, "/inference") {
		// whisper.cpp HTTP server bridge: multipart/form-data WAV upload.
		var body bytes.Buffer
		mw := multipart.NewWriter(&body)
		part, err := mw.CreateFormFile("file", "chunk.wav")
		if err != nil {
			return err
		}
		if _, err := part.Write(WrapPCM16AsWAV(pcm16k, 16000, 1)); err != nil {
			return err
		}
		_ = mw.WriteField("response_format", "json")
		if err := mw.Close(); err != nil {
			return err
		}
		req, err = http.NewRequestWithContext(ctx, http.MethodPost, ep, &body)
		if err != nil {
			return err
		}
		req.Header.Set("Content-Type", mw.FormDataContentType())
	} else {
		rawBody, err := json.Marshal(map[string]any{
			"pcm_b64":        base64.StdEncoding.EncodeToString(pcm16k),
			"sample_rate_hz": 16000,
			"channel_hint":   chunk.ChannelHint,
			"source_role":    chunk.SourceRole,
			"speaker_id":     chunk.SpeakerHint,
			"speaker_name":   chunk.SpeakerName,
			"stream_id":      chunk.StreamID,
		})
		if err != nil {
			return err
		}
		req, err = http.NewRequestWithContext(ctx, http.MethodPost, ep, bytes.NewReader(rawBody))
		if err != nil {
			return err
		}
		req.Header.Set("Content-Type", "application/json")
	}

	resp, err := client.Do(req)
	if err != nil {
		return fmt.Errorf("local asr http request: %w", err)
	}
	defer resp.Body.Close()

	respBytes, err := io.ReadAll(io.LimitReader(resp.Body, 2*1024*1024))
	if err != nil {
		return err
	}
	if resp.StatusCode >= 300 {
		return fmt.Errorf("local asr http status %d: %s", resp.StatusCode, strings.TrimSpace(string(respBytes)))
	}
	if emit != nil {
		if c, ok := p.decodeWorkerCaption(respBytes, feats.EnergyDB); ok {
			if c.ChannelHint == "" {
				c.ChannelHint = chunk.ChannelHint
			}
			if c.SourceRole == "" {
				c.SourceRole = chunk.SourceRole
			}
			if c.SpeakerHint == "" {
				c.SpeakerHint = chunk.SpeakerHint
			}
			if c.SpeakerName == "" {
				c.SpeakerName = chunk.SpeakerName
			}
			if c.DurationMs <= 0 {
				c.DurationMs = feats.DurationMs
			}
			emit(c)
		}
	}
	return nil
}

func (p *LocalProvider) decodeWorkerCaption(raw []byte, fallbackEnergy float64) (RawCaption, bool) {
	var msg localWorkerResponse
	if err := json.Unmarshal(raw, &msg); err != nil {
		return RawCaption{}, false
	}
	text := strings.TrimSpace(msg.Text)
	if text == "" {
		return RawCaption{}, false
	}
	now := time.Now().UnixMilli()
	uttID := msg.UtteranceID
	if uttID == "" {
		uttID = fmt.Sprintf("local-utt-%d", p.seq.Add(1))
	}
	isFinal := true
	if msg.IsFinal != nil {
		isFinal = *msg.IsFinal
	}
	lang := msg.Lang
	if lang == "" {
		lang = msg.Language
	}
	if lang == "" {
		lang = detectScriptLang(text)
	}
	conf := msg.Confidence
	if conf <= 0 {
		conf = 0.90
	}
	energy := msg.EnergyDB
	if energy == 0 {
		energy = fallbackEnergy
	}
	startMs := msg.StartMs
	if startMs <= 0 {
		startMs = now
	}
	endMs := msg.EndMs
	if endMs < startMs {
		endMs = now
	}
	durMs := msg.DurationMs
	if durMs <= 0 && endMs > startMs {
		durMs = int(endMs - startMs)
	}
	var validEmb []float32
	if len(msg.Embedding) == diarize.CAMPlusPlusEmbeddingDim {
		if v, err := diarize.ValidateCAMPlusPlusEmbedding(msg.Embedding); err == nil {
			validEmb = v
		}
	}
	tier := "local_mac"
	if strings.EqualFold(msg.SourceRole, diarize.SourceRoleInterlocutorMic) {
		tier = "phone_companion"
	}
	return RawCaption{
		UtteranceID: uttID,
		Text:        text,
		Translation: strings.TrimSpace(msg.Translation),
		Lang:        lang,
		IsFinal:     isFinal,
		Confidence:  conf,
		Emotion:     msg.Emotion,
		Events:      hub.NormalizeEventIDs(append(append([]string{}, msg.Events...), msg.Event)...),
		StartMs:     startMs,
		EndMs:       endMs,
		DurationMs:  durMs,
		SpeakerHint: msg.SpeakerID,
		SpeakerName: msg.SpeakerName,
		IsSelfHint:  msg.IsSelf,
		Embedding:   validEmb,
		EnergyDB:    energy,
		ChannelHint: msg.ChannelHint,
		SourceRole:  msg.SourceRole,
		ComputeTier: tier,
	}, true
}

func (p *LocalProvider) UpdateConfig(cfg hub.RuntimeConfig) error {
	p.mu.Lock()
	if cfg.SampleRateHz > 0 {
		p.cfg.SampleRateHz = cfg.SampleRateHz
	}
	p.mu.Unlock()
	return nil
}

func (p *LocalProvider) Close() error {
	p.mu.Lock()
	cancel := p.cancel
	wsConn := p.wsConn
	unixConn := p.unix
	done := p.doneCh
	p.wsConn = nil
	p.unix = nil
	p.mu.Unlock()
	p.connected.Store(false)

	if cancel != nil {
		cancel()
	}
	if wsConn != nil {
		_ = wsConn.Close()
	}
	if unixConn != nil {
		_ = unixConn.Close()
	}
	if done != nil {
		select {
		case <-done:
		case <-time.After(2 * time.Second):
		}
	}
	return nil
}

// WrapPCM16AsWAV prepends a standard 44-byte RIFF/WAVE header onto raw PCM16 LE bytes
// for whisper.cpp HTTP /inference compatibility.
func WrapPCM16AsWAV(pcm []byte, sampleRate, channels int) []byte {
	if sampleRate <= 0 {
		sampleRate = 16000
	}
	if channels <= 0 {
		channels = 1
	}
	dataSize := uint32(len(pcm))
	byteRate := uint32(sampleRate * channels * 2)
	blockAlign := uint16(channels * 2)

	buf := make([]byte, 44+len(pcm))
	copy(buf[0:4], "RIFF")
	binary.LittleEndian.PutUint32(buf[4:8], 36+dataSize)
	copy(buf[8:12], "WAVE")
	copy(buf[12:16], "fmt ")
	binary.LittleEndian.PutUint32(buf[16:20], 16)
	binary.LittleEndian.PutUint16(buf[20:22], 1) // PCM
	binary.LittleEndian.PutUint16(buf[22:24], uint16(channels))
	binary.LittleEndian.PutUint32(buf[24:28], uint32(sampleRate))
	binary.LittleEndian.PutUint32(buf[28:32], byteRate)
	binary.LittleEndian.PutUint16(buf[32:34], blockAlign)
	binary.LittleEndian.PutUint16(buf[34:36], 16)
	copy(buf[36:40], "data")
	binary.LittleEndian.PutUint32(buf[40:44], dataSize)
	copy(buf[44:], pcm)
	return buf
}

func minDuration(a, b time.Duration) time.Duration {
	if a < b {
		return a
	}
	return b
}
