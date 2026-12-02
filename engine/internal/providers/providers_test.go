package providers

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"io"
	"math"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

func makeTestTonePCM16(freqHz float64, durSec float64, amp float64, rate int) []byte {
	n := int(float64(rate) * durSec)
	buf := make([]byte, n*2)
	for i := 0; i < n; i++ {
		s := int16(amp * 32767.0 * math.Sin(2.0*math.Pi*freqHz*float64(i)/float64(rate)))
		binary.LittleEndian.PutUint16(buf[i*2:i*2+2], uint16(s))
	}
	return buf
}

func TestOpenAIRealtimeMockWebSocketGAAndClientVAD(t *testing.T) {
	var mu sync.Mutex
	var gotAuth, gotBeta, gotQuery string
	var receivedTypes []string
	var appendBytes int

	upgrader := websocket.Upgrader{CheckOrigin: func(r *http.Request) bool { return true }}
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		gotAuth = r.Header.Get("Authorization")
		gotBeta = r.Header.Get("OpenAI-Beta")
		gotQuery = r.URL.RawQuery
		mu.Unlock()

		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer conn.Close()

		_ = conn.WriteJSON(map[string]any{"type": "session.created"})
		for {
			_, raw, err := conn.ReadMessage()
			if err != nil {
				return
			}
			var m map[string]any
			_ = json.Unmarshal(raw, &m)
			typ, _ := m["type"].(string)
			mu.Lock()
			receivedTypes = append(receivedTypes, typ)
			if typ == "input_audio_buffer.append" {
				if b64, ok := m["audio"].(string); ok {
					decoded, _ := base64.StdEncoding.DecodeString(b64)
					appendBytes = len(decoded)
				}
			}
			mu.Unlock()

			if typ == "input_audio_buffer.append" {
				_ = conn.WriteJSON(map[string]any{
					"type":    "conversation.item.input_audio_transcription.delta",
					"item_id": "item-1",
					"delta":   "你好，",
				})
				_ = conn.WriteJSON(map[string]any{
					"type":       "conversation.item.input_audio_transcription.completed",
					"item_id":    "item-1",
					"transcript": "你好，空间字幕。",
				})
				_ = conn.WriteJSON(map[string]any{
					"type": "response.text.done",
					"text": "Hello, spatial captions.",
				})
			}
		}
	}))
	defer ts.Close()

	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/v1/realtime?model=should-be-stripped"
	prov := NewOpenAIProvider(OpenAIConfig{
		APIKey:     "placeholder-openai-test-value",
		BaseURL:    wsURL,
		Model:      "gpt-4o-transcribe",
		Protocol:   "ga",
		VADMode:    "semantic_vad",
		TargetLang: "en",
		Bilingual:  true,
	})

	// Verify EndpointURL removes ?model= and injects intent=transcription.
	ep, err := prov.EndpointURL()
	if err != nil {
		t.Fatalf("EndpointURL failed: %v", err)
	}
	if strings.Contains(ep, "model=") || !strings.Contains(ep, "intent=transcription") {
		t.Fatalf("unexpected GA endpoint URL: %s", ep)
	}

	// Verify beta protocol toggle adds OpenAI-Beta while GA omits it.
	betaProv := NewOpenAIProvider(OpenAIConfig{APIKey: "placeholder-value", Protocol: "beta"})
	if betaProv.RequestHeaders().Get("OpenAI-Beta") != "realtime=v1" {
		t.Fatal("expected OpenAI-Beta header in beta protocol mode")
	}

	// Verify gpt-live-transcribe sets turn_detection: nil.
	liveProv := NewOpenAIProvider(OpenAIConfig{APIKey: "placeholder-value", Model: "gpt-live-transcribe"})
	su := liveProv.BuildSessionUpdate()
	sess := su["session"].(map[string]any)
	audioIn := sess["audio"].(map[string]any)["input"].(map[string]any)
	if audioIn["turn_detection"] != nil {
		t.Fatalf("expected turn_detection: nil for gpt-live-transcribe, got %v", audioIn["turn_detection"])
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var capMu sync.Mutex
	var captions []RawCaption
	done := make(chan struct{})
	if err := prov.Start(ctx, func(c RawCaption) {
		capMu.Lock()
		captions = append(captions, c)
		count := len(captions)
		capMu.Unlock()
		if count == 3 {
			close(done)
		}
	}, nil); err != nil {
		t.Fatalf("OpenAI Start failed: %v", err)
	}
	defer prov.Close()

	// Send 0.1s at 16kHz (3200 bytes) -> should be resampled to 24kHz (4800 bytes).
	if err := prov.SendAudio(ctx, AudioChunk{
		PCM:          makeTestTonePCM16(300, 0.1, 0.5, 16000),
		SampleRateHz: 16000,
	}); err != nil {
		t.Fatalf("OpenAI SendAudio failed: %v", err)
	}

	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for OpenAI mock captions")
	}

	mu.Lock()
	defer mu.Unlock()
	if gotAuth != "Bearer placeholder-openai-test-value" {
		t.Fatalf("unexpected Authorization header: %q", gotAuth)
	}
	if gotBeta != "" {
		t.Fatalf("expected GA mode to omit OpenAI-Beta header, got %q", gotBeta)
	}
	if strings.Contains(gotQuery, "model=") || !strings.Contains(gotQuery, "intent=transcription") {
		t.Fatalf("unexpected query string: %q", gotQuery)
	}
	if appendBytes != 4800 {
		t.Fatalf("expected 16kHz->24kHz resampled payload 4800 bytes, got %d", appendBytes)
	}
	if len(receivedTypes) < 2 || receivedTypes[0] != "session.update" || receivedTypes[1] != "input_audio_buffer.append" {
		t.Fatalf("unexpected frame sequence: %v", receivedTypes)
	}

	capMu.Lock()
	defer capMu.Unlock()
	if captions[0].IsFinal || captions[0].Text != "你好，" {
		t.Fatalf("unexpected partial caption: %+v", captions[0])
	}
	if !captions[1].IsFinal || captions[1].Text != "你好，空间字幕。" {
		t.Fatalf("unexpected completed caption: %+v", captions[1])
	}
	if captions[2].Translation != "Hello, spatial captions." {
		t.Fatalf("unexpected live translation caption: %+v", captions[2])
	}
}

