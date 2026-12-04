package diarize

import (
	"context"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"math"
	"testing"
)

func makeSinePCM16(freqHz float64, durSec float64, amp float64, sampleRate int) []byte {
	n := int(float64(sampleRate) * durSec)
	out := make([]byte, n*2)
	for i := 0; i < n; i++ {
		v := amp * math.Sin(2.0*math.Pi*freqHz*float64(i)/float64(sampleRate))
		s := int16(clamp(v*32767.0, -32768, 32767))
		binary.LittleEndian.PutUint16(out[i*2:i*2+2], uint16(s))
	}
	return out
}

func makeUnit192(axis int) []float32 {
	v := make([]float32, CAMPlusPlusEmbeddingDim)
	v[axis%CAMPlusPlusEmbeddingDim] = 1.0
	return v
}

func makeBlend192(a, b []float32, wa, wb float32) []float32 {
	v := make([]float32, CAMPlusPlusEmbeddingDim)
	for i := range v {
		v[i] = a[i]*wa + b[i]*wb
	}
	return NormalizeEmbedding(v)
}

type stubCAMExtractor struct {
	fn func(ctx context.Context, pcm []byte, sampleRateHz int) ([]float32, error)
}

func (s stubCAMExtractor) ExtractEmbedding(ctx context.Context, pcm []byte, sampleRateHz int) ([]float32, error) {
	return s.fn(ctx, pcm, sampleRateHz)
}

func TestCosineSimilarityResamplerAndStereoMix(t *testing.T) {
	a := NormalizeEmbedding([]float32{3, 4})
	b := NormalizeEmbedding([]float32{6, 8})
	c := NormalizeEmbedding([]float32{-4, 3})

	if sim := CosineSimilarity(a, b); math.Abs(sim-1.0) > 1e-6 {
		t.Fatalf("expected identical direction cosine=1.0, got %f", sim)
	}
	if sim := CosineSimilarity(a, c); math.Abs(sim) > 1e-6 {
		t.Fatalf("expected orthogonal cosine=0.0, got %f", sim)
	}

	pcm16k := makeSinePCM16(440, 0.1, 0.5, 16000)
	pcm24k := ResamplePCM16Mono(pcm16k, 16000, 24000)
	if len(pcm24k) != 2400*2 {
		t.Fatalf("expected 4800 bytes at 24kHz, got %d", len(pcm24k))
	}

	left := makeSinePCM16(200, 0.05, 0.5, 16000)
	right := makeSinePCM16(900, 0.05, 0.5, 16000)
	stereo := make([]byte, len(left)+len(right))
	for i := 0; i < len(left)/2; i++ {
		stereo[i*4] = left[i*2]
		stereo[i*4+1] = left[i*2+1]
		stereo[i*4+2] = right[i*2]
		stereo[i*4+3] = right[i*2+1]
	}
	gotL, gotR := SplitStereoPCM16(stereo)
	if string(gotL) != string(left) || string(gotR) != string(right) {
		t.Fatal("stereo PCM16 split mismatch")
	}
	mixed := MixStereoToMonoPCM16(left, right)
	if len(mixed) != len(left) {
		t.Fatalf("expected mixed mono len %d, got %d", len(left), len(mixed))
	}
}

func TestRegistryStartsEmptyAndRejectsEmptyOrInvalidEnrollment(t *testing.T) {
	reg := NewRegistry(DefaultOptions())
	if got := reg.List(); len(got) != 0 {
		t.Fatalf("registry must start empty with zero demo speakers, got %d", len(got))
	}

	// Empty PCM & empty embedding must fail (no fake basis embeddings).
	if _, err := reg.Enroll(EnrollRequest{SpeakerID: "me", Name: "Me"}); !errors.Is(err, ErrEmptyEnrollmentAudio) {
		t.Fatalf("expected ErrEmptyEnrollmentAudio, got %v", err)
	}

	// All-zero silent PCM must fail.
	silent := make([]byte, 16000*2) // 1s of zeros
	if _, err := reg.Enroll(EnrollRequest{
		SpeakerID:    "me",
		PCMB64:       base64.StdEncoding.EncodeToString(silent),
		SampleRateHz: 16000,
	}); !errors.Is(err, ErrEnrollmentSilent) {
		t.Fatalf("expected ErrEnrollmentSilent for zero PCM, got %v", err)
	}

	// Too-short PCM must fail.
	short := makeSinePCM16(220, 0.1, 0.5, 16000)
	if _, err := reg.Enroll(EnrollRequest{
		SpeakerID:    "me",
		RawPCM:       short,
		SampleRateHz: 16000,
	}); !errors.Is(err, ErrEnrollmentTooShort) {
		t.Fatalf("expected ErrEnrollmentTooShort, got %v", err)
	}

	// Wrong embedding dimension (e.g. legacy 32-dim Goertzel) must fail.
	if _, err := reg.Enroll(EnrollRequest{
		SpeakerID: "me",
		Embedding: make([]float32, 32),
	}); !errors.Is(err, ErrInvalidEmbeddingDim) {
		t.Fatalf("expected ErrInvalidEmbeddingDim for 32-dim vector, got %v", err)
	}

	// Real PCM without a CAM++ extractor configured must fail explicitly.
	realPCM := makeSinePCM16(220, 1.0, 0.5, 16000)
	if _, err := reg.Enroll(EnrollRequest{
		SpeakerID:    "me",
		RawPCM:       realPCM,
		SampleRateHz: 16000,
	}); !errors.Is(err, ErrEmbedderUnavailable) {
		t.Fatalf("expected ErrEmbedderUnavailable when extractor nil, got %v", err)
	}
}

