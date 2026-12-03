package api

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"io"
	"math"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/auth"
	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/Boulea7/holovoice-xr/engine/internal/providers"
	"github.com/Boulea7/holovoice-xr/engine/internal/translate"
	"github.com/gorilla/websocket"
)

func TestLocalWorkerReadinessRequiresAudioTransport(t *testing.T) {
	metadata := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{"ok": true, "backend": "sherpa"})
	}))
	defer metadata.Close()
	for _, tc := range []struct {
		name  string
		audio bool
	}{{"HTTP only", false}, {"HTTP and audio", true}} {
		t.Run(tc.name, func(t *testing.T) {
			audio := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if !tc.audio {
					http.Error(w, "offline", http.StatusServiceUnavailable)
					return
				}
				upgrader := websocket.Upgrader{}
				conn, err := upgrader.Upgrade(w, r, nil)
				if err == nil {
					defer conn.Close()
					_, _, _ = conn.ReadMessage()
				}
			}))
			defer audio.Close()
			s := NewServer(Options{
				LocalASRURL:     "ws" + strings.TrimPrefix(audio.URL, "http") + "/ws/asr",
				LocalASRHTTPURL: metadata.URL,
				DBPath:          "none",
			})
			if err := s.Start(context.Background()); err != nil {
				t.Fatal(err)
			}
			defer s.Close()
			response := httptest.NewRecorder()
			s.Handler().ServeHTTP(response, httptest.NewRequest(http.MethodGet, "/api/v1/health", nil))
			var health struct {
				LocalWorker providers.LocalWorkerStatus `json:"local_worker"`
				Ready       map[string]bool             `json:"providers_ready"`
			}
			if err := json.Unmarshal(response.Body.Bytes(), &health); err != nil {
				t.Fatal(err)
			}
			if health.LocalWorker.Backend != "sherpa" || health.LocalWorker.Connected != tc.audio || health.Ready["local"] != tc.audio {
				t.Fatalf("unexpected worker readiness: %+v", health)
			}
		})
	}
}

func makeTonePCM16(freqHz, durSec, amp float64, sr int) []byte {
	n := int(float64(sr) * durSec)
	out := make([]byte, n*2)
	for i := 0; i < n; i++ {
		s := int16(amp * 32767.0 * math.Sin(2.0*math.Pi*freqHz*float64(i)/float64(sr)))
		binary.LittleEndian.PutUint16(out[i*2:i*2+2], uint16(s))
	}
	return out
}

func unit192(axis int) []float32 {
	v := make([]float32, diarize.CAMPlusPlusEmbeddingDim)
	v[axis%diarize.CAMPlusPlusEmbeddingDim] = 1.0
	return v
}

type fakeProvider struct {
	mu       sync.Mutex
	emit     providers.EmitFunc
	received []providers.AudioChunk
}

func (f *fakeProvider) Name() string { return "local" }
func (f *fakeProvider) Ready() bool  { return true }
func (f *fakeProvider) Start(_ context.Context, emit providers.EmitFunc, onStatus providers.StatusFunc) error {
	f.mu.Lock()
	f.emit = emit
	f.mu.Unlock()
	if onStatus != nil {
		onStatus("streaming", "fake local provider ready")
	}
	return nil
}
func (f *fakeProvider) SendAudio(_ context.Context, chunk providers.AudioChunk) error {
	f.mu.Lock()
	f.received = append(f.received, chunk)
	emit := f.emit
	f.mu.Unlock()
	if emit != nil && chunk.SourceRole == diarize.SourceRoleInterlocutorMic {
		emit(providers.RawCaption{
			UtteranceID: "utt-phone-1",
			Text:        "你好，我是通过手机伴侣麦说话的。",
			Lang:        "zh",
			IsFinal:     true,
			Confidence:  0.95,
			StartMs:     time.Now().UnixMilli(),
			EndMs:       time.Now().UnixMilli() + 1200,
			DurationMs:  1200,
			SourceRole:  chunk.SourceRole,
			ChannelHint: chunk.ChannelHint,
			SpeakerHint: chunk.SpeakerHint,
			SpeakerName: chunk.SpeakerName,
			Embedding:   unit192(4),
		})
	}
	return nil
}
func (f *fakeProvider) UpdateConfig(hub.RuntimeConfig) error { return nil }
func (f *fakeProvider) Close() error                         { return nil }

type stubTranslator struct{}

func (stubTranslator) Name() string { return "stub-local" }
func (stubTranslator) Ready() bool  { return true }
func (stubTranslator) Translate(_ context.Context, req translate.Request) (translate.Result, error) {
	return translate.Result{
		Translation: "Translated(" + req.TargetLang + "): " + req.Text,
		Provider:    "stub-local",
	}, nil
}

type stubEmbedder struct {
	vec []float32
}

