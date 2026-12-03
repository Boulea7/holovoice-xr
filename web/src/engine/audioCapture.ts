export interface PcmChunkEvent {
  pcm16: Int16Array
  pcmB64: string
  sampleRateHz: number
  rms: number
  vadActive: boolean
}

export interface MicStreamHandle {
  stop: () => void
}

export interface EnrollmentSampleResult {
  pcmB64: string
  sampleRateHz: number
  durationMs: number
  speechDurationMs: number
  peakRms: number
}

export class MicrophoneUnavailableError extends Error {
  constructor(
    message: string,
    public readonly code: 'NO_MEDIA_DEVICES' | 'PERMISSION_DENIED' | 'NO_AUDIO_WORKLET' | 'INSUFFICIENT_SPEECH',
  ) {
    super(message)
    this.name = 'MicrophoneUnavailableError'
  }
}

const VAD_RMS_THRESHOLD = 0.035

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

/**
 * Starts real 16kHz PCM16 microphone capture via Web Audio API AudioWorklet.
 * Never fabricates synthetic sine-wave frames if permission is denied or hardware is unavailable.
 */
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
    throw new MicrophoneUnavailableError(
      'Browser microphone API (getUserMedia / AudioContext) is unavailable in this environment.',
      'NO_MEDIA_DEVICES',
    )
  }

  let stream: MediaStream | null = null
  let ctx: AudioContext | null = null
  let workletUrl: string | null = null

  try {
    stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        echoCancellation: false,
        noiseSuppression: false,
        autoGainControl: false,
        channelCount: 1,
      },
      video: false,
    })

    ctx = new AudioContext()
    if (!ctx.audioWorklet || typeof URL.createObjectURL !== 'function') {
      throw new MicrophoneUnavailableError(
        'AudioWorklet is required for low-latency 16kHz PCM16 streaming.',
        'NO_AUDIO_WORKLET',
      )
    }

    const source = ctx.createMediaStreamSource(stream)
    const gain = ctx.createGain()
    gain.gain.value = 0

    const blob = new Blob([WORKLET_PROCESSOR_SOURCE], {
      type: 'application/javascript',
    })
    workletUrl = URL.createObjectURL(blob)
    await ctx.audioWorklet.addModule(workletUrl)
    const workletNode = new AudioWorkletNode(ctx, 'holovoice-pcm16-processor')

    workletNode.port.onmessage = (evt: MessageEvent<Float32Array>) => {
      const pcm16 = downsampleToPcm16(evt.data, ctx?.sampleRate ?? 48000, targetSampleRate)
      const rms = computePcm16Rms(pcm16)
      options.onChunk({
        pcm16,
        pcmB64: encodePcm16Base64(pcm16),
        sampleRateHz: targetSampleRate,
        rms,
        vadActive: rms >= VAD_RMS_THRESHOLD,
      })
    }

    source.connect(workletNode)
    workletNode.connect(gain)
    gain.connect(ctx.destination)

    return {
      stop: () => {
        workletNode.disconnect()
        source.disconnect()
        gain.disconnect()
        stream?.getTracks().forEach((t) => t.stop())
        if (workletUrl) URL.revokeObjectURL(workletUrl)
        void ctx?.close()
      },
    }
  } catch (err) {
    stream?.getTracks().forEach((t) => t.stop())
    if (workletUrl) URL.revokeObjectURL(workletUrl)
    if (ctx) void ctx.close()
    if (err instanceof MicrophoneUnavailableError) {
      throw err
    }
    const msg = err instanceof Error ? err.message : 'Microphone permission denied'
    throw new MicrophoneUnavailableError(msg, 'PERMISSION_DENIED')
  }
}

/**
 * Captures >= 2.5s of genuine VAD-gated PCM16 speech from the user's real microphone
 * for 192-dim CAM++ voiceprint enrollment. Rejects honestly if mic is unavailable or silent.
 */
export function captureVoiceprintSample(options: {
  durationMs?: number
  minSpeechMs?: number
  onProgress: (progress: number, rms: number) => void
  signal?: AbortSignal
}): Promise<EnrollmentSampleResult> {
  const durationMs = options.durationMs ?? 3000
  const minSpeechMs = options.minSpeechMs ?? 1200
  const sampleRateHz = 16000

  return new Promise((resolve, reject) => {
    const chunks: Int16Array[] = []
    let peakRms = 0
    let speechSamples = 0
    let handle: MicStreamHandle | null = null
    let finished = false
    const startedAt = Date.now()

    let progressTimer: ReturnType<typeof setInterval> | null = null
    let finishTimer: ReturnType<typeof setTimeout> | null = null

    const cleanup = () => {
      if (handle) {
        handle.stop()
        handle = null
      }
      if (progressTimer !== null) {
        clearInterval(progressTimer)
        progressTimer = null
      }
      if (finishTimer !== null) {
        clearTimeout(finishTimer)
        finishTimer = null
      }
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

    startAudioWorkletCapture({
      targetSampleRate: sampleRateHz,
      onChunk: (chunk) => {
        if (finished) return
        chunks.push(chunk.pcm16)
        peakRms = Math.max(peakRms, chunk.rms)
        if (chunk.vadActive) {
          speechSamples += chunk.pcm16.length
        }
        const elapsed = Date.now() - startedAt
        options.onProgress(Math.min(1, elapsed / durationMs), chunk.rms)
      },
    })
      .then((h) => {
        if (finished) {
          h.stop()
          return
        }
        handle = h
        progressTimer = setInterval(() => {
          if (finished) return
          const elapsed = Date.now() - startedAt
          options.onProgress(Math.min(0.99, elapsed / durationMs), peakRms * 0.65)
        }, 80)

        finishTimer = setTimeout(() => {
          if (finished) return
          finished = true
          cleanup()
          options.signal?.removeEventListener('abort', onAbort)

          const totalSamples = chunks.reduce((acc, c) => acc + c.length, 0)
          const speechDurationMs = Math.round((speechSamples / sampleRateHz) * 1000)

          if (totalSamples === 0 || speechDurationMs < minSpeechMs) {
            reject(
              new MicrophoneUnavailableError(
                'Not enough live speech detected during enrollment. Please speak clearly for 3 seconds.',
                'INSUFFICIENT_SPEECH',
              ),
            )
            return
          }

          const merged = new Int16Array(totalSamples)
          let offset = 0
          for (const c of chunks) {
            merged.set(c, offset)
            offset += c.length
          }

          options.onProgress(1, peakRms)
          resolve({
            pcmB64: encodePcm16Base64(merged),
            sampleRateHz,
            durationMs,
            speechDurationMs,
            peakRms: Number(peakRms.toFixed(2)),
          })
        }, durationMs)
      })
      .catch((err) => {
        if (finished) return
        finished = true
        cleanup()
        options.signal?.removeEventListener('abort', onAbort)
        reject(err)
      })
  })
}
