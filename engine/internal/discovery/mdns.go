package discovery

import (
	"fmt"
	"net"
	"os"
	"strconv"
	"strings"
	"sync"

	"github.com/grandcat/zeroconf"
)

const (
	ServiceType = "_holovoice._tcp"
	Domain      = "local."
)

// Config configures mDNS service advertisement for _holovoice._tcp.
type Config struct {
	InstanceName    string
	Port            int
	Version         string
	Provider        string
	AuthMode        string
	WSPath          string
	CompanionWSPath string
}

// BuildTXTRecords creates canonical non-secret DNS-SD TXT records for Android NsdManager & LAN peers.
func BuildTXTRecords(cfg Config) []string {
	wsPath := cfg.WSPath
	if wsPath == "" {
		wsPath = "/ws/captions"
	}
	companionPath := cfg.CompanionWSPath
	if companionPath == "" {
		companionPath = "/ws/companion"
	}
	authLabel := "bearer"
	if strings.EqualFold(cfg.AuthMode, "off") {
		authLabel = "off"
	}
	provider := cfg.Provider
	if provider == "" {
		provider = "local"
	}
	ver := cfg.Version
	if ver == "" {
		ver = "0.2.0"
	}
	return []string{
		"v=1",
		"version=" + ver,
		"ws=" + wsPath,
		"phone_ws=" + companionPath,
		"provider=" + provider,
		"auth=" + authLabel,
	}
}

// ParseListenPort extracts the numeric TCP port from a listen address (e.g. ":9488", "0.0.0.0:9488").
func ParseListenPort(listenAddr string) int {
	listenAddr = strings.TrimSpace(listenAddr)
	if listenAddr == "" {
		return 9488
	}
	_, portStr, err := net.SplitHostPort(listenAddr)
	if err != nil {
		return 9488
	}
	p, err := strconv.Atoi(portStr)
	if err != nil || p <= 0 || p > 65535 {
		return 9488
	}
	return p
}

// Advertiser broadcasts the HoloVoice daemon via mDNS (_holovoice._tcp).
type Advertiser struct {
	mu       sync.Mutex
	server   *zeroconf.Server
	instance string
	port     int
	txt      []string
}

// Start registers the _holovoice._tcp mDNS record on local network interfaces.
func Start(cfg Config) (*Advertiser, error) {
	if cfg.Port <= 0 {
		cfg.Port = 9488
	}
	instance := strings.TrimSpace(cfg.InstanceName)
	if instance == "" {
		host, err := os.Hostname()
		if err != nil || strings.TrimSpace(host) == "" {
			host = "host"
		}
		host = strings.TrimSuffix(host, ".local")
		instance = fmt.Sprintf("HoloVoice-%s", host)
	}
	txt := BuildTXTRecords(cfg)
	srv, err := zeroconf.Register(instance, ServiceType, Domain, cfg.Port, txt, nil)
	if err != nil {
		return nil, fmt.Errorf("register mdns %s: %w", ServiceType, err)
	}
	return &Advertiser{
		server:   srv,
		instance: instance,
		port:     cfg.Port,
		txt:      txt,
	}, nil
}

// Status returns non-secret discovery metadata suitable for /api/v1/health.
func (a *Advertiser) Status() map[string]any {
	if a == nil {
		return map[string]any{
			"enabled": false,
			"service": ServiceType,
		}
	}
	a.mu.Lock()
	defer a.mu.Unlock()
	return map[string]any{
		"enabled":  a.server != nil,
		"service":  ServiceType,
		"instance": a.instance,
		"port":     a.port,
		"txt":      append([]string(nil), a.txt...),
	}
}

// Close stops broadcasting the mDNS record.
func (a *Advertiser) Close() {
	if a == nil {
		return
	}
	a.mu.Lock()
	srv := a.server
	a.server = nil
	a.mu.Unlock()
	if srv != nil {
		srv.Shutdown()
	}
}