func TestDoubaoBinaryCodecAndMockWebSocket(t *testing.T) {
	// 1) Binary framing codec roundtrip (gzip + sequence + error frame).
	payload := []byte(`{"result":{"text":"测试豆包二进制协议"}}`)
	encoded, err := EncodeDoubaoFrame(DoubaoFrame{
		MessageType:   DoubaoMsgFullServerResponse,
		MessageFlags:  DoubaoFlagPosSeq,
		Serialization: DoubaoSerialJSON,
		Compression:   DoubaoCompGzip,
		HasSequence:   true,
		Sequence:      42,
		Payload:       payload,
	})
	if err != nil {
		t.Fatalf("EncodeDoubaoFrame failed: %v", err)
	}
	// Verify Big-Endian 4-byte fixed header bytes.
	if encoded[0] != 0x11 || encoded[1] != 0x91 || encoded[2] != 0x11 || encoded[3] != 0x00 {
		t.Fatalf("unexpected 4-byte header: %x", encoded[:4])
	}
	decoded, err := DecodeDoubaoFrame(encoded)
	if err != nil {
		t.Fatalf("DecodeDoubaoFrame failed: %v", err)
	}
	if decoded.Sequence != 42 || !bytes.Equal(decoded.Payload, payload) {
		t.Fatalf("decoded mismatch: seq=%d payload=%s", decoded.Sequence, string(decoded.Payload))
	}

	// Error frame test.
	errFrameBytes, err := EncodeDoubaoFrame(DoubaoFrame{
		MessageType:   DoubaoMsgServerErrorResponse,
		MessageFlags:  DoubaoFlagNoSeq,
		Serialization: DoubaoSerialJSON,
		Compression:   DoubaoCompNone,
		ErrorCode:     45000001,
		Payload:       []byte(`{"message":"quota exceeded"}`),
	})
	if err != nil {
		t.Fatalf("EncodeDoubaoFrame error frame failed: %v", err)
	}
	decErr, err := DecodeDoubaoFrame(errFrameBytes)
	if err != nil {
		t.Fatalf("DecodeDoubaoFrame error frame failed: %v", err)
	}
	if decErr.MessageType != DoubaoMsgServerErrorResponse || decErr.ErrorCode != 45000001 {
		t.Fatalf("unexpected decoded error frame: %+v", decErr)
	}

	// 2) Full mock WebSocket test with Volcengine SAUC v3 headers + binary framing.
	var mu sync.Mutex
	var gotHeaders http.Header
	var gotClientFrames []DoubaoFrame

	upgrader := websocket.Upgrader{CheckOrigin: func(r *http.Request) bool { return true }}
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		gotHeaders = r.Header.Clone()
		mu.Unlock()

		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer conn.Close()

		for {
			_, raw, err := conn.ReadMessage()
			if err != nil {
				return
			}
			f, err := DecodeDoubaoFrame(raw)
			if err != nil {
				t.Errorf("server failed decoding client frame: %v", err)
				return
			}
			mu.Lock()
			gotClientFrames = append(gotClientFrames, f)
			mu.Unlock()

			if f.MessageType == DoubaoMsgAudioOnlyRequest && f.MessageFlags == DoubaoFlagPosSeq {
				// Push partial then definite utterance response frames.
				for _, definite := range []bool{false, true} {
					respJSON, _ := json.Marshal(map[string]any{
						"result": map[string]any{
							"utterances": []map[string]any{{
								"text":       "豆包实时语音识别已连接",
								"start_time": 0,
								"end_time":   650,
								"definite":   definite,
							}},
						},
					})
					serverFrame, _ := EncodeDoubaoFrame(DoubaoFrame{
						MessageType:   DoubaoMsgFullServerResponse,
						MessageFlags:  DoubaoFlagPosSeq,
						Serialization: DoubaoSerialJSON,
						Compression:   DoubaoCompGzip,
						HasSequence:   true,
						Sequence:      f.Sequence,
						Payload:       respJSON,
					})
					_ = conn.WriteMessage(websocket.BinaryMessage, serverFrame)
				}
			}
		}
	}))
	defer ts.Close()

	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/api/v3/sauc/bigmodel_async"
	prov := NewDoubaoProvider(DoubaoConfig{
		AppKey:       "placeholder-app-key",
		AccessKey:    "placeholder-access-key",
		ResourceID:   DefaultDoubaoResourceID,
		EndpointURL:  wsURL,
		SampleRateHz: 16000,
		UseGzip:      true,
	})

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var capMu sync.Mutex
	var gotCaps []RawCaption
	done := make(chan struct{})
	if err := prov.Start(ctx, func(c RawCaption) {
		capMu.Lock()
		gotCaps = append(gotCaps, c)
		n := len(gotCaps)
		capMu.Unlock()
		if n == 2 {
			close(done)
		}
	}, nil); err != nil {
		t.Fatalf("Doubao Start failed: %v", err)
	}

	if err := prov.SendAudio(ctx, AudioChunk{
		PCM:          makeTestTonePCM16(240, 0.1, 0.5, 16000),
		SampleRateHz: 16000,
	}); err != nil {
		t.Fatalf("Doubao SendAudio failed: %v", err)
	}

	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for Doubao utterances")
	}
	_ = prov.Close()

	mu.Lock()
	defer mu.Unlock()
	if gotHeaders.Get("X-Api-App-Key") != "placeholder-app-key" ||
		gotHeaders.Get("X-Api-Access-Key") != "placeholder-access-key" ||
		gotHeaders.Get("X-Api-Resource-Id") != DefaultDoubaoResourceID ||
		gotHeaders.Get("X-Api-Connect-Id") == "" {
		t.Fatalf("missing required Volcengine headers: %+v", gotHeaders)
	}
	if len(gotClientFrames) < 2 {
		t.Fatalf("expected init + audio frames, got %d", len(gotClientFrames))
	}
	if gotClientFrames[0].MessageType != DoubaoMsgFullClientRequest || !strings.Contains(string(gotClientFrames[0].Payload), `"show_utterances":true`) {
		t.Fatalf("unexpected initial Doubao FullClientRequest: %+v", gotClientFrames[0])
	}
	if gotClientFrames[1].MessageType != DoubaoMsgAudioOnlyRequest {
		t.Fatalf("expected second frame AudioOnlyRequest, got %x", gotClientFrames[1].MessageType)
	}

	capMu.Lock()
	defer capMu.Unlock()
	if gotCaps[0].IsFinal || !gotCaps[1].IsFinal || gotCaps[1].Text != "豆包实时语音识别已连接" {
		t.Fatalf("expected partial then definite final caption, got %+v", gotCaps)
	}
}

