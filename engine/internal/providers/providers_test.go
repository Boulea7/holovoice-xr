package providers

import (
	"bufio"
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
	"sync/atomic"
	"testing"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/gorilla/websocket"
)

func TestLocalWorkerEndpointDefaultsAndOverrides(t *testing.T) {
	for _, tc := range []struct{ name, flagURL, envURL, envHTTP, wantWS, wantHTTP string }{
		{"bundled worker", "", "", "", "ws://127.0.0.1:9490/ws/asr", "http://127.0.0.1:9489/health"},
		{"explicit same origin", "wss://asr.example/audio", "ws://unused.example", "", "wss://asr.example/audio", "https://asr.example/health"},
		{"environment same origin", "", "ws://127.0.0.1:9489/ws/asr", "", "ws://127.0.0.1:9489/ws/asr", "http://127.0.0.1:9489/health"},
		{"explicit HTTP base", "", "", "http://other.example:7000", "ws://127.0.0.1:9490/ws/asr", "http://other.example:7000/health"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Setenv("LOCAL_ASR_URL", tc.envURL)
			t.Setenv("LOCAL_ASR_HTTP_URL", tc.envHTTP)
			cfg := LocalASRConfigFromEnv(tc.flagURL)
			health, err := deriveLocalWorkerURL(cfg.EndpointURL, cfg.HTTPBaseURL, "/health")
			if err != nil || cfg.EndpointURL != tc.wantWS || health != tc.wantHTTP {
				t.Fatalf("audio=%q health=%q err=%v", cfg.EndpointURL, health, err)
			}
		})
	}
}

func makeTestTonePCM16(freqHz float64, durSec float64, amp float64, rate int) []byte {
	n := int(float64(rate) * durSec)
	buf := make([]byte, n*2)
	for i := 0; i < n; i++ {
		s := int16(amp * 32767.0 * math.Sin(2.0*math.Pi*freqHz*float64(i)/float64(rate)))
		binary.LittleEndian.PutUint16(buf[i*2:i*2+2], uint16(s))
	}
	return buf
}

func makeTest192Vec(axis int) []float32 {
	v := make([]float32, diarize.CAMPlusPlusEmbeddingDim)
	v[axis%diarize.CAMPlusPlusEmbeddingDim] = 1.0
	return v
}

type recordingEmbedder struct {
	mu      sync.Mutex
	samples [][]byte
	vec     []float32
}

func (e *recordingEmbedder) ExtractEmbedding(_ context.Context, pcm []byte, _ int) ([]float32, error) {
	e.mu.Lock()
	cp := make([]byte, len(pcm))
	copy(cp, pcm)
	e.samples = append(e.samples, cp)
	vec := e.vec
	e.mu.Unlock()
	return vec, nil
}

