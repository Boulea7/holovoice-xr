package hub

import (
	"reflect"
	"testing"
)

func TestNormalizeEventIDsMapsStableAndRawTags(t *testing.T) {
	got := NormalizeEventIDs(
		"laughter",
		"<|Applause|>",
		"bgm",
		"aed",
		"event_unk",
		"music", // duplicate of the bgm mapping, must collapse
		"",
		"   ",
		"<|UnknownSound|>",
		"nonsense",
	)
	want := []string{
		EventLaughter,
		EventApplause,
		EventMusic,
		EventAudioEvent,
		EventOther,
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("NormalizeEventIDs = %#v, want %#v", got, want)
	}
}

func TestNormalizeEventIDsEmpty(t *testing.T) {
	if got := NormalizeEventIDs(); got == nil || len(got) != 0 {
		t.Fatalf("expected empty non-nil slice, got %#v", got)
	}
	if got := NormalizeEventIDs("   ", "<|Nope|>"); len(got) != 0 {
		t.Fatalf("expected no ids for unknown tokens, got %#v", got)
	}
}

func TestNormalizeOneEventAcceptsWrappedStableIDs(t *testing.T) {
	cases := map[string]string{
		"LAUGHTER":     EventLaughter,
		"<|Laughter|>": EventLaughter,
		" Applause ":   EventApplause,
		"<|BGM|>":       EventMusic,
		"aed":          EventAudioEvent,
		"event_unk":    EventOther,
		"speech":       "",
		"":             "",
	}
	for raw, want := range cases {
		if got := normalizeOneEvent(raw); got != want {
			t.Errorf("normalizeOneEvent(%q) = %q, want %q", raw, got, want)
		}
	}
}
