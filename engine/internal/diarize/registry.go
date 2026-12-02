package diarize

import (
	"encoding/base64"
	"errors"
	"fmt"
	"math"
	"sort"
	"strings"
	"sync"
	"time"
)

var (
	ErrSpeakerNotFound = errors.New("speaker not found")
	ErrInvalidMerge    = errors.New("cannot merge speaker into itself")
)

var defaultPalette = []string{
	"#A78BFA", // Violet
	"#34D399", // Emerald
	"#F472B6", // Pink
	"#FBBF24", // Amber
	"#60A5FA", // Blue
	"#FB923C", // Orange
	"#2DD4BF", // Teal
}

// Options tunes online speaker diarization and self-vs-other routing.
type Options struct {
	SimilarityThreshold  float64 // Minimum cosine similarity to match an existing speaker (default 0.72)
	SelfEnergyBias       float64 // Bonus added to enrolled self speaker when audio energy exceeds NearFieldThresholdDB (default 0.14)
	NearFieldThresholdDB float64 // dBFS threshold considered near-field headset mic speech (default -20.0 dBFS)
	HysteresisMs         int64   // Anti-flicker window in ms preventing rapid speaker flip-flop (default 400ms)
	HysteresisMargin     float64 // Score margin required to override active speaker inside HysteresisMs (default 0.12)
	CentroidEMA          float64 // Running centroid update weight for matched utterances (default 0.15)
	AnchorEMA            float64 // Spatial anchor EMA smoothing factor (default 0.15)
	AnchorDeadbandM      float64 // Spatial anchor deadband in meters (default 0.08m)
}

// DefaultOptions returns production-calibrated spatial diarization defaults.
func DefaultOptions() Options {
	return Options{
		SimilarityThreshold:  0.72,
		SelfEnergyBias:       0.14,
		NearFieldThresholdDB: -20.0,
		HysteresisMs:         400,
		HysteresisMargin:     0.12,
		CentroidEMA:          0.15,
		AnchorEMA:            0.15,
		AnchorDeadbandM:      0.08,
	}
}

type speakerRecord struct {
	speaker   Speaker
	embedding []float32
	samples   int
}

// Registry maintains the session's speaker roster, voiceprint centroids, and 3D spatial anchors.
type Registry struct {
	mu            sync.RWMutex
	opts          Options
	records       map[string]*speakerRecord
	order         []string
	nextAutoIndex int
	lastActiveID  string
	lastActiveMs  int64
}

// NewRegistry initializes a speaker registry with the provided options.
func NewRegistry(opts Options) *Registry {
	defaults := DefaultOptions()
	if opts.SimilarityThreshold <= 0 {
		opts.SimilarityThreshold = defaults.SimilarityThreshold
	}
	if opts.SelfEnergyBias == 0 {
		opts.SelfEnergyBias = defaults.SelfEnergyBias
	}
	if opts.NearFieldThresholdDB == 0 {
		opts.NearFieldThresholdDB = defaults.NearFieldThresholdDB
	}
	if opts.HysteresisMs <= 0 {
		opts.HysteresisMs = defaults.HysteresisMs
	}
	if opts.HysteresisMargin <= 0 {
		opts.HysteresisMargin = defaults.HysteresisMargin
	}
	if opts.CentroidEMA <= 0 {
		opts.CentroidEMA = defaults.CentroidEMA
	}
	if opts.AnchorEMA <= 0 {
		opts.AnchorEMA = defaults.AnchorEMA
	}
	if opts.AnchorDeadbandM <= 0 {
		opts.AnchorDeadbandM = defaults.AnchorDeadbandM
	}
	return &Registry{
		opts:    opts,
		records: make(map[string]*speakerRecord),
	}
}

