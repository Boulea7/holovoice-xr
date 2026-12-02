export interface PcmChunkEvent {
  pcm16: Int16Array
  pcmB64: string
  sampleRateHz: number
  rms: number
  simulated: boolean
}

export interface MicStreamHandle {
  simulated: boolean
  stop: () => void
}

export interface EnrollmentSampleResult {
  pcmB64: string
  sampleRateHz: number
  durationMs: number
  usedRealMic: boolean
  peakRms: number
}

const WORKLET_PROCESSOR_SOURCE = `
class HoloVoicePcm16Processor extends AudioWorkletProcessor {
  constructor() {
    super();
    this._buffer = [];
    this._chunkSize = 1600;
  }

  process(inputs) {
    const input = inputs[0];
    if (!input || !input[0]) return true;
    const channel = input[0];
    for (let i = 0; i < channel.length; i++) {
      this._buffer.push(channel[i]);
    }
    if (this._buffer.length >= this._chunkSize) {
      const slice = new Float32Array(this._buffer.splice(0, this._chunkSize));
      this.port.postMessage(slice, [slice.buffer]);
    }
    return true;
  }
}
registerProcessor('holovoice-pcm16-processor', HoloVoicePcm16Processor);
`

export function downsampleToPcm16(
  input: Float32Array,
  inputSampleRate: number,
  targetSampleRate = 16000,
): Int16Array {
  if (inputSampleRate <= targetSampleRate || input.length === 0) {
    const out = new Int16Array(input.length)
    for (let i = 0; i < input.length; i += 1) {
      const s = Math.max(-1, Math.min(1, input[i]))
      out[i] = s < 0 ? Math.round(s * 0x8000) : Math.round(s * 0x7fff)
    }
    return out
  }

  const ratio = inputSampleRate / targetSampleRate
  const outputLength = Math.max(1, Math.floor(input.length / ratio))
  const out = new Int16Array(outputLength)
  for (let i = 0; i < outputLength; i += 1) {
    const start = Math.floor(i * ratio)
    const end = Math.min(input.length, Math.floor((i + 1) * ratio))
    let sum = 0
    let count = 0
    for (let j = start; j < end; j += 1) {
      sum += input[j]
      count += 1
    }
    const sample = Math.max(-1, Math.min(1, count > 0 ? sum / count : 0))
    out[i] = sample < 0 ? Math.round(sample * 0x8000) : Math.round(sample * 0x7fff)
  }
  return out
}

export function computePcm16Rms(pcm16: Int16Array): number {
  if (pcm16.length === 0) return 0
  let sumSq = 0
  for (let i = 0; i < pcm16.length; i += 1) {
    const normalized = pcm16[i] / 32768
    sumSq += normalized * normalized
  }
  return Math.min(1, Math.sqrt(sumSq / pcm16.length) * 2.4)
}

export function encodePcm16Base64(pcm16: Int16Array): string {
  const bytes = new Uint8Array(pcm16.buffer, pcm16.byteOffset, pcm16.byteLength)
  let binary = ''
  const chunk = 0x8000
  for (let i = 0; i < bytes.length; i += chunk) {
    const slice = bytes.subarray(i, i + chunk)
    binary += String.fromCharCode(...slice)
  }
  return btoa(binary)
}

export function synthesizeVoiceFrame(
  sampleCount: number,
  phaseOffset: number,
  sampleRateHz = 16000,
): Int16Array {
  const out = new Int16Array(sampleCount)
  for (let i = 0; i < sampleCount; i += 1) {
    const t = (i + phaseOffset) / sampleRateHz
    const env = 0.55 + 0.45 * Math.sin(t * 7.5)
    const wave =
      0.24 * Math.sin(2 * Math.PI * 185 * t) +
      0.14 * Math.sin(2 * Math.PI * 370 * t) +
      0.08 * Math.sin(2 * Math.PI * 740 * t)
    const clamped = Math.max(-1, Math.min(1, wave * env))
    out[i] = Math.round(clamped * 0x7fff)
  }
  return out
}

function startSimulatedMicStream(
  targetSampleRate: number,
  onChunk: (chunk: PcmChunkEvent) => void,
): MicStreamHandle {
  let phase = 0
  const frameSamples = Math.round(targetSampleRate * 0.1)
  const intervalId = setInterval(() => {
    const pcm16 = synthesizeVoiceFrame(frameSamples, phase, targetSampleRate)
    phase += frameSamples
    onChunk({
      pcm16,
      pcmB64: encodePcm16Base64(pcm16),
      sampleRateHz: targetSampleRate,
      rms: computePcm16Rms(pcm16),
      simulated: true,
    })
  }, 100)

  return {
    simulated: true,
    stop: () => clearInterval(intervalId),
  }
}

