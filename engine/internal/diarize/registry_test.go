package diarize

import (
	"encoding/base64"
	"encoding/binary"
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

func TestCosineSimilarityAndResampler(t *testing.T) {
	a := NormalizeEmbedding([]float32{3, 4})
	b := NormalizeEmbedding([]float32{6, 8})
	c := NormalizeEmbedding([]float32{-4, 3})

	if sim := CosineSimilarity(a, b); math.Abs(sim-1.0) > 1e-6 {
		t.Fatalf("expected identical direction cosine=1.0, got %f", sim)
	}
	if sim := CosineSimilarity(a, c); math.Abs(sim) > 1e-6 {
		t.Fatalf("expected orthogonal cosine=0.0, got %f", sim)
	}

	pcm16k := makeSinePCM16(440, 0.1, 0.5, 16000) // 1600 samples = 3200 bytes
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
}

func TestEnrollClusterSelfBiasAndHysteresis(t *testing.T) {
	reg := NewRegistry(DefaultOptions())

	// Enroll self voice using base64 PCM16 (low fundamental frequency, near-field loud).
	mePCM := makeSinePCM16(185, 0.4, 0.65, 16000)
	meSp, err := reg.Enroll(EnrollRequest{
		SpeakerID:    "me",
		Name:         "Me",
		Role:         RoleSelf,
		DurationMs:   3000,
		PCMB64:       base64.StdEncoding.EncodeToString(mePCM),
		SampleRateHz: 16000,
	})
	if err != nil {
		t.Fatalf("Enroll failed: %v", err)
	}
	if !meSp.Enrolled || meSp.Role != RoleSelf {
		t.Fatalf("expected enrolled self speaker, got %+v", meSp)
	}

	// Self audio matches enrolled self profile with high confidence.
	meFeats := ExtractPCM16Features(mePCM, 16000)
	resMe := reg.Assign(AssignInput{
		Embedding:   meFeats.Embedding,
		EnergyDB:    meFeats.EnergyDB,
		TimestampMs: 1000,
	})
	if !resMe.IsSelf || resMe.Speaker.ID != "me" {
		t.Fatalf("expected self speaker match, got %+v", resMe)
	}

	// Distant higher-pitched voice after 400ms hysteresis window clusters as a new interlocutor.
	otherPCM := makeSinePCM16(1720, 0.4, 0.20, 16000)
	otherFeats := ExtractPCM16Features(otherPCM, 16000)
	resOther := reg.Assign(AssignInput{
		Embedding:   otherFeats.Embedding,
		EnergyDB:    otherFeats.EnergyDB,
		TimestampMs: 2000,
	})
	if resOther.IsSelf || !resOther.CreatedNew {
		t.Fatalf("expected new interlocutor cluster, got %+v", resOther)
	}

	// Subsequent utterance from the same interlocutor reuses the same cluster ID.
	resOther2 := reg.Assign(AssignInput{
		Embedding:   otherFeats.Embedding,
		EnergyDB:    otherFeats.EnergyDB,
		TimestampMs: 3000,
	})
	if resOther2.Speaker.ID != resOther.Speaker.ID || resOther2.CreatedNew {
		t.Fatalf("expected reuse of %s, got %+v", resOther.Speaker.ID, resOther2)
	}

	// Near-field self-bias helps borderline self embedding win when spoken loudly into headset mic,
	// whereas the same embedding spoken quietly (-35 dBFS) routes to the closer interlocutor.
	regBias := NewRegistry(DefaultOptions())
	_, _ = regBias.Enroll(EnrollRequest{SpeakerID: "me", Name: "Me", Role: RoleSelf, Embedding: []float32{1, 0, 0, 0}})
	_, _ = regBias.Enroll(EnrollRequest{SpeakerID: "guest", Name: "Guest", Role: RoleInterlocutor, Embedding: []float32{0, 1, 0, 0}})
	borderline := NormalizeEmbedding([]float32{0.68, 0.73, 0, 0})
	quiet := regBias.Assign(AssignInput{
		Embedding:   borderline,
		EnergyDB:    -35.0, // Quiet far-field speech -> closer cosine (guest 0.73 > me 0.68)
		TimestampMs: 4000,
	})
	if quiet.IsSelf || quiet.Speaker.ID != "guest" {
		t.Fatalf("expected far-field quiet speech to select guest, got %+v", quiet)
	}
	biased := regBias.Assign(AssignInput{
		Embedding:   borderline,
		EnergyDB:    -12.0, // Strong near-field headset voice -> me gets +0.14 bias (0.82 > 0.73)
		TimestampMs: 5000,
	})
	if !biased.IsSelf || biased.Speaker.ID != "me" {
		t.Fatalf("expected near-field self-bias to select me, got %+v", biased)
	}

	// Anti-flicker hysteresis retains active speaker inside 400ms for small margin differences.
	regHyst := NewRegistry(Options{
		SimilarityThreshold: 0.70,
		HysteresisMs:        400,
		HysteresisMargin:    0.15,
	})
	_, _ = regHyst.Enroll(EnrollRequest{SpeakerID: "alice", Name: "Alice", Role: RoleInterlocutor, Embedding: []float32{1, 0, 0, 0}})
	_, _ = regHyst.Enroll(EnrollRequest{SpeakerID: "bob", Name: "Bob", Role: RoleInterlocutor, Embedding: []float32{0.8, 0.6, 0, 0}})
	r1 := regHyst.Assign(AssignInput{Embedding: []float32{1, 0, 0, 0}, TimestampMs: 1000})
	if r1.Speaker.ID != "alice" {
		t.Fatalf("expected alice, got %s", r1.Speaker.ID)
	}
	r2 := regHyst.Assign(AssignInput{Embedding: []float32{0.89, 0.45, 0, 0}, TimestampMs: 1150})
	if r2.Speaker.ID != "alice" {
		t.Fatalf("expected hysteresis to keep alice within 150ms, got %s", r2.Speaker.ID)
	}
}

func TestRenameMergeAndAnchorSmoothing(t *testing.T) {
	reg := NewRegistry(DefaultOptions())
	reg.SeedDemoSpeakers()

	newName := "Alice Chen"
	updated, err := reg.Update("alice", UpdateSpeakerRequest{Name: &newName})
	if err != nil || updated.Name != "Alice Chen" {
		t.Fatalf("expected renamed Alice Chen, got %+v err=%v", updated, err)
	}

	// Merge mina into kenji.
	merged, err := reg.Merge("mina", "kenji")
	if err != nil {
		t.Fatalf("Merge failed: %v", err)
	}
	if merged.ID != "kenji" {
		t.Fatalf("expected merged target kenji, got %s", merged.ID)
	}
	if _, exists := reg.Get("mina"); exists {
		t.Fatal("expected source speaker mina to be removed after merge")
	}

	// Unpinned anchor moves smoothly (EMA); tiny jitter < 8cm stays locked; pinned snaps immediately.
	before, _ := reg.Get("alice")
	tinyMove := before.Anchor
	tinyMove.X += 0.02 // 2cm < 8cm deadband
	tinyMove.DistanceM = 0
	afterTiny, err := reg.SetAnchor("alice", tinyMove)
	if err != nil {
		t.Fatalf("SetAnchor tiny failed: %v", err)
	}
	if afterTiny.Anchor.X != before.Anchor.X {
		t.Fatalf("expected <8cm jitter to stay filtered, got X=%f vs %f", afterTiny.Anchor.X, before.Anchor.X)
	}

	pinned := Anchor3D{AzimuthDeg: -40, ElevationDeg: 5, DistanceM: 1.5, Pinned: true}
	afterPin, err := reg.SetAnchor("alice", pinned)
	if err != nil {
		t.Fatalf("SetAnchor pinned failed: %v", err)
	}
	if !afterPin.Anchor.Pinned || math.Abs(afterPin.Anchor.AzimuthDeg-(-40)) > 0.1 || afterPin.Anchor.Z >= 0 {
		t.Fatalf("expected snapped pinned anchor with negative Z forward, got %+v", afterPin.Anchor)
	}
}
