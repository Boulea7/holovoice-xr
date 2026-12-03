package providers

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/rand"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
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

const (
	DefaultDoubaoSAUCURL     = "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async"
	DefaultDoubaoDialogueURL = "wss://openspeech.bytedance.com/api/v3/realtime/dialogue"
	DefaultDoubaoResourceID  = "volc.seedasr.sauc.duration"
	DoubaoDialogueResourceID = "volc.speech.dialog"
)

// Volcengine SAUC v3 binary protocol header bitfields (4-byte Big-Endian fixed header).
const (
	DoubaoProtocolVersion byte = 0x1
	DoubaoHeaderSizeWords byte = 0x1 // 1 * 4 = 4 bytes

	DoubaoMsgFullClientRequest   byte = 0x1
	DoubaoMsgAudioOnlyRequest    byte = 0x2
	DoubaoMsgFullServerResponse  byte = 0x9
	DoubaoMsgServerErrorResponse byte = 0xF

	DoubaoFlagNoSeq      byte = 0x0
	DoubaoFlagPosSeq     byte = 0x1
	DoubaoFlagLastNoSeq  byte = 0x2
	DoubaoFlagLastNegSeq byte = 0x3

	DoubaoSerialNone byte = 0x0
	DoubaoSerialJSON byte = 0x1

	DoubaoCompNone byte = 0x0
	DoubaoCompGzip byte = 0x1
)

// DoubaoFrame represents a decoded Volcengine binary framing message.
type DoubaoFrame struct {
	Version       byte
	HeaderWords   byte
	MessageType   byte
	MessageFlags  byte
	Serialization byte
	Compression   byte
	HasSequence   bool
	Sequence      int32
	ErrorCode     uint32
	Payload       []byte
}

// EncodeDoubaoFrame packs a DoubaoFrame into the Volcengine SAUC v3 Big-Endian binary wire format.
func EncodeDoubaoFrame(frame DoubaoFrame) ([]byte, error) {
	ver := frame.Version
	if ver == 0 {
		ver = DoubaoProtocolVersion
	}
	hdrWords := frame.HeaderWords
	if hdrWords == 0 {
		hdrWords = DoubaoHeaderSizeWords
	}

	payload := frame.Payload
	if frame.Compression == DoubaoCompGzip && len(payload) > 0 {
		var gzBuf bytes.Buffer
		zw := gzip.NewWriter(&gzBuf)
		if _, err := zw.Write(payload); err != nil {
			return nil, fmt.Errorf("gzip compress doubao payload: %w", err)
		}
		if err := zw.Close(); err != nil {
			return nil, fmt.Errorf("gzip close doubao payload: %w", err)
		}
		payload = gzBuf.Bytes()
	}

	var out bytes.Buffer
	out.WriteByte((ver << 4) | (hdrWords & 0x0F))
	out.WriteByte(((frame.MessageType & 0x0F) << 4) | (frame.MessageFlags & 0x0F))
	out.WriteByte(((frame.Serialization & 0x0F) << 4) | (frame.Compression & 0x0F))
	out.WriteByte(0x00)

	if frame.MessageType == DoubaoMsgServerErrorResponse {
		_ = binary.Write(&out, binary.BigEndian, frame.ErrorCode)
	} else if frame.HasSequence || (frame.MessageFlags&0x01) != 0 {
		_ = binary.Write(&out, binary.BigEndian, frame.Sequence)
	}

	_ = binary.Write(&out, binary.BigEndian, uint32(len(payload)))
	out.Write(payload)
	return out.Bytes(), nil
}

