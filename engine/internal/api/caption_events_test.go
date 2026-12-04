package api

import (
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/gorilla/websocket"
)

func equalStringSlices(got, want []string) bool {
	if len(got) != len(want) {
		return false
	}
	for i := range got {
		if got[i] != want[i] {
			return false
		}
	}
	return true
}

// TestCaptionEventsPassthroughHTTPAndWS (contract C-T24 / A-T17): event ids
// carried by an injected caption are normalized to the stable vocabulary and fan
// out over the standard WS caption frame so the Android event chips render them.
// The same injection core backs the WS "caption.push" control frame.
func TestCaptionEventsPassthroughHTTPAndWS(t *testing.T) {
	srv := newCaptionPushServer(t)
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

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

	marker := "C-T24事件透传句-51d2"
	body := `{"text":"` + marker + `","events":["laughter","<|Applause|>","bgm","aed","event_unk","music","bogus"]}`
	status, payload := postCaption(t, ts, body, true)
	if status != 200 {
		t.Fatalf("POST captions status=%d payload=%v", status, payload)
	}
	segRaw, _ := json.Marshal(payload["segment"])
	var respSeg hub.CaptionSegment
	if err := json.Unmarshal(segRaw, &respSeg); err != nil {
		t.Fatal(err)
	}
	wantEvents := []string{"laughter", "applause", "music", "audio_event", "other"}
	if !equalStringSlices(respSeg.Events, wantEvents) {
		t.Fatalf("HTTP response events = %#v, want %#v", respSeg.Events, wantEvents)
	}

	wsSeg := readWSUntilCaption(t, wsConn, marker, 3*time.Second)
	if !equalStringSlices(wsSeg.Events, wantEvents) {
		t.Fatalf("WS fanout events = %#v, want %#v", wsSeg.Events, wantEvents)
	}

	// WS caption.push frame carries events through the same injection core.
	marker2 := "C-T24-WS推送句-88a0"
	pushFrame := `{"type":"caption.push","text":"` + marker2 + `","events":["cough","cry","cough"]}`
	if err := wsConn.WriteMessage(websocket.TextMessage, []byte(pushFrame)); err != nil {
		t.Fatalf("write caption.push: %v", err)
	}
	wsSeg2 := readWSUntilCaption(t, wsConn, marker2, 3*time.Second)
	if want := []string{"cough", "cry"}; !equalStringSlices(wsSeg2.Events, want) {
		t.Fatalf("WS caption.push events = %#v, want %#v", wsSeg2.Events, want)
	}
}
