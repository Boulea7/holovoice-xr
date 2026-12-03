package translate

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"
)

// Request specifies a real-time subtitle translation call.
type Request struct {
	Text       string
	SourceLang string
	TargetLang string
	IsFinal    bool
}

// Result contains the translated subtitle output.
type Result struct {
	Translation string
	Provider    string
	LatencyMs   int64
}

// Translator defines a pluggable real-time translation backend.
type Translator interface {
	Name() string
	Ready() bool
	Translate(ctx context.Context, req Request) (Result, error)
}

// Config configures the decoupled real-time Translator stage.
// All credentials strictly come from env vars or runtime injection (never hardcoded).
type Config struct {
	Provider   string // auto | local | mlx | openai-compat | ollama | openai | doubao | deepl | none
	BaseURL    string // Local OpenAI-compat / MLX / llama.cpp / Ollama / custom endpoint URL
	Model      string // Model name for LLM-based translation
	APIKey     string // Explicit API key override (optional)
	Timeout    time.Duration
	HTTPClient *http.Client
}

// ConfigFromEnv builds Translator Config from environment variables without storing any secrets in code.
func ConfigFromEnv() Config {
	prov := strings.ToLower(strings.TrimSpace(os.Getenv("HOLOVOICE_TRANSLATOR")))
	if prov == "" {
		prov = "auto"
	}
	baseURL := strings.TrimSpace(os.Getenv("HOLOVOICE_TRANSLATE_URL"))
	if baseURL == "" {
		baseURL = strings.TrimSpace(os.Getenv("LOCAL_TRANSLATE_URL"))
	}
	model := strings.TrimSpace(os.Getenv("HOLOVOICE_TRANSLATE_MODEL"))
	apiKey := strings.TrimSpace(os.Getenv("HOLOVOICE_TRANSLATE_API_KEY"))

	return Config{
		Provider: prov,
		BaseURL:  baseURL,
		Model:    model,
		APIKey:   apiKey,
		Timeout:  6 * time.Second,
	}
}

// NormalizeLang reduces language tags (e.g. "zh-CN", "ZH", "en-US") to short base ISO codes.
func NormalizeLang(lang string) string {
	s := strings.ToLower(strings.TrimSpace(lang))
	if s == "" || s == "auto" || s == "multi" {
		return ""
	}
	if idx := strings.IndexAny(s, "-_"); idx > 0 {
		s = s[:idx]
	}
	switch s {
	case "cmn", "yue", "zh":
		return "zh"
	default:
		return s
	}
}

func displayLanguageName(code string) string {
	switch NormalizeLang(code) {
	case "zh":
		return "Simplified Chinese"
	case "en":
		return "English"
	case "ja":
		return "Japanese"
	case "ko":
		return "Korean"
	case "fr":
		return "French"
	case "de":
		return "German"
	case "es":
		return "Spanish"
	default:
		if strings.TrimSpace(code) == "" {
			return "English"
		}
		return code
	}
}

