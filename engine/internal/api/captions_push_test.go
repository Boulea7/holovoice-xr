package api

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/auth"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/gorilla/websocket"
)

const captionPushTestToken = "unit-test-caption-push-token"

func newCaptionPushServer(t *testing.T) *Server {
	t.Helper()
	srv := NewServer(Options{
		DBPath:     "none",
		AuthMode:   auth.ModeStrict,
		AuthToken:  captionPushTestToken,
		Embedder:   stubEmbedder{vec: unit192(0)},
		Translator: stubTranslator{},
	})
	t.Cleanup(func() { _ = srv.Close() })
	return srv
}

func captionAuthHeader() http.Header {
	return http.Header{"Authorization": []string{"Bearer " + captionPushTestToken}}
}

func postCaption(t *testing.T, ts *httptest.Server, body string, withAuth bool) (int, map[string]any) {
	t.Helper()
	req, err := http.NewRequest(http.MethodPost, ts.URL+"/api/v1/captions", strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Content-Type", "application/json")
	if withAuth {
		req.Header.Set("Authorization", "Bearer "+captionPushTestToken)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("POST captions: %v", err)
	}
	defer resp.Body.Close()
	var payload map[string]any
	_ = json.NewDecoder(resp.Body).Decode(&payload)
	return resp.StatusCode, payload
}

func waitSSELine(t *testing.T, lines <-chan string, match func(string) bool, timeout time.Duration) string {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		select {
		case line, ok := <-lines:
			if !ok {
				t.Fatal("SSE line channel closed before matching line")
			}
			if match(line) {
				return line
			}
		case <-time.After(10 * time.Millisecond):
		}
	}
	t.Fatal("timed out waiting for expected SSE line")
	return ""
}

func readWSUntilCaption(t *testing.T, conn *websocket.Conn, marker string, timeout time.Duration) *hub.CaptionSegment {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		_ = conn.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
		var ev hub.Event
		if err := conn.ReadJSON(&ev); err != nil {
			var netErr net.Error
			if errors.As(err, &netErr) && netErr.Timeout() {
				continue
			}
			t.Fatalf("read WS event: %v", err)
		}
		if ev.Segment != nil && strings.Contains(ev.Segment.Text, marker) {
			return ev.Segment
		}
	}
	t.Fatalf("did not receive WS caption containing %q", marker)
	return nil
}

