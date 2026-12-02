package sim

import (
	"context"
	"testing"
	"time"
)

func TestSimulatorStreamsBilingualMultiSpeakerTurns(t *testing.T) {
	cfg := Config{
		PartialInterval: time.Millisecond,
		TurnInterval:    time.Millisecond,
		Loop:            false,
		MaxTurns:        4,
		Bilingual:       true,
		TargetLang:      "en",
	}
	s := New(cfg, nil)

	var partials, finals int
	speakers := map[string]bool{}
	langs := map[string]bool{}

	err := s.Run(context.Background(), func(c EmittedCaption) {
		speakers[c.SpeakerID] = true
		langs[c.Lang] = true
		if c.Anchor.DistanceM <= 0 {
			t.Errorf("expected positive anchor distance for %s", c.SpeakerID)
		}
		if c.IsFinal {
			finals++
			if c.Translation == "" {
				t.Errorf("expected bilingual translation on final utterance for %s", c.SpeakerID)
			}
		} else {
			partials++
		}
	})
	if err != nil {
		t.Fatalf("Simulator.Run failed: %v", err)
	}
	if finals != 4 {
		t.Fatalf("expected 4 final utterances, got %d", finals)
	}
	if partials < 4 {
		t.Fatalf("expected progressive partial hypotheses before finals, got %d", partials)
	}
	for _, id := range []string{"me", "alice", "kenji", "mina"} {
		if !speakers[id] {
			t.Errorf("expected speaker %q in first 4 turns", id)
		}
	}
	for _, lang := range []string{"zh", "en", "ja"} {
		if !langs[lang] {
			t.Errorf("expected multilingual %q coverage in demo script", lang)
		}
	}
}
