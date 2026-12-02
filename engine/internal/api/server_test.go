package api

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/Boulea7/holovoice-xr/engine/internal/sim"
	"github.com/gorilla/websocket"
)

func TestServerHealthZeroSecretsSpeakersAndExports(t *testing.T) {
	// Set synthetic non-secret placeholder env vars and verify health NEVER echoes their values.
	t.Setenv("OPENAI_API_KEY", "unit-test-placeholder-never-echoed")
	t.Setenv("DOUBAO_API_KEY", "unit-test-doubao-never-echoed")

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	srv := NewServer(Options{
		InitialConfig: hub.RuntimeConfig{
			Provider:     "demo",
			TargetLang:   "en",
			Bilingual:    true,
			VADMode:      "semantic_vad",
			SampleRateHz: 16000,
		},
		DemoConfig: sim.Config{
			PartialInterval: 5 * time.Millisecond,
			TurnInterval:    10 * time.Millisecond,
			Loop:            false,
			MaxTurns:        2,
			Bilingual:       true,
			TargetLang:      "en",
		},
	})
	if err := srv.Start(ctx); err != nil {
		t.Fatalf("Server.Start failed: %v", err)
	}
	defer srv.Close()

	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	// Wait briefly for 2 demo turns to populate transcript.
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if srv.Hub().SegmentCount() >= 2 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}

	// 1) GET /api/v1/health
	resp, err := http.Get(ts.URL + "/api/v1/health")
	if err != nil {
		t.Fatalf("GET health failed: %v", err)
	}
	rawHealth, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if strings.Contains(string(rawHealth), "unit-test-placeholder") || strings.Contains(string(rawHealth), "unit-test-doubao") {
		t.Fatalf("secret leaked in health response: %s", string(rawHealth))
	}
	var health map[string]any
	_ = json.Unmarshal(rawHealth, &health)
	if health["ok"] != true || health["provider"] != "demo" {
		t.Fatalf("unexpected health response: %+v", health)
	}
	if _, ok := health["providers_ready"]; !ok {
		t.Fatal("expected providers_ready in health")
	}
	if _, ok := health["providers_available"]; !ok {
		t.Fatal("expected providers_available in health")
	}

	// 2) POST /api/v1/speakers/enroll
	enrollBody := `{"speaker_id":"me","name":"Alex (Me)","role":"self","duration_ms":3000,"pcm_b64":"` +
		base64.StdEncoding.EncodeToString(make([]byte, 3200)) + `","sample_rate_hz":16000}`
	resp, err = http.Post(ts.URL+"/api/v1/speakers/enroll", "application/json", strings.NewReader(enrollBody))
	if err != nil || resp.StatusCode != http.StatusOK {
		t.Fatalf("enroll failed: status=%d err=%v", resp.StatusCode, err)
	}
	resp.Body.Close()

	// 3) POST /api/v1/speakers/alice/anchor
	anchorBody := `{"azimuth_deg":-30,"elevation_deg":4,"distance_m":1.65,"pinned":true}`
	resp, err = http.Post(ts.URL+"/api/v1/speakers/alice/anchor", "application/json", strings.NewReader(anchorBody))
	if err != nil || resp.StatusCode != http.StatusOK {
		t.Fatalf("anchor failed: status=%d err=%v", resp.StatusCode, err)
	}
	resp.Body.Close()

	// 4) PATCH /api/v1/speakers/alice (rename)
	req, _ := http.NewRequest(http.MethodPatch, ts.URL+"/api/v1/speakers/alice", strings.NewReader(`{"name":"Alice Lin"}`))
	req.Header.Set("Content-Type", "application/json")
	resp, err = http.DefaultClient.Do(req)
	if err != nil || resp.StatusCode != http.StatusOK {
		t.Fatalf("rename failed: err=%v", err)
	}
	resp.Body.Close()

	// 5) PATCH /api/v1/speakers/mina (merge_into kenji)
	req, _ = http.NewRequest(http.MethodPatch, ts.URL+"/api/v1/speakers/mina", strings.NewReader(`{"merge_into":"kenji"}`))
	req.Header.Set("Content-Type", "application/json")
	resp, err = http.DefaultClient.Do(req)
	if err != nil || resp.StatusCode != http.StatusOK {
		t.Fatalf("merge failed: err=%v", err)
	}
	resp.Body.Close()

	// 6) Verify transcript exports (JSON, SRT, VTT, Markdown) reflect renamed Alice Lin.
	for _, tc := range []struct {
		format string
		expect string
	}{
		{"json", "Alice Lin"},
		{"srt", "Alice Lin:"},
		{"vtt", "WEBVTT"},
		{"md", "# HoloVoice XR Session Transcript"},
	} {
		r, err := http.Get(ts.URL + "/api/v1/transcript?format=" + tc.format)
		if err != nil {
			t.Fatalf("transcript %s failed: %v", tc.format, err)
		}
		b, _ := io.ReadAll(r.Body)
		r.Body.Close()
		if !strings.Contains(string(b), tc.expect) {
			t.Fatalf("transcript format=%s missing %q in:\n%s", tc.format, tc.expect, string(b))
		}
	}

	// 7) PATCH /api/v1/config with invalid provider fails safely without crashing demo.
	req, _ = http.NewRequest(http.MethodPatch, ts.URL+"/api/v1/config", strings.NewReader(`{"provider":"nonexistent"}`))
	req.Header.Set("Content-Type", "application/json")
	resp, err = http.DefaultClient.Do(req)
	if err != nil || resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 on invalid provider, got status=%d err=%v", resp.StatusCode, err)
	}
	resp.Body.Close()
}

