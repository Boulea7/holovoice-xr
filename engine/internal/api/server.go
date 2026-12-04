package api

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"maps"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode/utf8"

	"github.com/Boulea7/holovoice-xr/engine/internal/auth"
	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/discovery"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/Boulea7/holovoice-xr/engine/internal/providers"
	"github.com/Boulea7/holovoice-xr/engine/internal/store"
	"github.com/Boulea7/holovoice-xr/engine/internal/translate"
	"github.com/gorilla/websocket"
)

const Version = "0.2.0"

// ProviderFactory builds a Provider instance by name ("local", "openai", "doubao", "deepgram").
type ProviderFactory func(name string, cfg hub.RuntimeConfig) (providers.Provider, error)

// Options configures the HoloVoice API Server and Engine coordinator.
type Options struct {
	InitialConfig   hub.RuntimeConfig
	LocalASRURL     string
	LocalASRHTTPURL string
	DBPath          string // Empty -> ~/.local/share/holovoice/holovoice.db; ":memory:" for ephemeral tests
	Store           *store.Store
	AuthMode        auth.Mode
	AuthToken       string
	Embedder        diarize.EmbeddingExtractor
	TranslatorCfg   translate.Config
	Translator      translate.Translator
	EnableMDNS      bool
	ListenAddr      string
	MDNSInstance    string
	Factory         ProviderFactory
}

type translateTrack struct {
	cancel      context.CancelFunc
	lastPartial time.Time
	lastText    string
}

// Server coordinates the active ASR provider, unified 192-dim CAM++ diarization registry,
// SQLite persistence, decoupled real-time Translator, Bearer pairing auth, mDNS advertisement,
// and exposes REST, WebSocket (/ws/captions, /ws/companion), SSE (/api/v1/events), and mobile /companion.
type Server struct {
	mu              sync.RWMutex
	hub             *hub.Hub
	registry        *diarize.Registry
	store           *store.Store
	ownsStore       bool
	authMgr         *auth.Manager
	translator      *translate.Manager
	embedder        diarize.EmbeddingExtractor
	localProbe      *providers.LocalProvider
	mdns            *discovery.Advertiser
	cfg             hub.RuntimeConfig
	localASRURL     string
	localASRHTTPURL string
	enableMDNS      bool
	listenAddr      string
	mdnsInstance    string
	factory         ProviderFactory

	provider    providers.Provider
	providerCtx context.Context
	running     bool
	upgrader    websocket.Upgrader

	trMu        sync.Mutex
	trByUtt     map[string]*translateTrack
	connCounter atomic.Uint64

	// wsTiming bounds WebSocket liveness and writes so half-open peers (WiFi
	// switches, headset sleep) cannot pin reader goroutines or hub subscriptions.
	wsTiming wsTiming
}

// wsTiming configures WebSocket read deadlines, server-initiated pings, and write timeouts.
// Package-level defaults are production values; tests construct a Server and shorten them.
type wsTiming struct {
	// readTimeout is the maximum gap between inbound frames. It is refreshed by
	// every data frame and by Ping/Pong control frames.
	readTimeout time.Duration
	// pingInterval is how often the server sends a protocol Ping. Must be well
	// below readTimeout so a healthy peer's Pong refreshes the deadline.
	pingInterval time.Duration
	// writeTimeout bounds every JSON/control write; a timed-out write corrupts
	// the connection and the writer goroutine exits.
	writeTimeout time.Duration
}

func defaultWSTiming() wsTiming {
	return wsTiming{
		readTimeout:  90 * time.Second,
		pingInterval: 30 * time.Second,
		writeTimeout: 10 * time.Second,
	}
}

func (t wsTiming) withDefaults() wsTiming {
	if t.readTimeout <= 0 {
		t.readTimeout = defaultWSTiming().readTimeout
	}
	if t.pingInterval <= 0 {
		t.pingInterval = defaultWSTiming().pingInterval
	}
	if t.writeTimeout <= 0 {
		t.writeTimeout = defaultWSTiming().writeTimeout
	}
	return t
}

// NewServer constructs a production HoloVoice Server (defaulting to real "local" provider with ZERO demo speakers).
func NewServer(opts Options) *Server {
	cfg := opts.InitialConfig
	if strings.TrimSpace(cfg.Provider) == "" {
		cfg.Provider = "local"
	}
	if strings.TrimSpace(cfg.TargetLang) == "" {
		cfg.TargetLang = "en"
	}
	if strings.TrimSpace(cfg.VADMode) == "" {
		cfg.VADMode = "semantic_vad"
	}
	if cfg.SampleRateHz <= 0 {
		cfg.SampleRateHz = 16000
	}
	if strings.TrimSpace(cfg.Translator) == "" {
		if opts.TranslatorCfg.Provider != "" {
			cfg.Translator = opts.TranslatorCfg.Provider
		} else {
			cfg.Translator = "auto"
		}
	}

	localCfg := providers.LocalASRConfigFromEnv(opts.LocalASRURL)
	if strings.TrimSpace(opts.LocalASRHTTPURL) != "" {
		localCfg.HTTPBaseURL = strings.TrimSpace(opts.LocalASRHTTPURL)
	}
	localProbe := providers.NewLocalProvider(localCfg)

	embedder := opts.Embedder
	if embedder == nil {
		embedder = localProbe
	}

	var st *store.Store
	ownsStore := false
	if opts.Store != nil {
		st = opts.Store
	} else if !strings.EqualFold(strings.TrimSpace(opts.DBPath), "none") {
		if opened, err := store.Open(opts.DBPath); err == nil {
			st = opened
			ownsStore = true
		}
	}

	regOpts := diarize.DefaultOptions()
	regOpts.Extractor = embedder
	reg := diarize.NewRegistry(regOpts)

	h := hub.New(reg, cfg.Provider)
	if st != nil {
		if snaps, aliases, err := st.LoadSpeakers(); err == nil && len(snaps) > 0 {
			reg.LoadSnapshots(snaps, aliases)
		}
		if segs, err := st.LoadRecentSegments(500); err == nil && len(segs) > 0 {
			h.LoadSegments(segs)
		}
	}

	authMode := opts.AuthMode
	if authMode == "" {
		authMode = auth.ModeLAN
	}
	var metaStore auth.MetaStore
	if st != nil {
		metaStore = st
	}
	authMgr, err := auth.NewManager(auth.Options{
		Mode:        authMode,
		StaticToken: opts.AuthToken,
		Store:       metaStore,
	})
	if err != nil {
		authMgr, _ = auth.NewManager(auth.Options{Mode: auth.ModeLAN})
	}

	trCfg := opts.TranslatorCfg
	if trCfg.Provider == "" && trCfg.BaseURL == "" && trCfg.Model == "" && trCfg.APIKey == "" {
		trCfg = translate.ConfigFromEnv()
	}
	if cfg.Translator != "" {
		trCfg.Provider = cfg.Translator
	}
	if cfg.TranslateURL != "" {
		trCfg.BaseURL = cfg.TranslateURL
	}
	if cfg.TranslateModel != "" {
		trCfg.Model = cfg.TranslateModel
	}
	trMgr := translate.NewManager(trCfg, opts.Translator)

	s := &Server{
		hub:             h,
		registry:        reg,
		store:           st,
		ownsStore:       ownsStore,
		authMgr:         authMgr,
		translator:      trMgr,
		embedder:        embedder,
		localProbe:      localProbe,
		cfg:             cfg,
		localASRURL:     localCfg.EndpointURL,
		localASRHTTPURL: localCfg.HTTPBaseURL,
		enableMDNS:      opts.EnableMDNS,
		listenAddr:      opts.ListenAddr,
		mdnsInstance:    opts.MDNSInstance,
		factory:         opts.Factory,
		trByUtt:         make(map[string]*translateTrack),
		wsTiming:        defaultWSTiming(),
		upgrader: websocket.Upgrader{
			ReadBufferSize:  8192,
			WriteBufferSize: 8192,
			CheckOrigin:     func(r *http.Request) bool { return true },
		},
	}
	if s.factory == nil {
		s.factory = s.defaultProviderFactory
	}
	return s
}