// SeedDemoSpeakers populates the canonical 4-speaker XR meeting scene (Me, Alice, Kenji, Mina).
func (r *Registry) SeedDemoSpeakers() []Speaker {
	r.mu.Lock()
	defer r.mu.Unlock()

	seeds := []struct {
		sp  Speaker
		emb []float32
	}{
		{
			sp: Speaker{
				ID:         "me",
				Name:       "Me",
				Role:       RoleSelf,
				ColorHex:   "#38BDF8",
				Enrolled:   true,
				Confidence: 0.97,
				Anchor: Anchor3D{
					AzimuthDeg:   0,
					ElevationDeg: -14,
					DistanceM:    0.65,
					Pinned:       true,
				}.NormalizeCoords(),
			},
			emb: deterministicBasisEmbedding(0, defaultAcousticEmbeddingDim),
		},
		{
			sp: Speaker{
				ID:         "alice",
				Name:       "Alice",
				Role:       RoleInterlocutor,
				ColorHex:   "#A78BFA",
				Enrolled:   true,
				Confidence: 0.94,
				Anchor: Anchor3D{
					AzimuthDeg:   -26,
					ElevationDeg: 2,
					DistanceM:    1.75,
					Pinned:       false,
				}.NormalizeCoords(),
			},
			emb: deterministicBasisEmbedding(1, defaultAcousticEmbeddingDim),
		},
		{
			sp: Speaker{
				ID:         "kenji",
				Name:       "Kenji",
				Role:       RoleInterlocutor,
				ColorHex:   "#34D399",
				Enrolled:   true,
				Confidence: 0.92,
				Anchor: Anchor3D{
					AzimuthDeg:   22,
					ElevationDeg: 1,
					DistanceM:    1.85,
					Pinned:       false,
				}.NormalizeCoords(),
			},
			emb: deterministicBasisEmbedding(2, defaultAcousticEmbeddingDim),
		},
		{
			sp: Speaker{
				ID:         "mina",
				Name:       "Mina",
				Role:       RoleInterlocutor,
				ColorHex:   "#F472B6",
				Enrolled:   true,
				Confidence: 0.91,
				Anchor: Anchor3D{
					AzimuthDeg:   48,
					ElevationDeg: 0,
					DistanceM:    2.1,
					Pinned:       false,
				}.NormalizeCoords(),
			},
			emb: deterministicBasisEmbedding(3, defaultAcousticEmbeddingDim),
		},
	}

	out := make([]Speaker, 0, len(seeds))
	for _, s := range seeds {
		if existing, ok := r.records[s.sp.ID]; ok {
			out = append(out, existing.speaker)
			continue
		}
		r.records[s.sp.ID] = &speakerRecord{
			speaker:   s.sp,
			embedding: s.emb,
			samples:   3,
		}
		r.order = append(r.order, s.sp.ID)
		out = append(out, s.sp)
	}
	return out
}

// List returns all speakers in stable order (self first, then creation order).
func (r *Registry) List() []Speaker {
	r.mu.RLock()
	defer r.mu.RUnlock()

	out := make([]Speaker, 0, len(r.records))
	for _, id := range r.order {
		if rec, ok := r.records[id]; ok {
			out = append(out, rec.speaker)
		}
	}
	sort.SliceStable(out, func(i, j int) bool {
		if out[i].Role == RoleSelf && out[j].Role != RoleSelf {
			return true
		}
		if out[j].Role == RoleSelf && out[i].Role != RoleSelf {
			return false
		}
		return false
	})
	return out
}

// Get returns a speaker by ID.
func (r *Registry) Get(id string) (Speaker, bool) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	rec, ok := r.records[id]
	if !ok {
		return Speaker{}, false
	}
	return rec.speaker, true
}