// DecodeDoubaoFrame unpacks a Volcengine SAUC v3 binary WebSocket frame and transparently inflates gzip payloads.
func DecodeDoubaoFrame(raw []byte) (DoubaoFrame, error) {
	if len(raw) < 4 {
		return DoubaoFrame{}, fmt.Errorf("doubao frame too short: %d bytes", len(raw))
	}
	ver := (raw[0] >> 4) & 0x0F
	hdrWords := raw[0] & 0x0F
	headerBytes := int(hdrWords) * 4
	if headerBytes < 4 || len(raw) < headerBytes {
		return DoubaoFrame{}, fmt.Errorf("invalid doubao header size: %d bytes", headerBytes)
	}

	f := DoubaoFrame{
		Version:       ver,
		HeaderWords:   hdrWords,
		MessageType:   (raw[1] >> 4) & 0x0F,
		MessageFlags:  raw[1] & 0x0F,
		Serialization: (raw[2] >> 4) & 0x0F,
		Compression:   raw[2] & 0x0F,
	}

	offset := headerBytes
	if f.MessageType == DoubaoMsgServerErrorResponse {
		if len(raw) < offset+8 {
			return DoubaoFrame{}, errors.New("doubao error frame truncated")
		}
		f.ErrorCode = binary.BigEndian.Uint32(raw[offset : offset+4])
		offset += 4
	} else if (f.MessageFlags & 0x01) != 0 {
		if len(raw) < offset+4 {
			return DoubaoFrame{}, errors.New("doubao sequence field truncated")
		}
		f.HasSequence = true
		f.Sequence = int32(binary.BigEndian.Uint32(raw[offset : offset+4]))
		offset += 4
	}

	if len(raw) < offset+4 {
		return DoubaoFrame{}, errors.New("doubao payload size truncated")
	}
	payloadSize := int(binary.BigEndian.Uint32(raw[offset : offset+4]))
	offset += 4
	if len(raw) < offset+payloadSize {
		return DoubaoFrame{}, fmt.Errorf("doubao payload truncated: need %d have %d", payloadSize, len(raw)-offset)
	}
	payload := raw[offset : offset+payloadSize]

	if f.Compression == DoubaoCompGzip && len(payload) > 0 {
		zr, err := gzip.NewReader(bytes.NewReader(payload))
		if err != nil {
			return DoubaoFrame{}, fmt.Errorf("doubao gzip reader: %w", err)
		}
		defer zr.Close()
		inflated, err := io.ReadAll(zr)
		if err != nil {
			return DoubaoFrame{}, fmt.Errorf("doubao gzip inflate: %w", err)
		}
		payload = inflated
	} else {
		payload = append([]byte(nil), payload...)
	}
	f.Payload = payload
	return f, nil
}

// DoubaoConfig configures ByteDance Volcengine Doubao BigModel Streaming ASR (SAUC v3) or opt-in Dialogue mode.
type DoubaoConfig struct {
	APIKey           string // Optional unified X-Api-Key (DOUBAO_API_KEY)
	AppKey           string // X-Api-App-Key (DOUBAO_APP_KEY)
	AccessKey        string // X-Api-Access-Key (DOUBAO_ACCESS_KEY)
	ResourceID       string // X-Api-Resource-Id (DOUBAO_RESOURCE_ID)
	EndpointURL      string // Public Volcengine WS URL (DOUBAO_WS_URL)
	Mode             string // "sauc" (default) or opt-in "dialogue"
	SampleRateHz     int    // 16000 (default) or 24000
	UseGzip          bool   // Compress client JSON/audio frames with gzip
	ReconnectBackoff time.Duration
	Embedder         diarize.EmbeddingExtractor
	Dialer           *websocket.Dialer
}

// DoubaoConfigFromEnv reads Doubao credentials and endpoint configuration strictly from env vars.
func DoubaoConfigFromEnv() DoubaoConfig {
	mode := strings.TrimSpace(strings.ToLower(os.Getenv("DOUBAO_MODE")))
	if mode == "" {
		mode = "sauc"
	}
	endpoint := strings.TrimSpace(os.Getenv("DOUBAO_WS_URL"))
	resID := strings.TrimSpace(os.Getenv("DOUBAO_RESOURCE_ID"))
	if mode == "dialogue" {
		if endpoint == "" {
			endpoint = DefaultDoubaoDialogueURL
		}
		if resID == "" {
			resID = DoubaoDialogueResourceID
		}
	} else {
		if endpoint == "" {
			endpoint = DefaultDoubaoSAUCURL
		}
		if resID == "" {
			resID = DefaultDoubaoResourceID
		}
	}
	return DoubaoConfig{
		APIKey:           strings.TrimSpace(os.Getenv("DOUBAO_API_KEY")),
		AppKey:           strings.TrimSpace(os.Getenv("DOUBAO_APP_KEY")),
		AccessKey:        strings.TrimSpace(os.Getenv("DOUBAO_ACCESS_KEY")),
		ResourceID:       resID,
		EndpointURL:      endpoint,
		Mode:             mode,
		SampleRateHz:     16000,
		UseGzip:          true,
		ReconnectBackoff: 500 * time.Millisecond,
	}
}