func (s *Server) defaultProviderFactory(name string, cfg hub.RuntimeConfig) (providers.Provider, error) {
	switch strings.ToLower(strings.TrimSpace(name)) {
	case "demo":
		return nil, errors.New("demo provider has been removed; configure real provider: local, openai, doubao, or deepgram")
	case "local":
		lcfg := providers.LocalASRConfigFromEnv(s.localASRURL)
		if s.localASRHTTPURL != "" {
			lcfg.HTTPBaseURL = s.localASRHTTPURL
		}
		if cfg.SampleRateHz > 0 {
			lcfg.SampleRateHz = cfg.SampleRateHz
		}
		return providers.NewLocalProvider(lcfg), nil
	case "openai":
		ocfg := providers.OpenAIConfigFromEnv()
		ocfg.Bilingual = cfg.Bilingual
		ocfg.TargetLang = cfg.TargetLang
		if cfg.VADMode != "" {
			ocfg.VADMode = cfg.VADMode
		}
		ocfg.Embedder = s.embedder
		return providers.NewOpenAIProvider(ocfg), nil
	case "doubao":
		dcfg := providers.DoubaoConfigFromEnv()
		if cfg.SampleRateHz == 16000 || cfg.SampleRateHz == 24000 {
			dcfg.SampleRateHz = cfg.SampleRateHz
		}
		dcfg.Embedder = s.embedder
		return providers.NewDoubaoProvider(dcfg), nil
	case "deepgram":
		dgcfg := providers.DeepgramConfigFromEnv()
		if cfg.SampleRateHz > 0 {
			dgcfg.SampleRateHz = cfg.SampleRateHz
		}
		dgcfg.Embedder = s.embedder
		return providers.NewDeepgramProvider(dgcfg), nil
	default:
		return nil, fmt.Errorf("unknown provider %q (expected local, openai, doubao, or deepgram)", name)
	}
}

// Hub returns the underlying Hub for NDJSON stdout streaming or external inspection.
func (s *Server) Hub() *hub.Hub {
	return s.hub
}

// Auth returns the Bearer pairing auth manager.
func (s *Server) Auth() *auth.Manager {
	return s.authMgr
}

// Store returns the underlying SQLite persistence store (may be nil if disabled).
func (s *Server) Store() *store.Store {
	return s.store
}

// Start launches the configured initial provider and optional mDNS _holovoice._tcp advertisement.
func (s *Server) Start(ctx context.Context) error {
	s.mu.Lock()
	s.providerCtx = ctx
	initial := s.cfg.Provider
	enableMDNS := s.enableMDNS
	listenAddr := s.listenAddr
	mdnsName := s.mdnsInstance
	authMode := string(s.authMgr.Mode())
	s.mu.Unlock()

	if err := s.SwitchProvider(ctx, initial); err != nil {
		return err
	}

	if enableMDNS {
		adv, err := discovery.Start(discovery.Config{
			InstanceName: mdnsName,
			Port:         discovery.ParseListenPort(listenAddr),
			Version:      Version,
			Provider:     initial,
			AuthMode:     authMode,
		})
		if err == nil {
			s.mu.Lock()
			s.mdns = adv
			s.mu.Unlock()
		}
	}
	return nil
}

// Close shuts down the active provider, mDNS advertiser, in-flight translators, and owned SQLite store.
func (s *Server) Close() error {
	s.trMu.Lock()
	for id, tr := range s.trByUtt {
		if tr.cancel != nil {
			tr.cancel()
		}
		delete(s.trByUtt, id)
	}
	s.trMu.Unlock()

	s.mu.Lock()
	prov := s.provider
	adv := s.mdns
	st := s.store
	owns := s.ownsStore
	s.provider = nil
	s.mdns = nil
	s.running = false
	s.mu.Unlock()

	if adv != nil {
		adv.Close()
	}
	var firstErr error
	if prov != nil {
		if err := prov.Close(); err != nil {
			firstErr = err
		}
	}
	if owns && st != nil {
		if err := st.Close(); err != nil && firstErr == nil {
			firstErr = err
		}
	}
	return firstErr
}

// SwitchProvider cleanly stops any running provider and starts the requested one.
func (s *Server) SwitchProvider(ctx context.Context, name string) error {
	name = strings.ToLower(strings.TrimSpace(name))
	if name == "" {
		return errors.New("provider name is required")
	}

	s.mu.RLock()
	cfg := s.cfg
	baseCtx := s.providerCtx
	s.mu.RUnlock()

	if baseCtx == nil {
		baseCtx = ctx
	}
	cfg.Provider = name
	nextProv, err := s.factory(name, cfg)
	if err != nil {
		return err
	}
	if !nextProv.Ready() {
		return fmt.Errorf("provider %q is not configured; check required environment variables", name)
	}

	if err := nextProv.Start(baseCtx, s.handleRawCaption, func(status, message string) {
		s.hub.PublishProviderStatus(name, status, message)
	}); err != nil {
		return err
	}

	s.mu.Lock()
	prev := s.provider
	s.provider = nextProv
	s.cfg.Provider = name
	s.running = true
	if lp, ok := nextProv.(*providers.LocalProvider); ok {
		s.localProbe = lp
		if s.embedder == nil {
			s.embedder = lp
			s.registry.SetExtractor(lp)
		}
	}
	s.mu.Unlock()

	s.hub.SetProvider(name)
	if prev != nil {
		_ = prev.Close()
	}
	s.hub.PublishProviderStatus(name, "ready", fmt.Sprintf("Active provider switched to %s", name))
	return nil
}

// IngestAudio routes raw PCM16 LE frames from WS clients or companion mics to the active provider.
func (s *Server) IngestAudio(ctx context.Context, chunk providers.AudioChunk) error {
	s.mu.RLock()
	prov := s.provider
	sr := s.cfg.SampleRateHz
	s.mu.RUnlock()
	if prov == nil {
		return errors.New("no active provider")
	}
	if chunk.SampleRateHz <= 0 {
		chunk.SampleRateHz = sr
	}
	return prov.SendAudio(ctx, chunk)
}

