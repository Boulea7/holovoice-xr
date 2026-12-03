package translate

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
)

func TestOpenAICompatOllamaDeepLAndManagerCache(t *testing.T) {
	var oaiCalls atomic.Int32
	oaiSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		oaiCalls.Add(1)
		if r.URL.Path != "/v1/chat/completions" {
			http.NotFound(w, r)
			return
		}
		if r.Header.Get("Authorization") != "Bearer test-oai-key" {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{
			"choices": []map[string]any{{
				"message": map[string]any{"content": "Hello, world!"},
			}},
		})
	}))
	defer oaiSrv.Close()

	mgr := NewManager(Config{
		Provider: "openai",
		BaseURL:  oaiSrv.URL,
		APIKey:   "test-oai-key",
		Model:    "gpt-4o-mini",
	}, nil)
	if !mgr.Ready() || mgr.ProviderName() != "openai" {
		t.Fatalf("expected openai translator ready, got ready=%v name=%s", mgr.Ready(), mgr.ProviderName())
	}

	// Translate zh -> en.
	res, err := mgr.Translate(context.Background(), Request{
		Text:       "你好，世界！",
		SourceLang: "zh",
		TargetLang: "en",
		IsFinal:    true,
	})
	if err != nil || res.Translation != "Hello, world!" {
		t.Fatalf("unexpected openai translation: res=%+v err=%v", res, err)
	}

	// Second identical request hits cache (no extra HTTP call).
	res2, err := mgr.Translate(context.Background(), Request{
		Text:       "你好，世界！",
		SourceLang: "zh",
		TargetLang: "en",
		IsFinal:    true,
	})
	if err != nil || res2.Translation != "Hello, world!" || oaiCalls.Load() != 1 {
		t.Fatalf("expected cache hit with 1 HTTP call, got calls=%d res=%+v err=%v", oaiCalls.Load(), res2, err)
	}

	// Same language zh -> zh short-circuits without calling upstream.
	sameRes, err := mgr.Translate(context.Background(), Request{
		Text:       "你好",
		SourceLang: "zh-CN",
		TargetLang: "zh",
	})
	if err != nil || sameRes.Translation != "" || oaiCalls.Load() != 1 {
		t.Fatalf("expected same-language short-circuit, got res=%+v calls=%d", sameRes, oaiCalls.Load())
	}

	// Local Ollama /api/chat test.
	ollamaSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/chat" {
			http.NotFound(w, r)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{
			"message": map[string]any{"content": "欢迎使用空间字幕"},
		})
	}))
	defer ollamaSrv.Close()

	mgr.UpdateConfig(Config{
		Provider: "ollama",
		BaseURL:  ollamaSrv.URL,
		Model:    "qwen2.5:3b",
	})
	olRes, err := mgr.Translate(context.Background(), Request{
		Text:       "Welcome to spatial captions",
		SourceLang: "en",
		TargetLang: "zh",
	})
	if err != nil || olRes.Translation != "欢迎使用空间字幕" {
		t.Fatalf("unexpected ollama translation: res=%+v err=%v", olRes, err)
	}

	// DeepL v2 /translate test.
	deeplSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "DeepL-Auth-Key test-deepl:fx" {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{
			"translations": []map[string]any{{"text": "Bonjour le monde"}},
		})
	}))
	defer deeplSrv.Close()

	mgr.UpdateConfig(Config{
		Provider: "deepl",
		BaseURL:  deeplSrv.URL,
		APIKey:   "test-deepl:fx",
	})
	dlRes, err := mgr.Translate(context.Background(), Request{
		Text:       "Hello world",
		SourceLang: "en",
		TargetLang: "fr",
	})
	if err != nil || dlRes.Translation != "Bonjour le monde" {
		t.Fatalf("unexpected deepl translation: res=%+v err=%v", dlRes, err)
	}
}