// DoubaoProvider implements Provider for ByteDance Volcengine Doubao SAUC v3 streaming ASR
// with automatic WS reconnect, stereo ChannelHint preservation, and segment-timestamp PCM alignment.
type DoubaoProvider struct {
	mu          sync.Mutex
	writeMu     sync.Mutex
	cfg         DoubaoConfig
	conn        *websocket.Conn
	cancel      context.CancelFunc
	doneCh      chan struct{}
	seq         atomic.Int32
	uttCounter  atomic.Uint64
	activeUttID string
	audioBuf    *TimestampedAudioBuffer
}

// NewDoubaoProvider creates a Volcengine Doubao streaming ASR provider.
func NewDoubaoProvider(cfg DoubaoConfig) *DoubaoProvider {
	if cfg.Mode == "" {
		cfg.Mode = "sauc"
	}
	if cfg.EndpointURL == "" {
		if cfg.Mode == "dialogue" {
			cfg.EndpointURL = DefaultDoubaoDialogueURL
		} else {
			cfg.EndpointURL = DefaultDoubaoSAUCURL
		}
	}
	if cfg.ResourceID == "" {
		if cfg.Mode == "dialogue" {
			cfg.ResourceID = DoubaoDialogueResourceID
		} else {
			cfg.ResourceID = DefaultDoubaoResourceID
		}
	}
	if cfg.SampleRateHz != 16000 && cfg.SampleRateHz != 24000 {
		cfg.SampleRateHz = 16000
	}
	if cfg.ReconnectBackoff <= 0 {
		cfg.ReconnectBackoff = 500 * time.Millisecond
	}
	return &DoubaoProvider{
		cfg:      cfg,
		audioBuf: NewTimestampedAudioBuffer(30000),
	}
}

func (p *DoubaoProvider) Name() string { return "doubao" }

func (p *DoubaoProvider) Ready() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.cfg.APIKey != "" {
		return true
	}
	return p.cfg.AppKey != "" && p.cfg.AccessKey != ""
}

// RequestHeaders constructs Volcengine SAUC v3 upgrade headers supporting both X-Api-Key
// and X-Api-App-Key + X-Api-Access-Key auth modes.
func (p *DoubaoProvider) RequestHeaders(connectID string) http.Header {
	p.mu.Lock()
	cfg := p.cfg
	p.mu.Unlock()

	if connectID == "" {
		connectID = randomUUID()
	}
	hdr := http.Header{}
	if cfg.APIKey != "" {
		hdr.Set("X-Api-Key", cfg.APIKey)
	}
	if cfg.AppKey != "" {
		hdr.Set("X-Api-App-Key", cfg.AppKey)
	}
	if cfg.AccessKey != "" {
		hdr.Set("X-Api-Access-Key", cfg.AccessKey)
	}
	hdr.Set("X-Api-Resource-Id", cfg.ResourceID)
	hdr.Set("X-Api-Connect-Id", connectID)
	hdr.Set("X-Api-Request-Id", connectID)
	return hdr
}

// BuildFullClientRequest builds the initial SAUC v3 JSON full-client-request payload.
func (p *DoubaoProvider) BuildFullClientRequest() ([]byte, error) {
	p.mu.Lock()
	sr := p.cfg.SampleRateHz
	useGzip := p.cfg.UseGzip
	p.mu.Unlock()

	payload := map[string]any{
		"user": map[string]any{
			"uid": "holovoice-xr-client",
		},
		"audio": map[string]any{
			"format":  "pcm",
			"codec":   "raw",
			"rate":    sr,
			"bits":    16,
			"channel": 1,
		},
		"request": map[string]any{
			"model_name":       "bigmodel",
			"enable_itn":       true,
			"enable_punc":      true,
			"enable_nonstream": true,
			"show_utterances":  true,
			"result_type":      "single",
		},
	}
	body, err := json.Marshal(payload)
	if err != nil {
		return nil, err
	}
	comp := DoubaoCompNone
	if useGzip {
		comp = DoubaoCompGzip
	}
	return EncodeDoubaoFrame(DoubaoFrame{
		Version:       DoubaoProtocolVersion,
		HeaderWords:   DoubaoHeaderSizeWords,
		MessageType:   DoubaoMsgFullClientRequest,
		MessageFlags:  DoubaoFlagPosSeq,
		Serialization: DoubaoSerialJSON,
		Compression:   comp,
		HasSequence:   true,
		Sequence:      1,
		Payload:       body,
	})
}