// Enroll creates or updates a speaker voiceprint from raw PCM16, base64 PCM16, or a direct embedding.
func (r *Registry) Enroll(req EnrollRequest) (Speaker, error) {
	r.mu.Lock()
	defer r.mu.Unlock()

	id := strings.TrimSpace(req.SpeakerID)
	if id == "" {
		id = "me"
	}
	name := strings.TrimSpace(req.Name)
	role := req.Role
	if role == "" {
		if id == "me" {
			role = RoleSelf
		} else {
			role = RoleInterlocutor
		}
	}
	if name == "" {
		if role == RoleSelf {
			name = "Me"
		} else {
			name = strings.ToUpper(id[:1]) + id[1:]
		}
	}

	var emb []float32
	if len(req.Embedding) > 0 {
		emb = NormalizeEmbedding(req.Embedding)
	} else {
		pcm := req.RawPCM
		if len(pcm) == 0 && strings.TrimSpace(req.PCMB64) != "" {
			decoded, err := base64.StdEncoding.DecodeString(strings.TrimSpace(req.PCMB64))
			if err != nil {
				return Speaker{}, fmt.Errorf("invalid pcm_b64: %w", err)
			}
			pcm = decoded
		}
		if len(pcm) > 0 {
			sr := req.SampleRateHz
			if sr <= 0 {
				sr = 16000
			}
			feats := ExtractPCM16Features(pcm, sr)
			emb = feats.Embedding
		} else {
			// Allow zero-audio UI onboarding simulation in demo mode with a deterministic unique basis vector.
			emb = deterministicBasisEmbedding(len(r.records)+7, defaultAcousticEmbeddingDim)
		}
	}

	confidence := 0.96
	if req.DurationMs > 0 && req.DurationMs < 1500 {
		confidence = 0.86
	}

	nowMs := time.Now().UnixMilli()
	if rec, exists := r.records[id]; exists {
		if req.Name != "" {
			rec.speaker.Name = name
		}
		if req.Role != "" {
			rec.speaker.Role = role
		}
		if req.ColorHex != "" {
			rec.speaker.ColorHex = req.ColorHex
		}
		if req.Anchor != nil {
			rec.speaker.Anchor = req.Anchor.NormalizeCoords()
		}
		rec.speaker.Enrolled = true
		rec.speaker.Confidence = confidence
		rec.speaker.LastSpokeMs = nowMs
		if len(emb) > 0 {
			if len(rec.embedding) == len(emb) {
				rec.embedding = blendEmbeddings(rec.embedding, emb, 0.5)
			} else {
				rec.embedding = emb
			}
		}
		rec.samples++
		return rec.speaker, nil
	}

	color := req.ColorHex
	if color == "" {
		if role == RoleSelf {
			color = "#38BDF8"
		} else {
			color = defaultPalette[len(r.records)%len(defaultPalette)]
		}
	}

	anchor := defaultAnchorForSpeaker(role, len(r.records))
	if req.Anchor != nil {
		anchor = req.Anchor.NormalizeCoords()
	}

	sp := Speaker{
		ID:          id,
		Name:        name,
		Role:        role,
		ColorHex:    color,
		Enrolled:    true,
		Confidence:  confidence,
		Anchor:      anchor,
		Active:      false,
		LastSpokeMs: nowMs,
	}
	r.records[id] = &speakerRecord{
		speaker:   sp,
		embedding: emb,
		samples:   1,
	}
	r.order = append(r.order, id)
	return sp, nil
}

// Update modifies a speaker's name, color, or role.
func (r *Registry) Update(id string, req UpdateSpeakerRequest) (Speaker, error) {
	r.mu.Lock()
	defer r.mu.Unlock()

	rec, ok := r.records[id]
	if !ok {
		return Speaker{}, ErrSpeakerNotFound
	}
	if req.Name != nil && strings.TrimSpace(*req.Name) != "" {
		rec.speaker.Name = strings.TrimSpace(*req.Name)
	}
	if req.ColorHex != nil && strings.TrimSpace(*req.ColorHex) != "" {
		rec.speaker.ColorHex = strings.TrimSpace(*req.ColorHex)
	}
	if req.Role != nil && (*req.Role == RoleSelf || *req.Role == RoleInterlocutor) {
		rec.speaker.Role = *req.Role
	}
	return rec.speaker, nil
}