// TestCaptionPushRouteFansOutToWSAndSSE is the T25 end-to-end contract: an
// authenticated POST injects a line that appears on both the WS and SSE subscriber
// streams, lands in the hub transcript/search, and creates a stable external speaker.
func TestCaptionPushRouteFansOutToWSAndSSE(t *testing.T) {
	srv := newCaptionPushServer(t)
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	// SSE subscriber with Bearer header; collect lines in a goroutine.
	sseReq, _ := http.NewRequestWithContext(context.Background(), http.MethodGet, ts.URL+"/api/v1/events", nil)
	sseReq.Header.Set("Authorization", "Bearer "+captionPushTestToken)
	sseResp, err := http.DefaultClient.Do(sseReq)
	if err != nil {
		t.Fatalf("SSE connect: %v", err)
	}
	defer sseResp.Body.Close()
	if sseResp.StatusCode != http.StatusOK {
		t.Fatalf("SSE status=%d", sseResp.StatusCode)
	}
	scanner := bufio.NewScanner(sseResp.Body)
	scanner.Buffer(make([]byte, 1<<20), 1<<20)
	sseLines := make(chan string, 512)
	go func() {
		for scanner.Scan() {
			sseLines <- scanner.Text()
		}
		close(sseLines)
	}()
	waitSSELine(t, sseLines, func(l string) bool { return strings.HasPrefix(l, "event: snapshot") }, 2*time.Second)

	// WS subscriber with Bearer header; consume the snapshot.
	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/ws/captions"
	wsConn, _, err := websocket.DefaultDialer.Dial(wsURL, captionAuthHeader())
	if err != nil {
		t.Fatalf("WS dial: %v", err)
	}
	defer wsConn.Close()
	_ = wsConn.SetReadDeadline(time.Now().Add(2 * time.Second))
	var snap hub.Event
	if err := wsConn.ReadJSON(&snap); err != nil || snap.Type != hub.EventSnapshot {
		t.Fatalf("expected WS snapshot, got %+v err=%v", snap, err)
	}

	marker := "T25注入句-Agent台词-7f3a"
	body := `{"text":"` + marker + `","translation":"injected translation","speaker_id":"agent","speaker_name":"Agent","lang":"zh","target_lang":"en"}`
	status, payload := postCaption(t, ts, body, true)
	if status != http.StatusOK {
		t.Fatalf("POST captions status=%d payload=%v", status, payload)
	}
	if payload["ok"] != true || payload["event"] != string(hub.EventCaptionFinal) {
		t.Fatalf("unexpected push response: %+v", payload)
	}
	segRaw, _ := json.Marshal(payload["segment"])
	var respSeg hub.CaptionSegment
	if err := json.Unmarshal(segRaw, &respSeg); err != nil {
		t.Fatal(err)
	}
	if respSeg.Text != marker || respSeg.SpeakerID != "agent" || respSeg.SpeakerName != "Agent" ||
		respSeg.ComputeTier != "external_push" || !respSeg.IsFinal {
		t.Fatalf("unexpected injected segment: %+v", respSeg)
	}

	// WS fanout carries the injected line as a standard caption.final event.
	wsSeg := readWSUntilCaption(t, wsConn, marker, 3*time.Second)
	if wsSeg.Translation != "injected translation" {
		t.Fatalf("injected translation not preserved on WS: %+v", wsSeg)
	}

	// SSE fanout carries the same line in a caption data frame.
	waitSSELine(t, sseLines, func(l string) bool {
		return strings.HasPrefix(l, "data:") && strings.Contains(l, marker)
	}, 3*time.Second)

	// The line is searchable through the transcript REST export.
	searchReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/api/v1/transcript?q="+url.QueryEscape(marker), nil)
	searchReq.Header.Set("Authorization", "Bearer "+captionPushTestToken)
	searchResp, err := http.DefaultClient.Do(searchReq)
	if err != nil {
		t.Fatal(err)
	}
	searchBody, _ := io.ReadAll(searchResp.Body)
	searchResp.Body.Close()
	if searchResp.StatusCode != http.StatusOK || !strings.Contains(string(searchBody), marker) {
		t.Fatalf("injected caption missing from transcript search: status=%d body=%s", searchResp.StatusCode, searchBody)
	}

	// A second push with the same speaker id reuses the speaker record.
	marker2 := "T25第二句-9c21"
	status2, _ := postCaption(t, ts, `{"text":"`+marker2+`","speaker_id":"agent"}`, true)
	if status2 != http.StatusOK {
		t.Fatalf("second push status=%d", status2)
	}
	speakers := srv.Hub().Registry().List()
	agentCount := 0
	for _, sp := range speakers {
		if sp.ID == "agent" {
			agentCount++
			if sp.Name != "Agent" {
				t.Fatalf("external speaker name not preserved: %q", sp.Name)
			}
		}
	}
	if agentCount != 1 {
		t.Fatalf("expected exactly one reused agent speaker, got %d in %+v", agentCount, speakers)
	}
	if got := srv.Hub().SegmentCount(); got != 2 {
		t.Fatalf("expected 2 hub segments, got %d", got)
	}
}

// TestCaptionPushAuthAndValidation covers the shared Bearer gate and input rules.
func TestCaptionPushAuthAndValidation(t *testing.T) {
	srv := newCaptionPushServer(t)
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	if status, _ := postCaption(t, ts, `{"text":"x"}`, false); status != http.StatusUnauthorized {
		t.Fatalf("missing token expected 401, got %d", status)
	}

	req, _ := http.NewRequest(http.MethodPost, ts.URL+"/api/v1/captions", strings.NewReader(`{"text":"x"}`))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer wrong-token")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("bad token expected 401, got %d", resp.StatusCode)
	}

	if status, _ := postCaption(t, ts, `{not-json`, true); status != http.StatusBadRequest {
		t.Fatalf("invalid JSON expected 400, got %d", status)
	}
	if status, _ := postCaption(t, ts, `{"text":"   "}`, true); status != http.StatusBadRequest {
		t.Fatalf("empty text expected 400, got %d", status)
	}
	tooLong := `{"text":"` + strings.Repeat("长", maxInjectedCaptionRunes+1) + `"}`
	if status, _ := postCaption(t, ts, tooLong, true); status != http.StatusBadRequest {
		t.Fatalf("oversized text expected 400, got %d", status)
	}

	getReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/api/v1/captions", nil)
	getReq.Header.Set("Authorization", "Bearer "+captionPushTestToken)
	getResp, err := http.DefaultClient.Do(getReq)
	if err != nil {
		t.Fatal(err)
	}
	getResp.Body.Close()
	if getResp.StatusCode != http.StatusMethodNotAllowed {
		t.Fatalf("GET expected 405, got %d", getResp.StatusCode)
	}
}