func (s *Server) handleRawCaption(raw providers.RawCaption) {
	if strings.TrimSpace(raw.Text) == "" {
		return
	}
	assign := s.registry.Assign(diarize.AssignInput{
		SpeakerHint: raw.SpeakerHint,
		SpeakerName: raw.SpeakerName,
		IsSelfHint:  raw.IsSelfHint,
		Embedding:   raw.Embedding,
		EnergyDB:    raw.EnergyDB,
		ChannelHint: raw.ChannelHint,
		SourceRole:  raw.SourceRole,
		DurationMs:  raw.DurationMs,
		Anchor:      raw.Anchor,
		TimestampMs: raw.EndMs,
	})
	if assign.CreatedNew || len(raw.Embedding) == diarize.CAMPlusPlusEmbeddingDim {
		s.persistSpeaker(assign.Speaker.ID)
	}
	if assign.CreatedNew {
		s.hub.PublishSpeakerUpdate(assign.Speaker)
	}

	conf := raw.Confidence
	if conf <= 0 {
		conf = assign.Confidence
	}
	anchor := assign.Speaker.Anchor
	s.mu.RLock()
	bilingual := s.cfg.Bilingual
	targetLang := s.cfg.TargetLang
	activeProv := s.cfg.Provider
	baseCtx := s.providerCtx
	s.mu.RUnlock()

	translation := raw.Translation
	if !bilingual {
		translation = ""
	}
	if raw.TargetLang != "" {
		targetLang = raw.TargetLang
	}
	tier := raw.ComputeTier
	if tier == "" {
		switch {
		case strings.EqualFold(raw.SourceRole, diarize.SourceRoleInterlocutorMic):
			tier = "phone_companion"
		case activeProv == "local":
			tier = "local_mac"
		default:
			tier = "cloud_realtime"
		}
	}

	published := s.hub.PublishCaption(hub.CaptionSegment{
		UtteranceID: raw.UtteranceID,
		SpeakerID:   assign.Speaker.ID,
		SpeakerName: assign.Speaker.Name,
		IsSelf:      assign.IsSelf,
		SourceRole:  raw.SourceRole,
		ComputeTier: tier,
		Text:        raw.Text,
		Translation: translation,
		Lang:        raw.Lang,
		TargetLang:  targetLang,
		IsFinal:     raw.IsFinal,
		Confidence:  conf,
		Emotion:     raw.Emotion,
		Events:      raw.Events,
		StartMs:     raw.StartMs,
		EndMs:       raw.EndMs,
		Anchor:      &anchor,
	})
	if published.IsFinal && s.store != nil {
		_ = s.store.UpsertSegment(published)
	}

	// Decoupled real-time Translator stage wired to EVERY ASR provider!
	if bilingual && strings.TrimSpace(published.Translation) == "" && s.translator != nil && s.translator.Ready() {
		s.scheduleTranslation(baseCtx, published)
	}
}

func (s *Server) scheduleTranslation(baseCtx context.Context, seg hub.CaptionSegment) {
	if translate.NormalizeLang(seg.Lang) != "" &&
		translate.NormalizeLang(seg.Lang) == translate.NormalizeLang(seg.TargetLang) {
		return
	}
	if !seg.IsFinal && utf8.RuneCountInString(strings.TrimSpace(seg.Text)) < 4 {
		return
	}

	now := time.Now()
	s.trMu.Lock()
	track, ok := s.trByUtt[seg.UtteranceID]
	if !ok {
		track = &translateTrack{}
		s.trByUtt[seg.UtteranceID] = track
	}
	if !seg.IsFinal {
		if track.lastText == seg.Text {
			s.trMu.Unlock()
			return
		}
		if !track.lastPartial.IsZero() && now.Sub(track.lastPartial) < 300*time.Millisecond {
			s.trMu.Unlock()
			return
		}
		track.lastPartial = now
	}
	track.lastText = seg.Text
	if track.cancel != nil {
		track.cancel()
	}
	if baseCtx == nil {
		baseCtx = context.Background()
	}
	trCtx, cancel := context.WithTimeout(baseCtx, 6*time.Second)
	track.cancel = cancel
	s.trMu.Unlock()

	go func() {
		defer func() {
			cancel()
			if seg.IsFinal {
				s.trMu.Lock()
				if cur, exists := s.trByUtt[seg.UtteranceID]; exists && cur.lastText == seg.Text {
					delete(s.trByUtt, seg.UtteranceID)
				}
				s.trMu.Unlock()
			}
		}()

		res, err := s.translator.Translate(trCtx, translate.Request{
			Text:       seg.Text,
			SourceLang: seg.Lang,
			TargetLang: seg.TargetLang,
			IsFinal:    seg.IsFinal,
		})
		if err != nil || strings.TrimSpace(res.Translation) == "" || trCtx.Err() != nil {
			return
		}

		// Merge translation onto the latest state of this utterance without regressing partial->final.
		updated := seg
		if latest, exists := s.hub.GetSegmentByUtterance(seg.UtteranceID); exists {
			if !seg.IsFinal && latest.IsFinal {
				return
			}
			updated = latest
		}
		updated.Translation = strings.TrimSpace(res.Translation)
		out := s.hub.PublishCaption(updated)
		if out.IsFinal && s.store != nil {
			_ = s.store.UpsertSegment(out)
		}
	}()
}

func (s *Server) persistSpeaker(id string) {
	if s.store == nil {
		return
	}
	if snap, ok := s.registry.SnapshotByID(id); ok {
		_ = s.store.UpsertSpeaker(snap)
	}
}

// Handler returns the complete HTTP/WS/SSE router with CORS and Bearer pairing auth middleware.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	// Public non-secret health, pairing claim, and zero-install phone companion web page.
	mux.HandleFunc("/companion", s.handleCompanionPage)
	mux.HandleFunc("/api/v1/health", s.handleHealth)
	mux.HandleFunc("/api/v1/pair/start", s.handlePairStart)
	mux.HandleFunc("/api/v1/pair/claim", s.handlePairClaim)

	// Protected API & streaming routes (Bearer token required on LAN; loopback trusted in ModeLAN).
	mux.HandleFunc("/api/v1/config", s.requireAuth(s.handleConfig))
	mux.HandleFunc("/api/v1/speakers", s.requireAuth(s.handleSpeakers))
	mux.HandleFunc("/api/v1/speakers/enroll", s.requireAuth(s.handleSpeakerEnroll))
	mux.HandleFunc("/api/v1/speakers/", s.requireAuth(s.handleSpeakerByID))
	mux.HandleFunc("/api/v1/transcript", s.requireAuth(s.handleTranscript))
	mux.HandleFunc("/api/v1/captions", s.requireAuth(s.handleCaptionPush))
	mux.HandleFunc("/api/v1/events", s.requireAuth(s.handleSSE))
	mux.HandleFunc("/ws/captions", s.requireAuth(s.handleWebSocket))
	mux.HandleFunc("/ws/companion", s.requireAuth(s.handleCompanionWebSocket))
	return corsMiddleware(mux)
}

func (s *Server) requireAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if s.authMgr != nil && !s.authMgr.AuthorizeRequest(r) {
			w.Header().Set("WWW-Authenticate", `Bearer realm="holovoice-xr"`)
			writeError(w, http.StatusUnauthorized, "unauthorized: valid Bearer token required for LAN access (claim via /api/v1/pair/claim)")
			return
		}
		next(w, r)
	}
}

func corsMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PATCH, DELETE, OPTIONS")
		w.Header().Set("Access-Control-Allow-Headers", "Content-Type, Authorization")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

func (s *Server) handleCompanionPage(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(http.StatusOK)
	_, _ = io.WriteString(w, companionPageHTML)
}