func TestWebSocketAndSSEConcurrentFanout(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	srv := NewServer(Options{
		InitialConfig: hub.RuntimeConfig{
			Provider:     "demo",
			TargetLang:   "en",
			Bilingual:    true,
			SampleRateHz: 16000,
		},
		DemoConfig: sim.Config{
			PartialInterval: 15 * time.Millisecond,
			TurnInterval:    30 * time.Millisecond,
			Loop:            true,
			Bilingual:       true,
			TargetLang:      "en",
		},
	})
	if err := srv.Start(ctx); err != nil {
		t.Fatalf("Server.Start failed: %v", err)
	}
	defer srv.Close()

	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	// 1) Connect SSE subscriber (/api/v1/events)
	sseCtx, sseCancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer sseCancel()
	sseReq, _ := http.NewRequestWithContext(sseCtx, http.MethodGet, ts.URL+"/api/v1/events", nil)
	sseResp, err := http.DefaultClient.Do(sseReq)
	if err != nil {
		t.Fatalf("SSE connect failed: %v", err)
	}
	defer sseResp.Body.Close()

	sseEvents := make(chan string, 16)
	go func() {
		scanner := bufio.NewScanner(sseResp.Body)
		for scanner.Scan() {
			line := scanner.Text()
			if strings.HasPrefix(line, "event: ") {
				sseEvents <- strings.TrimPrefix(line, "event: ")
			}
		}
	}()

	// 2) Connect WebSocket client (/ws/captions)
	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/ws/captions"
	wsConn, _, err := websocket.DefaultDialer.Dial(wsURL, nil)
	if err != nil {
		t.Fatalf("WS dial failed: %v", err)
	}
	defer wsConn.Close()

	// Expect immediate snapshot event on WS.
	var snap hub.Event
	if err := wsConn.ReadJSON(&snap); err != nil {
		t.Fatalf("WS read snapshot failed: %v", err)
	}
	if snap.Type != hub.EventSnapshot || len(snap.Speakers) < 4 {
		t.Fatalf("expected snapshot with 4 demo speakers, got %+v", snap)
	}

	// Send binary PCM16 chunk, JSON audio.chunk, speaker.anchor, and ping.
	_ = wsConn.WriteMessage(websocket.BinaryMessage, make([]byte, 640))
	_ = wsConn.WriteJSON(map[string]any{
		"type":           "audio.chunk",
		"pcm_b64":        base64.StdEncoding.EncodeToString(make([]byte, 640)),
		"sample_rate_hz": 16000,
	})
	_ = wsConn.WriteJSON(map[string]any{
		"type":          "speaker.anchor",
		"speaker_id":    "kenji",
		"azimuth_deg":   35,
		"elevation_deg": 2,
		"distance_m":    1.9,
		"pinned":        true,
	})
	_ = wsConn.WriteJSON(map[string]any{"type": "ping"})

	var sawPong, sawSpeakerUpdate, sawPartial, sawFinal bool
	_ = wsConn.SetReadDeadline(time.Now().Add(3 * time.Second))
	for !(sawPong && sawSpeakerUpdate && sawPartial && sawFinal) {
		var ev hub.Event
		if err := wsConn.ReadJSON(&ev); err != nil {
			t.Fatalf("WS read loop ended early (pong=%v spk=%v partial=%v final=%v): %v",
				sawPong, sawSpeakerUpdate, sawPartial, sawFinal, err)
		}
		switch ev.Type {
		case hub.EventPong:
			sawPong = true
		case hub.EventSpeakerUpdated:
			if ev.Speaker != nil && ev.Speaker.ID == "kenji" && ev.Speaker.Anchor.Pinned {
				sawSpeakerUpdate = true
			}
		case hub.EventCaptionPartial:
			sawPartial = true
		case hub.EventCaptionFinal:
			sawFinal = true
		}
	}

	// Verify SSE simultaneously received snapshot + live caption.final fanout.
	var sseSnapshot, sseFinal bool
	timeout := time.After(2 * time.Second)
	for !(sseSnapshot && sseFinal) {
		select {
		case name := <-sseEvents:
			if name == string(hub.EventSnapshot) {
				sseSnapshot = true
			}
			if name == string(hub.EventCaptionFinal) {
				sseFinal = true
			}
		case <-timeout:
			t.Fatalf("SSE fanout incomplete: snapshot=%v final=%v", sseSnapshot, sseFinal)
		}
	}

	// Ensure CORS headers present on preflight OPTIONS.
	optReq, _ := http.NewRequest(http.MethodOptions, ts.URL+"/api/v1/health", bytes.NewReader(nil))
	optResp, err := http.DefaultClient.Do(optReq)
	if err != nil {
		t.Fatalf("OPTIONS failed: %v", err)
	}
	optResp.Body.Close()
	if optResp.Header.Get("Access-Control-Allow-Origin") != "*" {
		t.Fatal("expected wildcard CORS header on OPTIONS")
	}

	// Quick check speaker anchor persisted in registry.
	kenji, ok := srv.Hub().Registry().Get("kenji")
	if !ok || !kenji.Anchor.Pinned || kenji.Anchor.AzimuthDeg != 35 || kenji.Role != diarize.RoleInterlocutor {
		t.Fatalf("expected pinned kenji anchor, got %+v", kenji)
	}
}