// Build constructs a concrete Translator for the given Config.
func Build(cfg Config) Translator {
	timeout := cfg.Timeout
	if timeout <= 0 {
		timeout = 6 * time.Second
	}
	client := cfg.HTTPClient
	if client == nil {
		client = &http.Client{Timeout: timeout}
	}

	prov := strings.ToLower(strings.TrimSpace(cfg.Provider))
	if prov == "" {
		prov = "auto"
	}

	switch prov {
	case "none", "off", "disabled":
		return noopTranslator{name: "none"}

	case "local", "mlx", "openai-compat":
		base := strings.TrimSpace(cfg.BaseURL)
		if base == "" {
			base = strings.TrimSpace(os.Getenv("LOCAL_TRANSLATE_URL"))
		}
		if base == "" {
			base = "http://127.0.0.1:8080/v1/chat/completions"
		}
		model := strings.TrimSpace(cfg.Model)
		if model == "" {
			model = strings.TrimSpace(os.Getenv("LOCAL_TRANSLATE_MODEL"))
		}
		if model == "" {
			model = "HY-MT1.5-1.8B"
		}
		return &OpenAICompatTranslator{
			name:    prov,
			baseURL: normalizeChatCompletionsURL(base),
			model:   model,
			apiKey:  strings.TrimSpace(cfg.APIKey),
			client:  client,
		}

	case "ollama":
		base := strings.TrimSpace(cfg.BaseURL)
		if base == "" {
			base = strings.TrimSpace(os.Getenv("OLLAMA_URL"))
		}
		if base == "" {
			base = "http://127.0.0.1:11434"
		}
		model := strings.TrimSpace(cfg.Model)
		if model == "" {
			model = strings.TrimSpace(os.Getenv("OLLAMA_TRANSLATE_MODEL"))
		}
		if model == "" {
			model = strings.TrimSpace(os.Getenv("OLLAMA_MODEL"))
		}
		if model == "" {
			model = "qwen2.5:3b"
		}
		return &OllamaTranslator{
			baseURL: strings.TrimRight(base, "/"),
			model:   model,
			client:  client,
		}

	case "openai":
		key := strings.TrimSpace(cfg.APIKey)
		if key == "" {
			key = strings.TrimSpace(os.Getenv("OPENAI_API_KEY"))
		}
		base := strings.TrimSpace(cfg.BaseURL)
		if base == "" {
			base = strings.TrimSpace(os.Getenv("OPENAI_BASE_URL"))
		}
		if base == "" {
			base = "https://api.openai.com/v1/chat/completions"
		}
		model := strings.TrimSpace(cfg.Model)
		if model == "" {
			model = strings.TrimSpace(os.Getenv("OPENAI_TRANSLATE_MODEL"))
		}
		if model == "" {
			model = "gpt-4o-mini"
		}
		return &OpenAICompatTranslator{
			name:        "openai",
			baseURL:     normalizeChatCompletionsURL(base),
			model:       model,
			apiKey:      key,
			requireKey:  true,
			client:      client,
		}

	case "doubao":
		key := strings.TrimSpace(cfg.APIKey)
		if key == "" {
			key = strings.TrimSpace(os.Getenv("DOUBAO_ARK_API_KEY"))
		}
		if key == "" {
			key = strings.TrimSpace(os.Getenv("ARK_API_KEY"))
		}
		base := strings.TrimSpace(cfg.BaseURL)
		if base == "" {
			base = strings.TrimSpace(os.Getenv("DOUBAO_ARK_BASE_URL"))
		}
		if base == "" {
			base = "https://ark.cn-beijing.volces.com/api/v3/chat/completions"
		}
		model := strings.TrimSpace(cfg.Model)
		if model == "" {
			model = strings.TrimSpace(os.Getenv("DOUBAO_TRANSLATE_MODEL"))
		}
		if model == "" {
			model = "doubao-1-5-lite-32k-250115"
		}
		return &OpenAICompatTranslator{
			name:       "doubao",
			baseURL:    normalizeChatCompletionsURL(base),
			model:      model,
			apiKey:     key,
			requireKey: true,
			client:     client,
		}

	case "deepl":
		key := strings.TrimSpace(cfg.APIKey)
		if key == "" {
			key = strings.TrimSpace(os.Getenv("DEEPL_API_KEY"))
		}
		base := strings.TrimSpace(cfg.BaseURL)
		if base == "" {
			base = strings.TrimSpace(os.Getenv("DEEPL_API_URL"))
		}
		if base == "" {
			if strings.HasSuffix(key, ":fx") {
				base = "https://api-free.deepl.com/v2/translate"
			} else {
				base = "https://api.deepl.com/v2/translate"
			}
		}
		return &DeepLTranslator{
			baseURL: base,
			apiKey:  key,
			client:  client,
		}

	case "auto":
		// Priority: explicit local URL -> configured Ollama -> Cloud OpenAI -> Doubao Ark -> DeepL -> none.
		if strings.TrimSpace(cfg.BaseURL) != "" || strings.TrimSpace(os.Getenv("LOCAL_TRANSLATE_URL")) != "" {
			sub := cfg
			sub.Provider = "local"
			return Build(sub)
		}
		if strings.TrimSpace(os.Getenv("OLLAMA_URL")) != "" || strings.TrimSpace(os.Getenv("OLLAMA_TRANSLATE_MODEL")) != "" {
			sub := cfg
			sub.Provider = "ollama"
			return Build(sub)
		}
		if strings.TrimSpace(os.Getenv("OPENAI_API_KEY")) != "" {
			sub := cfg
			sub.Provider = "openai"
			return Build(sub)
		}
		if strings.TrimSpace(os.Getenv("DOUBAO_ARK_API_KEY")) != "" || strings.TrimSpace(os.Getenv("ARK_API_KEY")) != "" {
			sub := cfg
			sub.Provider = "doubao"
			return Build(sub)
		}
		if strings.TrimSpace(os.Getenv("DEEPL_API_KEY")) != "" {
			sub := cfg
			sub.Provider = "deepl"
			return Build(sub)
		}
		return noopTranslator{name: "unconfigured"}

	default:
		return noopTranslator{name: prov}
	}
}

