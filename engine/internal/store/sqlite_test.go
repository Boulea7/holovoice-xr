package store

import (
	"math"
	"path/filepath"
	"testing"

	"github.com/Boulea7/holovoice-xr/engine/internal/diarize"
	"github.com/Boulea7/holovoice-xr/engine/internal/hub"
)

func TestSQLitePersistenceSpeakersAliasesAndTranscripts(t *testing.T) {
	dbPath := filepath.Join(t.TempDir(), "holovoice.db")
	st, err := Open(dbPath)
	if err != nil {
		t.Fatalf("Open sqlite failed: %v", err)
	}

	emb := make([]float32, diarize.CAMPlusPlusEmbeddingDim)
	for i := range emb {
		emb[i] = float32(i+1) / 192.0
	}
	emb = diarize.NormalizeEmbedding(emb)

	snap1 := diarize.SpeakerSnapshot{
		Speaker: diarize.Speaker{
			ID:          "me",
			Name:        "Me",
			Role:        diarize.RoleSelf,
			ColorHex:    "#38BDF8",
			Enrolled:    true,
			Confidence:  0.96,
			Anchor:      diarize.Anchor3D{AzimuthDeg: 0, ElevationDeg: -14, DistanceM: 0.65, Pinned: true}.NormalizeCoords(),
			LastSpokeMs: 1000,
		},
		Embedding: emb,
		Samples:   3,
	}
	if err := st.UpsertSpeaker(snap1); err != nil {
		t.Fatalf("UpsertSpeaker me failed: %v", err)
	}

	snap2 := diarize.SpeakerSnapshot{
		Speaker: diarize.Speaker{
			ID:          "spk-1",
			Name:        "Speaker 1",
			Role:        diarize.RoleInterlocutor,
			ColorHex:    "#A78BFA",
			Enrolled:    false,
			Confidence:  0.88,
			Anchor:      diarize.Anchor3D{AzimuthDeg: -22, ElevationDeg: 1, DistanceM: 1.8}.NormalizeCoords(),
			LastSpokeMs: 1200,
		},
		Embedding: emb,
		Samples:   2,
	}
	if err := st.UpsertSpeaker(snap2); err != nil {
		t.Fatalf("UpsertSpeaker spk-1 failed: %v", err)
	}

	// Merge spk-2 -> spk-1 with alias persistence.
	if err := st.RecordMerge("spk-2", snap2); err != nil {
		t.Fatalf("RecordMerge failed: %v", err)
	}

	seg := hub.CaptionSegment{
		ID:          "seg-1",
		UtteranceID: "utt-1",
		SpeakerID:   "spk-1",
		SpeakerName: "Speaker 1",
		IsSelf:      false,
		SourceRole:  diarize.SourceRoleInterlocutorMic,
		ComputeTier: "phone_companion",
		Text:        "你好，我们开始测试吧。",
		Translation: "Hello, let's begin the test.",
		Lang:        "zh",
		TargetLang:  "en",
		IsFinal:     true,
		Confidence:  0.94,
		StartMs:     2000,
		EndMs:       3200,
	}
	if err := st.UpsertSegment(seg); err != nil {
		t.Fatalf("UpsertSegment failed: %v", err)
	}

	if err := st.SetMeta("pairing_token", "test-token-value"); err != nil {
		t.Fatalf("SetMeta failed: %v", err)
	}
	if err := st.Close(); err != nil {
		t.Fatalf("Close failed: %v", err)
	}

	// Re-open from disk and verify full round-trip persistence.
	st2, err := Open(dbPath)
	if err != nil {
		t.Fatalf("Re-open sqlite failed: %v", err)
	}
	defer st2.Close()

	snaps, aliases, err := st2.LoadSpeakers()
	if err != nil {
		t.Fatalf("LoadSpeakers failed: %v", err)
	}
	if len(snaps) != 2 {
		t.Fatalf("expected 2 persisted speakers, got %d", len(snaps))
	}
	if len(snaps[0].Embedding) != diarize.CAMPlusPlusEmbeddingDim {
		t.Fatalf("expected 192-dim persisted embedding, got %d", len(snaps[0].Embedding))
	}
	if math.Abs(diarize.CosineSimilarity(snaps[0].Embedding, emb)-1.0) > 1e-5 {
		t.Fatal("persisted 192-dim CAM++ embedding drift detected")
	}
	if aliases["spk-2"] != "spk-1" {
		t.Fatalf("expected persisted alias spk-2 -> spk-1, got %+v", aliases)
	}

	segs, err := st2.LoadRecentSegments(50)
	if err != nil {
		t.Fatalf("LoadRecentSegments failed: %v", err)
	}
	if len(segs) != 1 || segs[0].Translation != "Hello, let's begin the test." || segs[0].SourceRole != diarize.SourceRoleInterlocutorMic {
		t.Fatalf("unexpected persisted segments: %+v", segs)
	}

	tok, ok, err := st2.GetMeta("pairing_token")
	if err != nil || !ok || tok != "test-token-value" {
		t.Fatalf("unexpected persisted meta: tok=%q ok=%v err=%v", tok, ok, err)
	}
}
