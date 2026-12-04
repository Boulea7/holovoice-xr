package api

import (
	"bufio"
	"bytes"
	"encoding/base64"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/auth"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/gorilla/websocket"
)

// fastWSTiming shortens every heartbeat deadline so the half-open/heartbeat tests
// run in well under a second instead of waiting for production-grade timeouts.
func fastWSTiming() wsTiming {
	return wsTiming{
		readTimeout:  400 * time.Millisecond,
		pingInterval: 90 * time.Millisecond,
		writeTimeout: 2 * time.Second,
	}
}

func newWSTimingServer(t *testing.T, timing wsTiming) *Server {
	t.Helper()
	srv := NewServer(Options{
		DBPath:   "none",
		AuthMode: auth.ModeOff,
	})
	srv.wsTiming = timing
	t.Cleanup(func() { _ = srv.Close() })
	return srv
}

func waitForSubscriberCount(t *testing.T, srv *Server, want int, timeout time.Duration) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if got := srv.Hub().SubscriberCount(); got == want {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatalf("hub subscriber count never reached %d (last=%d)", want, srv.Hub().SubscriberCount())
}

func wsURLFor(t *testing.T, ts *httptest.Server, path string) string {
	t.Helper()
	return "ws" + strings.TrimPrefix(ts.URL, "http") + path
}

// dialRawWebSocket performs a minimal RFC 6455 handshake over a raw TCP connection
// and returns the connection plus a buffered reader that may already hold frame bytes.
func dialRawWebSocket(t *testing.T, wsURL string) (net.Conn, *bufio.Reader) {
	t.Helper()
	u, err := url.Parse(wsURL)
	if err != nil {
		t.Fatalf("parse ws url: %v", err)
	}
	conn, err := net.Dial("tcp", u.Host)
	if err != nil {
		t.Fatalf("raw dial %s: %v", u.Host, err)
	}
	key := base64.StdEncoding.EncodeToString(bytes.Repeat([]byte{0x42}, 16))
	req := fmt.Sprintf(
		"GET %s HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"+
			"Sec-WebSocket-Key: %s\r\nSec-WebSocket-Version: 13\r\n\r\n",
		u.RequestURI(), u.Host, key,
	)
	if _, err := conn.Write([]byte(req)); err != nil {
		_ = conn.Close()
		t.Fatalf("write handshake: %v", err)
	}
	br := bufio.NewReader(conn)
	resp, err := http.ReadResponse(br, &http.Request{Method: http.MethodGet})
	if err != nil {
		_ = conn.Close()
		t.Fatalf("read handshake response: %v", err)
	}
	if resp.StatusCode != http.StatusSwitchingProtocols {
		_ = conn.Close()
		t.Fatalf("expected 101 Switching Protocols, got %d", resp.StatusCode)
	}
	return conn, br
}

// TestWebSocketReadDeadlineReapsSilentPeer simulates a half-open connection: the
// client completes the handshake but never sends a frame or answers server pings.
// The server read deadline must fire, tear down the session, and drop the hub subscription.
func TestWebSocketReadDeadlineReapsSilentPeer(t *testing.T) {
	srv := newWSTimingServer(t, fastWSTiming())
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	conn, br := dialRawWebSocket(t, wsURLFor(t, ts, "/ws/captions"))
	defer conn.Close()

	// Drain whatever frames the server sent (snapshot + pings) until the server closes.
	_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
	var readErr error
	for {
		if _, err := br.ReadByte(); err != nil {
			readErr = err
			break
		}
	}
	var netErr net.Error
	if errors.As(readErr, &netErr) && netErr.Timeout() {
		t.Fatalf("silent half-open peer was not reaped by the read deadline: %v", readErr)
	}
	if readErr == nil {
		t.Fatal("expected a read error after the server reaped the silent connection")
	}

	waitForSubscriberCount(t, srv, 0, 2*time.Second)
}

// TestWebSocketHeartbeatKeepsActiveClientAndCleansUp verifies server protocol pings
// are answered by a healthy client (refreshing the server deadline), the subscription
// stays registered while connected, and a normal close unregisters it.
func TestWebSocketHeartbeatKeepsActiveClientAndCleansUp(t *testing.T) {
	srv := newWSTimingServer(t, wsTiming{
		readTimeout:  2 * time.Second,
		pingInterval: 80 * time.Millisecond,
		writeTimeout: 2 * time.Second,
	})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	conn, _, err := websocket.DefaultDialer.Dial(wsURLFor(t, ts, "/ws/captions"), nil)
	if err != nil {
		t.Fatalf("dial ws: %v", err)
	}
	defer conn.Close()

	var serverPings atomic.Int32
	conn.SetPingHandler(func(appData string) error {
		serverPings.Add(1)
		return conn.WriteControl(websocket.PongMessage, []byte(appData), time.Now().Add(time.Second))
	})

	readerErr := make(chan error, 1)
	go func() {
		for {
			var ev hub.Event
			if err := conn.ReadJSON(&ev); err != nil {
				readerErr <- err
				return
			}
		}
	}()

	// Let several ping intervals elapse; the pong replies keep the server deadline alive.
	time.Sleep(900 * time.Millisecond)

	if got := serverPings.Load(); got < 2 {
		t.Fatalf("expected periodic server pings (>=2), got %d", got)
	}
	waitForSubscriberCount(t, srv, 1, time.Second)

	// Graceful client close must release the hub subscription.
	_ = conn.WriteMessage(websocket.CloseMessage, websocket.FormatCloseMessage(websocket.CloseNormalClosure, ""))
	_ = conn.Close()
	select {
	case <-readerErr:
	case <-time.After(2 * time.Second):
		t.Fatal("background reader did not exit after close")
	}
	waitForSubscriberCount(t, srv, 0, 2*time.Second)
}

// TestWebSocketApplicationPingPong ensures the JSON {"type":"ping"} control frame
// still receives the direct "pong" event after the heartbeat refactor.
func TestWebSocketApplicationPingPong(t *testing.T) {
	srv := newWSTimingServer(t, fastWSTiming())
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()

	conn, _, err := websocket.DefaultDialer.Dial(wsURLFor(t, ts, "/ws/captions"), nil)
	if err != nil {
		t.Fatalf("dial ws: %v", err)
	}
	defer conn.Close()

	readEvent := func() (hub.Event, error) {
		_ = conn.SetReadDeadline(time.Now().Add(2 * time.Second))
		var ev hub.Event
		err := conn.ReadJSON(&ev)
		return ev, err
	}

	snap, err := readEvent()
	if err != nil {
		t.Fatalf("read snapshot: %v", err)
	}
	if snap.Type != hub.EventSnapshot {
		t.Fatalf("expected snapshot first, got %q", snap.Type)
	}

	if err := conn.WriteMessage(websocket.TextMessage, []byte(`{"type":"ping"}`)); err != nil {
		t.Fatalf("write app ping: %v", err)
	}
	for {
		ev, err := readEvent()
		if err != nil {
			t.Fatalf("read pong: %v", err)
		}
		if ev.Type == hub.EventPong {
			return
		}
	}
}