// TestCaptionPushWSControlFrame verifies the caption.push WS ingress frame uses the
// same injection core and fans the caption back out to the socket.
func TestCaptionPushWSControlFrame(t *testing.T) {
	srv := newCaptionPushServer(t)
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	wsURL := "ws" + strings.TrimPrefix(ts.URL, "http") + "/ws/captions?token=" + url.QueryEscape(captionPushTestToken)
	conn, _, err := websocket.DefaultDialer.Dial(wsURL, nil)
	if err != nil {
		t.Fatalf("WS dial: %v", err)
	}
	defer conn.Close()
	_ = conn.SetReadDeadline(time.Now().Add(2 * time.Second))
	var snap hub.Event
	if err := conn.ReadJSON(&snap); err != nil || snap.Type != hub.EventSnapshot {
		t.Fatalf("expected snapshot, got %+v err=%v", snap, err)
	}

	marker := "ws-caption-push-55ee"
	frame := `{"type":"caption.push","text":"` + marker + `","speaker_id":"ws-agent","speaker_name":"WS Agent","lang":"en"}`
	if err := conn.WriteMessage(websocket.TextMessage, []byte(frame)); err != nil {
		t.Fatalf("write caption.push: %v", err)
	}
	seg := readWSUntilCaption(t, conn, marker, 3*time.Second)
	if seg.SpeakerID != "ws-agent" || seg.SpeakerName != "WS Agent" {
		t.Fatalf("unexpected WS-pushed segment speaker: %+v", seg)
	}

	// Invalid push over WS returns a direct error event instead of killing the socket.
	if err := conn.WriteMessage(websocket.TextMessage, []byte(`{"type":"caption.push","text":""}`)); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(2 * time.Second)
	var sawError bool
	for time.Now().Before(deadline) && !sawError {
		_ = conn.SetReadDeadline(time.Now().Add(500 * time.Millisecond))
		var ev hub.Event
		if err := conn.ReadJSON(&ev); err != nil {
			var netErr net.Error
			if errors.As(err, &netErr) && netErr.Timeout() {
				continue
			}
			continue
		}
		if ev.Type == hub.EventError && strings.Contains(ev.Message, "text is required") {
			sawError = true
		}
	}
	if !sawError {
		t.Fatal("expected direct error event for empty caption.push")
	}
}

// TestCaptionPushPartialThenFinalRefinesOneSegment checks utterance_id upsert so a
// streaming external producer can push partial hypotheses and a final refinement.
func TestCaptionPushPartialThenFinalRefinesOneSegment(t *testing.T) {
	srv := newCaptionPushServer(t)
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	partial := `{"text":"partial line","utterance_id":"ext-utt-1","is_final":false,"speaker_id":"agent"}`
	if status, p := postCaption(t, ts, partial, true); status != http.StatusOK || p["event"] != string(hub.EventCaptionPartial) {
		t.Fatalf("partial push status=%d payload=%+v", status, p)
	}
	final := `{"text":"final refined line","utterance_id":"ext-utt-1","is_final":true,"speaker_id":"agent"}`
	if status, p := postCaption(t, ts, final, true); status != http.StatusOK || p["event"] != string(hub.EventCaptionFinal) {
		t.Fatalf("final push status=%d payload=%+v", status, p)
	}
	if got := srv.Hub().SegmentCount(); got != 1 {
		t.Fatalf("same utterance should refine one segment, got %d", got)
	}
	seg, ok := srv.Hub().GetSegmentByUtterance("ext-utt-1")
	if !ok || seg.Text != "final refined line" || !seg.IsFinal {
		t.Fatalf("refined segment wrong: %+v ok=%v", seg, ok)
	}
}