// Merge merges sourceID into targetID, combining voiceprint centroids weighted by sample count
// and deleting sourceID from the registry.
func (r *Registry) Merge(sourceID, targetID string) (Speaker, error) {
	r.mu.Lock()
	defer r.mu.Unlock()

	if sourceID == targetID {
		return Speaker{}, ErrInvalidMerge
	}
	src, ok := r.records[sourceID]
	if !ok {
		return Speaker{}, fmt.Errorf("source %w: %s", ErrSpeakerNotFound, sourceID)
	}
	dst, ok := r.records[targetID]
	if !ok {
		return Speaker{}, fmt.Errorf("target %w: %s", ErrSpeakerNotFound, targetID)
	}

	total := max(src.samples+dst.samples, 1)
	if len(src.embedding) > 0 && len(src.embedding) == len(dst.embedding) {
		weightSrc := float64(src.samples) / float64(total)
		dst.embedding = blendEmbeddings(dst.embedding, src.embedding, weightSrc)
	} else if len(dst.embedding) == 0 && len(src.embedding) > 0 {
		dst.embedding = append([]float32(nil), src.embedding...)
	}
	dst.samples = total
	if src.speaker.Enrolled {
		dst.speaker.Enrolled = true
	}
	if src.speaker.LastSpokeMs > dst.speaker.LastSpokeMs {
		dst.speaker.LastSpokeMs = src.speaker.LastSpokeMs
	}
	if src.speaker.Confidence > dst.speaker.Confidence {
		dst.speaker.Confidence = src.speaker.Confidence
	}

	delete(r.records, sourceID)
	newOrder := make([]string, 0, len(r.order))
	for _, id := range r.order {
		if id != sourceID {
			newOrder = append(newOrder, id)
		}
	}
	r.order = newOrder
	if r.lastActiveID == sourceID {
		r.lastActiveID = targetID
	}
	return dst.speaker, nil
}

// SetAnchor updates a speaker's 3D spatial anchor. Unpinned updates apply EMA smoothing.
func (r *Registry) SetAnchor(id string, anchor Anchor3D) (Speaker, error) {
	r.mu.Lock()
	defer r.mu.Unlock()

	rec, ok := r.records[id]
	if !ok {
		return Speaker{}, ErrSpeakerNotFound
	}
	if anchor.Pinned || (rec.speaker.Anchor.DistanceM == 0 && rec.speaker.Anchor.X == 0 && rec.speaker.Anchor.Z == 0) {
		rec.speaker.Anchor = anchor.NormalizeCoords()
	} else {
		rec.speaker.Anchor = SmoothAnchor(rec.speaker.Anchor, anchor, r.opts.AnchorEMA, r.opts.AnchorDeadbandM)
	}
	return rec.speaker, nil
}

