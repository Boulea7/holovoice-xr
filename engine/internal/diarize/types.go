package diarize

import "math"

// SpeakerRole classifies whether a speaker is the headset wearer ("self") or another person.
type SpeakerRole string

const (
	RoleSelf         SpeakerRole = "self"
	RoleInterlocutor SpeakerRole = "interlocutor"
)

// Anchor3D represents a speaker's spatial position around the listener in the XR scene.
// AzimuthDeg: 0 is straight ahead, negative is left, positive is right.
// ElevationDeg: 0 is eye level, positive is up, negative is down.
// DistanceM: radial distance in meters.
type Anchor3D struct {
	AzimuthDeg   float64 `json:"azimuth_deg"`
	ElevationDeg float64 `json:"elevation_deg"`
	DistanceM    float64 `json:"distance_m"`
	Pinned       bool    `json:"pinned"`
	X            float64 `json:"x"`
	Y            float64 `json:"y"`
	Z            float64 `json:"z"`
}

// NormalizeCoords ensures Cartesian (X, Y, Z) and spherical (AzimuthDeg, ElevationDeg, DistanceM)
// fields are mutually consistent using a right-handed XR coordinate frame (+X right, +Y up, -Z forward).
func (a Anchor3D) NormalizeCoords() Anchor3D {
	if a.DistanceM <= 0 && (a.X != 0 || a.Y != 0 || a.Z != 0) {
		dist := math.Sqrt(a.X*a.X + a.Y*a.Y + a.Z*a.Z)
		if dist > 0 {
			a.DistanceM = round3(dist)
			a.AzimuthDeg = round2(math.Atan2(a.X, -a.Z) * 180.0 / math.Pi)
			a.ElevationDeg = round2(math.Asin(clamp(a.Y/dist, -1, 1)) * 180.0 / math.Pi)
		}
		return a
	}

	if a.DistanceM <= 0 {
		a.DistanceM = 1.6
	}
	if a.X == 0 && a.Y == 0 && a.Z == 0 {
		az := a.AzimuthDeg * math.Pi / 180.0
		el := a.ElevationDeg * math.Pi / 180.0
		horiz := a.DistanceM * math.Cos(el)
		a.X = round3(horiz * math.Sin(az))
		a.Y = round3(a.DistanceM * math.Sin(el))
		a.Z = round3(-horiz * math.Cos(az))
	}
	return a
}

// SmoothAnchor applies exponential moving average (alpha=0.15 by default) when the spatial
// displacement exceeds the jitter deadband (0.08m), avoiding subtitle wobble in XR.
// Pinned updates snap immediately.
func SmoothAnchor(prev, next Anchor3D, alpha float64, deadbandM float64) Anchor3D {
	prev = prev.NormalizeCoords()
	next = next.NormalizeCoords()
	if next.Pinned || alpha <= 0 || alpha >= 1 {
		return next
	}
	dx := next.X - prev.X
	dy := next.Y - prev.Y
	dz := next.Z - prev.Z
	dist := math.Sqrt(dx*dx + dy*dy + dz*dz)
	if dist < deadbandM {
		return prev
	}
	blended := Anchor3D{
		X:      round3(prev.X + alpha*dx),
		Y:      round3(prev.Y + alpha*dy),
		Z:      round3(prev.Z + alpha*dz),
		Pinned: next.Pinned,
	}
	return blended.NormalizeCoords()
}

// Speaker represents an enrolled or dynamically clustered speaker in the session.
type Speaker struct {
	ID          string      `json:"id"`
	Name        string      `json:"name"`
	Role        SpeakerRole `json:"role"`
	ColorHex    string      `json:"color_hex"`
	Enrolled    bool        `json:"enrolled"`
	Confidence  float64     `json:"confidence"`
	Anchor      Anchor3D    `json:"anchor"`
	Active      bool        `json:"active"`
	LastSpokeMs int64       `json:"last_spoke_ms"`
}

// AudioFeatures captures lightweight acoustic metrics and a voiceprint vector.
type AudioFeatures struct {
	RMS              float64   `json:"rms"`
	EnergyDB         float64   `json:"energy_db"`
	ZeroCrossingRate float64   `json:"zcr"`
	DurationMs       int       `json:"duration_ms"`
	Embedding        []float32 `json:"embedding,omitempty"`
}

// EnrollRequest defines the payload for 3-second voiceprint enrollment.
type EnrollRequest struct {
	SpeakerID    string      `json:"speaker_id,omitempty"`
	Name         string      `json:"name,omitempty"`
	Role         SpeakerRole `json:"role,omitempty"`
	ColorHex     string      `json:"color_hex,omitempty"`
	DurationMs   int         `json:"duration_ms,omitempty"`
	PCMB64       string      `json:"pcm_b64,omitempty"`
	RawPCM       []byte      `json:"-"`
	SampleRateHz int         `json:"sample_rate_hz,omitempty"`
	Embedding    []float32   `json:"embedding,omitempty"`
	Anchor       *Anchor3D   `json:"anchor,omitempty"`
}

// UpdateSpeakerRequest modifies speaker metadata or triggers a merge.
type UpdateSpeakerRequest struct {
	Name      *string      `json:"name,omitempty"`
	ColorHex  *string      `json:"color_hex,omitempty"`
	Role      *SpeakerRole `json:"role,omitempty"`
	MergeInto string       `json:"merge_into,omitempty"`
}

// AssignInput supplies acoustic/embedding/hint signals for online speaker routing.
type AssignInput struct {
	SpeakerHint string
	SpeakerName string
	IsSelfHint  *bool
	Embedding   []float32
	EnergyDB    float64
	ChannelHint string // "", "left" (self), "right" (interlocutor)
	Anchor      *Anchor3D
	TimestampMs int64
}

// AssignResult is the diarization decision for a speech segment.
type AssignResult struct {
	Speaker    Speaker
	Confidence float64
	IsSelf     bool
	CreatedNew bool
}

func round2(v float64) float64 {
	return math.Round(v*100) / 100
}

func round3(v float64) float64 {
	return math.Round(v*1000) / 1000
}

func clamp(v, minVal, maxVal float64) float64 {
	if v < minVal {
		return minVal
	}
	if v > maxVal {
		return maxVal
	}
	return v
}