func TestOpenAIRealtimeReconnectChannelHintAndTimestampAlignment(t *testing.T) {
	var mu sync.Mutex
	var gotAuth, gotBeta, gotQuery string
	var receivedTypes []string
	var appendBytes int
	var connections atomic.Int32

	upgrader := websocket.Upgrader{CheckOrigin: func(r *http.Request) bool { return true }}
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		connNum := connections.Add(1)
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
				if connNum == 1 {
					// Emit timestamped speech span for first 500ms chunk (ChannelHint="left") then drop socket to test reconnect!
					_ = conn.WriteJSON(map[string]any{
						"type":           "input_audio_buffer.speech_started",
						"item_id":        "item-1",
						"audio_start_ms": 0,
					})
					_ = conn.WriteJSON(map[string]any{
						"type":         "input_audio_buffer.speech_stopped",
						"item_id":      "item-1",
						"audio_end_ms": 500,
					})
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
					// Force disconnect after first utterance to verify auto-reconnect.
					time.Sleep(25 * time.Millisecond)
					return
				}
				// On reconnected session #2, emit second utterance.
				_ = conn.WriteJSON(map[string]any{
					"type":           "input_audio_buffer.speech_started",
					"item_id":        "item-2",
					"audio_start_ms": 0,
				})
				_ = conn.WriteJSON(map[string]any{
					"type":         "input_audio_buffer.speech_stopped",
					"item_id":      "item-2",
					"audio_end_ms": 500,
				})
				_ = conn.WriteJSON(map[string]any{
					"type":       "conversation.item.input_audio_transcription.completed",
					"item_id":    "item-2",
					"transcript": "重连后恢复字幕。",
				})
			}
		}
	}))
	defer ts.Close()

	emb := &recordingEmbedder{vec: makeTest192Vec(3)}
	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/v1/realtime?model=should-be-stripped"
	prov := NewOpenAIProvider(OpenAIConfig{
		APIKey:           "placeholder-openai-test-value",
		BaseURL:          wsURL,
		Model:            "gpt-4o-transcribe",
		Protocol:         "ga",
		VADMode:          "semantic_vad",
		TargetLang:       "en",
		Bilingual:        true,
		ReconnectBackoff: 20 * time.Millisecond,
		Embedder:         emb,
	})

	ep, err := prov.EndpointURL()
	if err != nil || strings.Contains(ep, "model=") || !strings.Contains(ep, "intent=transcription") {
		t.Fatalf("unexpected GA endpoint URL: %s err=%v", ep, err)
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var capMu sync.Mutex
	var captions []RawCaption
	reconnectedCh := make(chan struct{}, 2)
	secondDone := make(chan struct{})
	var secondOnce sync.Once

	if err := prov.Start(ctx, func(c RawCaption) {
		capMu.Lock()
		captions = append(captions, c)
		capMu.Unlock()
		if c.UtteranceID == "item-2" && c.IsFinal {
			secondOnce.Do(func() { close(secondDone) })
		}
	}, func(status, msg string) {
		if status == "streaming" && strings.Contains(msg, "reconnected") {
			select {
			case reconnectedCh <- struct{}{}:
			default:
			}
		}
	}); err != nil {
		t.Fatalf("OpenAI Start failed: %v", err)
	}
	defer prov.Close()

	// Send 0.5s left-channel audio (16kHz -> 24kHz = 24000 bytes).
	if err := prov.SendAudio(ctx, AudioChunk{
		PCM:          makeTestTonePCM16(300, 0.5, 0.5, 16000),
		SampleRateHz: 16000,
		ChannelHint:  "left",
	}); err != nil {
		t.Fatalf("OpenAI SendAudio 1 failed: %v", err)
	}

	// Wait for automatic WS reconnect after server closed connection #1.
	select {
	case <-reconnectedCh:
	case <-time.After(3 * time.Second):
		t.Fatal("timed out waiting for OpenAI automatic WS reconnect")
	}

	// Send second utterance tagged with Phone Companion interlocutor_mic.
	if err := prov.SendAudio(ctx, AudioChunk{
		PCM:          makeTestTonePCM16(620, 0.5, 0.5, 16000),
		SampleRateHz: 16000,
		ChannelHint:  "right",
		SourceRole:   diarize.SourceRoleInterlocutorMic,
	}); err != nil {
		t.Fatalf("OpenAI SendAudio 2 failed: %v", err)
	}

	select {
	case <-secondDone:
	case <-time.After(3 * time.Second):
		t.Fatal("timed out waiting for OpenAI post-reconnect caption")
	}

	mu.Lock()
	if gotAuth != "Bearer placeholder-openai-test-value" || gotBeta != "" {
		mu.Unlock()
		t.Fatalf("unexpected headers: auth=%q beta=%q", gotAuth, gotBeta)
	}
	if strings.Contains(gotQuery, "model=") || !strings.Contains(gotQuery, "intent=transcription") {
		mu.Unlock()
		t.Fatalf("unexpected query: %q", gotQuery)
	}
	if appendBytes != 24000 {
		mu.Unlock()
		t.Fatalf("expected 0.5s 24kHz payload 24000 bytes, got %d", appendBytes)
	}
	mu.Unlock()

	capMu.Lock()
	defer capMu.Unlock()
	var item1Final, item2Final *RawCaption
	for i := range captions {
		if captions[i].UtteranceID == "item-1" && captions[i].IsFinal {
			item1Final = &captions[i]
		}
		if captions[i].UtteranceID == "item-2" && captions[i].IsFinal {
			item2Final = &captions[i]
		}
	}
	if item1Final == nil || item1Final.ChannelHint != "left" || len(item1Final.Embedding) != 192 {
		t.Fatalf("expected item-1 final with ChannelHint=left and 192-dim CAM++ embedding, got %+v", item1Final)
	}
	if item2Final == nil || item2Final.ChannelHint != "right" || item2Final.SourceRole != diarize.SourceRoleInterlocutorMic {
		t.Fatalf("expected item-2 final preserving right/interlocutor_mic, got %+v", item2Final)
	}
}