// BuildAudioChunkFrame wraps a PCM16 chunk into a Volcengine binary AudioOnlyRequest frame.
func (p *DoubaoProvider) BuildAudioChunkFrame(pcm []byte, seq int32, isLast bool) ([]byte, error) {
	p.mu.Lock()
	useGzip := p.cfg.UseGzip
	p.mu.Unlock()

	flags := DoubaoFlagPosSeq
	wireSeq := seq
	if isLast {
		flags = DoubaoFlagLastNegSeq
		if wireSeq > 0 {
			wireSeq = -wireSeq
		}
	}
	comp := DoubaoCompNone
	if useGzip {
		comp = DoubaoCompGzip
	}
	return EncodeDoubaoFrame(DoubaoFrame{
		Version:       DoubaoProtocolVersion,
		HeaderWords:   DoubaoHeaderSizeWords,
		MessageType:   DoubaoMsgAudioOnlyRequest,
		MessageFlags:  flags,
		Serialization: DoubaoSerialNone,
		Compression:   comp,
		HasSequence:   true,
		Sequence:      wireSeq,
		Payload:       pcm,
	})
}

// Start dials Volcengine Doubao SAUC v3 WebSocket, sends FullClientRequest, and maintains automatic WS reconnection.
func (p *DoubaoProvider) Start(ctx context.Context, emit EmitFunc, onStatus StatusFunc) error {
	if !p.Ready() {
		if onStatus != nil {
			onStatus("error", "DOUBAO_API_KEY or DOUBAO_APP_KEY+DOUBAO_ACCESS_KEY not set")
		}
		return errors.New("doubao provider requires DOUBAO_API_KEY or DOUBAO_APP_KEY+DOUBAO_ACCESS_KEY")
	}

	p.mu.Lock()
	endpoint := p.cfg.EndpointURL
	dialer := p.cfg.Dialer
	if dialer == nil {
		dialer = websocket.DefaultDialer
	}
	baseBackoff := p.cfg.ReconnectBackoff
	p.mu.Unlock()

	if onStatus != nil {
		onStatus("connecting", "Connecting to Volcengine Doubao SAUC v3")
	}

	conn, _, err := dialer.DialContext(ctx, endpoint, p.RequestHeaders(""))
	if err != nil {
		if onStatus != nil {
			onStatus("error", fmt.Sprintf("Doubao dial failed: %v", err))
		}
		return fmt.Errorf("doubao dial: %w", err)
	}

	initFrame, err := p.BuildFullClientRequest()
	if err != nil {
		_ = conn.Close()
		return err
	}

	runCtx, cancel := context.WithCancel(ctx)
	doneCh := make(chan struct{})

	p.mu.Lock()
	p.conn = conn
	p.cancel = cancel
	p.doneCh = doneCh
	p.seq.Store(1)
	p.audioBuf.ResetStreamClock()
	p.mu.Unlock()

	if err := p.writeBinary(initFrame); err != nil {
		_ = conn.Close()
		cancel()
		close(doneCh)
		return fmt.Errorf("doubao send init frame: %w", err)
	}

	if onStatus != nil {
		onStatus("streaming", "Doubao BigModel Streaming ASR active")
	}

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
				nextConn, _, dialErr := dialer.DialContext(runCtx, endpoint, p.RequestHeaders(""))
				if dialErr != nil {
					if onStatus != nil && runCtx.Err() == nil {
						onStatus("reconnecting", fmt.Sprintf("Doubao reconnect failed (%v); retrying...", dialErr))
					}
					backoff = minDuration(backoff*2, 10*time.Second)
					continue
				}
				reInit, buildErr := p.BuildFullClientRequest()
				if buildErr != nil {
					_ = nextConn.Close()
					backoff = minDuration(backoff*2, 10*time.Second)
					continue
				}
				p.mu.Lock()
				p.conn = nextConn
				p.seq.Store(1)
				p.activeUttID = ""
				p.audioBuf.ResetStreamClock()
				p.mu.Unlock()
				if err := p.writeBinary(reInit); err != nil {
					_ = nextConn.Close()
					p.mu.Lock()
					p.conn = nil
					p.mu.Unlock()
					backoff = minDuration(backoff*2, 10*time.Second)
					continue
				}
				current = nextConn
				backoff = baseBackoff
				if onStatus != nil {
					onStatus("streaming", "Doubao BigModel Streaming ASR reconnected")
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
						onStatus("reconnecting", fmt.Sprintf("Doubao stream closed (%v); reconnecting...", readErr))
					}
					break
				}
				captions, statusMsg, decodeErr := p.ParseServerFrame(raw)
				if decodeErr != nil && onStatus != nil {
					onStatus("error", decodeErr.Error())
					continue
				}
				if statusMsg != "" && onStatus != nil {
					onStatus("info", statusMsg)
				}
				for _, c := range captions {
					emit(c)
				}
			}
		}
	}()
	return nil
}

