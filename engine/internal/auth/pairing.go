package auth

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"fmt"
	"math/big"
	"net"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"
)

const metaKeyBearerToken = "pairing_bearer_token"

// Mode controls where Bearer authentication is enforced.
type Mode string

const (
	// ModeLAN trusts loopback (127.0.0.1 / ::1, e.g. adb reverse) while enforcing Bearer auth for all LAN clients.
	ModeLAN Mode = "lan"
	// ModeStrict enforces Bearer auth on every connection including loopback.
	ModeStrict Mode = "strict"
	// ModeOff disables auth checks (local development/testing only).
	ModeOff Mode = "off"
)

// MetaStore is a minimal persistence interface satisfied by store.Store.
type MetaStore interface {
	GetMeta(key string) (string, bool, error)
	SetMeta(key, value string) error
}

// PairChallenge represents an active short-lived 6-digit pairing code.
type PairChallenge struct {
	Code        string `json:"code"`
	ExpiresAtMs int64  `json:"expires_at_ms"`
}

// Manager manages persistent Bearer pairing tokens and single-use 6-digit pairing challenges.
type Manager struct {
	mu           sync.Mutex
	mode         Mode
	token        string
	activeCode   string
	codeExpiry   time.Time
	store        MetaStore
}

// Options configures the auth Manager.
type Options struct {
	Mode        Mode
	StaticToken string // Optional explicit token (e.g. HOLOVOICE_AUTH_TOKEN or --auth-token)
	Store       MetaStore
}

// NewManager loads or generates a cryptographically random persistent Bearer token.
func NewManager(opts Options) (*Manager, error) {
	mode := opts.Mode
	if mode == "" {
		mode = ModeLAN
	}
	if mode != ModeLAN && mode != ModeStrict && mode != ModeOff {
		return nil, fmt.Errorf("invalid auth mode %q (expected lan, strict, or off)", mode)
	}

	tok := strings.TrimSpace(opts.StaticToken)
	if tok == "" {
		tok = strings.TrimSpace(os.Getenv("HOLOVOICE_AUTH_TOKEN"))
	}
	if tok == "" && opts.Store != nil {
		if persisted, ok, err := opts.Store.GetMeta(metaKeyBearerToken); err == nil && ok && strings.TrimSpace(persisted) != "" {
			tok = strings.TrimSpace(persisted)
		}
	}
	if tok == "" {
		generated, err := generateBearerToken()
		if err != nil {
			return nil, err
		}
		tok = generated
		if opts.Store != nil {
			_ = opts.Store.SetMeta(metaKeyBearerToken, tok)
		}
	}

	return &Manager{
		mode:  mode,
		token: tok,
		store: opts.Store,
	}, nil
}

// Mode returns the active authentication mode.
func (m *Manager) Mode() Mode {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.mode
}

// Token returns the daemon's Bearer token (strictly for trusted local CLI/loopback pairing handoff; never expose publicly).
func (m *Manager) Token() string {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.token
}

// StartPairing mints a single-use 6-digit numeric pairing code valid for ttl (default 5 minutes).
func (m *Manager) StartPairing(ttl time.Duration) (PairChallenge, error) {
	if ttl <= 0 {
		ttl = 5 * time.Minute
	}
	code, err := generateSixDigitCode()
	if err != nil {
		return PairChallenge{}, err
	}
	exp := time.Now().Add(ttl)

	m.mu.Lock()
	m.activeCode = code
	m.codeExpiry = exp
	m.mu.Unlock()

	return PairChallenge{
		Code:        code,
		ExpiresAtMs: exp.UnixMilli(),
	}, nil
}

// ClaimPairing verifies and consumes a single-use 6-digit pairing code, returning the Bearer token.
func (m *Manager) ClaimPairing(code string) (string, error) {
	code = strings.TrimSpace(code)
	if code == "" {
		return "", errors.New("pairing code is required")
	}

	m.mu.Lock()
	defer m.mu.Unlock()

	if m.activeCode == "" || time.Now().After(m.codeExpiry) {
		m.activeCode = ""
		return "", errors.New("no active pairing challenge (expired or not started)")
	}
	if subtle.ConstantTimeCompare([]byte(code), []byte(m.activeCode)) != 1 {
		return "", errors.New("invalid pairing code")
	}
	// Single-use code: burn immediately upon successful claim.
	m.activeCode = ""
	m.codeExpiry = time.Time{}
	return m.token, nil
}

// AuthorizeRequest validates whether an incoming HTTP or WebSocket request is permitted.
func (m *Manager) AuthorizeRequest(r *http.Request) bool {
	m.mu.Lock()
	mode := m.mode
	expected := m.token
	m.mu.Unlock()

	if mode == ModeOff {
		return true
	}

	provided := ExtractBearerToken(r)
	if provided != "" {
		return subtle.ConstantTimeCompare([]byte(provided), []byte(expected)) == 1
	}

	// In default LAN mode, trust direct loopback connections (127.0.0.1 / ::1, e.g. adb reverse).
	if mode == ModeLAN && IsLoopbackRemoteAddr(r.RemoteAddr) {
		return true
	}
	return false
}

// Status returns non-secret auth telemetry safe for /api/v1/health.
func (m *Manager) Status() map[string]any {
	m.mu.Lock()
	defer m.mu.Unlock()
	hasCode := m.activeCode != "" && time.Now().Before(m.codeExpiry)
	return map[string]any{
		"mode":                string(m.mode),
		"lan_bearer_required": m.mode != ModeOff,
		"loopback_trusted":    m.mode != ModeStrict,
		"pairing_active":      hasCode,
	}
}

// ExtractBearerToken reads a Bearer token from Authorization header, ?token= query param (WS/SSE),
// or Sec-WebSocket-Protocol ("holovoice-token.<token>").
func ExtractBearerToken(r *http.Request) string {
	if authHdr := strings.TrimSpace(r.Header.Get("Authorization")); authHdr != "" {
		parts := strings.SplitN(authHdr, " ", 2)
		if len(parts) == 2 && strings.EqualFold(parts[0], "Bearer") {
			return strings.TrimSpace(parts[1])
		}
	}
	if qTok := strings.TrimSpace(r.URL.Query().Get("token")); qTok != "" {
		return qTok
	}
	if protoHdr := r.Header.Get("Sec-WebSocket-Protocol"); protoHdr != "" {
		for _, part := range strings.Split(protoHdr, ",") {
			p := strings.TrimSpace(part)
			if strings.HasPrefix(p, "holovoice-token.") {
				return strings.TrimPrefix(p, "holovoice-token.")
			}
		}
	}
	return ""
}

// IsLoopbackRemoteAddr returns true only when remoteAddr's TCP peer IP is strictly loopback (127.0.0.0/8 or ::1).
func IsLoopbackRemoteAddr(remoteAddr string) bool {
	host := strings.TrimSpace(remoteAddr)
	if host == "" {
		return false
	}
	if h, _, err := net.SplitHostPort(host); err == nil {
		host = h
	}
	host = strings.Trim(host, "[]")
	ip := net.ParseIP(host)
	return ip != nil && ip.IsLoopback()
}

func generateBearerToken() (string, error) {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", fmt.Errorf("generate bearer token: %w", err)
	}
	return "hv_" + base64.RawURLEncoding.EncodeToString(b), nil
}

func generateSixDigitCode() (string, error) {
	n, err := rand.Int(rand.Reader, big.NewInt(1000000))
	if err != nil {
		return "", fmt.Errorf("generate pairing code: %w", err)
	}
	return fmt.Sprintf("%06d", n.Int64()), nil
}