// Assign routes an utterance to the best matching speaker using explicit hints, stereo channel hints,
// cosine similarity against stored centroids, near-field energy self-bias, and anti-flicker hysteresis.
func (r *Registry) Assign(in AssignInput) AssignResult {
	r.mu.Lock()
	defer r.mu.Unlock()

	ts := in.TimestampMs
	if ts <= 0 {
		ts = time.Now().UnixMilli()
	}

	// 1. Explicit speaker hint (used by simulator, dual-TX stereo split, or upstream diarizer IDs).
	if hint := strings.TrimSpace(in.SpeakerHint); hint != "" {
		if rec, ok := r.records[hint]; ok {
			if len(in.Embedding) > 0 && len(in.Embedding) == len(rec.embedding) {
				rec.embedding = blendEmbeddings(rec.embedding, NormalizeEmbedding(in.Embedding), r.opts.CentroidEMA)
				rec.samples++
			}
			if in.Anchor != nil && !rec.speaker.Anchor.Pinned {
				rec.speaker.Anchor = SmoothAnchor(rec.speaker.Anchor, *in.Anchor, r.opts.AnchorEMA, r.opts.AnchorDeadbandM)
			}
			r.markActiveLocked(rec.speaker.ID, ts)
			return AssignResult{
				Speaker:    rec.speaker,
				Confidence: maxFloat(rec.speaker.Confidence, 0.90),
				IsSelf:     rec.speaker.Role == RoleSelf,
			}
		}
		// Create speaker from hint.
		role := RoleInterlocutor
		if hint == "me" || (in.IsSelfHint != nil && *in.IsSelfHint) {
			role = RoleSelf
		}
		name := strings.TrimSpace(in.SpeakerName)
		if name == "" {
			if role == RoleSelf {
				name = "Me"
			} else {
				name = strings.ToUpper(hint[:1]) + hint[1:]
			}
		}
		sp := r.createSpeakerLocked(hint, name, role, NormalizeEmbedding(in.Embedding), in.Anchor, 0.90, ts)
		r.markActiveLocked(sp.ID, ts)
		return AssignResult{
			Speaker:    sp,
			Confidence: sp.Confidence,
			IsSelf:     sp.Role == RoleSelf,
			CreatedNew: true,
		}
	}

	// 2. Dual-TX USB stereo channel hint ("left" = self headset mic).
	if strings.EqualFold(in.ChannelHint, "left") {
		if selfRec := r.findSelfLocked(); selfRec != nil {
			r.markActiveLocked(selfRec.speaker.ID, ts)
			return AssignResult{
				Speaker:    selfRec.speaker,
				Confidence: 0.96,
				IsSelf:     true,
			}
		}
		sp := r.createSpeakerLocked("me", "Me", RoleSelf, NormalizeEmbedding(in.Embedding), in.Anchor, 0.95, ts)
		r.markActiveLocked(sp.ID, ts)
		return AssignResult{
			Speaker:    sp,
			Confidence: 0.95,
			IsSelf:     true,
			CreatedNew: true,
		}
	}

	// 3. Embedding cosine similarity matching + near-field self-bias + anti-flicker hysteresis.
	normEmb := NormalizeEmbedding(in.Embedding)
	if len(normEmb) > 0 && len(r.records) > 0 {
		bestID := ""
		bestScore := -2.0
		bestRawSim := -2.0
		lastActiveScore := -2.0

		for _, id := range r.order {
			rec := r.records[id]
			if len(rec.embedding) != len(normEmb) {
				continue
			}
			sim := CosineSimilarity(rec.embedding, normEmb)
			score := sim
			// Near-field self-bias: headset wearer's own voice arrives significantly louder at the near-field mic.
			if rec.speaker.Role == RoleSelf && in.EnergyDB != 0 && in.EnergyDB >= r.opts.NearFieldThresholdDB {
				score = math.Min(1.0, score+r.opts.SelfEnergyBias)
			}
			if id == r.lastActiveID {
				lastActiveScore = score
			}
			if score > bestScore {
				bestScore = score
				bestRawSim = sim
				bestID = id
			}
		}

		// Anti-flicker hysteresis: keep current speaker inside 400ms unless challenger beats by margin.
		if bestID != "" && r.lastActiveID != "" && bestID != r.lastActiveID {
			if ts-r.lastActiveMs < r.opts.HysteresisMs && lastActiveScore >= r.opts.SimilarityThreshold*0.85 {
				if bestScore-lastActiveScore < r.opts.HysteresisMargin {
					bestID = r.lastActiveID
					bestScore = lastActiveScore
				}
			}
		}

		if bestID != "" && bestScore >= r.opts.SimilarityThreshold {
			rec := r.records[bestID]
			rec.embedding = blendEmbeddings(rec.embedding, normEmb, r.opts.CentroidEMA)
			rec.samples++
			conf := round2(clamp(math.Max(bestRawSim, bestScore), 0.50, 0.99))
			rec.speaker.Confidence = conf
			if in.Anchor != nil && !rec.speaker.Anchor.Pinned {
				rec.speaker.Anchor = SmoothAnchor(rec.speaker.Anchor, *in.Anchor, r.opts.AnchorEMA, r.opts.AnchorDeadbandM)
			}
			r.markActiveLocked(rec.speaker.ID, ts)
			return AssignResult{
				Speaker:    rec.speaker,
				Confidence: conf,
				IsSelf:     rec.speaker.Role == RoleSelf,
			}
		}
	}

	// 4. Fallback when no embedding is present: near-field energy self-bias or explicit IsSelfHint.
	if len(normEmb) == 0 {
		if (in.IsSelfHint != nil && *in.IsSelfHint) || (in.EnergyDB != 0 && in.EnergyDB >= r.opts.NearFieldThresholdDB) {
			if selfRec := r.findSelfLocked(); selfRec != nil {
				r.markActiveLocked(selfRec.speaker.ID, ts)
				return AssignResult{
					Speaker:    selfRec.speaker,
					Confidence: 0.88,
					IsSelf:     true,
				}
			}
		}
		if r.lastActiveID != "" {
			if rec, ok := r.records[r.lastActiveID]; ok {
				r.markActiveLocked(rec.speaker.ID, ts)
				return AssignResult{
					Speaker:    rec.speaker,
					Confidence: maxFloat(rec.speaker.Confidence, 0.80),
					IsSelf:     rec.speaker.Role == RoleSelf,
				}
			}
		}
	}

	// 5. Auto-create a new interlocutor cluster.
	r.nextAutoIndex++
	newID := fmt.Sprintf("spk-%d", r.nextAutoIndex)
	newName := fmt.Sprintf("Speaker %c", 'A'+rune((r.nextAutoIndex-1)%26))
	role := RoleInterlocutor
	if in.IsSelfHint != nil && *in.IsSelfHint {
		newID = "me"
		newName = "Me"
		role = RoleSelf
	}
	sp := r.createSpeakerLocked(newID, newName, role, normEmb, in.Anchor, 0.84, ts)
	r.markActiveLocked(sp.ID, ts)
	return AssignResult{
		Speaker:    sp,
		Confidence: sp.Confidence,
		IsSelf:     sp.Role == RoleSelf,
		CreatedNew: true,
	}
}