func (s *Server) handlePairStart(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	// Starting a pairing code is strictly restricted to loopback or already-authenticated sessions.
	if !auth.IsLoopbackRemoteAddr(r.RemoteAddr) && !s.authMgr.AuthorizeRequest(r) {
		writeError(w, http.StatusForbidden, "pair start requires loopback or authenticated Bearer session")
		return
	}
	chal, err := s.authMgr.StartPairing(5 * time.Minute)
	if err != nil {
		writeError(w, http.StatusInternalServerError, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":             true,
		"code":           chal.Code,
		"expires_at_ms":  chal.ExpiresAtMs,
		"companion_path": "/companion?code=" + chal.Code,
	})
}

func (s *Server) handlePairClaim(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	var req struct {
		Code string `json:"code"`
	}
	if err := decodeJSONBody(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	tok, err := s.authMgr.ClaimPairing(req.Code)
	if err != nil {
		writeError(w, http.StatusUnauthorized, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":                true,
		"bearer_token":      tok,
		"ws_path":           "/ws/captions",
		"companion_ws_path": "/ws/companion",
	})
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	s.mu.RLock()
	cfg := s.cfg
	running := s.running
	localURL := s.localASRURL
	probe := s.localProbe
	if active, ok := s.provider.(*providers.LocalProvider); ok {
		probe = active
	}
	adv := s.mdns
	s.mu.RUnlock()

	avail := providers.EnvStatus(localURL)
	var workerStatus providers.LocalWorkerStatus
	if probe != nil {
		workerStatus = probe.ProbeHealth(r.Context())
	} else {
		workerStatus = providers.LocalWorkerStatus{
			URL:          localURL,
			EmbeddingDim: diarize.CAMPlusPlusEmbeddingDim,
			SetupGuide:   providers.DefaultLocalSetupGuide,
		}
	}

	ready := maps.Clone(avail)
	ready["local"] = workerStatus.Connected
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":                  true,
		"version":             Version,
		"provider":            cfg.Provider,
		"running":             running,
		"sample_rate_hz":      cfg.SampleRateHz,
		"ws_path":             "/ws/captions",
		"companion_ws_path":   "/ws/companion",
		"companion_web_path":  "/companion",
		"sse_path":            "/api/v1/events",
		"speakers_count":      len(s.registry.List()),
		"segments_count":      s.hub.SegmentCount(),
		"providers_ready":     ready,
		"providers_available": avail,
		"local_worker":        workerStatus,
		"translator":          s.translator.Status(cfg.TargetLang, cfg.Bilingual),
		"auth":                s.authMgr.Status(),
		"mdns":                adv.Status(),
	})
}

func (s *Server) handleConfig(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodGet:
		s.mu.RLock()
		cfg := s.cfg
		s.mu.RUnlock()
		writeJSON(w, http.StatusOK, cfg)

	case http.MethodPatch:
		var req struct {
			Provider       *string `json:"provider"`
			TargetLang     *string `json:"target_lang"`
			Bilingual      *bool   `json:"bilingual"`
			VADMode        *string `json:"vad_mode"`
			SampleRateHz   *int    `json:"sample_rate_hz"`
			Translator     *string `json:"translator"`
			TranslateURL   *string `json:"translate_url"`
			TranslateModel *string `json:"translate_model"`
		}
		if err := decodeJSONBody(r, &req); err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}

		s.mu.Lock()
		nextCfg := s.cfg
		if req.TargetLang != nil && strings.TrimSpace(*req.TargetLang) != "" {
			nextCfg.TargetLang = strings.TrimSpace(*req.TargetLang)
		}
		if req.Bilingual != nil {
			nextCfg.Bilingual = *req.Bilingual
		}
		if req.VADMode != nil && strings.TrimSpace(*req.VADMode) != "" {
			nextCfg.VADMode = strings.TrimSpace(*req.VADMode)
		}
		if req.SampleRateHz != nil && (*req.SampleRateHz == 16000 || *req.SampleRateHz == 24000) {
			nextCfg.SampleRateHz = *req.SampleRateHz
		}
		trChanged := false
		if req.Translator != nil && strings.TrimSpace(*req.Translator) != "" {
			nextCfg.Translator = strings.ToLower(strings.TrimSpace(*req.Translator))
			trChanged = true
		}
		if req.TranslateURL != nil {
			nextCfg.TranslateURL = strings.TrimSpace(*req.TranslateURL)
			trChanged = true
		}
		if req.TranslateModel != nil {
			nextCfg.TranslateModel = strings.TrimSpace(*req.TranslateModel)
			trChanged = true
		}
		providerChanged := req.Provider != nil && strings.TrimSpace(*req.Provider) != "" &&
			!strings.EqualFold(strings.TrimSpace(*req.Provider), s.cfg.Provider)
		s.cfg = nextCfg
		prov := s.provider
		s.mu.Unlock()

		if trChanged && s.translator != nil {
			trCfg := translate.ConfigFromEnv()
			trCfg.Provider = nextCfg.Translator
			if nextCfg.TranslateURL != "" {
				trCfg.BaseURL = nextCfg.TranslateURL
			}
			if nextCfg.TranslateModel != "" {
				trCfg.Model = nextCfg.TranslateModel
			}
			s.translator.UpdateConfig(trCfg)
		}

		if providerChanged {
			if err := s.SwitchProvider(r.Context(), *req.Provider); err != nil {
				writeError(w, http.StatusBadRequest, err.Error())
				return
			}
		} else if prov != nil {
			_ = prov.UpdateConfig(nextCfg)
		}

		s.mu.RLock()
		finalCfg := s.cfg
		s.mu.RUnlock()
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":         true,
			"config":     finalCfg,
			"translator": s.translator.Status(finalCfg.TargetLang, finalCfg.Bilingual),
		})

	default:
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
	}
}

func (s *Server) handleSpeakers(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"speakers": s.registry.List(),
	})
}

func (s *Server) handleSpeakerEnroll(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	var req diarize.EnrollRequest
	if err := decodeJSONBody(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	sp, err := s.registry.EnrollContext(r.Context(), req)
	if err != nil {
		status := http.StatusBadRequest
		if errors.Is(err, diarize.ErrEmbedderUnavailable) || strings.Contains(err.Error(), "unreachable") {
			status = http.StatusServiceUnavailable
		}
		writeError(w, status, err.Error())
		return
	}
	s.persistSpeaker(sp.ID)
	s.hub.SyncSpeakerMetadata(sp.ID, sp)
	if s.store != nil {
		_ = s.store.SyncSegmentSpeaker(sp.ID, sp)
	}
	s.hub.PublishSpeakerUpdate(sp)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":            true,
		"speaker":       sp,
		"embedding_dim": diarize.CAMPlusPlusEmbeddingDim,
	})
}

