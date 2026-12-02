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
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/gorilla/websocket"
)

const DefaultLocalASRURL = "ws://127.0.0.1:9489/ws/asr"

// LocalASRConfig configures the local open-source small-model worker bridge.
// Supports:
//   - WebSocket: ws://127.0.0.1:9489/ws/asr (engine/local_asr/worker.py sherpa-onnx / faster-whisper)
//   - UNIX socket: unix:///tmp/holovoice-local-asr.sock (NDJSON streaming)
//   - HTTP JSON: http://127.0.0.1:9489/v1/transcribe (worker.py HTTP mode)
//   - whisper.cpp HTTP server: http://127.0.0.1:8080/inference (multipart WAV upload)
type LocalASRConfig struct {
	EndpointURL  string
	SampleRateHz int
	Language     string
	HTTPClient   *http.Client
	Dialer       *websocket.Dialer
}

// LocalASRConfigFromEnv builds LocalASRConfig from LOCAL_ASR_URL or defaults.
func LocalASRConfigFromEnv(overrideURL string) LocalASRConfig {
	ep := strings.TrimSpace(overrideURL)
	if ep == "" {
		ep = strings.TrimSpace(os.Getenv("LOCAL_ASR_URL"))
	}
	if ep == "" {
		ep = DefaultLocalASRURL
	}
	return LocalASRConfig{
		EndpointURL:  ep,
		SampleRateHz: 16000,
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
	SpeakerID   string    `json:"speaker_id"`
	SpeakerName string    `json:"speaker_name"`
	IsSelf      *bool     `json:"is_self"`
	Embedding   []float32 `json:"embedding"`
	EnergyDB    float64   `json:"energy_db"`
	StartMs     int64     `json:"start_ms"`
	EndMs       int64     `json:"end_ms"`
}

// LocalProvider bridges Go holovoice-daemon to engine/local_asr (sherpa-onnx / faster-whisper / whisper.cpp)
// over local WebSocket, UNIX domain socket, or HTTP.
type LocalProvider struct {
	mu      sync.Mutex
	writeMu sync.Mutex
	cfg     LocalASRConfig
	emit    EmitFunc
	wsConn  *websocket.Conn
	unix    net.Conn
	cancel  context.CancelFunc
	doneCh  chan struct{}
	seq     atomic.Uint64
}

// NewLocalProvider creates a LocalProvider for the given endpoint URL.
func NewLocalProvider(cfg LocalASRConfig) *LocalProvider {
	if cfg.EndpointURL == "" {
		cfg.EndpointURL = DefaultLocalASRURL
	}
	if cfg.SampleRateHz <= 0 {
		cfg.SampleRateHz = 16000
	}
	if cfg.HTTPClient == nil {
		cfg.HTTPClient = &http.Client{Timeout: 10 * time.Second}
	}
	return &LocalProvider{cfg: cfg}
}

func (p *LocalProvider) Name() string { return "local" }

func (p *LocalProvider) Ready() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return strings.TrimSpace(p.cfg.EndpointURL) != ""
}

// Start establishes the configured transport (WS, UNIX socket, or stateless HTTP bridge).
func (p *LocalProvider) Start(ctx context.Context, emit EmitFunc, onStatus StatusFunc) error {
	p.mu.Lock()
	ep := p.cfg.EndpointURL
	p.emit = emit
	p.mu.Unlock()

	switch {
	case strings.HasPrefix(ep, "ws://") || strings.HasPrefix(ep, "wss://"):
		return p.startWS(ctx, ep, emit, onStatus)
	case strings.HasPrefix(ep, "unix://"):
		return p.startUnix(ctx, strings.TrimPrefix(ep, "unix://"), emit, onStatus)
	case strings.HasPrefix(ep, "http://") || strings.HasPrefix(ep, "https://"):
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
		dialer = websocket.DefaultDialer
	}
	p.mu.Unlock()

	if onStatus != nil {
		onStatus("connecting", fmt.Sprintf("Connecting to local ASR worker at %s", ep))
	}
	conn, _, err := dialer.DialContext(ctx, ep, nil)
	if err != nil {
		if onStatus != nil {
			onStatus("error", fmt.Sprintf("Local ASR WS unreachable (%s): %v", ep, err))
		}
		return fmt.Errorf("local asr ws dial: %w", err)
	}

	runCtx, cancel := context.WithCancel(ctx)
	doneCh := make(chan struct{})
	p.mu.Lock()
	p.wsConn = conn
	p.cancel = cancel
	p.doneCh = doneCh
	p.mu.Unlock()

	if onStatus != nil {
		onStatus("streaming", "Local sherpa-onnx / whisper WS worker active")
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
					onStatus("error", fmt.Sprintf("Local ASR WS closed: %v", err))
				}
				return
			}
			if c, ok := p.decodeWorkerCaption(raw, 0); ok {
				emit(c)
			}
		}
	}()
	return nil
}

func (p *LocalProvider) startUnix(ctx context.Context, sockPath string, emit EmitFunc, onStatus StatusFunc) error {
	if onStatus != nil {
		onStatus("connecting", fmt.Sprintf("Connecting to local ASR UNIX socket %s", sockPath))
	}
	var d net.Dialer
	conn, err := d.DialContext(ctx, "unix", sockPath)
	if err != nil {
		if onStatus != nil {
			onStatus("error", fmt.Sprintf("Local ASR UNIX dial failed: %v", err))
		}
		return fmt.Errorf("local asr unix dial: %w", err)
	}

	runCtx, cancel := context.WithCancel(ctx)
	doneCh := make(chan struct{})
	p.mu.Lock()
	p.unix = conn
	p.cancel = cancel
	p.doneCh = doneCh
	p.mu.Unlock()

	if onStatus != nil {
		onStatus("streaming", "Local ASR UNIX worker active")
	}

	go func() {
		defer func() {
			_ = conn.Close()
			close(doneCh)
		}()
		scanner := bufio.NewScanner(conn)
		scanner.Buffer(make([]byte, 0, 64*1024), 2*1024*1024)
		for scanner.Scan() {
			if runCtx.Err() != nil {
				return
			}
			if c, ok := p.decodeWorkerCaption(scanner.Bytes(), 0); ok {
				emit(c)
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
		return p.sendHTTP(ctx, client, ep, pcm16k, feats, chunk.ChannelHint, emit)
	}
	return errors.New("local ASR provider not started")
}

func (p *LocalProvider) sendHTTP(
	ctx context.Context,
	client *http.Client,
	ep string,
	pcm16k []byte,
	feats diarize.AudioFeatures,
	channelHint string,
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
		// engine/local_asr/worker.py JSON HTTP API.
		rawBody, err := json.Marshal(map[string]any{
			"pcm_b64":        base64.StdEncoding.EncodeToString(pcm16k),
			"sample_rate_hz": 16000,
			"channel_hint":   channelHint,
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
			if len(c.Embedding) == 0 {
				c.Embedding = feats.Embedding
			}
			if c.ChannelHint == "" {
				c.ChannelHint = channelHint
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
	return RawCaption{
		UtteranceID: uttID,
		Text:        text,
		Translation: strings.TrimSpace(msg.Translation),
		Lang:        lang,
		IsFinal:     isFinal,
		Confidence:  conf,
		Emotion:     msg.Emotion,
		StartMs:     startMs,
		EndMs:       endMs,
		SpeakerHint: msg.SpeakerID,
		SpeakerName: msg.SpeakerName,
		IsSelfHint:  msg.IsSelf,
		Embedding:   msg.Embedding,
		EnergyDB:    energy,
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