func (e stubEmbedder) ExtractEmbedding(_ context.Context, _ []byte, _ int) ([]float32, error) {
	return e.vec, nil
}

func TestServerNoDemoDefaultsUnifiedEnrollSQLiteAndTranslator(t *testing.T) {
	t.Setenv("OPENAI_API_KEY", "unit-test-placeholder-never-echoed")
	t.Setenv("DOUBAO_API_KEY", "unit-test-doubao-never-echoed")
	t.Setenv("DEEPGRAM_API_KEY", "unit-test-deepgram-never-echoed")

	dbPath := filepath.Join(t.TempDir(), "holovoice.db")
	fp := &fakeProvider{}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	srv := NewServer(Options{
		InitialConfig: hub.RuntimeConfig{
			Provider:   "local",
			TargetLang: "en",
			Bilingual:  true,
		},
		DBPath:     dbPath,
		AuthMode:   auth.ModeLAN,
		Embedder:   stubEmbedder{vec: unit192(0)},
		Translator: stubTranslator{},
		Factory: func(name string, _ hub.RuntimeConfig) (providers.Provider, error) {
			if name == "demo" {
				return nil, http.ErrNotSupported
			}
			return fp, nil
		},
	})
	if err := srv.Start(ctx); err != nil {
		t.Fatalf("Server.Start failed: %v", err)
	}
	defer srv.Close()

	// Must start with ZERO demo speakers (no Alice/Kenji/Mina!).
	if list := srv.Hub().Registry().List(); len(list) != 0 {
		t.Fatalf("expected 0 speakers on fresh startup, got %+v", list)
	}

	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	// 1) GET /api/v1/health defaults to local, never leaks secrets, reports readiness + translator + auth + mdns.
	resp, err := http.Get(ts.URL + "/api/v1/health")
	if err != nil {
		t.Fatalf("GET health failed: %v", err)
	}
	rawHealth, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	for _, secret := range []string{"unit-test-placeholder", "unit-test-doubao", "unit-test-deepgram", srv.Auth().Token()} {
		if strings.Contains(string(rawHealth), secret) {
			t.Fatalf("secret leaked in health response: %s", string(rawHealth))
		}
	}
	var health map[string]any
	_ = json.Unmarshal(rawHealth, &health)
	if health["ok"] != true || health["provider"] != "local" {
		t.Fatalf("unexpected health response: %+v", health)
	}
	if _, hasDemo := health["providers_ready"].(map[string]any)["demo"]; hasDemo {
		t.Fatalf("demo provider must not appear in providers_ready: %+v", health["providers_ready"])
	}

	// 2) Reject empty/silent enrollment (no fake basis vectors).
	resp, err = http.Post(ts.URL+"/api/v1/speakers/enroll", "application/json", strings.NewReader(`{"speaker_id":"me","name":"Me"}`))
	if err != nil || resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for empty enrollment, got status=%d err=%v", resp.StatusCode, err)
	}
	resp.Body.Close()

	// 3) Real non-silent PCM enrollment forwards to 192-dim CAM++ embedder and persists to SQLite.
	realPCM := makeTonePCM16(210, 0.8, 0.5, 16000)
	enrollBody := `{"speaker_id":"me","name":"Me","role":"self","pcm_b64":"` +
		base64.StdEncoding.EncodeToString(realPCM) + `","sample_rate_hz":16000}`
	resp, err = http.Post(ts.URL+"/api/v1/speakers/enroll", "application/json", strings.NewReader(enrollBody))
	if err != nil || resp.StatusCode != http.StatusOK {
		t.Fatalf("real PCM enroll failed: status=%d err=%v", resp.StatusCode, err)
	}
	resp.Body.Close()

	// 4) Phone Companion WS (/ws/companion) ingests interlocutor_mic audio, never routes to "me", and triggers decoupled Translator!
	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/ws/companion?speaker_name=ZhangSan"
	wsConn, _, err := websocket.DefaultDialer.Dial(wsURL, nil)
	if err != nil {
		t.Fatalf("WS companion dial failed: %v", err)
	}
	defer wsConn.Close()

	var snap hub.Event
	if err := wsConn.ReadJSON(&snap); err != nil || snap.Type != hub.EventSnapshot {
		t.Fatalf("expected snapshot on companion WS, got %+v err=%v", snap, err)
	}
	_ = wsConn.WriteMessage(websocket.BinaryMessage, makeTonePCM16(520, 0.2, 0.4, 16000))

	var translatedSeg *hub.CaptionSegment
	_ = wsConn.SetReadDeadline(time.Now().Add(3 * time.Second))
	for translatedSeg == nil {
		var ev hub.Event
		if err := wsConn.ReadJSON(&ev); err != nil {
			t.Fatalf("waiting for translated companion caption failed: %v", err)
		}
		if ev.Type == hub.EventCaptionFinal && ev.Segment != nil && ev.Segment.Translation != "" {
			translatedSeg = ev.Segment
		}
	}
	if translatedSeg.IsSelf || translatedSeg.SourceRole != diarize.SourceRoleInterlocutorMic || translatedSeg.ComputeTier != "phone_companion" {
		t.Fatalf("unexpected companion segment: %+v", translatedSeg)
	}
	if !strings.HasPrefix(translatedSeg.Translation, "Translated(en):") {
		t.Fatalf("expected decoupled translator output, got %q", translatedSeg.Translation)
	}

	// 5) Verify GET /companion serves zero-install mobile HTML5 companion page.
	compResp, err := http.Get(ts.URL + "/companion")
	if err != nil || compResp.StatusCode != http.StatusOK {
		t.Fatalf("GET /companion failed: err=%v", err)
	}
	compHTML, _ := io.ReadAll(compResp.Body)
	compResp.Body.Close()
	if !strings.Contains(string(compHTML), "interlocutor_mic") || !strings.Contains(string(compHTML), "/ws/companion") {
		t.Fatal("/companion HTML missing companion WS wiring")
	}

	// 6) Verify SQLite persistence across server restart!
	_ = srv.Close()
	srv2 := NewServer(Options{
		DBPath:     dbPath,
		AuthMode:   auth.ModeLAN,
		Embedder:   stubEmbedder{vec: unit192(0)},
		Translator: stubTranslator{},
		Factory:    func(string, hub.RuntimeConfig) (providers.Provider, error) { return &fakeProvider{}, nil },
	})
	defer srv2.Close()
	if len(srv2.Hub().Registry().List()) < 2 {
		t.Fatalf("expected persisted speakers reloaded from SQLite, got %+v", srv2.Hub().Registry().List())
	}
	if srv2.Hub().SegmentCount() < 1 {
		t.Fatalf("expected persisted transcript segments reloaded from SQLite, got %d", srv2.Hub().SegmentCount())
	}
}