func (r *Registry) findSelfLocked() *speakerRecord {
	if rec, ok := r.records["me"]; ok {
		return rec
	}
	for _, id := range r.order {
		if rec := r.records[id]; rec.speaker.Role == RoleSelf {
			return rec
		}
	}
	return nil
}

func (r *Registry) createSpeakerLocked(id, name string, role SpeakerRole, emb []float32, anchor *Anchor3D, conf float64, ts int64) Speaker {
	color := "#38BDF8"
	if role != RoleSelf {
		color = defaultPalette[len(r.records)%len(defaultPalette)]
	}
	a := defaultAnchorForSpeaker(role, len(r.records))
	if anchor != nil {
		a = anchor.NormalizeCoords()
	}
	sp := Speaker{
		ID:          id,
		Name:        name,
		Role:        role,
		ColorHex:    color,
		Enrolled:    false,
		Confidence:  round2(conf),
		Anchor:      a,
		Active:      true,
		LastSpokeMs: ts,
	}
	r.records[id] = &speakerRecord{
		speaker:   sp,
		embedding: emb,
		samples:   1,
	}
	r.order = append(r.order, id)
	return sp
}

func (r *Registry) markActiveLocked(activeID string, ts int64) {
	for id, rec := range r.records {
		if id == activeID {
			rec.speaker.Active = true
			rec.speaker.LastSpokeMs = ts
		} else {
			rec.speaker.Active = false
		}
	}
	r.lastActiveID = activeID
	r.lastActiveMs = ts
}

func defaultAnchorForSpeaker(role SpeakerRole, idx int) Anchor3D {
	if role == RoleSelf {
		return Anchor3D{AzimuthDeg: 0, ElevationDeg: -14, DistanceM: 0.65, Pinned: true}.NormalizeCoords()
	}
	azimuths := []float64{-28, 24, 48, -48, 0}
	az := azimuths[idx%len(azimuths)]
	return Anchor3D{AzimuthDeg: az, ElevationDeg: 1, DistanceM: 1.8}.NormalizeCoords()
}

func blendEmbeddings(base, incoming []float32, alpha float64) []float32 {
	if len(base) == 0 {
		return NormalizeEmbedding(incoming)
	}
	if len(incoming) != len(base) {
		return base
	}
	out := make([]float32, len(base))
	w0 := float32(1.0 - alpha)
	w1 := float32(alpha)
	for i := range base {
		out[i] = base[i]*w0 + incoming[i]*w1
	}
	return NormalizeEmbedding(out)
}

func deterministicBasisEmbedding(seed int, dim int) []float32 {
	v := make([]float32, dim)
	for i := 0; i < dim; i++ {
		angle := float64((seed+1)*(i+3)) * 0.713
		v[i] = float32(math.Sin(angle) + 0.35*math.Cos(angle*1.7))
	}
	return NormalizeEmbedding(v)
}

func maxFloat(a, b float64) float64 {
	if a > b {
		return a
	}
	return b
}
