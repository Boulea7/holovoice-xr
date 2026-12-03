package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/api"
	"github.com/Boulea7/holovoice-xr/engine/internal/auth"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
	"github.com/Boulea7/holovoice-xr/engine/internal/providers"
	"github.com/Boulea7/holovoice-xr/engine/internal/store"
	"github.com/Boulea7/holovoice-xr/engine/internal/translate"
)

func main() {
	var (
		listenAddr      = flag.String("listen", ":9488", "HTTP/WS/SSE listen address (ignored when --no-http is set)")
		providerName    = flag.String("provider", "local", "Active real ASR provider: local | openai | doubao | deepgram")
		ndjson          = flag.Bool("ndjson", false, "Emit live caption & speaker events as NDJSON lines on stdout")
		noHTTP          = flag.Bool("no-http", false, "Run headless without binding an HTTP server (useful with --ndjson)")
		targetLang      = flag.String("target-lang", "en", "Default live translation target language")
		bilingual       = flag.Bool("bilingual", true, "Emit live bilingual translations when a translator backend is configured")
		vadMode         = flag.String("vad-mode", "semantic_vad", "OpenAI VAD mode: semantic_vad | server_vad | client")
		sampleRate      = flag.Int("sample-rate", 16000, "Default ingest PCM16 sample rate in Hz (16000 or 24000)")
		localASRURL     = flag.String("local-asr-url", "", "Local ASR worker endpoint (ws://, unix://, or http://; overrides LOCAL_ASR_URL)")
		localASRHTTPURL = flag.String("local-asr-http-url", "", "Optional local ASR worker HTTP base URL for /health and /v1/embed")
		dbPath          = flag.String("db", "", "SQLite persistence DB path (default ~/.local/share/holovoice/holovoice.db)")
		authMode        = flag.String("auth-mode", "lan", "Auth mode: lan (Bearer on LAN, loopback trusted) | strict | off")
		authToken       = flag.String("auth-token", "", "Optional explicit Bearer token (overrides HOLOVOICE_AUTH_TOKEN / persisted token)")
		translatorProv  = flag.String("translator", "", "Real-time translator backend: auto | local | ollama | mlx | openai | doubao | deepl | none")
		translateURL    = flag.String("translate-url", "", "Translator endpoint URL (e.g. http://127.0.0.1:8080/v1/chat/completions or http://127.0.0.1:11434)")
		translateModel  = flag.String("translate-model", "", "Translator model name")
		noMDNS          = flag.Bool("no-mdns", false, "Disable _holovoice._tcp mDNS LAN advertisement")
		mdnsName        = flag.String("mdns-name", "", "Optional custom mDNS instance name")
		showVersion     = flag.Bool("version", false, "Print daemon version and exit")
	)
	flag.Parse()

	if *showVersion {
		fmt.Printf("holovoice-daemon %s\n", api.Version)
		return
	}

	logger := log.New(os.Stderr, "[holovoice-daemon] ", log.LstdFlags)

	prov := strings.ToLower(strings.TrimSpace(*providerName))
	if prov == "demo" {
		logger.Fatalf("demo provider has been removed; run with --provider local (default), openai, doubao, or deepgram")
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	resolvedLocalURL := *localASRURL
	if resolvedLocalURL == "" {
		resolvedLocalURL = providers.LocalASRConfigFromEnv("").EndpointURL
	}
	resolvedDB := strings.TrimSpace(*dbPath)
	if resolvedDB == "" {
		resolvedDB = store.DefaultDBPath()
	}

	trCfg := translate.ConfigFromEnv()
	if strings.TrimSpace(*translatorProv) != "" {
		trCfg.Provider = strings.TrimSpace(*translatorProv)
	}
	if strings.TrimSpace(*translateURL) != "" {
		trCfg.BaseURL = strings.TrimSpace(*translateURL)
	}
	if strings.TrimSpace(*translateModel) != "" {
		trCfg.Model = strings.TrimSpace(*translateModel)
	}

	srv := api.NewServer(api.Options{
		InitialConfig: hub.RuntimeConfig{
			Provider:       prov,
			TargetLang:     *targetLang,
			Bilingual:      *bilingual,
			VADMode:        *vadMode,
			SampleRateHz:   *sampleRate,
			Translator:     trCfg.Provider,
			TranslateURL:   trCfg.BaseURL,
			TranslateModel: trCfg.Model,
		},
		LocalASRURL:     resolvedLocalURL,
		LocalASRHTTPURL: *localASRHTTPURL,
		DBPath:          resolvedDB,
		AuthMode:        auth.Mode(strings.ToLower(strings.TrimSpace(*authMode))),
		AuthToken:       *authToken,
		TranslatorCfg:   trCfg,
		EnableMDNS:      !*noMDNS && !*noHTTP,
		ListenAddr:      *listenAddr,
		MDNSInstance:    *mdnsName,
	})

	var ndjsonDone chan struct{}
	if *ndjson {
		subCh, unsub := srv.Hub().Subscribe(128)
		ndjsonDone = make(chan struct{})
		enc := json.NewEncoder(os.Stdout)
		_ = enc.Encode(srv.Hub().SnapshotEvent())

		go func() {
			defer func() {
				unsub()
				close(ndjsonDone)
			}()
			for {
				select {
				case <-ctx.Done():
					return
				case ev, open := <-subCh:
					if !open {
						return
					}
					if err := enc.Encode(ev); err != nil {
						return
					}
				}
			}
		}()
	}

	if err := srv.Start(ctx); err != nil {
		logger.Fatalf("failed to start provider %q: %v", prov, err)
	}
	defer func() {
		_ = srv.Close()
	}()

	if *noHTTP {
		logger.Printf("running headless (provider=%s, db=%s, ndjson=%v)", prov, resolvedDB, *ndjson)
		<-ctx.Done()
		if ndjsonDone != nil {
			<-ndjsonDone
		}
		return
	}

	httpServer := &http.Server{
		Addr:              *listenAddr,
		Handler:           srv.Handler(),
		ReadHeaderTimeout: 10 * time.Second,
	}

	errCh := make(chan error, 1)
	go func() {
		logger.Printf("listening on %s (provider=%s, auth=%s, mdns=%v, db=%s, ws=/ws/captions, companion=/companion)",
			*listenAddr, prov, srv.Auth().Mode(), !*noMDNS, resolvedDB)
		if err := httpServer.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			errCh <- err
		}
	}()

	select {
	case <-ctx.Done():
		logger.Printf("shutting down cleanly...")
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		_ = httpServer.Shutdown(shutdownCtx)
	case err := <-errCh:
		logger.Fatalf("http server error: %v", err)
	}
}
