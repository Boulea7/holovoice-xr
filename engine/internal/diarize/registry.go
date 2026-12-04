package diarize

import (
	"context"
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
	ErrSpeakerNotFound       = errors.New("speaker not found")
	ErrInvalidMerge          = errors.New("cannot merge speaker into itself")
	ErrEmptyEnrollmentAudio  = errors.New("enrollment requires real non-silent PCM16 audio or a 192-dim CAM++ embedding")
	ErrEnrollmentTooShort    = errors.New("enrollment audio is too short")
	ErrEnrollmentSilent      = errors.New("enrollment audio is silent")
	ErrEmbedderUnavailable   = errors.New("CAM++ speaker embedding extractor unavailable")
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

// Options tunes online 192-dim CAM++ speaker diarization and self-vs-other routing.
type Options struct {
	SimilarityThreshold  float64 // Minimum CAM++ cosine similarity to match an existing speaker (default 0.52)
	SelfEnergyBias       float64 // Bonus added to enrolled self speaker when near-field mic audio exceeds NearFieldThresholdDB (default 0.10)
	NearFieldThresholdDB float64 // dBFS threshold considered near-field headset mic speech (default -20.0 dBFS)
	HysteresisMs         int64   // Anti-flicker window in ms preventing rapid speaker flip-flop (default 400ms)
	HysteresisMargin     float64 // Score margin required to override active speaker inside HysteresisMs (default 0.10)
	CentroidEMA          float64 // Running centroid update weight for matched utterances (default 0.15)
	AnchorEMA            float64 // Spatial anchor EMA smoothing factor (default 0.15)
	AnchorDeadbandM      float64 // Spatial anchor deadband in meters (default 0.08m)
	MinEnrollDurationMs  int     // Minimum PCM duration required for enrollment (default 500ms)
	MinEnrollEnergyDB    float64 // Minimum dBFS energy required so all-zero silence is rejected (default -55.0 dBFS)
	MinClusterDurationMs int     // Minimum utterance speech duration before creating/updating speaker clusters (default 1000ms)
	Extractor            EmbeddingExtractor
}

// DefaultOptions returns production-calibrated 192-dim CAM++ spatial diarization defaults.
func DefaultOptions() Options {
	return Options{
		SimilarityThreshold:  0.52,
		SelfEnergyBias:       0.14,
		NearFieldThresholdDB: -20.0,
		HysteresisMs:         400,
		HysteresisMargin:     0.10,
		CentroidEMA:          0.15,
		AnchorEMA:            0.15,
		AnchorDeadbandM:      0.08,
		MinEnrollDurationMs:  500,
		MinEnrollEnergyDB:    -55.0,
		MinClusterDurationMs: 1000,
	}
}

type speakerRecord struct {
	speaker   Speaker
	embedding []float32
	samples   int
}

// Registry maintains the session's speaker roster, unified 192-dim CAM++ voiceprint centroids,
// aliases, and 3D spatial anchors. It starts completely empty (zero fake demo speakers).
type Registry struct {
	mu            sync.RWMutex
	opts          Options
	extractor     EmbeddingExtractor
	records       map[string]*speakerRecord
	aliases       map[string]string // alias/merged ID -> canonical speaker ID
	order         []string
	nextAutoIndex int
	lastActiveID  string
	lastActiveMs  int64
}

// NewRegistry initializes an empty speaker registry with the provided options.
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
	if opts.MinEnrollDurationMs <= 0 {
		opts.MinEnrollDurationMs = defaults.MinEnrollDurationMs
	}
	if opts.MinEnrollEnergyDB == 0 {
		opts.MinEnrollEnergyDB = defaults.MinEnrollEnergyDB
	}
	if opts.MinClusterDurationMs <= 0 {
		opts.MinClusterDurationMs = defaults.MinClusterDurationMs
	}
	return &Registry{
		opts:      opts,
		extractor: opts.Extractor,
		records:   make(map[string]*speakerRecord),
		aliases:   make(map[string]string),
	}
}

// SetExtractor configures the unified 192-dim CAM++ embedding extractor used during enrollment.
func (r *Registry) SetExtractor(ext EmbeddingExtractor) {
	r.mu.Lock()
	r.extractor = ext
	r.mu.Unlock()
}