// SendAudio resamples PCM16 to configured Doubao rate, records timestamped 16kHz PCM + ChannelHint,
// and sends an AudioOnlyRequest binary frame.
func (p *DoubaoProvider) SendAudio(_ context.Context, chunk AudioChunk) error {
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
		return errors.New("doubao websocket not connected")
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
	nextSeq := p.seq.Add(1)
	frame, err := p.BuildAudioChunkFrame(pcmOut, nextSeq, false)
	if err != nil {
		return err
	}
	return p.writeBinary(frame)
}

// ParseServerFrame decodes a Volcengine binary frame, slices the exact utterance PCM via
// [start_time, end_time] stream timestamps, preserves stereo ChannelHint, and extracts 192-dim CAM++ embeddings.
func (p *DoubaoProvider) ParseServerFrame(raw []byte) ([]RawCaption, string, error) {
	frame, err := DecodeDoubaoFrame(raw)
	if err != nil {
		return nil, "", err
	}
	if frame.MessageType == DoubaoMsgServerErrorResponse {
		return nil, "", fmt.Errorf("doubao server error %d: %s", frame.ErrorCode, string(frame.Payload))
	}
	if len(frame.Payload) == 0 {
		return nil, "", nil
	}

	var resp struct {
		Result struct {
			Text       string `json:"text"`
			Utterances []struct {
				Text      string `json:"text"`
				StartTime int64  `json:"start_time"`
				EndTime   int64  `json:"end_time"`
				Definite  bool   `json:"definite"`
				Language  string `json:"language"`
			} `json:"utterances"`
		} `json:"result"`
	}
	if err := json.Unmarshal(frame.Payload, &resp); err != nil {
		return nil, "", fmt.Errorf("doubao json response parse: %w", err)
	}

	p.mu.Lock()
	embedder := p.cfg.Embedder
	now := time.Now().UnixMilli()

	if len(resp.Result.Utterances) > 0 {
		out := make([]RawCaption, 0, len(resp.Result.Utterances))
		type uttWork struct {
			caption RawCaption
			slice   AudioSlice
			isFinal bool
		}
		works := make([]uttWork, 0, len(resp.Result.Utterances))
		for idx, u := range resp.Result.Utterances {
			text := strings.TrimSpace(u.Text)
			if text == "" {
				continue
			}
			uttID := p.activeUttID
			if uttID == "" {
				uttID = fmt.Sprintf("doubao-utt-%d", p.uttCounter.Add(1))
				p.activeUttID = uttID
			}
			if idx > 0 {
				uttID = fmt.Sprintf("%s-%d", uttID, idx)
			}
			lang := u.Language
			if lang == "" {
				lang = detectScriptLang(text)
			}
			conf := 0.85
			if u.Definite {
				conf = 0.95
				p.activeUttID = ""
			}

			var slice AudioSlice
			if u.EndTime > u.StartTime {
				slice = p.audioBuf.SliceByStreamMs(u.StartTime, u.EndTime)
			}
			if len(slice.PCM) == 0 {
				slice = p.audioBuf.SliceRecent(max64(500, u.EndTime-u.StartTime))
			}

			startMs, endMs := sliceTimestamps(slice, now)
			if endMs == startMs && u.EndTime > u.StartTime {
				endMs = startMs + (u.EndTime - u.StartTime)
			}
			works = append(works, uttWork{
				caption: RawCaption{
					UtteranceID: uttID,
					Text:        text,
					Lang:        lang,
					IsFinal:     u.Definite,
					Confidence:  conf,
					StartMs:     startMs,
					EndMs:       endMs,
					DurationMs:  slice.DurationMs,
					EnergyDB:    slice.EnergyDB,
					ChannelHint: slice.ChannelHint,
					SourceRole:  slice.SourceRole,
					SpeakerHint: slice.SpeakerHint,
					SpeakerName: slice.SpeakerName,
					ComputeTier: computeTierForCloud(slice.SourceRole),
				},
				slice:   slice,
				isFinal: u.Definite,
			})
		}
		p.mu.Unlock()

		for _, w := range works {
			if w.isFinal {
				w.caption.Embedding = extractCAMEmbedding(embedder, w.slice)
			}
			out = append(out, w.caption)
		}
		return out, "", nil
	}

	text := strings.TrimSpace(resp.Result.Text)
	if text == "" {
		p.mu.Unlock()
		return nil, "", nil
	}
	if p.activeUttID == "" {
		p.activeUttID = fmt.Sprintf("doubao-utt-%d", p.uttCounter.Add(1))
	}
	isFinal := frame.MessageFlags == DoubaoFlagLastNoSeq || frame.MessageFlags == DoubaoFlagLastNegSeq
	uttID := p.activeUttID
	if isFinal {
		p.activeUttID = ""
	}
	slice := p.audioBuf.SliceRecent(2000)
	p.mu.Unlock()

	var emb []float32
	if isFinal {
		emb = extractCAMEmbedding(embedder, slice)
	}
	startMs, endMs := sliceTimestamps(slice, now)
	return []RawCaption{{
		UtteranceID: uttID,
		Text:        text,
		Lang:        detectScriptLang(text),
		IsFinal:     isFinal,
		Confidence:  0.90,
		StartMs:     startMs,
		EndMs:       endMs,
		DurationMs:  slice.DurationMs,
		Embedding:   emb,
		EnergyDB:    slice.EnergyDB,
		ChannelHint: slice.ChannelHint,
		SourceRole:  slice.SourceRole,
		SpeakerHint: slice.SpeakerHint,
		SpeakerName: slice.SpeakerName,
		ComputeTier: computeTierForCloud(slice.SourceRole),
	}}, "", nil
}