func (s *Server) handleSpeakerByID(w http.ResponseWriter, r *http.Request) {
	trimmed := strings.TrimPrefix(r.URL.Path, "/api/v1/speakers/")
	parts := strings.Split(strings.Trim(trimmed, "/"), "/")
	if len(parts) == 0 || parts[0] == "" {
		writeError(w, http.StatusNotFound, "speaker id required")
		return
	}
	speakerID := parts[0]

	// POST /api/v1/speakers/:id/anchor
	if len(parts) == 2 && parts[1] == "anchor" {
		if r.Method != http.MethodPost {
			writeError(w, http.StatusMethodNotAllowed, "method not allowed")
			return
		}
		var anchor diarize.Anchor3D
		if err := decodeJSONBody(r, &anchor); err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		sp, err := s.registry.SetAnchor(speakerID, anchor)
		if err != nil {
			writeError(w, http.StatusNotFound, err.Error())
			return
		}
		s.persistSpeaker(sp.ID)
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
		if s.store != nil {
			_ = s.store.SyncSegmentSpeaker(sp.ID, sp)
		}
		s.hub.PublishSpeakerUpdate(sp)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"speaker": sp,
		})
		return
	}

	// POST /api/v1/speakers/:id/merge
	if len(parts) == 2 && parts[1] == "merge" {
		if r.Method != http.MethodPost {
			writeError(w, http.StatusMethodNotAllowed, "method not allowed")
			return
		}
		var req struct {
			TargetID string `json:"target_id"`
		}
		if err := decodeJSONBody(r, &req); err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		merged, err := s.registry.Merge(speakerID, strings.TrimSpace(req.TargetID))
		if err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		if s.store != nil {
			if snap, ok := s.registry.SnapshotByID(merged.ID); ok {
				_ = s.store.RecordMerge(speakerID, snap)
			}
			_ = s.store.SyncSegmentSpeaker(speakerID, merged)
		}
		reattributed := s.hub.SyncSpeakerMetadata(speakerID, merged)
		s.hub.PublishSpeakerUpdate(merged)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":                    true,
			"speaker":               merged,
			"merged_from":           speakerID,
			"segments_reattributed": reattributed,
		})
		return
	}

	if len(parts) != 1 {
		writeError(w, http.StatusNotFound, "unknown speaker route")
		return
	}

	switch r.Method {
	case http.MethodGet:
		sp, ok := s.registry.Get(speakerID)
		if !ok {
			writeError(w, http.StatusNotFound, "speaker not found")
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"speaker": sp})

	case http.MethodPatch:
		var req diarize.UpdateSpeakerRequest
		if err := decodeJSONBody(r, &req); err != nil {
			writeError(w, http.StatusBadRequest, err.Error())
			return
		}
		if strings.TrimSpace(req.MergeInto) != "" {
			merged, err := s.registry.Merge(speakerID, strings.TrimSpace(req.MergeInto))
			if err != nil {
				writeError(w, http.StatusBadRequest, err.Error())
				return
			}
			if s.store != nil {
				if snap, ok := s.registry.SnapshotByID(merged.ID); ok {
					_ = s.store.RecordMerge(speakerID, snap)
				}
				_ = s.store.SyncSegmentSpeaker(speakerID, merged)
			}
			reattributed := s.hub.SyncSpeakerMetadata(speakerID, merged)
			s.hub.PublishSpeakerUpdate(merged)
			writeJSON(w, http.StatusOK, map[string]any{
				"ok":                    true,
				"speaker":               merged,
				"merged_from":           speakerID,
				"segments_reattributed": reattributed,
			})
			return
		}

		sp, err := s.registry.Update(speakerID, req)
		if err != nil {
			writeError(w, http.StatusNotFound, err.Error())
			return
		}
		s.persistSpeaker(sp.ID)
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
		if s.store != nil {
			_ = s.store.SyncSegmentSpeaker(sp.ID, sp)
		}
		s.hub.PublishSpeakerUpdate(sp)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"speaker": sp,
		})

	default:
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
	}
}

func (s *Server) handleTranscript(w http.ResponseWriter, r *http.Request) {
	switch r.Method {
	case http.MethodDelete:
		s.hub.ClearTranscript()
		if s.store != nil {
			_ = s.store.ClearSegments()
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})
		return
	case http.MethodGet:
	default:
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}

	q := r.URL.Query()
	filter := hub.TranscriptFilter{
		SpeakerID:  q.Get("speaker_id"),
		Query:      q.Get("q"),
		FinalsOnly: q.Get("finals_only") == "true",
	}
	if v := q.Get("self_only"); v != "" {
		if b, err := strconv.ParseBool(v); err == nil {
			filter.SelfOnly = &b
		}
	}

	segments := s.hub.SearchTranscript(filter)
	format := strings.ToLower(strings.TrimSpace(q.Get("format")))
	switch format {
	case "", "json":
		raw, err := hub.ExportJSON(segments)
		if err != nil {
			writeError(w, http.StatusInternalServerError, err.Error())
			return
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(raw)
	case "srt":
		w.Header().Set("Content-Type", "application/x-subrip; charset=utf-8")
		w.Header().Set("Content-Disposition", `attachment; filename="holovoice-transcript.srt"`)
		w.WriteHeader(http.StatusOK)
		_, _ = io.WriteString(w, hub.ExportSRT(segments))
	case "vtt":
		w.Header().Set("Content-Type", "text/vtt; charset=utf-8")
		w.Header().Set("Content-Disposition", `attachment; filename="holovoice-transcript.vtt"`)
		w.WriteHeader(http.StatusOK)
		_, _ = io.WriteString(w, hub.ExportVTT(segments))
	case "md", "markdown":
		w.Header().Set("Content-Type", "text/markdown; charset=utf-8")
		w.Header().Set("Content-Disposition", `attachment; filename="holovoice-transcript.md"`)
		w.WriteHeader(http.StatusOK)
		_, _ = io.WriteString(w, hub.ExportMarkdown(segments))
	default:
		writeError(w, http.StatusBadRequest, fmt.Sprintf("unsupported export format %q (use json, srt, vtt, or md)", format))
	}
}

// captionPushRequest is the T25 external injection contract for POST /api/v1/captions
// and the WS "caption.push" control frame. Fields mirror hub.CaptionSegment so KIT
// `captions push` can forward either plain text or a full NDJSON caption line.
type captionPushRequest struct {
	Text        string            `json:"text"`
	Translation string            `json:"translation"`
	SpeakerID   string            `json:"speaker_id"`
	SpeakerName string            `json:"speaker_name"`
	Lang        string            `json:"lang"`
	TargetLang  string            `json:"target_lang"`
	UtteranceID string            `json:"utterance_id"`
	Emotion     string            `json:"emotion"`
	Events      []string          `json:"events"`
	Confidence  float64           `json:"confidence"`
	IsFinal     *bool             `json:"is_final"`
	Anchor      *diarize.Anchor3D `json:"anchor"`
}

const maxInjectedCaptionRunes = 8000

// handleCaptionPush accepts external lines (Agent replies, KIT/CLI text, third-party
// programs) and publishes them into the same hub caption stream consumed by WS/SSE,
// NDJSON, transcript REST/export and the headset spatial cards. Auth is the shared
// Bearer pairing middleware (loopback trusted in ModeLAN).
func (s *Server) handleCaptionPush(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	var req captionPushRequest
	if err := decodeJSONBody(r, &req); err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	seg, err := s.injectCaption(req)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	eventType := hub.EventCaptionPartial
	if seg.IsFinal {
		eventType = hub.EventCaptionFinal
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"event":    eventType,
		"segment":  seg,
		"ws_path":  "/ws/captions",
		"sse_path": "/api/v1/events",
	})
}