func TestStrictBearerPairingAuthAndSSEFanout(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	fp := &fakeProvider{}
	srv := NewServer(Options{
		DBPath:     ":memory:",
		AuthMode:   auth.ModeStrict,
		Embedder:   stubEmbedder{vec: unit192(1)},
		Translator: stubTranslator{},
		Factory:    func(string, hub.RuntimeConfig) (providers.Provider, error) { return fp, nil },
	})
	if err := srv.Start(ctx); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	defer srv.Close()

	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	// Unauthenticated request to /api/v1/speakers must return 401 in strict mode.
	resp, err := http.Get(ts.URL + "/api/v1/speakers")
	if err != nil || resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 without Bearer token, got status=%d err=%v", resp.StatusCode, err)
	}
	resp.Body.Close()

	// Start pairing from loopback -> claim 6-digit code -> receive Bearer token.
	pResp, err := http.Post(ts.URL+"/api/v1/pair/start", "application/json", bytes.NewReader(nil))
	if err != nil || pResp.StatusCode != http.StatusOK {
		t.Fatalf("pair start failed: status=%d err=%v", pResp.StatusCode, err)
	}
	var started struct {
		Code string `json:"code"`
	}
	_ = json.NewDecoder(pResp.Body).Decode(&started)
	pResp.Body.Close()
	if len(started.Code) != 6 {
		t.Fatalf("expected 6-digit pairing code, got %q", started.Code)
	}

	cResp, err := http.Post(ts.URL+"/api/v1/pair/claim", "application/json", strings.NewReader(`{"code":"`+started.Code+`"}`))
	if err != nil || cResp.StatusCode != http.StatusOK {
		t.Fatalf("pair claim failed: status=%d err=%v", cResp.StatusCode, err)
	}
	var claimed struct {
		BearerToken string `json:"bearer_token"`
	}
	_ = json.NewDecoder(cResp.Body).Decode(&claimed)
	cResp.Body.Close()
	if claimed.BearerToken == "" {
		t.Fatal("expected non-empty bearer_token from claim")
	}

	// Authenticated SSE stream works with Bearer header.
	sseCtx, sseCancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer sseCancel()
	sseReq, _ := http.NewRequestWithContext(sseCtx, http.MethodGet, ts.URL+"/api/v1/events", nil)
	sseReq.Header.Set("Authorization", "Bearer "+claimed.BearerToken)
	sseResp, err := http.DefaultClient.Do(sseReq)
	if err != nil || sseResp.StatusCode != http.StatusOK {
		t.Fatalf("authenticated SSE failed: status=%d err=%v", sseResp.StatusCode, err)
	}
	defer sseResp.Body.Close()
	scanner := bufio.NewScanner(sseResp.Body)
	var sawSnapshot bool
	for scanner.Scan() {
		if strings.HasPrefix(scanner.Text(), "event: snapshot") {
			sawSnapshot = true
			break
		}
	}
	if !sawSnapshot {
		t.Fatal("expected snapshot SSE event")
	}
}
