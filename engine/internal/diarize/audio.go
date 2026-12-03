package diarize

import (
	"encoding/binary"
	"errors"
	"fmt"
	"math"
)

var (
	// ErrInvalidEmbeddingDim is returned when a speaker embedding does not match the unified 192-dim CAM++ space.
	ErrInvalidEmbeddingDim = errors.New("speaker embedding must be a finite non-zero 192-dim CAM++ vector")
)

// ExtractPCM16Features computes RMS, dBFS energy, zero-crossing rate, and duration from
// 16-bit little-endian mono PCM. Speaker embeddings strictly come from the 192-dim CAM++ ONNX space.
func ExtractPCM16Features(pcm []byte, sampleRate int) AudioFeatures {
	if sampleRate <= 0 {
		sampleRate = 16000
	}
	n := len(pcm) / 2
	if n == 0 {
		return AudioFeatures{
			EnergyDB: -96.0,
		}
	}

	var sumSq float64
	var zc int
	var prev float64
	for i := 0; i < n; i++ {
		raw := int16(binary.LittleEndian.Uint16(pcm[i*2 : i*2+2]))
		v := float64(raw) / 32768.0
		sumSq += v * v
		if i > 0 && ((prev >= 0 && v < 0) || (prev < 0 && v >= 0)) {
			zc++
		}
		prev = v
	}

	rms := math.Sqrt(sumSq / float64(n))
	energyDB := -96.0
	if rms > 1e-6 {
		energyDB = 20.0 * math.Log10(rms)
	}
	zcr := float64(zc) / float64(n)
	durationMs := int(float64(n) * 1000.0 / float64(sampleRate))

	return AudioFeatures{
		RMS:              round3(rms),
		EnergyDB:         round2(energyDB),
		ZeroCrossingRate: round3(zcr),
		DurationMs:       durationMs,
	}
}

// ValidateCAMPlusPlusEmbedding checks that v is a valid finite non-zero 192-dim CAM++ vector
// and returns its L2-normalized copy.
func ValidateCAMPlusPlusEmbedding(v []float32) ([]float32, error) {
	if len(v) != CAMPlusPlusEmbeddingDim {
		return nil, fmt.Errorf("%w: got %d dims, expected %d", ErrInvalidEmbeddingDim, len(v), CAMPlusPlusEmbeddingDim)
	}
	var sum float64
	for _, x := range v {
		if math.IsNaN(float64(x)) || math.IsInf(float64(x), 0) {
			return nil, fmt.Errorf("%w: contains NaN/Inf", ErrInvalidEmbeddingDim)
		}
		sum += float64(x) * float64(x)
	}
	if sum <= 1e-12 {
		return nil, fmt.Errorf("%w: zero L2 norm", ErrInvalidEmbeddingDim)
	}
	inv := float32(1.0 / math.Sqrt(sum))
	out := make([]float32, len(v))
	for i, x := range v {
		out[i] = x * inv
	}
	return out, nil
}

// ResamplePCM16Mono linearly resamples 16-bit signed LE mono PCM between arbitrary sample rates
// (e.g., 16kHz -> 24kHz for OpenAI Realtime API).
func ResamplePCM16Mono(pcm []byte, fromRate, toRate int) []byte {
	if len(pcm) < 2 || fromRate <= 0 || toRate <= 0 || fromRate == toRate {
		out := make([]byte, len(pcm))
		copy(out, pcm)
		return out
	}
	inSamples := len(pcm) / 2
	outSamples := int(math.Round(float64(inSamples) * float64(toRate) / float64(fromRate)))
	if outSamples <= 0 {
		return nil
	}
	out := make([]byte, outSamples*2)
	ratio := float64(fromRate) / float64(toRate)
	for i := 0; i < outSamples; i++ {
		pos := float64(i) * ratio
		idx := int(pos)
		frac := pos - float64(idx)
		if idx >= inSamples-1 {
			s := int16(binary.LittleEndian.Uint16(pcm[(inSamples-1)*2 : inSamples*2]))
			binary.LittleEndian.PutUint16(out[i*2:i*2+2], uint16(s))
			continue
		}
		s0 := float64(int16(binary.LittleEndian.Uint16(pcm[idx*2 : idx*2+2])))
		s1 := float64(int16(binary.LittleEndian.Uint16(pcm[(idx+1)*2 : (idx+1)*2+2])))
		interp := s0 + (s1-s0)*frac
		if interp > 32767 {
			interp = 32767
		} else if interp < -32768 {
			interp = -32768
		}
		binary.LittleEndian.PutUint16(out[i*2:i*2+2], uint16(int16(math.Round(interp))))
	}
	return out
}

// SplitStereoPCM16 separates interleaved stereo 16-bit LE PCM into left (L) and right (R) mono streams.
// Useful for dual-TX USB microphone setups where L=self and R=interlocutor.
func SplitStereoPCM16(pcm []byte) (left []byte, right []byte) {
	frames := len(pcm) / 4
	if frames == 0 {
		return nil, nil
	}
	left = make([]byte, frames*2)
	right = make([]byte, frames*2)
	for i := 0; i < frames; i++ {
		left[i*2] = pcm[i*4]
		left[i*2+1] = pcm[i*4+1]
		right[i*2] = pcm[i*4+2]
		right[i*2+1] = pcm[i*4+3]
	}
	return left, right
}

// MixStereoToMonoPCM16 mixes left and right mono PCM16 LE streams into a single averaged mono stream
// without doubling duration or clipping.
func MixStereoToMonoPCM16(left, right []byte) []byte {
	n := min(len(left), len(right)) / 2
	if n == 0 {
		if len(left) > 0 {
			out := make([]byte, len(left))
			copy(out, left)
			return out
		}
		out := make([]byte, len(right))
		copy(out, right)
		return out
	}
	out := make([]byte, n*2)
	for i := 0; i < n; i++ {
		l := int32(int16(binary.LittleEndian.Uint16(left[i*2 : i*2+2])))
		r := int32(int16(binary.LittleEndian.Uint16(right[i*2 : i*2+2])))
		avg := int16((l + r) / 2)
		binary.LittleEndian.PutUint16(out[i*2:i*2+2], uint16(avg))
	}
	return out
}

// NormalizeEmbedding returns an L2 unit-norm copy of v.
func NormalizeEmbedding(v []float32) []float32 {
	if len(v) == 0 {
		return nil
	}
	var sum float64
	for _, x := range v {
		sum += float64(x) * float64(x)
	}
	out := make([]float32, len(v))
	if sum == 0 {
		return out
	}
	inv := float32(1.0 / math.Sqrt(sum))
	for i, x := range v {
		out[i] = x * inv
	}
	return out
}

// CosineSimilarity computes cosine similarity in [-1, 1] between two equal-length embeddings.
func CosineSimilarity(a, b []float32) float64 {
	if len(a) == 0 || len(a) != len(b) {
		return 0
	}
	var dot, na, nb float64
	for i := range a {
		fa := float64(a[i])
		fb := float64(b[i])
		dot += fa * fb
		na += fa * fa
		nb += fb * fb
	}
	if na == 0 || nb == 0 {
		return 0
	}
	return clamp(dot/(math.Sqrt(na)*math.Sqrt(nb)), -1.0, 1.0)
}