func TestDoubaoBinaryCodecReconnectChannelHintAndAlignedSlices(t *testing.T) {
	// 1) Binary framing codec roundtrip.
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
	decoded, err := DecodeDoubaoFrame(encoded)
	if err != nil || decoded.Sequence != 42 || !bytes.Equal(decoded.Payload, payload) {
		t.Fatalf("DecodeDoubaoFrame mismatch: decoded=%+v err=%v", decoded, err)
	}

	// 2) Full mock WebSocket testing aligned segment timestamps (first 500ms = left, second 500ms = right) + reconnect.
	var conns atomic.Int32
	upgrader := websocket.Upgrader{CheckOrigin: func(r *http.Request) bool { return true }}
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		cnum := conns.Add(1)
		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer conn.Close()

		audioChunks := 0
		for {
			_, raw, err := conn.ReadMessage()
			if err != nil {
				return
			}
			f, err := DecodeDoubaoFrame(raw)
			if err != nil {
				return
			}
			if f.MessageType == DoubaoMsgAudioOnlyRequest && f.MessageFlags == DoubaoFlagPosSeq {
				audioChunks++
				if cnum == 1 && audioChunks == 2 {
					// Emit two utterances: [0..500ms] was left channel, [500..1000ms] was right channel!
					respJSON, _ := json.Marshal(map[string]any{
						"result": map[string]any{
							"utterances": []map[string]any{
								{"text": "左声道本人说话", "start_time": 0, "end_time": 500, "definite": true},
								{"text": "右声道对方回复", "start_time": 500, "end_time": 1000, "definite": true},
							},
						},
					})
					sf, _ := EncodeDoubaoFrame(DoubaoFrame{
						MessageType:   DoubaoMsgFullServerResponse,
						MessageFlags:  DoubaoFlagPosSeq,
						Serialization: DoubaoSerialJSON,
						Compression:   DoubaoCompGzip,
						HasSequence:   true,
						Sequence:      f.Sequence,
						Payload:       respJSON,
					})
					_ = conn.WriteMessage(websocket.BinaryMessage, sf)
					time.Sleep(20 * time.Millisecond)
					return // trigger reconnect
				}
				if cnum == 2 && audioChunks == 1 {
					respJSON, _ := json.Marshal(map[string]any{
						"result": map[string]any{
							"utterances": []map[string]any{
								{"text": "豆包重连成功", "start_time": 0, "end_time": 500, "definite": true},
							},
						},
					})
					sf, _ := EncodeDoubaoFrame(DoubaoFrame{
						MessageType:   DoubaoMsgFullServerResponse,
						MessageFlags:  DoubaoFlagPosSeq,
						Serialization: DoubaoSerialJSON,
						Compression:   DoubaoCompGzip,
						HasSequence:   true,
						Sequence:      f.Sequence,
						Payload:       respJSON,
					})
					_ = conn.WriteMessage(websocket.BinaryMessage, sf)
				}
			}
		}
	}))
	defer ts.Close()

	emb := &recordingEmbedder{vec: makeTest192Vec(7)}
	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/api/v3/sauc/bigmodel_async"
	prov := NewDoubaoProvider(DoubaoConfig{
		AppKey:           "placeholder-app-key",
		AccessKey:        "placeholder-access-key",
		ResourceID:       DefaultDoubaoResourceID,
		EndpointURL:      wsURL,
		SampleRateHz:     16000,
		UseGzip:          true,
		ReconnectBackoff: 20 * time.Millisecond,
		Embedder:         emb,
	})

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	var mu sync.Mutex
	var got []RawCaption
	reconnCh := make(chan struct{}, 2)
	doneCh := make(chan struct{})
	var doneOnce sync.Once

	if err := prov.Start(ctx, func(c RawCaption) {
		mu.Lock()
		got = append(got, c)
		n := len(got)
		mu.Unlock()
		if n >= 3 {
			doneOnce.Do(func() { close(doneCh) })
		}
	}, func(status, msg string) {
		if status == "streaming" && strings.Contains(msg, "reconnected") {
			select {
			case reconnCh <- struct{}{}:
			default:
			}
		}
	}); err != nil {
		t.Fatalf("Doubao Start failed: %v", err)
	}
	defer prov.Close()

	// Chunk 1: [0..500ms] left channel; Chunk 2: [500..1000ms] right channel.
	_ = prov.SendAudio(ctx, AudioChunk{PCM: makeTestTonePCM16(200, 0.5, 0.5, 16000), SampleRateHz: 16000, ChannelHint: "left"})
	_ = prov.SendAudio(ctx, AudioChunk{PCM: makeTestTonePCM16(800, 0.5, 0.5, 16000), SampleRateHz: 16000, ChannelHint: "right"})

	select {
	case <-reconnCh:
	case <-time.After(3 * time.Second):
		t.Fatal("timed out waiting for Doubao WS reconnect")
	}

	_ = prov.SendAudio(ctx, AudioChunk{PCM: makeTestTonePCM16(300, 0.5, 0.5, 16000), SampleRateHz: 16000, ChannelHint: "right"})

	select {
	case <-doneCh:
	case <-time.After(3 * time.Second):
		t.Fatal("timed out waiting for Doubao captions")
	}

	mu.Lock()
	defer mu.Unlock()
	if got[0].ChannelHint != "left" || len(got[0].Embedding) != 192 {
		t.Fatalf("utterance 0 [0..500ms] should align to left channel + 192-dim CAM++, got %+v", got[0])
	}
	if got[1].ChannelHint != "right" || len(got[1].Embedding) != 192 {
		t.Fatalf("utterance 1 [500..1000ms] should align to right channel + 192-dim CAM++, got %+v", got[1])
	}
	if got[2].Text != "豆包重连成功" {
		t.Fatalf("expected post-reconnect caption, got %+v", got[2])
	}
}

