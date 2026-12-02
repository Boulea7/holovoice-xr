package api

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/Boulea7/holovoice-xr/engine/internal/providers"
	"github.com/Boulea7/holovoice-xr/engine/internal/sim"
	"github.com/gorilla/websocket"
)

const Version = "0.1.0"

// ProviderFactory builds a Provider instance by name ("demo", "openai", "doubao", "local").
type ProviderFactory func(name string, cfg hub.RuntimeConfig) (providers.Provider, error)

// Options configures the HoloVoice API Server and Engine coordinator.
type Options struct {
	InitialConfig hub.RuntimeConfig
	LocalASRURL   string
	DemoConfig    sim.Config
	Factory       ProviderFactory
}

// Server coordinates the active ASR provider, online diarization registry, caption Hub,
// and exposes REST, WebSocket (/ws/captions), and SSE (/api/v1/events) endpoints.
type Server struct {
	mu          sync.RWMutex
	hub         *hub.Hub
	registry    *diarize.Registry
	cfg         hub.RuntimeConfig
	localASRURL string
	demoCfg     sim.Config
	factory     ProviderFactory

	provider    providers.Provider
	providerCtx context.Context
	running     bool
	upgrader    websocket.Upgrader
}

// NewServer constructs a HoloVoice Server ready to be started and mounted on net/http.
func NewServer(opts Options) *Server {
	cfg := opts.InitialConfig
	if cfg.Provider == "" {
		cfg.Provider = "demo"
	}
	if cfg.TargetLang == "" {
		cfg.TargetLang = "en"
	}
	if cfg.VADMode == "" {
		cfg.VADMode = "semantic_vad"
	}
	if cfg.SampleRateHz <= 0 {
		cfg.SampleRateHz = 16000
	}

	demoCfg := opts.DemoConfig
	if demoCfg.PartialInterval <= 0 {
		demoCfg.PartialInterval = sim.DefaultConfig().PartialInterval
	}
	if demoCfg.TurnInterval <= 0 {
		demoCfg.TurnInterval = sim.DefaultConfig().TurnInterval
	}
	demoCfg.Bilingual = cfg.Bilingual
	demoCfg.TargetLang = cfg.TargetLang

	reg := diarize.NewRegistry(diarize.DefaultOptions())
	if cfg.Provider == "demo" {
		reg.SeedDemoSpeakers()
	}
	h := hub.New(reg, cfg.Provider)

	s := &Server{
		hub:         h,
		registry:    reg,
		cfg:         cfg,
		localASRURL: opts.LocalASRURL,
		demoCfg:     demoCfg,
		factory:     opts.Factory,
		upgrader: websocket.Upgrader{
			ReadBufferSize:  8192,
			WriteBufferSize: 8192,
			// Allow local WebSpatial browser & emulator origins cleanly.
			CheckOrigin: func(r *http.Request) bool { return true },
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
		dcfg := s.demoCfg
		dcfg.Bilingual = cfg.Bilingual
		dcfg.TargetLang = cfg.TargetLang
		return providers.NewDemoProvider(dcfg), nil
	case "openai":
		ocfg := providers.OpenAIConfigFromEnv()
		ocfg.Bilingual = cfg.Bilingual
		ocfg.TargetLang = cfg.TargetLang
		if cfg.VADMode != "" {
			ocfg.VADMode = cfg.VADMode
		}
		return providers.NewOpenAIProvider(ocfg), nil
	case "doubao":
		dcfg := providers.DoubaoConfigFromEnv()
		if cfg.SampleRateHz == 16000 || cfg.SampleRateHz == 24000 {
			dcfg.SampleRateHz = cfg.SampleRateHz
		}
		return providers.NewDoubaoProvider(dcfg), nil
	case "local":
		lcfg := providers.LocalASRConfigFromEnv(s.localASRURL)
		if cfg.SampleRateHz > 0 {
			lcfg.SampleRateHz = cfg.SampleRateHz
		}
		return providers.NewLocalProvider(lcfg), nil
	default:
		return nil, fmt.Errorf("unknown provider %q (expected demo, openai, doubao, or local)", name)
	}
}

// Hub returns the underlying Hub for NDJSON stdout streaming or external inspection.
func (s *Server) Hub() *hub.Hub {
	return s.hub
}

// Start launches the configured initial provider.
func (s *Server) Start(ctx context.Context) error {
	s.mu.Lock()
	s.providerCtx = ctx
	initial := s.cfg.Provider
	s.mu.Unlock()
	return s.SwitchProvider(ctx, initial)
}

// Close shuts down the active provider cleanly.
func (s *Server) Close() error {
	s.mu.Lock()
	prov := s.provider
	s.provider = nil
	s.running = false
	s.mu.Unlock()
	if prov != nil {
		return prov.Close()
	}
	return nil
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
	if name == "demo" {
		s.registry.SeedDemoSpeakers()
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
	s.mu.Unlock()

	s.hub.SetProvider(name)
	if prev != nil {
		_ = prev.Close()
	}
	s.hub.PublishProviderStatus(name, "ready", fmt.Sprintf("Active provider switched to %s", name))
	return nil
}

// IngestAudio routes raw PCM16 LE frames from WS clients or local capture to the active provider.
func (s *Server) IngestAudio(ctx context.Context, chunk providers.AudioChunk) error {
	s.mu.RLock()
	prov := s.provider
	s.mu.RUnlock()
	if prov == nil {
		return errors.New("no active provider")
	}
	if chunk.SampleRateHz <= 0 {
		s.mu.RLock()
		chunk.SampleRateHz = s.cfg.SampleRateHz
		s.mu.RUnlock()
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
		Anchor:      raw.Anchor,
		TimestampMs: raw.EndMs,
	})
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
	s.mu.RUnlock()

	translation := raw.Translation
	if !bilingual {
		translation = ""
	}
	if raw.TargetLang != "" {
		targetLang = raw.TargetLang
	}

	s.hub.PublishCaption(hub.CaptionSegment{
		UtteranceID: raw.UtteranceID,
		SpeakerID:   assign.Speaker.ID,
		SpeakerName: assign.Speaker.Name,
		IsSelf:      assign.IsSelf,
		Text:        raw.Text,
		Translation: translation,
		Lang:        raw.Lang,
		TargetLang:  targetLang,
		IsFinal:     raw.IsFinal,
		Confidence:  conf,
		Emotion:     raw.Emotion,
		StartMs:     raw.StartMs,
		EndMs:       raw.EndMs,
		Anchor:      &anchor,
	})
}

// Handler returns the complete HTTP/WS/SSE router with CORS middleware enabled.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/api/v1/health", s.handleHealth)
	mux.HandleFunc("/api/v1/config", s.handleConfig)
	mux.HandleFunc("/api/v1/speakers", s.handleSpeakers)
	mux.HandleFunc("/api/v1/speakers/enroll", s.handleSpeakerEnroll)
	mux.HandleFunc("/api/v1/speakers/", s.handleSpeakerByID)
	mux.HandleFunc("/api/v1/transcript", s.handleTranscript)
	mux.HandleFunc("/api/v1/events", s.handleSSE)
	mux.HandleFunc("/ws/captions", s.handleWebSocket)
	return corsMiddleware(mux)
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

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		return
	}
	s.mu.RLock()
	cfg := s.cfg
	running := s.running
	localURL := s.localASRURL
	s.mu.RUnlock()

	// Booleans only — zero secret values ever leave the daemon.
	avail := providers.EnvStatus(localURL)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":                  true,
		"version":             Version,
		"provider":            cfg.Provider,
		"running":             running,
		"sample_rate_hz":      cfg.SampleRateHz,
		"ws_path":             "/ws/captions",
		"sse_path":            "/api/v1/events",
		"speakers_count":      len(s.registry.List()),
		"segments_count":      s.hub.SegmentCount(),
		"providers_ready":     avail,
		"providers_available": avail,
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
			Provider     *string `json:"provider"`
			TargetLang   *string `json:"target_lang"`
			Bilingual    *bool   `json:"bilingual"`
			VADMode      *string `json:"vad_mode"`
			SampleRateHz *int    `json:"sample_rate_hz"`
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
		providerChanged := req.Provider != nil && strings.TrimSpace(*req.Provider) != "" &&
			!strings.EqualFold(strings.TrimSpace(*req.Provider), s.cfg.Provider)
		s.cfg = nextCfg
		prov := s.provider
		s.mu.Unlock()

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
			"ok":     true,
			"config": finalCfg,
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
	sp, err := s.registry.Enroll(req)
	if err != nil {
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	s.hub.SyncSpeakerMetadata(sp.ID, sp)
	s.hub.PublishSpeakerUpdate(sp)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"speaker": sp,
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
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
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
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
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

	// Send immediate snapshot event.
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

func (s *Server) handleWebSocket(w http.ResponseWriter, r *http.Request) {
	conn, err := s.upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	defer conn.Close()

	channels := 1
	if c, err := strconv.Atoi(r.URL.Query().Get("channels")); err == nil && c == 2 {
		channels = 2
	}

	subCh, unsub := s.hub.Subscribe(128)
	defer unsub()

	directCh := make(chan hub.Event, 32)
	doneCh := make(chan struct{})

	// Single writer goroutine owns all writes to conn to eliminate concurrent write races.
	go func() {
		defer close(doneCh)
		if err := conn.WriteJSON(s.hub.SnapshotEvent()); err != nil {
			return
		}
		for {
			select {
			case ev := <-directCh:
				if err := conn.WriteJSON(ev); err != nil {
					return
				}
			case ev, open := <-subCh:
				if !open {
					return
				}
				if err := conn.WriteJSON(ev); err != nil {
					return
				}
			}
		}
	}()

	sendDirect := func(ev hub.Event) {
		select {
		case directCh <- ev:
		case <-doneCh:
		default:
		}
	}

	for {
		msgType, data, err := conn.ReadMessage()
		if err != nil {
			return
		}
		switch msgType {
		case websocket.BinaryMessage:
			if channels == 2 {
				left, right := diarize.SplitStereoPCM16(data)
				_ = s.IngestAudio(r.Context(), providers.AudioChunk{PCM: left, ChannelHint: "left", TimestampMs: time.Now().UnixMilli()})
				_ = s.IngestAudio(r.Context(), providers.AudioChunk{PCM: right, ChannelHint: "right", TimestampMs: time.Now().UnixMilli()})
			} else {
				_ = s.IngestAudio(r.Context(), providers.AudioChunk{PCM: data, TimestampMs: time.Now().UnixMilli()})
			}
		case websocket.TextMessage:
			s.handleWSControlMessage(r.Context(), data, sendDirect)
		}
	}
}

func (s *Server) handleWSControlMessage(ctx context.Context, raw []byte, sendDirect func(hub.Event)) {
	var msg struct {
		Type         string              `json:"type"`
		PCMB64       string              `json:"pcm_b64"`
		SampleRateHz int                 `json:"sample_rate_hz"`
		ChannelHint  string              `json:"channel_hint"`
		Provider     string              `json:"provider"`
		TargetLang   string              `json:"target_lang"`
		Bilingual    *bool               `json:"bilingual"`
		VADMode      string              `json:"vad_mode"`
		SpeakerID    string              `json:"speaker_id"`
		SourceID     string              `json:"source_id"`
		TargetID     string              `json:"target_id"`
		Name         string              `json:"name"`
		ColorHex     string              `json:"color_hex"`
		Role         diarize.SpeakerRole `json:"role"`
		DurationMs   int                 `json:"duration_ms"`
		AzimuthDeg   float64             `json:"azimuth_deg"`
		ElevationDeg float64             `json:"elevation_deg"`
		DistanceM    float64             `json:"distance_m"`
		Pinned       bool                `json:"pinned"`
		X            float64             `json:"x"`
		Y            float64             `json:"y"`
		Z            float64             `json:"z"`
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

	case "audio.chunk":
		pcm, err := base64.StdEncoding.DecodeString(strings.TrimSpace(msg.PCMB64))
		if err != nil {
			sendDirect(hub.Event{Type: hub.EventError, TsMs: time.Now().UnixMilli(), Message: "invalid base64 audio.chunk"})
			return
		}
		_ = s.IngestAudio(ctx, providers.AudioChunk{
			PCM:          pcm,
			SampleRateHz: msg.SampleRateHz,
			ChannelHint:  msg.ChannelHint,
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
		cfgCopy := s.cfg
		prov := s.provider
		s.mu.Unlock()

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
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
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
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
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
		s.hub.SyncSpeakerMetadata(src, merged)
		s.hub.PublishSpeakerUpdate(merged)

	case "speaker.enroll":
		sp, err := s.registry.Enroll(diarize.EnrollRequest{
			SpeakerID:    msg.SpeakerID,
			Name:         msg.Name,
			Role:         msg.Role,
			DurationMs:   msg.DurationMs,
			PCMB64:       msg.PCMB64,
			SampleRateHz: msg.SampleRateHz,
		})
		if err != nil {
			sendDirect(hub.Event{Type: hub.EventError, TsMs: time.Now().UnixMilli(), Message: err.Error()})
			return
		}
		s.hub.SyncSpeakerMetadata(sp.ID, sp)
		s.hub.PublishSpeakerUpdate(sp)
	}
}

func decodeJSONBody(r *http.Request, dst any) error {
	if r.Body == nil {
		return errors.New("empty request body")
	}
	dec := json.NewDecoder(io.LimitReader(r.Body, 4*1024*1024))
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