export async function startAudioWorkletCapture(options: {
  targetSampleRate?: number
  onChunk: (chunk: PcmChunkEvent) => void
}): Promise<MicStreamHandle> {
  const targetSampleRate = options.targetSampleRate ?? 16000

  if (
    typeof navigator === 'undefined' ||
    !navigator.mediaDevices?.getUserMedia ||
    typeof AudioContext === 'undefined'
  ) {
    return startSimulatedMicStream(targetSampleRate, options.onChunk)
  }

  let stream: MediaStream | null = null
  let ctx: AudioContext | null = null
  let workletUrl: string | null = null

  try {
    stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        echoCancellation: true,
        noiseSuppression: true,
        autoGainControl: true,
        channelCount: 1,
      },
      video: false,
    })

    ctx = new AudioContext()
    const source = ctx.createMediaStreamSource(stream)
    const gain = ctx.createGain()
    gain.gain.value = 0

    if (ctx.audioWorklet && typeof URL.createObjectURL === 'function') {
      const blob = new Blob([WORKLET_PROCESSOR_SOURCE], {
        type: 'application/javascript',
      })
      workletUrl = URL.createObjectURL(blob)
      await ctx.audioWorklet.addModule(workletUrl)
      const workletNode = new AudioWorkletNode(ctx, 'holovoice-pcm16-processor')
      workletNode.port.onmessage = (evt: MessageEvent<Float32Array>) => {
        const pcm16 = downsampleToPcm16(evt.data, ctx?.sampleRate ?? 48000, targetSampleRate)
        options.onChunk({
          pcm16,
          pcmB64: encodePcm16Base64(pcm16),
          sampleRateHz: targetSampleRate,
          rms: computePcm16Rms(pcm16),
          simulated: false,
        })
      }
      source.connect(workletNode)
      workletNode.connect(gain)
      gain.connect(ctx.destination)

      return {
        simulated: false,
        stop: () => {
          workletNode.disconnect()
          source.disconnect()
          gain.disconnect()
          stream?.getTracks().forEach((t) => t.stop())
          if (workletUrl) URL.revokeObjectURL(workletUrl)
          void ctx?.close()
        },
      }
    }

    // Fallback when AudioWorklet is unavailable
    stream.getTracks().forEach((t) => t.stop())
    void ctx.close()
    return startSimulatedMicStream(targetSampleRate, options.onChunk)
  } catch {
    stream?.getTracks().forEach((t) => t.stop())
    if (workletUrl) URL.revokeObjectURL(workletUrl)
    if (ctx) void ctx.close()
    return startSimulatedMicStream(targetSampleRate, options.onChunk)
  }
}

export function captureVoiceprintSample(options: {
  durationMs?: number
  onProgress: (progress: number, rms: number) => void
  signal?: AbortSignal
}): Promise<EnrollmentSampleResult> {
  const durationMs = options.durationMs ?? 3000
  const sampleRateHz = 16000

  return new Promise((resolve, reject) => {
    const chunks: Int16Array[] = []
    let peakRms = 0
    let usedRealMic = false
    let handle: MicStreamHandle | null = null
    let finished = false
    const startedAt = Date.now()

    const cleanup = () => {
      if (handle) {
        handle.stop()
        handle = null
      }
      clearInterval(progressTimer)
      clearTimeout(finishTimer)
    }

    const onAbort = () => {
      if (finished) return
      finished = true
      cleanup()
      reject(new DOMException('Voice enrollment cancelled', 'AbortError'))
    }

    if (options.signal?.aborted) {
      onAbort()
      return
    }
    options.signal?.addEventListener('abort', onAbort, { once: true })

    void startAudioWorkletCapture({
      targetSampleRate: sampleRateHz,
      onChunk: (chunk) => {
        if (finished) return
        usedRealMic = !chunk.simulated
        chunks.push(chunk.pcm16)
        peakRms = Math.max(peakRms, chunk.rms)
        const elapsed = Date.now() - startedAt
        options.onProgress(Math.min(1, elapsed / durationMs), chunk.rms)
      },
    }).then((h) => {
      if (finished) {
        h.stop()
      } else {
        handle = h
      }
    })

    const progressTimer = setInterval(() => {
      if (finished) return
      const elapsed = Date.now() - startedAt
      options.onProgress(Math.min(0.99, elapsed / durationMs), peakRms * 0.7)
    }, 80)

    const finishTimer = setTimeout(() => {
      if (finished) return
      finished = true
      cleanup()
      options.signal?.removeEventListener('abort', onAbort)

      const totalSamples = chunks.reduce((acc, c) => acc + c.length, 0)
      const merged =
        totalSamples > 0
          ? (() => {
              const out = new Int16Array(totalSamples)
              let offset = 0
              for (const c of chunks) {
                out.set(c, offset)
                offset += c.length
              }
              return out
            })()
          : synthesizeVoiceFrame(sampleRateHz, 0, sampleRateHz)

      options.onProgress(1, Math.max(peakRms, 0.45))
      resolve({
        pcmB64: encodePcm16Base64(merged),
        sampleRateHz,
        durationMs,
        usedRealMic,
        peakRms: Number(Math.max(peakRms, 0.42).toFixed(2)),
      })
    }, durationMs)
  })
}
