package diarize

import (
	"encoding/binary"
	"math"
)

const defaultAcousticEmbeddingDim = 32

// ExtractPCM16Features computes RMS, dBFS energy, zero-crossing rate, duration,
// and a normalized 32-band spectral energy voiceprint from 16-bit little-endian mono PCM.
// This allows deterministic voiceprint enrollment and clustering even without external neural models.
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

	samples := make([]float64, n)
	var sumSq float64
	var zc int
	var prev float64
	for i := 0; i < n; i++ {
		raw := int16(binary.LittleEndian.Uint16(pcm[i*2 : i*2+2]))
		v := float64(raw) / 32768.0
		samples[i] = v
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

	emb := computeSpectralEmbedding(samples, sampleRate, defaultAcousticEmbeddingDim)
	return AudioFeatures{
		RMS:              round3(rms),
		EnergyDB:         round2(energyDB),
		ZeroCrossingRate: round3(zcr),
		DurationMs:       durationMs,
		Embedding:        emb,
	}
}

// computeSpectralEmbedding computes a compact Goertzel filterbank log-energy vector
// across logarithmically spaced voice frequencies (85Hz..3800Hz), L2-normalized.
func computeSpectralEmbedding(samples []float64, sampleRate int, dims int) []float32 {
	if len(samples) == 0 || dims <= 0 {
		return nil
	}
	// Analyze up to 16000 samples (~1s at 16kHz) with uniform stride for fast O(N) runtime.
	const maxSamples = 4096
	stride := 1
	if len(samples) > maxSamples {
		stride = len(samples) / maxSamples
	}
	win := make([]float64, 0, min(len(samples), maxSamples))
	for i := 0; i < len(samples); i += stride {
		win = append(win, samples[i])
	}
	effRate := float64(sampleRate) / float64(stride)
	n := len(win)
	if n < 16 {
		vec := make([]float32, dims)
		vec[0] = 1
		return vec
	}

	// Apply Hann window.
	for i := 0; i < n; i++ {
		w := 0.5 * (1.0 - math.Cos(2.0*math.Pi*float64(i)/float64(n-1)))
		win[i] *= w
	}

	minFreq := 85.0
	maxFreq := math.Min(3800.0, effRate*0.45)
	if maxFreq <= minFreq {
		maxFreq = minFreq + 500
	}

	vec := make([]float32, dims)
	logMin := math.Log(minFreq)
	logMax := math.Log(maxFreq)
	for b := 0; b < dims; b++ {
		frac := float64(b) / float64(max(dims-1, 1))
		freq := math.Exp(logMin + frac*(logMax-logMin))
		power := goertzelPower(win, freq, effRate)
		vec[b] = float32(math.Log1p(power * 1000.0))
	}
	return NormalizeEmbedding(vec)
}

func goertzelPower(samples []float64, targetFreq, sampleRate float64) float64 {
	omega := 2.0 * math.Pi * targetFreq / sampleRate
	coeff := 2.0 * math.Cos(omega)
	var s0, s1, s2 float64
	for _, x := range samples {
		s0 = x + coeff*s1 - s2
		s2 = s1
		s1 = s0
	}
	power := s1*s1 + s2*s2 - coeff*s1*s2
	if power < 0 {
		return 0
	}
	return power / float64(len(samples)*len(samples))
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