// LoadSnapshots hydrates the registry from persisted SQLite snapshots and alias mappings.
func (r *Registry) LoadSnapshots(snaps []SpeakerSnapshot, aliases map[string]string) {
	r.mu.Lock()
	defer r.mu.Unlock()

	for _, snap := range snaps {
		if snap.Speaker.ID == "" {
			continue
		}
		var emb []float32
		if len(snap.Embedding) == CAMPlusPlusEmbeddingDim {
			if norm, err := ValidateCAMPlusPlusEmbedding(snap.Embedding); err == nil {
				emb = norm
			}
		}
		sp := snap.Speaker
		sp.Active = false
		sp.Anchor = sp.Anchor.NormalizeCoords()
		samples := snap.Samples
		if samples <= 0 {
			samples = 1
		}
		if _, exists := r.records[sp.ID]; !exists {
			r.order = append(r.order, sp.ID)
		}
		r.records[sp.ID] = &speakerRecord{
			speaker:   sp,
			embedding: emb,
			samples:   samples,
		}
		// Advance auto-speaker counter past persisted spk-N records.
		if strings.HasPrefix(sp.ID, "spk-") {
			var n int
			if _, err := fmt.Sscanf(sp.ID, "spk-%d", &n); err == nil && n > r.nextAutoIndex {
				r.nextAutoIndex = n
			}
		}
	}
	for alias, target := range aliases {
		alias = strings.TrimSpace(alias)
		target = strings.TrimSpace(target)
		if alias != "" && target != "" && alias != target {
			if _, ok := r.records[target]; ok {
				r.aliases[alias] = target
			}
		}
	}
	r.refreshSpeakerAliasesLocked()
}

// SnapshotByID returns a copy of the speaker record including its 192-dim CAM++ centroid.
func (r *Registry) SnapshotByID(id string) (SpeakerSnapshot, bool) {
	r.mu.RLock()
	defer r.mu.RUnlock()

	canonical := r.resolveAliasLocked(id)
	rec, ok := r.records[canonical]
	if !ok {
		return SpeakerSnapshot{}, false
	}
	embCopy := append([]float32(nil), rec.embedding...)
	sp := rec.speaker
	sp.Aliases = append([]string(nil), rec.speaker.Aliases...)
	return SpeakerSnapshot{
		Speaker:   sp,
		Embedding: embCopy,
		Samples:   rec.samples,
	}, true
}