func TestUnified192DimCAMPlusPlusEnrollmentDiarizationAndInterlocutorMic(t *testing.T) {
	vecMe := makeUnit192(0)
	vecOther := makeUnit192(1)
	vecGuest := makeUnit192(2)

	reg := NewRegistry(Options{
		Extractor: stubCAMExtractor{
			fn: func(_ context.Context, _ []byte, _ int) ([]float32, error) {
				return vecMe, nil
			},
		},
	})

	// Enroll self via real non-silent PCM forwarded to CAM++ extractor.
	mePCM := makeSinePCM16(185, 1.0, 0.65, 16000)
	meSp, err := reg.Enroll(EnrollRequest{
		SpeakerID:    "me",
		Name:         "Me",
		Role:         RoleSelf,
		PCMB64:       base64.StdEncoding.EncodeToString(mePCM),
		SampleRateHz: 16000,
	})
	if err != nil {
		t.Fatalf("Enroll failed: %v", err)
	}
	if !meSp.Enrolled || meSp.Role != RoleSelf {
		t.Fatalf("expected enrolled self speaker, got %+v", meSp)
	}

	// Matching 192-dim CAM++ vector assigns to "me".
	resMe := reg.Assign(AssignInput{
		Embedding:   vecMe,
		EnergyDB:    -15.0,
		DurationMs:  1500,
		TimestampMs: 1000,
	})
	if !resMe.IsSelf || resMe.Speaker.ID != "me" {
		t.Fatalf("expected self speaker match, got %+v", resMe)
	}

	// Orthogonal 192-dim vector with >=1.0s duration creates Speaker 1.
	resOther := reg.Assign(AssignInput{
		Embedding:   vecOther,
		EnergyDB:    -28.0,
		DurationMs:  1400,
		TimestampMs: 2000,
	})
	if resOther.IsSelf || !resOther.CreatedNew || resOther.Speaker.ID != "spk-1" {
		t.Fatalf("expected new interlocutor spk-1, got %+v", resOther)
	}

	// Short <1.0s utterance does NOT spawn a spurious new cluster when another cluster exists.
	resShort := reg.Assign(AssignInput{
		Embedding:   vecGuest,
		EnergyDB:    -28.0,
		DurationMs:  400,
		TimestampMs: 2500,
	})
	if resShort.CreatedNew {
		t.Fatalf("short 400ms utterance must not spawn a new cluster, got %+v", resShort)
	}

	// Phone Companion mic (source_role="interlocutor_mic") NEVER assigns to "me" even if loud or similar!
	resPhone := reg.Assign(AssignInput{
		Embedding:   vecMe,
		EnergyDB:    -8.0,
		SourceRole:  SourceRoleInterlocutorMic,
		DurationMs:  1500,
		TimestampMs: 4000,
	})
	if resPhone.IsSelf || resPhone.Speaker.Role == RoleSelf {
		t.Fatalf("interlocutor_mic must never assign to self, got %+v", resPhone)
	}

	// Near-field self-bias helps borderline wearer speech win on headset mic.
	regBias := NewRegistry(DefaultOptions())
	_, _ = regBias.Enroll(EnrollRequest{SpeakerID: "me", Name: "Me", Role: RoleSelf, Embedding: vecMe})
	_, _ = regBias.Enroll(EnrollRequest{SpeakerID: "guest", Name: "Guest", Role: RoleInterlocutor, Embedding: vecOther})
	borderline := makeBlend192(vecMe, vecOther, 0.68, 0.73)
	quiet := regBias.Assign(AssignInput{
		Embedding:   borderline,
		EnergyDB:    -35.0,
		DurationMs:  1500,
		TimestampMs: 5000,
	})
	if quiet.IsSelf || quiet.Speaker.ID != "guest" {
		t.Fatalf("expected quiet far-field to select guest, got %+v", quiet)
	}
	biased := regBias.Assign(AssignInput{
		Embedding:   borderline,
		EnergyDB:    -12.0,
		DurationMs:  1500,
		TimestampMs: 6000,
	})
	if !biased.IsSelf || biased.Speaker.ID != "me" {
		t.Fatalf("expected loud near-field to select me, got %+v", biased)
	}
}