func TestDeepgramNova3StreamingReconnectAndAlignment(t *testing.T) {
	var gotAuth string
	upgrader := websocket.Upgrader{CheckOrigin: func(r *http.Request) bool { return true }}
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotAuth = r.Header.Get("Authorization")
		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			return
		}
		defer conn.Close()
		for {
			mt, _, err := conn.ReadMessage()
			if err != nil {
				return
			}
			if mt == websocket.BinaryMessage {
				spk := 1
				_ = conn.WriteJSON(map[string]any{
					"type":         "Results",
					"is_final":     true,
					"speech_final": true,
					"start":        0.0,
					"duration":     0.5,
					"channel": map[string]any{
						"alternatives": []map[string]any{{
							"transcript": "Deepgram Nova-3 live caption",
							"confidence": 0.97,
							"languages":  []string{"en"},
							"words":      []map[string]any{{"speaker": spk}},
						}},
					},
				})
			}
		}
	}))
	defer ts.Close()

	emb := &recordingEmbedder{vec: makeTest192Vec(11)}
	prov := NewDeepgramProvider(DeepgramConfig{
		APIKey:   "placeholder-dg-key",
		BaseURL:  "ws" + strings.TrimPrefix(ts.URL, "http") + "/v1/listen",
		Embedder: emb,
	})
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	gotCh := make(chan RawCaption, 2)
	if err := prov.Start(ctx, func(c RawCaption) { gotCh <- c }, nil); err != nil {
		t.Fatalf("Deepgram Start failed: %v", err)
	}
	defer prov.Close()

	if err := prov.SendAudio(ctx, AudioChunk{
		PCM:          makeTestTonePCM16(440, 0.5, 0.4, 16000),
		SampleRateHz: 16000,
		ChannelHint:  "right",
		SourceRole:   diarize.SourceRoleInterlocutorMic,
	}); err != nil {
		t.Fatalf("Deepgram SendAudio failed: %v", err)
	}

	select {
	case c := <-gotCh:
		if gotAuth != "Token placeholder-dg-key" {
			t.Fatalf("unexpected Deepgram auth header: %q", gotAuth)
		}
		if c.Text != "Deepgram Nova-3 live caption" || c.ChannelHint != "right" || c.SourceRole != diarize.SourceRoleInterlocutorMic || len(c.Embedding) != 192 {
			t.Fatalf("unexpected Deepgram caption: %+v", c)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for Deepgram caption")
	}
}