// UpdateConfig adjusts sample rate preferences if updated before next stream.
func (p *DoubaoProvider) UpdateConfig(cfg hub.RuntimeConfig) error {
	p.mu.Lock()
	if cfg.SampleRateHz == 16000 || cfg.SampleRateHz == 24000 {
		p.cfg.SampleRateHz = cfg.SampleRateHz
	}
	p.mu.Unlock()
	return nil
}

// Close sends a final empty last-audio packet and closes the Volcengine WebSocket cleanly.
func (p *DoubaoProvider) Close() error {
	p.mu.Lock()
	conn := p.conn
	cancel := p.cancel
	done := p.doneCh
	p.conn = nil
	p.mu.Unlock()

	if conn != nil {
		lastSeq := p.seq.Add(1)
		if lastFrame, err := p.BuildAudioChunkFrame(nil, lastSeq, true); err == nil {
			p.writeMu.Lock()
			_ = conn.WriteMessage(websocket.BinaryMessage, lastFrame)
			p.writeMu.Unlock()
		}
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

func (p *DoubaoProvider) writeBinary(data []byte) error {
	p.writeMu.Lock()
	defer p.writeMu.Unlock()

	p.mu.Lock()
	conn := p.conn
	p.mu.Unlock()
	if conn == nil {
		return errors.New("doubao websocket closed")
	}
	return conn.WriteMessage(websocket.BinaryMessage, data)
}

func randomUUID() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6] = (b[6] & 0x0f) | 0x40
	b[8] = (b[8] & 0x3f) | 0x80
	s := hex.EncodeToString(b[:])
	return fmt.Sprintf("%s-%s-%s-%s-%s", s[0:8], s[8:12], s[12:16], s[16:20], s[20:32])
}

func max64(a, b int64) int64 {
	if a > b {
		return a
	}
	return b
}
