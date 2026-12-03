package auth

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

type memMeta struct {
	vals map[string]string
}

func (m *memMeta) GetMeta(key string) (string, bool, error) {
	v, ok := m.vals[key]
	return v, ok, nil
}

func (m *memMeta) SetMeta(key, value string) error {
	if m.vals == nil {
		m.vals = make(map[string]string)
	}
	m.vals[key] = value
	return nil
}

func TestPairingAuthLANLoopbackAndClaimFlow(t *testing.T) {
	st := &memMeta{}
	mgr, err := NewManager(Options{Mode: ModeLAN, Store: st})
	if err != nil {
		t.Fatalf("NewManager failed: %v", err)
	}
	tok := mgr.Token()
	if tok == "" {
		t.Fatal("expected generated bearer token")
	}

	// Token persists across restart via MetaStore.
	mgr2, err := NewManager(Options{Mode: ModeLAN, Store: st})
	if err != nil || mgr2.Token() != tok {
		t.Fatalf("expected persisted token across restart, got %q vs %q err=%v", mgr2.Token(), tok, err)
	}

	// Loopback allowed without token in ModeLAN.
	loopReq := httptest.NewRequest(http.MethodGet, "/api/v1/speakers", nil)
	loopReq.RemoteAddr = "127.0.0.1:54321"
	if !mgr.AuthorizeRequest(loopReq) {
		t.Fatal("expected loopback request authorized in ModeLAN")
	}

	// Non-loopback LAN request rejected without Bearer token.
	lanReq := httptest.NewRequest(http.MethodGet, "/api/v1/speakers", nil)
	lanReq.RemoteAddr = "198.51.100.12:54321"
	if mgr.AuthorizeRequest(lanReq) {
		t.Fatal("expected LAN request without token to be rejected")
	}

	// Wrong token rejected even on loopback.
	badLoop := httptest.NewRequest(http.MethodGet, "/api/v1/speakers", nil)
	badLoop.RemoteAddr = "127.0.0.1:54321"
	badLoop.Header.Set("Authorization", "Bearer wrong-token")
	if mgr.AuthorizeRequest(badLoop) {
		t.Fatal("expected invalid explicit Bearer token to be rejected")
	}

	// Pairing challenge claim returns token once and burns code.
	chal, err := mgr.StartPairing(2 * time.Minute)
	if err != nil || len(chal.Code) != 6 {
		t.Fatalf("unexpected pairing challenge: %+v err=%v", chal, err)
	}
	claimed, err := mgr.ClaimPairing(chal.Code)
	if err != nil || claimed != tok {
		t.Fatalf("ClaimPairing failed: claimed=%q err=%v", claimed, err)
	}
	if _, err := mgr.ClaimPairing(chal.Code); err == nil {
		t.Fatal("expected single-use pairing code to fail on replay")
	}

	// LAN request with valid Bearer header or WS ?token= passes.
	lanReq.Header.Set("Authorization", "Bearer "+claimed)
	if !mgr.AuthorizeRequest(lanReq) {
		t.Fatal("expected LAN request with valid Bearer token to succeed")
	}
	wsReq := httptest.NewRequest(http.MethodGet, "/ws/captions?token="+claimed, nil)
	wsReq.RemoteAddr = "198.51.100.12:54321"
	if !mgr.AuthorizeRequest(wsReq) {
		t.Fatal("expected LAN WS request with ?token= to succeed")
	}

	// Strict mode rejects even loopback without token.
	strictMgr, err := NewManager(Options{Mode: ModeStrict, StaticToken: "strict-secret-test"})
	if err != nil {
		t.Fatalf("NewManager strict failed: %v", err)
	}
	if strictMgr.AuthorizeRequest(loopReq) {
		t.Fatal("expected ModeStrict to reject unauthenticated loopback request")
	}
}