func normalizeChatCompletionsURL(raw string) string {
	u := strings.TrimRight(strings.TrimSpace(raw), "/")
	if strings.HasSuffix(u, "/chat/completions") {
		return u
	}
	if strings.HasSuffix(u, "/v1") || strings.HasSuffix(u, "/v3") {
		return u + "/chat/completions"
	}
	return u + "/v1/chat/completions"
}

type noopTranslator struct {
	name string
}

func (n noopTranslator) Name() string { return n.name }
func (n noopTranslator) Ready() bool  { return false }
func (n noopTranslator) Translate(_ context.Context, _ Request) (Result, error) {
	return Result{}, errors.New("translator not configured")
}

// OpenAICompatTranslator supports local llama.cpp/MLX/vLLM servers plus Cloud OpenAI & Volcengine Doubao Ark.
type OpenAICompatTranslator struct {
	name       string
	baseURL    string
	model      string
	apiKey     string
	requireKey bool
	client     *http.Client
}

func (t *OpenAICompatTranslator) Name() string { return t.name }
func (t *OpenAICompatTranslator) Ready() bool {
	if t.baseURL == "" {
		return false
	}
	if t.requireKey && t.apiKey == "" {
		return false
	}
	return true
}

func (t *OpenAICompatTranslator) Translate(ctx context.Context, req Request) (Result, error) {
	if !t.Ready() {
		return Result{}, fmt.Errorf("translator %s not configured", t.name)
	}
	start := time.Now()
	targetName := displayLanguageName(req.TargetLang)
	sysPrompt := fmt.Sprintf(
		"You are a low-latency real-time subtitle translator. Translate the input utterance faithfully and naturally into %s. Output ONLY the translated text with no quotes, explanations, or prefixes.",
		targetName,
	)

	payload := map[string]any{
		"model":       t.model,
		"temperature": 0.1,
		"stream":      false,
		"messages": []map[string]string{
			{"role": "system", "content": sysPrompt},
			{"role": "user", "content": req.Text},
		},
	}
	body, err := json.Marshal(payload)
	if err != nil {
		return Result{}, err
	}

	httpReq, err := http.NewRequestWithContext(ctx, http.MethodPost, t.baseURL, bytes.NewReader(body))
	if err != nil {
		return Result{}, err
	}
	httpReq.Header.Set("Content-Type", "application/json")
	if t.apiKey != "" {
		httpReq.Header.Set("Authorization", "Bearer "+t.apiKey)
	}

	resp, err := t.client.Do(httpReq)
	if err != nil {
		return Result{}, fmt.Errorf("%s translate request: %w", t.name, err)
	}
	defer resp.Body.Close()

	raw, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return Result{}, err
	}
	if resp.StatusCode >= 300 {
		return Result{}, fmt.Errorf("%s translate HTTP %d", t.name, resp.StatusCode)
	}

	var parsed struct {
		Choices []struct {
			Message struct {
				Content string `json:"content"`
			} `json:"message"`
		} `json:"choices"`
	}
	if err := json.Unmarshal(raw, &parsed); err != nil {
		return Result{}, fmt.Errorf("%s decode response: %w", t.name, err)
	}
	if len(parsed.Choices) == 0 {
		return Result{}, fmt.Errorf("%s returned empty choices", t.name)
	}
	out := strings.TrimSpace(parsed.Choices[0].Message.Content)
	return Result{
		Translation: out,
		Provider:    t.name,
		LatencyMs:   time.Since(start).Milliseconds(),
	}, nil
}

// OllamaTranslator translates via local Ollama /api/chat.
type OllamaTranslator struct {
	baseURL string
	model   string
	client  *http.Client
}