// Aliases returns a copy of all alias -> canonical speaker ID mappings.
func (r *Registry) Aliases() map[string]string {
	r.mu.RLock()
	defer r.mu.RUnlock()
	out := make(map[string]string, len(r.aliases))
	for k, v := range r.aliases {
		out[k] = v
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
			sp := rec.speaker
			sp.Aliases = append([]string(nil), rec.speaker.Aliases...)
			out = append(out, sp)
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

// Get returns a speaker by ID (resolving merged aliases automatically).
func (r *Registry) Get(id string) (Speaker, bool) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	canonical := r.resolveAliasLocked(id)
	rec, ok := r.records[canonical]
	if !ok {
		return Speaker{}, false
	}
	sp := rec.speaker
	sp.Aliases = append([]string(nil), rec.speaker.Aliases...)
	return sp, true
}

// Enroll creates or updates a speaker voiceprint using context.Background().
func (r *Registry) Enroll(req EnrollRequest) (Speaker, error) {
	return r.EnrollContext(context.Background(), req)
}

// EnrollContext creates or updates a speaker voiceprint in the unified 192-dim CAM++ space.
// Rejects empty/silent PCM and non-192-dim vectors — zero fake basis embeddings!
func (r *Registry) EnrollContext(ctx context.Context, req EnrollRequest) (Speaker, error) {
	var emb []float32
	var durMs int

	if len(req.Embedding) > 0 {
		validated, err := ValidateCAMPlusPlusEmbedding(req.Embedding)
		if err != nil {
			return Speaker{}, err
		}
		emb = validated
		durMs = req.DurationMs
	} else {
		pcm := req.RawPCM
		if len(pcm) == 0 && strings.TrimSpace(req.PCMB64) != "" {
			decoded, err := base64.StdEncoding.DecodeString(strings.TrimSpace(req.PCMB64))
			if err != nil {
				return Speaker{}, fmt.Errorf("invalid pcm_b64: %w", err)
			}
			pcm = decoded
		}
		if len(pcm) == 0 {
			return Speaker{}, ErrEmptyEnrollmentAudio
		}
		sr := req.SampleRateHz
		if sr <= 0 {
			sr = 16000
		}
		feats := ExtractPCM16Features(pcm, sr)
		r.mu.RLock()
		minDur := r.opts.MinEnrollDurationMs
		minEnergy := r.opts.MinEnrollEnergyDB
		ext := r.extractor
		r.mu.RUnlock()

		if feats.DurationMs < minDur {
			return Speaker{}, fmt.Errorf("%w: got %dms, need at least %dms", ErrEnrollmentTooShort, feats.DurationMs, minDur)
		}
		if feats.EnergyDB < minEnergy {
			return Speaker{}, fmt.Errorf("%w: measured %.1f dBFS (< %.1f dBFS threshold)", ErrEnrollmentSilent, feats.EnergyDB, minEnergy)
		}
		if ext == nil {
			return Speaker{}, ErrEmbedderUnavailable
		}
		pcm16k := ResamplePCM16Mono(pcm, sr, 16000)
		rawEmb, err := ext.ExtractEmbedding(ctx, pcm16k, 16000)
		if err != nil {
			return Speaker{}, fmt.Errorf("extract 192-dim CAM++ embedding: %w", err)
		}
		validated, err := ValidateCAMPlusPlusEmbedding(rawEmb)
		if err != nil {
			return Speaker{}, err
		}
		emb = validated
		durMs = feats.DurationMs
	}

	r.mu.Lock()
	defer r.mu.Unlock()

	id := strings.TrimSpace(req.SpeakerID)
	if id == "" {
		id = "me"
	}
	id = r.resolveAliasLocked(id)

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

	confidence := 0.96
	if durMs > 0 && durMs < 1500 {
		confidence = 0.88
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
		if len(rec.embedding) == CAMPlusPlusEmbeddingDim {
			rec.embedding = blendEmbeddings(rec.embedding, emb, 0.5)
		} else {
			rec.embedding = emb
		}
		rec.samples++
		sp := rec.speaker
		sp.Aliases = append([]string(nil), rec.speaker.Aliases...)
		return sp, nil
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

	canonical := r.resolveAliasLocked(id)
	rec, ok := r.records[canonical]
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
	sp := rec.speaker
	sp.Aliases = append([]string(nil), rec.speaker.Aliases...)
	return sp, nil
}

// UpsertExternalSpeaker get-or-creates a speaker for externally injected captions
// (Agent/CLI/third-party text pushed via POST /api/v1/captions or the caption.push
// WS frame). Unlike Enroll it requires no voiceprint; the speaker is marked active
// so spatial cards and the speaker roster render the injected line. It returns the
// speaker and true when a new record was created.
func (r *Registry) UpsertExternalSpeaker(id, name string, anchor *Anchor3D) (Speaker, bool) {
	id = strings.TrimSpace(id)
	if id == "" {
		id = "agent"
	}
	name = strings.TrimSpace(name)
	if name == "" {
		name = "Agent"
	}
	nowMs := time.Now().UnixMilli()

	r.mu.Lock()
	defer r.mu.Unlock()

	canonical := r.resolveAliasLocked(id)
	if rec, ok := r.records[canonical]; ok {
		if name != "" && name != rec.speaker.Name {
			rec.speaker.Name = name
		}
		if anchor != nil && !rec.speaker.Anchor.Pinned {
			rec.speaker.Anchor = anchor.NormalizeCoords()
		}
		r.markActiveLocked(canonical, nowMs)
		sp := cloneSpeaker(rec.speaker)
		return sp, false
	}

	role := RoleInterlocutor
	if strings.EqualFold(canonical, "me") {
		role = RoleSelf
		if name == "Agent" {
			name = "Me"
		}
	}
	sp := r.createSpeakerLocked(canonical, name, role, nil, anchor, 0.99, nowMs)
	r.markActiveLocked(sp.ID, nowMs)
	return cloneSpeaker(sp), true
}

// Merge merges sourceID into targetID, combining 192-dim CAM++ centroids weighted by sample count,
// recording sourceID as a persistent alias of targetID, and deleting sourceID from active records.
func (r *Registry) Merge(sourceID, targetID string) (Speaker, error) {
	r.mu.Lock()
	defer r.mu.Unlock()

	sourceID = r.resolveAliasLocked(strings.TrimSpace(sourceID))
	targetID = r.resolveAliasLocked(strings.TrimSpace(targetID))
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
	if len(src.embedding) == CAMPlusPlusEmbeddingDim && len(dst.embedding) == CAMPlusPlusEmbeddingDim {
		weightSrc := float64(src.samples) / float64(total)
		dst.embedding = blendEmbeddings(dst.embedding, src.embedding, weightSrc)
	} else if len(dst.embedding) == 0 && len(src.embedding) == CAMPlusPlusEmbeddingDim {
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

	// Re-point any aliases previously targeting sourceID to targetID, and alias sourceID itself.
	for alias, mapped := range r.aliases {
		if mapped == sourceID {
			r.aliases[alias] = targetID
		}
	}
	r.aliases[sourceID] = targetID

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
	r.refreshSpeakerAliasesLocked()
	sp := dst.speaker
	sp.Aliases = append([]string(nil), dst.speaker.Aliases...)
	return sp, nil
}

// SetAnchor updates a speaker's 3D spatial anchor. Unpinned updates apply EMA smoothing.
func (r *Registry) SetAnchor(id string, anchor Anchor3D) (Speaker, error) {
	r.mu.Lock()
	defer r.mu.Unlock()

	canonical := r.resolveAliasLocked(id)
	rec, ok := r.records[canonical]
	if !ok {
		return Speaker{}, ErrSpeakerNotFound
	}
	if anchor.Pinned || (rec.speaker.Anchor.DistanceM == 0 && rec.speaker.Anchor.X == 0 && rec.speaker.Anchor.Z == 0) {
		rec.speaker.Anchor = anchor.NormalizeCoords()
	} else {
		rec.speaker.Anchor = SmoothAnchor(rec.speaker.Anchor, anchor, r.opts.AnchorEMA, r.opts.AnchorDeadbandM)
	}
	sp := rec.speaker
	sp.Aliases = append([]string(nil), rec.speaker.Aliases...)
	return sp, nil
}

// Assign routes an utterance to the best matching speaker using explicit hints, Phone Companion
// interlocutor mic role, stereo channel hints, unified 192-dim CAM++ cosine similarity,
// near-field self-bias, and anti-flicker hysteresis.
func (r *Registry) Assign(in AssignInput) AssignResult {
	r.mu.Lock()
	defer r.mu.Unlock()

	ts := in.TimestampMs
	if ts <= 0 {
		ts = time.Now().UnixMilli()
	}

	var normEmb []float32
	if len(in.Embedding) == CAMPlusPlusEmbeddingDim {
		if valid, err := ValidateCAMPlusPlusEmbedding(in.Embedding); err == nil {
			normEmb = valid
		}
	}

	isInterlocutorMic := strings.EqualFold(strings.TrimSpace(in.SourceRole), SourceRoleInterlocutorMic) ||
		strings.EqualFold(strings.TrimSpace(in.ChannelHint), "right")
	allowCentroidUpdate := in.DurationMs <= 0 || in.DurationMs >= r.opts.MinClusterDurationMs

	// 1. Explicit speaker hint (upstream diarizer ID, merged alias, or Phone Companion tag).
	if hint := strings.TrimSpace(in.SpeakerHint); hint != "" {
		canonical := r.resolveAliasLocked(hint)
		if rec, ok := r.records[canonical]; ok {
			if !(isInterlocutorMic && rec.speaker.Role == RoleSelf) {
				if len(normEmb) == CAMPlusPlusEmbeddingDim && allowCentroidUpdate {
					if len(rec.embedding) == CAMPlusPlusEmbeddingDim {
						rec.embedding = blendEmbeddings(rec.embedding, normEmb, r.opts.CentroidEMA)
					} else {
						rec.embedding = normEmb
					}
					rec.samples++
				}
				if in.Anchor != nil && !rec.speaker.Anchor.Pinned {
					rec.speaker.Anchor = SmoothAnchor(rec.speaker.Anchor, *in.Anchor, r.opts.AnchorEMA, r.opts.AnchorDeadbandM)
				}
				r.markActiveLocked(rec.speaker.ID, ts)
				return AssignResult{
					Speaker:    cloneSpeaker(rec.speaker),
					Confidence: maxFloat(rec.speaker.Confidence, 0.90),
					IsSelf:     rec.speaker.Role == RoleSelf,
				}
			}
		}
		if !(isInterlocutorMic && strings.EqualFold(canonical, "me")) {
			role := RoleInterlocutor
			if !isInterlocutorMic && (canonical == "me" || (in.IsSelfHint != nil && *in.IsSelfHint)) {
				role = RoleSelf
			}
			name := strings.TrimSpace(in.SpeakerName)
			if name == "" {
				if role == RoleSelf {
					name = "Me"
				} else {
					name = strings.ToUpper(canonical[:1]) + canonical[1:]
				}
			}
			sp := r.createSpeakerLocked(canonical, name, role, normEmb, in.Anchor, 0.90, ts)
			r.markActiveLocked(sp.ID, ts)
			return AssignResult{
				Speaker:    sp,
				Confidence: sp.Confidence,
				IsSelf:     sp.Role == RoleSelf,
				CreatedNew: true,
			}
		}
	}

	// 2. Dual-TX USB stereo left channel always routes to wearer ("me").
	if !isInterlocutorMic && strings.EqualFold(strings.TrimSpace(in.ChannelHint), "left") {
		if selfRec := r.findSelfLocked(); selfRec != nil {
			if len(normEmb) == CAMPlusPlusEmbeddingDim && allowCentroidUpdate {
				if len(selfRec.embedding) == CAMPlusPlusEmbeddingDim {
					selfRec.embedding = blendEmbeddings(selfRec.embedding, normEmb, r.opts.CentroidEMA)
				} else {
					selfRec.embedding = normEmb
				}
				selfRec.samples++
			}
			r.markActiveLocked(selfRec.speaker.ID, ts)
			return AssignResult{
				Speaker:    cloneSpeaker(selfRec.speaker),
				Confidence: 0.96,
				IsSelf:     true,
			}
		}
		sp := r.createSpeakerLocked("me", "Me", RoleSelf, normEmb, in.Anchor, 0.95, ts)
		r.markActiveLocked(sp.ID, ts)
		return AssignResult{
			Speaker:    sp,
			Confidence: 0.95,
			IsSelf:     true,
			CreatedNew: true,
		}
	}

	// 3. Unified 192-dim CAM++ cosine similarity matching + near-field self-bias + anti-flicker hysteresis.
	if len(normEmb) == CAMPlusPlusEmbeddingDim && len(r.records) > 0 {
		bestID := ""
		bestScore := -2.0
		bestRawSim := -2.0
		lastActiveScore := -2.0

		for _, id := range r.order {
			rec := r.records[id]
			if isInterlocutorMic && rec.speaker.Role == RoleSelf {
				continue
			}
			if len(rec.embedding) != CAMPlusPlusEmbeddingDim {
				continue
			}
			sim := CosineSimilarity(rec.embedding, normEmb)
			score := sim
			// Near-field self-bias applies only on headset wearer mic (never on Phone Companion interlocutor mic).
			if !isInterlocutorMic && rec.speaker.Role == RoleSelf && in.EnergyDB != 0 && in.EnergyDB >= r.opts.NearFieldThresholdDB {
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
			lastRec := r.records[r.lastActiveID]
			lastEligible := lastRec != nil && !(isInterlocutorMic && lastRec.speaker.Role == RoleSelf)
			if lastEligible && ts-r.lastActiveMs < r.opts.HysteresisMs && lastActiveScore >= r.opts.SimilarityThreshold*0.85 {
				if bestScore-lastActiveScore < r.opts.HysteresisMargin {
					bestID = r.lastActiveID
					bestScore = lastActiveScore
				}
			}
		}

		if bestID != "" && bestScore >= r.opts.SimilarityThreshold {
			rec := r.records[bestID]
			if allowCentroidUpdate {
				rec.embedding = blendEmbeddings(rec.embedding, normEmb, r.opts.CentroidEMA)
				rec.samples++
			}
			conf := round2(clamp(math.Max(bestRawSim, bestScore), 0.50, 0.99))
			rec.speaker.Confidence = conf
			if in.Anchor != nil && !rec.speaker.Anchor.Pinned {
				rec.speaker.Anchor = SmoothAnchor(rec.speaker.Anchor, *in.Anchor, r.opts.AnchorEMA, r.opts.AnchorDeadbandM)
			}
			r.markActiveLocked(rec.speaker.ID, ts)
			return AssignResult{
				Speaker:    cloneSpeaker(rec.speaker),
				Confidence: conf,
				IsSelf:     rec.speaker.Role == RoleSelf,
			}
		}

		// Prevent short <1.0s utterances from thrashing by spawning spurious new Speaker N clusters.
		if !allowCentroidUpdate && bestID != "" {
			rec := r.records[bestID]
			r.markActiveLocked(rec.speaker.ID, ts)
			return AssignResult{
				Speaker:    cloneSpeaker(rec.speaker),
				Confidence: round2(clamp(math.Max(bestRawSim, 0.55), 0.50, 0.90)),
				IsSelf:     rec.speaker.Role == RoleSelf,
			}
		}
	}

	// 4. Fallback when no 192-dim CAM++ embedding is present.
	if len(normEmb) == 0 {
		if !isInterlocutorMic && ((in.IsSelfHint != nil && *in.IsSelfHint) || (in.EnergyDB != 0 && in.EnergyDB >= r.opts.NearFieldThresholdDB)) {
			if selfRec := r.findSelfLocked(); selfRec != nil {
				r.markActiveLocked(selfRec.speaker.ID, ts)
				return AssignResult{
					Speaker:    cloneSpeaker(selfRec.speaker),
					Confidence: 0.85,
					IsSelf:     true,
				}
			}
		}
		if r.lastActiveID != "" {
			if rec, ok := r.records[r.lastActiveID]; ok {
				if !(isInterlocutorMic && rec.speaker.Role == RoleSelf) {
					r.markActiveLocked(rec.speaker.ID, ts)
					return AssignResult{
						Speaker:    cloneSpeaker(rec.speaker),
						Confidence: maxFloat(rec.speaker.Confidence, 0.80),
						IsSelf:     rec.speaker.Role == RoleSelf,
					}
				}
			}
		}
		if isInterlocutorMic {
			if interRec := r.findLastInterlocutorLocked(); interRec != nil {
				r.markActiveLocked(interRec.speaker.ID, ts)
				return AssignResult{
					Speaker:    cloneSpeaker(interRec.speaker),
					Confidence: maxFloat(interRec.speaker.Confidence, 0.80),
					IsSelf:     false,
				}
			}
		}
	}

	// 5. Auto-create a new speaker cluster.
	r.nextAutoIndex++
	newID := fmt.Sprintf("spk-%d", r.nextAutoIndex)
	newName := strings.TrimSpace(in.SpeakerName)
	if newName == "" {
		newName = fmt.Sprintf("Speaker %d", r.nextAutoIndex)
	}
	role := RoleInterlocutor
	if !isInterlocutorMic && in.IsSelfHint != nil && *in.IsSelfHint {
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

func (r *Registry) resolveAliasLocked(id string) string {
	seen := 0
	curr := id
	for seen < 8 {
		next, ok := r.aliases[curr]
		if !ok || next == curr {
			break
		}
		curr = next
		seen++
	}
	return curr
}

func (r *Registry) refreshSpeakerAliasesLocked() {
	grouped := make(map[string][]string)
	for alias, target := range r.aliases {
		grouped[target] = append(grouped[target], alias)
	}
	for id, rec := range r.records {
		list := grouped[id]
		sort.Strings(list)
		rec.speaker.Aliases = list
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

func (r *Registry) findLastInterlocutorLocked() *speakerRecord {
	var best *speakerRecord
	for _, id := range r.order {
		rec := r.records[id]
		if rec.speaker.Role != RoleInterlocutor {
			continue
		}
		if best == nil || rec.speaker.LastSpokeMs > best.speaker.LastSpokeMs {
			best = rec
		}
	}
	return best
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

func cloneSpeaker(sp Speaker) Speaker {
	sp.Aliases = append([]string(nil), sp.Aliases...)
	return sp
}

func maxFloat(a, b float64) float64 {
	if a > b {
		return a
	}
	return b
}
