package hub

import (
	"encoding/json"
	"strings"
	"testing"
	"time"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
)

func testUnit192(axis int) []float32 {
	v := make([]float32, diarize.CAMPlusPlusEmbeddingDim)
	v[axis%diarize.CAMPlusPlusEmbeddingDim] = 1.0
	return v
}

func TestHubPartialToFinalFanoutAndReattribution(t *testing.T) {
	reg := diarize.NewRegistry(diarize.DefaultOptions())
	_, err := reg.Enroll(diarize.EnrollRequest{
		SpeakerID: "spk-1",
		Name:      "Speaker 1",
		Role:      diarize.RoleInterlocutor,
		Embedding: testUnit192(1),
	})
	if err != nil {
		t.Fatalf("Enroll failed: %v", err)
	}
	h := New(reg, "local")

	ch1, unsub1 := h.Subscribe(16)
	defer unsub1()
	ch2, unsub2 := h.Subscribe(16)
	defer unsub2()

	start := int64(1700000000000)
	partial := h.PublishCaption(CaptionSegment{
		UtteranceID: "utt-1",
		SpeakerID:   "spk-1",
		SpeakerName: "Speaker 1",
		IsSelf:      false,
		Text:        "Hello spatial",
		Lang:        "en",
		IsFinal:     false,
		Confidence:  0.85,
		StartMs:     start,
		EndMs:       start + 400,
	})

	final := h.PublishCaption(CaptionSegment{
		UtteranceID: "utt-1",
		SpeakerID:   "spk-1",
		SpeakerName: "Speaker 1",
		IsSelf:      false,
		Text:        "Hello spatial captions!",
		Translation: "你好，空间字幕！",
		Lang:        "en",
		TargetLang:  "zh",
		IsFinal:     true,
		Confidence:  0.96,
		StartMs:     start + 500, // should keep original start
		EndMs:       start + 1500,
	})

	if partial.ID != final.ID {
		t.Fatalf("expected partial->final to preserve segment ID (%s vs %s)", partial.ID, final.ID)
	}
	if final.StartMs != start {
		t.Fatalf("expected preserved StartMs=%d, got %d", start, final.StartMs)
	}
	if h.SegmentCount() != 1 {
		t.Fatalf("expected 1 stored segment after partial->final upsert, got %d", h.SegmentCount())
	}

	// Both subscribers receive partial then final.
	for i, ch := range []<-chan Event{ch1, ch2} {
		select {
		case ev := <-ch:
			if ev.Type != EventCaptionPartial {
				t.Fatalf("sub %d expected caption.partial, got %s", i, ev.Type)
			}
		case <-time.After(time.Second):
			t.Fatalf("sub %d timed out waiting for partial", i)
		}
		select {
		case ev := <-ch:
			if ev.Type != EventCaptionFinal || ev.Segment == nil || ev.Segment.Text != "Hello spatial captions!" {
				t.Fatalf("sub %d unexpected final event: %+v", i, ev)
			}
		case <-time.After(time.Second):
			t.Fatalf("sub %d timed out waiting for final", i)
		}
	}

	// Rename/merge speaker metadata propagates across stored segments.
	newName := "Zhang San"
	sp, err := reg.Update("spk-1", diarize.UpdateSpeakerRequest{Name: &newName})
	if err != nil {
		t.Fatalf("Update failed: %v", err)
	}
	if count := h.SyncSpeakerMetadata("spk-1", sp); count != 1 {
		t.Fatalf("expected 1 updated segment, got %d", count)
	}

	// Search transcript by query and self filter.
	found := h.SearchTranscript(TranscriptFilter{Query: "空间字幕"})
	if len(found) != 1 || found[0].SpeakerName != "Zhang San" {
		t.Fatalf("unexpected search results: %+v", found)
	}
	onlySelf := true
	if len(h.SearchTranscript(TranscriptFilter{SelfOnly: &onlySelf})) != 0 {
		t.Fatal("expected 0 self-only results")
	}
}

func TestTranscriptExports(t *testing.T) {
	base := int64(1700000000000)
	segs := []CaptionSegment{
		{
			ID:          "seg-1",
			UtteranceID: "utt-1",
			SpeakerID:   "spk-1",
			SpeakerName: "Zhang San",
			Text:        "Welcome to HoloVoice XR.",
			Translation: "欢迎使用 HoloVoice XR。",
			Lang:        "en",
			IsFinal:     true,
			StartMs:     base,
			EndMs:       base + 2300,
		},
		{
			ID:          "seg-2",
			UtteranceID: "utt-2",
			SpeakerID:   "me",
			SpeakerName: "Me",
			IsSelf:      true,
			Text:        "字幕非常清晰。",
			Translation: "The captions are crystal clear.",
			Lang:        "zh",
			IsFinal:     true,
			StartMs:     base + 3000,
			EndMs:       base + 5200,
		},
	}

	srt := ExportSRT(segs)
	if !strings.Contains(srt, "00:00:00,000 --> 00:00:02,300") || !strings.Contains(srt, "Zhang San: Welcome to HoloVoice XR.") || !strings.Contains(srt, "欢迎使用 HoloVoice XR。") {
		t.Fatalf("unexpected SRT output:\n%s", srt)
	}

	vtt := ExportVTT(segs)
	if !strings.HasPrefix(vtt, "WEBVTT\n\n") || !strings.Contains(vtt, "00:00:03.000 --> 00:00:05.200") || !strings.Contains(vtt, "<v Me>字幕非常清晰。") {
		t.Fatalf("unexpected VTT output:\n%s", vtt)
	}

	md := ExportMarkdown(segs)
	if !strings.Contains(md, "# HoloVoice XR Session Transcript") || !strings.Contains(md, "**[00:03] Me (Self)** `[zh]`") || !strings.Contains(md, "> The captions are crystal clear.") {
		t.Fatalf("unexpected Markdown output:\n%s", md)
	}

	rawJSON, err := ExportJSON(segs)
	if err != nil {
		t.Fatalf("ExportJSON failed: %v", err)
	}
	var parsed struct {
		Count    int              `json:"count"`
		Segments []CaptionSegment `json:"segments"`
	}
	if err := json.Unmarshal(rawJSON, &parsed); err != nil {
		t.Fatalf("invalid exported JSON: %v", err)
	}
	if parsed.Count != 2 || len(parsed.Segments) != 2 {
		t.Fatalf("unexpected exported JSON count=%d len=%d", parsed.Count, len(parsed.Segments))
	}
}