func (t *OllamaTranslator) Name() string { return "ollama" }
func (t *OllamaTranslator) Ready() bool  { return t.baseURL != "" && t.model != "" }

func (t *OllamaTranslator) Translate(ctx context.Context, req Request) (Result, error) {
	start := time.Now()
	targetName := displayLanguageName(req.TargetLang)
	payload := map[string]any{
		"model":  t.model,
		"stream": false,
		"options": map[string]any{
			"temperature": 0.1,
		},
		"messages": []map[string]string{
			{
				"role":    "system",
				"content": fmt.Sprintf("Translate the input subtitle into %s. Return ONLY the translated text without commentary.", targetName),
			},
			{"role": "user", "content": req.Text},
		},
	}
	body, err := json.Marshal(payload)
	if err != nil {
		return Result{}, err
	}
	httpReq, err := http.NewRequestWithContext(ctx, http.MethodPost, t.baseURL+"/api/chat", bytes.NewReader(body))
	if err != nil {
		return Result{}, err
	}
	httpReq.Header.Set("Content-Type", "application/json")

	resp, err := t.client.Do(httpReq)
	if err != nil {
		return Result{}, fmt.Errorf("ollama translate request: %w", err)
	}
	defer resp.Body.Close()

	raw, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return Result{}, err
	}
	if resp.StatusCode >= 300 {
		return Result{}, fmt.Errorf("ollama translate HTTP %d", resp.StatusCode)
	}
	var parsed struct {
		Message struct {
			Content string `json:"content"`
		} `json:"message"`
		Response string `json:"response"`
	}
	if err := json.Unmarshal(raw, &parsed); err != nil {
		return Result{}, err
	}
	out := strings.TrimSpace(parsed.Message.Content)
	if out == "" {
		out = strings.TrimSpace(parsed.Response)
	}
	return Result{
		Translation: out,
		Provider:    "ollama",
		LatencyMs:   time.Since(start).Milliseconds(),
	}, nil
}

// DeepLTranslator calls DeepL v2 /translate API.
type DeepLTranslator struct {
	baseURL string
	apiKey  string
	client  *http.Client
}

func (t *DeepLTranslator) Name() string { return "deepl" }
func (t *DeepLTranslator) Ready() bool  { return t.baseURL != "" && t.apiKey != "" }

func (t *DeepLTranslator) Translate(ctx context.Context, req Request) (Result, error) {
	if !t.Ready() {
		return Result{}, errors.New("deepl translator requires DEEPL_API_KEY")
	}
	start := time.Now()
	target := mapDeepLTargetLang(req.TargetLang)
	payload := map[string]any{
		"text":        []string{req.Text},
		"target_lang": target,
	}
	if src := mapDeepLSourceLang(req.SourceLang); src != "" {
		payload["source_lang"] = src
	}
	body, err := json.Marshal(payload)
	if err != nil {
		return Result{}, err
	}
	httpReq, err := http.NewRequestWithContext(ctx, http.MethodPost, t.baseURL, bytes.NewReader(body))
	if err != nil {
		return Result{}, err
	}
	httpReq.Header.Set("Content-Type", "application/json")
	httpReq.Header.Set("Authorization", "DeepL-Auth-Key "+t.apiKey)

	resp, err := t.client.Do(httpReq)
	if err != nil {
		return Result{}, fmt.Errorf("deepl translate request: %w", err)
	}
	defer resp.Body.Close()

	raw, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return Result{}, err
	}
	if resp.StatusCode >= 300 {
		return Result{}, fmt.Errorf("deepl translate HTTP %d", resp.StatusCode)
	}
	var parsed struct {
		Translations []struct {
			Text string `json:"text"`
		} `json:"translations"`
	}
	if err := json.Unmarshal(raw, &parsed); err != nil {
		return Result{}, err
	}
	if len(parsed.Translations) == 0 {
		return Result{}, errors.New("deepl returned empty translations")
	}
	return Result{
		Translation: strings.TrimSpace(parsed.Translations[0].Text),
		Provider:    "deepl",
		LatencyMs:   time.Since(start).Milliseconds(),
	}, nil
}