func TestLocalProviderWSHTTPWhisperCppAndUnix(t *testing.T) {
	ctx := context.Background()

	// 1) Mock whisper.cpp HTTP /inference server
	var gotMultipartWAV bool
	whisperSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/inference" {
			http.NotFound(w, r)
			return
		}
		if err := r.ParseMultipartForm(4 << 20); err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		file, _, err := r.FormFile("file")
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		defer file.Close()
		b, _ := io.ReadAll(file)
		if len(b) > 44 && string(b[0:4]) == "RIFF" && string(b[8:12]) == "WAVE" {
			gotMultipartWAV = true
		}
		_ = json.NewEncoder(w).Encode(map[string]any{
			"text":     "Whisper cpp local inference works",
			"language": "en",
		})
	}))
	defer whisperSrv.Close()

	httpProv := NewLocalProvider(LocalASRConfig{EndpointURL: whisperSrv.URL + "/inference"})
	var gotHTTPCap RawCaption
	if err := httpProv.Start(ctx, func(c RawCaption) { gotHTTPCap = c }, nil); err != nil {
		t.Fatalf("Local HTTP Start failed: %v", err)
	}
	if err := httpProv.SendAudio(ctx, AudioChunk{PCM: makeTestTonePCM16(260, 0.1, 0.5, 16000), SampleRateHz: 16000}); err != nil {
		t.Fatalf("Local HTTP SendAudio failed: %v", err)
	}
	if !gotMultipartWAV || gotHTTPCap.Text != "Whisper cpp local inference works" || len(gotHTTPCap.Embedding) == 0 {
		t.Fatalf("unexpected whisper.cpp bridge output: wav=%v cap=%+v", gotMultipartWAV, gotHTTPCap)
	}

	// 2) Mock WebSocket sherpa-onnx worker
	upgrader := websocket.Upgrader{CheckOrigin: func(r *http.Request) bool { return true }}
	wsWorker := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer conn.Close()
		_, _, err = conn.ReadMessage()
		if err != nil {
			return
		}
		_ = conn.WriteJSON(map[string]any{
			"text":       "WebSocket sherpa-onnx CAM++ active",
			"lang":       "en",
			"speaker_id": "kenji",
			"is_final":   true,
			"embedding":  []float32{0.0, 1.0, 0.0, 0.0},
		})
	}))
	defer wsWorker.Close()

	wsProv := NewLocalProvider(LocalASRConfig{EndpointURL: "ws" + strings.TrimPrefix(wsWorker.URL, "http") + "/ws/asr"})
	wsGot := make(chan RawCaption, 1)
	if err := wsProv.Start(ctx, func(c RawCaption) { wsGot <- c }, nil); err != nil {
		t.Fatalf("Local WS Start failed: %v", err)
	}
	defer wsProv.Close()
	if err := wsProv.SendAudio(ctx, AudioChunk{PCM: makeTestTonePCM16(320, 0.05, 0.5, 16000), SampleRateHz: 16000}); err != nil {
		t.Fatalf("Local WS SendAudio failed: %v", err)
	}
	select {
	case c := <-wsGot:
		if c.Text != "WebSocket sherpa-onnx CAM++ active" || c.SpeakerHint != "kenji" || len(c.Embedding) != 4 {
			t.Fatalf("unexpected local ws caption: %+v", c)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for local WS caption")
	}

	// 3) Mock UNIX domain socket NDJSON worker (keep path <104B for macOS sun_path limit)
	sockDir, err := os.MkdirTemp("/tmp", "hv-asr-")
	if err != nil {
		t.Fatalf("mkdirtemp failed: %v", err)
	}
	t.Cleanup(func() { _ = os.RemoveAll(sockDir) })
	sockPath := filepath.Join(sockDir, "asr.sock")
	ln, err := net.Listen("unix", sockPath)
	if err != nil {
		t.Fatalf("unix listen failed: %v", err)
	}
	defer ln.Close()

	go func() {
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		defer conn.Close()
		buf := make([]byte, 64*1024)
		_, _ = conn.Read(buf)
		resp, _ := json.Marshal(map[string]any{
			"text":       "Unix socket sherpa-onnx ok",
			"lang":       "en",
			"speaker_id": "alice",
			"is_final":   true,
			"embedding":  []float32{0.6, 0.8, 0, 0},
		})
		_, _ = conn.Write(append(resp, '\n'))
	}()

	unixProv := NewLocalProvider(LocalASRConfig{EndpointURL: "unix://" + sockPath})
	unixGot := make(chan RawCaption, 1)
	if err := unixProv.Start(ctx, func(c RawCaption) { unixGot <- c }, nil); err != nil {
		t.Fatalf("Local UNIX Start failed: %v", err)
	}
	defer unixProv.Close()

	if err := unixProv.SendAudio(ctx, AudioChunk{PCM: makeTestTonePCM16(300, 0.05, 0.5, 16000), SampleRateHz: 16000}); err != nil {
		t.Fatalf("Local UNIX SendAudio failed: %v", err)
	}
	select {
	case c := <-unixGot:
		if c.Text != "Unix socket sherpa-onnx ok" || c.SpeakerHint != "alice" || len(c.Embedding) != 4 {
			t.Fatalf("unexpected unix caption: %+v", c)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for local UNIX caption")
	}
}