// injectCaption validates and publishes one externally injected caption. Injected
// lines bypass ASR/diarization audio assignment and use a get-or-create external
// speaker (default stable id "agent") so they render on the same speaker cards.
// The published event is the standard caption.partial/caption.final frame, so all
// existing clients and the spatial UI render it without protocol changes.
func (s *Server) injectCaption(req captionPushRequest) (hub.CaptionSegment, error) {
	text := strings.TrimSpace(req.Text)
	if text == "" {
		return hub.CaptionSegment{}, errors.New("text is required")
	}
	if utf8.RuneCountInString(text) > maxInjectedCaptionRunes {
		return hub.CaptionSegment{}, fmt.Errorf("text too long: max %d runes", maxInjectedCaptionRunes)
	}
	isFinal := true
	if req.IsFinal != nil {
		isFinal = *req.IsFinal
	}

	speakerID := strings.TrimSpace(req.SpeakerID)
	if speakerID == "" {
		speakerID = "agent"
	}
	speakerName := strings.TrimSpace(req.SpeakerName)
	sp, created := s.registry.UpsertExternalSpeaker(speakerID, speakerName, req.Anchor)
	if created {
		s.persistSpeaker(sp.ID)
		s.hub.PublishSpeakerUpdate(sp)
	}

	conf := req.Confidence
	if conf <= 0 || conf > 1 {
		conf = 0.99
	}
	seg := hub.CaptionSegment{
		UtteranceID: strings.TrimSpace(req.UtteranceID),
		SpeakerID:   sp.ID,
		SpeakerName: sp.Name,
		IsSelf:      sp.Role == diarize.RoleSelf,
		SourceRole:  "external_push",
		ComputeTier: "external_push",
		Text:        text,
		Translation: strings.TrimSpace(req.Translation),
		Lang:        strings.TrimSpace(req.Lang),
		TargetLang:  strings.TrimSpace(req.TargetLang),
		IsFinal:     isFinal,
		Confidence:  conf,
		Emotion:     strings.TrimSpace(req.Emotion),
		Events:      hub.NormalizeEventIDs(req.Events...),
	}
	if req.Anchor != nil {
		anchor := req.Anchor.NormalizeCoords()
		seg.Anchor = &anchor
	} else {
		anchor := sp.Anchor
		seg.Anchor = &anchor
	}

	published := s.hub.PublishCaption(seg)
	if published.IsFinal && s.store != nil {
		_ = s.store.UpsertSegment(published)
	}
	return published, nil
}

func (s *Server) handleSSE(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	flusher, ok := w.(http.Flusher)
	if !ok {
		writeError(w, http.StatusInternalServerError, "streaming unsupported")
		return
	}

	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	w.Header().Set("Connection", "keep-alive")
	w.Header().Set("X-Accel-Buffering", "no")

	subCh, unsub := s.hub.Subscribe(128)
	defer unsub()

	writeSSEEvent(w, s.hub.SnapshotEvent())
	flusher.Flush()

	keepalive := time.NewTicker(20 * time.Second)
	defer keepalive.Stop()

	for {
		select {
		case <-r.Context().Done():
			return
		case <-keepalive.C:
			_, _ = io.WriteString(w, ": keepalive\n\n")
			flusher.Flush()
		case ev, open := <-subCh:
			if !open {
				return
			}
			writeSSEEvent(w, ev)
			flusher.Flush()
		}
	}
}

func writeSSEEvent(w io.Writer, ev hub.Event) {
	data, err := json.Marshal(ev)
	if err != nil {
		return
	}
	_, _ = fmt.Fprintf(w, "event: %s\ndata: %s\n\n", ev.Type, data)
}

type wsSessionMeta struct {
	streamID     string
	channels     int
	sampleRateHz int
	sourceRole   string
	channelHint  string
	speakerHint  string
	speakerName  string
}

func (s *Server) handleCompanionWebSocket(w http.ResponseWriter, r *http.Request) {
	s.serveWS(w, r, diarize.SourceRoleInterlocutorMic)
}

func (s *Server) handleWebSocket(w http.ResponseWriter, r *http.Request) {
	s.serveWS(w, r, "")
}

func (s *Server) serveWS(w http.ResponseWriter, r *http.Request, defaultSourceRole string) {
	conn, err := s.upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	defer conn.Close()

	q := r.URL.Query()
	channels := 1
	if c, err := strconv.Atoi(q.Get("channels")); err == nil && c == 2 {
		channels = 2
	}
	sr := 0
	if v, err := strconv.Atoi(q.Get("sample_rate")); err == nil && (v == 16000 || v == 24000) {
		sr = v
	}
	sourceRole := strings.TrimSpace(q.Get("source_role"))
	if sourceRole == "" {
		sourceRole = defaultSourceRole
	}
	meta := &wsSessionMeta{
		streamID:     fmt.Sprintf("ws-%d", s.connCounter.Add(1)),
		channels:     channels,
		sampleRateHz: sr,
		sourceRole:   sourceRole,
		channelHint:  strings.TrimSpace(q.Get("channel_hint")),
		speakerHint:  strings.TrimSpace(q.Get("speaker_id")),
		speakerName:  strings.TrimSpace(q.Get("speaker_name")),
	}
	if meta.sourceRole == diarize.SourceRoleInterlocutorMic && meta.channelHint == "" {
		meta.channelHint = "right"
	}

	timing := s.wsTiming.withDefaults()

	subCh, unsub := s.hub.Subscribe(128)
	defer unsub()

	directCh := make(chan hub.Event, 32)
	writerDone := make(chan struct{})

	// Liveness deadline: a half-open peer (WiFi switch, headset sleep, NAT timeout)
	// never sends another frame, so ReadMessage must time out instead of blocking forever.
	_ = conn.SetReadDeadline(time.Now().Add(timing.readTimeout))
	conn.SetPongHandler(func(string) error {
		return conn.SetReadDeadline(time.Now().Add(timing.readTimeout))
	})
	// Clients (OkHttp/Web) also send protocol Pings; answer with Pong and treat the
	// control frame as liveness proof so the read deadline is refreshed.
	conn.SetPingHandler(func(appData string) error {
		_ = conn.SetReadDeadline(time.Now().Add(timing.readTimeout))
		return conn.WriteControl(websocket.PongMessage, []byte(appData), time.Now().Add(timing.writeTimeout))
	})

	// Single writer goroutine owns every conn write (JSON frames and server Pings).
	go func() {
		defer close(writerDone)
		pingTicker := time.NewTicker(timing.pingInterval)
		defer pingTicker.Stop()

		writeJSON := func(ev hub.Event) bool {
			_ = conn.SetWriteDeadline(time.Now().Add(timing.writeTimeout))
			if err := conn.WriteJSON(ev); err != nil {
				return false
			}
			return true
		}

		if !writeJSON(s.hub.SnapshotEvent()) {
			return
		}
		for {
			select {
			case <-pingTicker.C:
				// WriteControl is safe concurrently with the reader's PingHandler Pong writes.
				if err := conn.WriteControl(websocket.PingMessage, nil, time.Now().Add(timing.writeTimeout)); err != nil {
					return
				}
			case ev := <-directCh:
				if !writeJSON(ev) {
					return
				}
			case ev, open := <-subCh:
				if !open || !writeJSON(ev) {
					return
				}
			case <-r.Context().Done():
				return
			}
		}
	}()

	sendDirect := func(ev hub.Event) {
		select {
		case directCh <- ev:
		case <-writerDone:
		default:
			// Writer stalled; drop the direct event rather than blocking the read loop.
		}
	}

	for {
		msgType, data, err := conn.ReadMessage()
		if err != nil {
			break
		}
		// Any inbound data frame proves the peer is alive; refresh the liveness deadline.
		_ = conn.SetReadDeadline(time.Now().Add(timing.readTimeout))
		switch msgType {
		case websocket.BinaryMessage:
			s.ingestWSBinary(r.Context(), meta, data)
		case websocket.TextMessage:
			s.handleWSControlMessage(r.Context(), meta, data, sendDirect)
		}
	}

	// Deterministic teardown: unregister the hub subscription, close the socket to
	// unblock the writer's in-flight write, and wait for the writer goroutine to exit.
	unsub()
	_ = conn.Close()
	<-writerDone
}