func TestLocalProviderWSHTTPWhisperCppUnixAndEmbed(t *testing.T) {
	ctx := context.Background()
	vec192 := makeTest192Vec(5)

	// 1) Mock whisper.cpp HTTP /inference server
	var gotMultipartWAV bool
	whisperSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/inference":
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
		case "/v1/embed":
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok":        true,
				"embedding": vec192,
			})
		case "/health":
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok":                      true,
				"backend":                 "sherpa-onnx",
				"neural_speaker_embedder": true,
				"embedding_dim":           192,
			})
		default:
			http.NotFound(w, r)
		}
	}))
	defer whisperSrv.Close()

	httpProv := NewLocalProvider(LocalASRConfig{EndpointURL: whisperSrv.URL + "/inference"})
	var gotHTTPCap RawCaption
	if err := httpProv.Start(ctx, func(c RawCaption) { gotHTTPCap = c }, nil); err != nil {
		t.Fatalf("Local HTTP Start failed: %v", err)
	}
	if err := httpProv.SendAudio(ctx, AudioChunk{PCM: makeTestTonePCM16(260, 0.5, 0.5, 16000), SampleRateHz: 16000, ChannelHint: "left"}); err != nil {
		t.Fatalf("Local HTTP SendAudio failed: %v", err)
	}
	if !gotMultipartWAV || gotHTTPCap.Text != "Whisper cpp local inference works" || gotHTTPCap.ChannelHint != "left" {
		t.Fatalf("unexpected whisper.cpp bridge output: wav=%v cap=%+v", gotMultipartWAV, gotHTTPCap)
	}
	// Verify unified 192-dim CAM++ /v1/embed extraction + /health probe.
	gotEmb, err := httpProv.ExtractEmbedding(ctx, makeTestTonePCM16(260, 0.6, 0.5, 16000), 16000)
	if err != nil || len(gotEmb) != 192 {
		t.Fatalf("ExtractEmbedding failed: len=%d err=%v", len(gotEmb), err)
	}
	hStatus := httpProv.ProbeHealth(ctx)
	if !hStatus.Connected || !hStatus.NeuralSpeakerEmbedder || hStatus.EmbeddingDim != 192 {
		t.Fatalf("unexpected ProbeHealth status: %+v", hStatus)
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
			"text":        "WebSocket sherpa-onnx CAM++ active",
			"lang":        "en",
			"speaker_id":  "spk-1",
			"is_final":    true,
			"source_role": diarize.SourceRoleInterlocutorMic,
			"embedding":   vec192,
		})
	}))
	defer wsWorker.Close()

	wsProv := NewLocalProvider(LocalASRConfig{EndpointURL: "ws" + strings.TrimPrefix(wsWorker.URL, "http") + "/ws/asr"})
	wsGot := make(chan RawCaption, 1)
	if err := wsProv.Start(ctx, func(c RawCaption) { wsGot <- c }, nil); err != nil {
		t.Fatalf("Local WS Start failed: %v", err)
	}
	defer wsProv.Close()
	if err := wsProv.SendAudio(ctx, AudioChunk{PCM: makeTestTonePCM16(320, 0.5, 0.5, 16000), SampleRateHz: 16000}); err != nil {
		t.Fatalf("Local WS SendAudio failed: %v", err)
	}
	select {
	case c := <-wsGot:
		if c.Text != "WebSocket sherpa-onnx CAM++ active" || c.SpeakerHint != "spk-1" || len(c.Embedding) != 192 || c.ComputeTier != "phone_companion" {
			t.Fatalf("unexpected local ws caption: %+v", c)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for local WS caption")
	}

	// 3) Mock UNIX domain socket NDJSON worker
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
		_, _ = bufio.NewReader(conn).ReadBytes('\n')
		resp, _ := json.Marshal(map[string]any{
			"text":       "Unix socket sherpa-onnx ok",
			"lang":       "en",
			"speaker_id": "spk-2",
			"is_final":   true,
			"embedding":  vec192,
		})
		_, _ = conn.Write(append(resp, '\n'))
	}()

	unixProv := NewLocalProvider(LocalASRConfig{EndpointURL: "unix://" + sockPath})
	unixGot := make(chan RawCaption, 1)
	if err := unixProv.Start(ctx, func(c RawCaption) { unixGot <- c }, nil); err != nil {
		t.Fatalf("Local UNIX Start failed: %v", err)
	}
	defer unixProv.Close()

	if err := unixProv.SendAudio(ctx, AudioChunk{PCM: makeTestTonePCM16(300, 0.5, 0.5, 16000), SampleRateHz: 16000}); err != nil {
		t.Fatalf("Local UNIX SendAudio failed: %v", err)
	}
	select {
	case c := <-unixGot:
		if c.Text != "Unix socket sherpa-onnx ok" || c.SpeakerHint != "spk-2" || len(c.Embedding) != 192 {
			t.Fatalf("unexpected unix caption: %+v", c)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timed out waiting for local UNIX caption")
	}
}