func TestRenameMergeAliasesAndAnchorSmoothing(t *testing.T) {
	reg := NewRegistry(DefaultOptions())
	_, err := reg.Enroll(EnrollRequest{SpeakerID: "spk-1", Name: "Speaker 1", Role: RoleInterlocutor, Embedding: makeUnit192(5)})
	if err != nil {
		t.Fatalf("enroll spk-1: %v", err)
	}
	_, err = reg.Enroll(EnrollRequest{SpeakerID: "spk-2", Name: "Speaker 2", Role: RoleInterlocutor, Embedding: makeUnit192(6)})
	if err != nil {
		t.Fatalf("enroll spk-2: %v", err)
	}

	newName := "Zhang San"
	updated, err := reg.Update("spk-1", UpdateSpeakerRequest{Name: &newName})
	if err != nil || updated.Name != "Zhang San" {
		t.Fatalf("expected renamed Zhang San, got %+v err=%v", updated, err)
	}

	merged, err := reg.Merge("spk-2", "spk-1")
	if err != nil {
		t.Fatalf("Merge failed: %v", err)
	}
	if merged.ID != "spk-1" || len(merged.Aliases) != 1 || merged.Aliases[0] != "spk-2" {
		t.Fatalf("expected merged spk-1 with alias spk-2, got %+v", merged)
	}

	// Alias resolution routes old ID hints cleanly to merged target.
	got, ok := reg.Get("spk-2")
	if !ok || got.ID != "spk-1" {
		t.Fatalf("expected alias lookup spk-2 -> spk-1, got %+v ok=%v", got, ok)
	}

	// Unpinned anchor filters <8cm jitter; pinned snaps immediately.
	before, _ := reg.Get("spk-1")
	tinyMove := before.Anchor
	tinyMove.X += 0.02
	tinyMove.DistanceM = 0
	afterTiny, err := reg.SetAnchor("spk-1", tinyMove)
	if err != nil {
		t.Fatalf("SetAnchor tiny failed: %v", err)
	}
	if afterTiny.Anchor.X != before.Anchor.X {
		t.Fatalf("expected <8cm jitter filtered, got X=%f vs %f", afterTiny.Anchor.X, before.Anchor.X)
	}

	pinned := Anchor3D{AzimuthDeg: -40, ElevationDeg: 5, DistanceM: 1.5, Pinned: true}
	afterPin, err := reg.SetAnchor("spk-1", pinned)
	if err != nil {
		t.Fatalf("SetAnchor pinned failed: %v", err)
	}
	if !afterPin.Anchor.Pinned || math.Abs(afterPin.Anchor.AzimuthDeg-(-40)) > 0.1 || afterPin.Anchor.Z >= 0 {
		t.Fatalf("expected snapped pinned anchor, got %+v", afterPin.Anchor)
	}
}

func TestUpsertExternalSpeakerGetOrCreateAndRename(t *testing.T) {
	reg := NewRegistry(DefaultOptions())

	sp, created := reg.UpsertExternalSpeaker("", "", nil)
	if !created || sp.ID != "agent" || sp.Name != "Agent" || sp.Role != RoleInterlocutor {
		t.Fatalf("expected default agent speaker created, got %+v created=%v", sp, created)
	}
	if !sp.Active {
		t.Fatal("external speaker should be active so spatial cards render the push")
	}

	// Same stable id reuses the record and updates a provided display name.
	sp2, created2 := reg.UpsertExternalSpeaker("agent", "Assistant", nil)
	if created2 || sp2.ID != "agent" || sp2.Name != "Assistant" {
		t.Fatalf("expected reuse + rename, got %+v created=%v", sp2, created2)
	}
	if len(reg.List()) != 1 {
		t.Fatalf("expected exactly one speaker, got %d", len(reg.List()))
	}

	// A pinned anchor is stored on creation; an unpinned anchor on an existing
	// speaker is normalized through the same anchor path.
	anchor := Anchor3D{AzimuthDeg: 12, ElevationDeg: 0, DistanceM: 2.0, Pinned: true}
	sp3, created3 := reg.UpsertExternalSpeaker("cli-pusher", "CLI", &anchor)
	if !created3 || !sp3.Anchor.Pinned || sp3.Anchor.AzimuthDeg != 12 {
		t.Fatalf("expected new pinned external speaker, got %+v created=%v", sp3, created3)
	}

	// The wearer id "me" stays the self role.
	me, createdMe := reg.UpsertExternalSpeaker("me", "", nil)
	if !createdMe || me.Role != RoleSelf {
		t.Fatalf("expected me as self, got %+v created=%v", me, createdMe)
	}
}