func mapDeepLTargetLang(lang string) string {
	switch NormalizeLang(lang) {
	case "zh":
		return "ZH-HANS"
	case "en":
		return "EN-US"
	case "ja":
		return "JA"
	case "ko":
		return "KO"
	case "fr":
		return "FR"
	case "de":
		return "DE"
	case "es":
		return "ES"
	default:
		return strings.ToUpper(strings.TrimSpace(lang))
	}
}

func mapDeepLSourceLang(lang string) string {
	switch NormalizeLang(lang) {
	case "zh":
		return "ZH"
	case "en":
		return "EN"
	case "ja":
		return "JA"
	case "ko":
		return "KO"
	case "fr":
		return "FR"
	case "de":
		return "DE"
	case "es":
		return "ES"
	default:
		return ""
	}
}

// Manager wraps a live-swappable Translator with bounded caching and same-language short-circuiting.
type Manager struct {
	mu       sync.RWMutex
	cfg      Config
	tr       Translator
	cache    map[string]string
	cacheOrd []string
	maxCache int
}

// NewManager creates a Translator Manager with caching.
func NewManager(cfg Config, custom Translator) *Manager {
	tr := custom
	if tr == nil {
		tr = Build(cfg)
	}
	return &Manager{
		cfg:      cfg,
		tr:       tr,
		cache:    make(map[string]string),
		maxCache: 512,
	}
}

// UpdateConfig hot-swaps the active translation provider/URL/model cleanly.
func (m *Manager) UpdateConfig(cfg Config) {
	tr := Build(cfg)
	m.mu.Lock()
	m.cfg = cfg
	m.tr = tr
	m.mu.Unlock()
}

// Ready reports whether a real translation backend is configured.
func (m *Manager) Ready() bool {
	if m == nil {
		return false
	}
	m.mu.RLock()
	tr := m.tr
	m.mu.RUnlock()
	return tr != nil && tr.Ready()
}

// ProviderName returns the active translator provider name.
func (m *Manager) ProviderName() string {
	if m == nil {
		return "none"
	}
	m.mu.RLock()
	tr := m.tr
	m.mu.RUnlock()
	if tr == nil {
		return "none"
	}
	return tr.Name()
}

// Status returns safe non-secret translator status for /api/v1/health.
func (m *Manager) Status(targetLang string, bilingual bool) map[string]any {
	m.mu.RLock()
	tr := m.tr
	model := m.cfg.Model
	m.mu.RUnlock()
	name := "none"
	ready := false
	if tr != nil {
		name = tr.Name()
		ready = tr.Ready()
	}
	return map[string]any{
		"provider":    name,
		"ready":       ready,
		"model":       model,
		"target_lang": targetLang,
		"bilingual":   bilingual,
	}
}

// Translate translates req.Text into req.TargetLang unless source==target or translator is unconfigured.
func (m *Manager) Translate(ctx context.Context, req Request) (Result, error) {
	text := strings.TrimSpace(req.Text)
	target := NormalizeLang(req.TargetLang)
	source := NormalizeLang(req.SourceLang)
	if text == "" || target == "" {
		return Result{}, nil
	}
	// Avoid pointless translation when utterance is already in the target language.
	if source != "" && source == target {
		return Result{}, nil
	}

	cacheKey := source + "|" + target + "|" + text
	m.mu.RLock()
	if hit, ok := m.cache[cacheKey]; ok {
		tr := m.tr
		m.mu.RUnlock()
		provName := ""
		if tr != nil {
			provName = tr.Name()
		}
		return Result{Translation: hit, Provider: provName}, nil
	}
	tr := m.tr
	m.mu.RUnlock()

	if tr == nil || !tr.Ready() {
		return Result{}, nil
	}

	res, err := tr.Translate(ctx, Request{
		Text:       text,
		SourceLang: source,
		TargetLang: target,
		IsFinal:    req.IsFinal,
	})
	if err != nil {
		return Result{}, err
	}
	if strings.TrimSpace(res.Translation) != "" {
		m.mu.Lock()
		if _, exists := m.cache[cacheKey]; !exists {
			if len(m.cacheOrd) >= m.maxCache {
				evict := m.cacheOrd[0]
				m.cacheOrd = m.cacheOrd[1:]
				delete(m.cache, evict)
			}
			m.cacheOrd = append(m.cacheOrd, cacheKey)
		}
		m.cache[cacheKey] = res.Translation
		m.mu.Unlock()
	}
	return res, nil
}