func (s *Server) ingestWSBinary(ctx context.Context, meta *wsSessionMeta, data []byte) {
	nowMs := time.Now().UnixMilli()
	if meta.channels == 2 {
		left, right := diarize.SplitStereoPCM16(data)
		s.mu.RLock()
		prov := s.provider
		s.mu.RUnlock()
		if mc, ok := prov.(providers.MultiChannelProvider); ok && mc.SupportsMultiChannel() {
			_ = s.IngestAudio(ctx, providers.AudioChunk{
				PCM:          left,
				SampleRateHz: meta.sampleRateHz,
				ChannelHint:  "left",
				SourceRole:   diarize.SourceRoleWearerMic,
				StreamID:     meta.streamID + ":left",
				TimestampMs:  nowMs,
			})
			_ = s.IngestAudio(ctx, providers.AudioChunk{
				PCM:          right,
				SampleRateHz: meta.sampleRateHz,
				ChannelHint:  "right",
				SourceRole:   diarize.SourceRoleInterlocutorMic,
				StreamID:     meta.streamID + ":right",
				TimestampMs:  nowMs,
			})
			return
		}
		// Single-stream cloud provider: mix L+R cleanly without time-doubling and tag dominant channel + isolated PCM.
		sr := meta.sampleRateHz
		if sr <= 0 {
			sr = 16000
		}
		fL := diarize.ExtractPCM16Features(left, sr)
		fR := diarize.ExtractPCM16Features(right, sr)
		chHint := "left"
		role := diarize.SourceRoleWearerMic
		diarPCM := left
		if fR.EnergyDB > fL.EnergyDB+3.0 {
			chHint = "right"
			role = diarize.SourceRoleInterlocutorMic
			diarPCM = right
		}
		_ = s.IngestAudio(ctx, providers.AudioChunk{
			PCM:          diarize.MixStereoToMonoPCM16(left, right),
			DiarizePCM:   diarPCM,
			SampleRateHz: meta.sampleRateHz,
			ChannelHint:  chHint,
			SourceRole:   role,
			StreamID:     meta.streamID,
			TimestampMs:  nowMs,
		})
		return
	}

	_ = s.IngestAudio(ctx, providers.AudioChunk{
		PCM:          data,
		SampleRateHz: meta.sampleRateHz,
		ChannelHint:  meta.channelHint,
		SourceRole:   meta.sourceRole,
		SpeakerHint:  meta.speakerHint,
		SpeakerName:  meta.speakerName,
		StreamID:     meta.streamID,
		TimestampMs:  nowMs,
	})
}

func (s *Server) handleWSControlMessage(ctx context.Context, meta *wsSessionMeta, raw []byte, sendDirect func(hub.Event)) {
	var msg struct {
		Type           string              `json:"type"`
		PCMB64         string              `json:"pcm_b64"`
		SampleRateHz   int                 `json:"sample_rate_hz"`
		ChannelHint    string              `json:"channel_hint"`
		SourceRole     string              `json:"source_role"`
		Provider       string              `json:"provider"`
		TargetLang     string              `json:"target_lang"`
		Bilingual      *bool               `json:"bilingual"`
		VADMode        string              `json:"vad_mode"`
		Translator     string              `json:"translator"`
		TranslateURL   string              `json:"translate_url"`
		TranslateModel string              `json:"translate_model"`
		SpeakerID      string              `json:"speaker_id"`
		SpeakerName    string              `json:"speaker_name"`
		SourceID       string              `json:"source_id"`
		TargetID       string              `json:"target_id"`
		Name           string              `json:"name"`
		ColorHex       string              `json:"color_hex"`
		Role           diarize.SpeakerRole `json:"role"`
		DurationMs     int                 `json:"duration_ms"`
		Embedding      []float32           `json:"embedding"`
		AzimuthDeg     float64             `json:"azimuth_deg"`
		ElevationDeg   float64             `json:"elevation_deg"`
		DistanceM      float64             `json:"distance_m"`
		Pinned         bool                `json:"pinned"`
		X              float64             `json:"x"`
		Y              float64             `json:"y"`
		Z              float64             `json:"z"`
		// T25 caption.push injection frame (same contract as POST /api/v1/captions).
		Text        string            `json:"text"`
		Translation string            `json:"translation"`
		Lang        string            `json:"lang"`
		UtteranceID string            `json:"utterance_id"`
		Emotion     string            `json:"emotion"`
		Events      []string          `json:"events"`
		IsFinal     *bool             `json:"is_final"`
		Confidence  float64           `json:"confidence"`
		Anchor      *diarize.Anchor3D `json:"anchor"`
	}
	if err := json.Unmarshal(raw, &msg); err != nil {
		sendDirect(hub.Event{
			Type:    hub.EventError,
			TsMs:    time.Now().UnixMilli(),
			Message: "invalid JSON frame",
		})
		return
	}

	switch msg.Type {
	case "ping":
		sendDirect(hub.Event{
			Type: hub.EventPong,
			TsMs: time.Now().UnixMilli(),
		})

	case "caption.push":
		// T25 ingress frame: same injection core as POST /api/v1/captions. The
		// resulting caption event is broadcast to every subscriber including this
		// connection, so no separate ack frame is needed on success.
		if _, err := s.injectCaption(captionPushRequest{
			Text:        msg.Text,
			Translation: msg.Translation,
			SpeakerID:   msg.SpeakerID,
			SpeakerName: msg.SpeakerName,
			Lang:        msg.Lang,
			TargetLang:  msg.TargetLang,
			UtteranceID: msg.UtteranceID,
			Emotion:     msg.Emotion,
			Events:      msg.Events,
			Confidence:  msg.Confidence,
			IsFinal:     msg.IsFinal,
			Anchor:      msg.Anchor,
		}); err != nil {
			sendDirect(hub.Event{Type: hub.EventError, TsMs: time.Now().UnixMilli(), Message: err.Error()})
		}

	case "session.hello":
		if strings.TrimSpace(msg.SourceRole) != "" {
			meta.sourceRole = strings.TrimSpace(msg.SourceRole)
		}
		if strings.TrimSpace(msg.ChannelHint) != "" {
			meta.channelHint = strings.TrimSpace(msg.ChannelHint)
		}
		if strings.TrimSpace(msg.SpeakerID) != "" {
			meta.speakerHint = strings.TrimSpace(msg.SpeakerID)
		}
		if strings.TrimSpace(msg.SpeakerName) != "" {
			meta.speakerName = strings.TrimSpace(msg.SpeakerName)
		} else if strings.TrimSpace(msg.Name) != "" {
			meta.speakerName = strings.TrimSpace(msg.Name)
		}
		if msg.SampleRateHz == 16000 || msg.SampleRateHz == 24000 {
			meta.sampleRateHz = msg.SampleRateHz
		}

	case "audio.chunk":
		pcm, err := base64.StdEncoding.DecodeString(strings.TrimSpace(msg.PCMB64))
		if err != nil {
			sendDirect(hub.Event{Type: hub.EventError, TsMs: time.Now().UnixMilli(), Message: "invalid base64 audio.chunk"})
			return
		}
		chHint := strings.TrimSpace(msg.ChannelHint)
		if chHint == "" {
			chHint = meta.channelHint
		}
		srcRole := strings.TrimSpace(msg.SourceRole)
		if srcRole == "" {
			srcRole = meta.sourceRole
		}
		spkID := strings.TrimSpace(msg.SpeakerID)
		if spkID == "" {
			spkID = meta.speakerHint
		}
		spkName := strings.TrimSpace(msg.SpeakerName)
		if spkName == "" {
			spkName = strings.TrimSpace(msg.Name)
		}
		if spkName == "" {
			spkName = meta.speakerName
		}
		sr := msg.SampleRateHz
		if sr <= 0 {
			sr = meta.sampleRateHz
		}
		_ = s.IngestAudio(ctx, providers.AudioChunk{
			PCM:          pcm,
			SampleRateHz: sr,
			ChannelHint:  chHint,
			SourceRole:   srcRole,
			SpeakerHint:  spkID,
			SpeakerName:  spkName,
			StreamID:     meta.streamID,
			TimestampMs:  time.Now().UnixMilli(),
		})

	case "provider.select":
		s.mu.Lock()
		if msg.TargetLang != "" {
			s.cfg.TargetLang = msg.TargetLang
		}
		if msg.Bilingual != nil {
			s.cfg.Bilingual = *msg.Bilingual
		}
		if msg.VADMode != "" {
			s.cfg.VADMode = msg.VADMode
		}
		trChanged := false
		if msg.Translator != "" {
			s.cfg.Translator = strings.ToLower(strings.TrimSpace(msg.Translator))
			trChanged = true
		}
		if msg.TranslateURL != "" {
			s.cfg.TranslateURL = strings.TrimSpace(msg.TranslateURL)
			trChanged = true
		}
		if msg.TranslateModel != "" {
			s.cfg.TranslateModel = strings.TrimSpace(msg.TranslateModel)
			trChanged = true
		}
		cfgCopy := s.cfg
		prov := s.provider
		s.mu.Unlock()

		if trChanged && s.translator != nil {
			trCfg := translate.ConfigFromEnv()
			trCfg.Provider = cfgCopy.Translator
			if cfgCopy.TranslateURL != "" {
				trCfg.BaseURL = cfgCopy.TranslateURL
			}
			if cfgCopy.TranslateModel != "" {
				trCfg.Model = cfgCopy.TranslateModel
			}
			s.translator.UpdateConfig(trCfg)
		}

		if msg.Provider != "" && !strings.EqualFold(msg.Provider, cfgCopy.Provider) {
			if err := s.SwitchProvider(ctx, msg.Provider); err != nil {
				sendDirect(hub.Event{Type: hub.EventError, TsMs: time.Now().UnixMilli(), Message: err.Error()})
			}
		} else if prov != nil {
			_ = prov.UpdateConfig(cfgCopy)
		}

	case "speaker.anchor":
		sp, err := s.registry.SetAnchor(msg.SpeakerID, diarize.Anchor3D{
			AzimuthDeg:   msg.AzimuthDeg,
			ElevationDeg: msg.ElevationDeg,
			DistanceM:    msg.DistanceM,
			Pinned:       msg.Pinned,
			X:            msg.X,
			Y:            msg.Y,
			Z:            msg.Z,
		})
		if err != nil {
			sendDirect(hub.Event{Type: hub.EventError, TsMs: time.Now().UnixMilli(), Message: err.Error()})
			return
		}
		s.persistSpeaker(sp.ID)
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
		if s.store != nil {
			_ = s.store.SyncSegmentSpeaker(sp.ID, sp)
		}
		s.hub.PublishSpeakerUpdate(sp)

	case "speaker.rename":
		var namePtr, colorPtr *string
		if strings.TrimSpace(msg.Name) != "" {
			n := strings.TrimSpace(msg.Name)
			namePtr = &n
		}
		if strings.TrimSpace(msg.ColorHex) != "" {
			c := strings.TrimSpace(msg.ColorHex)
			colorPtr = &c
		}
		sp, err := s.registry.Update(msg.SpeakerID, diarize.UpdateSpeakerRequest{
			Name:     namePtr,
			ColorHex: colorPtr,
		})
		if err != nil {
			sendDirect(hub.Event{Type: hub.EventError, TsMs: time.Now().UnixMilli(), Message: err.Error()})
			return
		}
		s.persistSpeaker(sp.ID)
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
		if s.store != nil {
			_ = s.store.SyncSegmentSpeaker(sp.ID, sp)
		}
		s.hub.PublishSpeakerUpdate(sp)

	case "speaker.merge":
		src := msg.SourceID
		if src == "" {
			src = msg.SpeakerID
		}
		merged, err := s.registry.Merge(src, msg.TargetID)
		if err != nil {
			sendDirect(hub.Event{Type: hub.EventError, TsMs: time.Now().UnixMilli(), Message: err.Error()})
			return
		}
		if s.store != nil {
			if snap, ok := s.registry.SnapshotByID(merged.ID); ok {
				_ = s.store.RecordMerge(src, snap)
			}
			_ = s.store.SyncSegmentSpeaker(src, merged)
		}
		s.hub.SyncSpeakerMetadata(src, merged)
		s.hub.PublishSpeakerUpdate(merged)

	case "speaker.enroll":
		sp, err := s.registry.EnrollContext(ctx, diarize.EnrollRequest{
			SpeakerID:    msg.SpeakerID,
			Name:         msg.Name,
			Role:         msg.Role,
			DurationMs:   msg.DurationMs,
			PCMB64:       msg.PCMB64,
			SampleRateHz: msg.SampleRateHz,
			Embedding:    msg.Embedding,
		})
		if err != nil {
			sendDirect(hub.Event{Type: hub.EventError, TsMs: time.Now().UnixMilli(), Message: err.Error()})
			return
		}
		s.persistSpeaker(sp.ID)
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
		if s.store != nil {
			_ = s.store.SyncSegmentSpeaker(sp.ID, sp)
		}
		s.hub.PublishSpeakerUpdate(sp)
	}
}

func decodeJSONBody(r *http.Request, dst any) error {
	if r.Body == nil {
		return errors.New("empty request body")
	}
	dec := json.NewDecoder(io.LimitReader(r.Body, 8*1024*1024))
	if err := dec.Decode(dst); err != nil {
		return fmt.Errorf("invalid JSON body: %w", err)
	}
	return nil
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	enc := json.NewEncoder(w)
	_ = enc.Encode(payload)
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]any{
		"ok":    false,
		"error": msg,
	})
}
