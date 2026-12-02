import {
  normalizeHealth,
  normalizeSegment,
  normalizeSpeaker,
  parseServerMessage,
  type CaptionSegment,
  type ConnectionState,
  type DaemonHealth,
  type ProviderId,
  type ServerEvent,
  type SpatialAnchor,
  type Speaker,
  type VadMode,
} from '../types/holovoice'

export function toHttpBaseUrl(url: string): string {
  const trimmed = url.trim().replace(/\/+$/, '')
  if (!trimmed) return 'http://127.0.0.1:9488'
  if (trimmed.startsWith('ws://')) return `http://${trimmed.slice(5).replace(/\/ws\/captions$/, '')}`
  if (trimmed.startsWith('wss://')) return `https://${trimmed.slice(6).replace(/\/ws\/captions$/, '')}`
  return trimmed.replace(/\/ws\/captions$/, '')
}

export function toCaptionsWsUrl(url: string, wsPath = '/ws/captions'): string {
  const httpBase = toHttpBaseUrl(url)
  const normalizedPath = wsPath.startsWith('/') ? wsPath : `/${wsPath}`
  if (httpBase.startsWith('https://')) {
    return `wss://${httpBase.slice(8)}${normalizedPath}`
  }
  if (httpBase.startsWith('http://')) {
    return `ws://${httpBase.slice(7)}${normalizedPath}`
  }
  return `ws://${httpBase}${normalizedPath}`
}

async function fetchJson(url: string, init?: RequestInit): Promise<unknown> {
  const res = await fetch(url, {
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...(init?.headers ?? {}),
    },
  })
  if (!res.ok) {
    throw new Error(`HTTP ${res.status} for ${url}`)
  }
  return res.json()
}

export async function fetchDaemonHealth(baseUrl: string): Promise<DaemonHealth> {
  const data = await fetchJson(`${toHttpBaseUrl(baseUrl)}/api/v1/health`)
  return normalizeHealth(data)
}

export async function patchDaemonConfig(
  baseUrl: string,
  patch: {
    provider?: ProviderId
    targetLang?: string
    bilingual?: boolean
    vadMode?: VadMode
    sampleRateHz?: number
  },
): Promise<unknown> {
  return fetchJson(`${toHttpBaseUrl(baseUrl)}/api/v1/config`, {
    method: 'PATCH',
    body: JSON.stringify({
      provider: patch.provider,
      target_lang: patch.targetLang,
      bilingual: patch.bilingual,
      vad_mode: patch.vadMode,
      sample_rate_hz: patch.sampleRateHz,
    }),
  })
}

export async function fetchDaemonSpeakers(baseUrl: string): Promise<Speaker[]> {
  const data = (await fetchJson(`${toHttpBaseUrl(baseUrl)}/api/v1/speakers`)) as {
    speakers?: unknown[]
  }
  const raw = Array.isArray(data?.speakers) ? data.speakers : []
  return raw.map(normalizeSpeaker).filter((s): s is Speaker => s !== null)
}

export async function enrollDaemonSpeaker(
  baseUrl: string,
  payload: {
    speakerId?: string
    name?: string
    durationMs: number
    pcmB64?: string
    sampleRateHz?: number
  },
): Promise<Speaker | null> {
  const data = (await fetchJson(`${toHttpBaseUrl(baseUrl)}/api/v1/speakers/enroll`, {
    method: 'POST',
    body: JSON.stringify({
      speaker_id: payload.speakerId ?? 'me',
      name: payload.name ?? 'Me',
      role: 'self',
      duration_ms: payload.durationMs,
      pcm_b64: payload.pcmB64,
      sample_rate_hz: payload.sampleRateHz ?? 16000,
    }),
  })) as { speaker?: unknown }
  return normalizeSpeaker(data?.speaker)
}

export async function renameDaemonSpeaker(
  baseUrl: string,
  speakerId: string,
  name: string,
): Promise<Speaker | null> {
  const data = (await fetchJson(
    `${toHttpBaseUrl(baseUrl)}/api/v1/speakers/${encodeURIComponent(speakerId)}`,
    {
      method: 'PATCH',
      body: JSON.stringify({ name }),
    },
  )) as { speaker?: unknown }
  return normalizeSpeaker(data?.speaker)
}

export async function pinDaemonSpeakerAnchor(
  baseUrl: string,
  speakerId: string,
  anchor: SpatialAnchor,
): Promise<Speaker | null> {
  const data = (await fetchJson(
    `${toHttpBaseUrl(baseUrl)}/api/v1/speakers/${encodeURIComponent(speakerId)}/anchor`,
    {
      method: 'POST',
      body: JSON.stringify({
        azimuth_deg: anchor.azimuthDeg,
        elevation_deg: anchor.elevationDeg,
        distance_m: anchor.distanceM,
        pinned: anchor.pinned,
        x: anchor.x,
        y: anchor.y,
        z: anchor.z,
      }),
    },
  )) as { speaker?: unknown }
  return normalizeSpeaker(data?.speaker)
}

export async function fetchDaemonTranscript(
  baseUrl: string,
  params?: { speakerId?: string; q?: string; selfOnly?: boolean },
): Promise<CaptionSegment[]> {
  const search = new URLSearchParams({ format: 'json' })
  if (params?.speakerId) search.set('speaker_id', params.speakerId)
  if (params?.q) search.set('q', params.q)
  if (params?.selfOnly) search.set('self_only', 'true')
  const data = (await fetchJson(
    `${toHttpBaseUrl(baseUrl)}/api/v1/transcript?${search.toString()}`,
  )) as { segments?: unknown[] }
  const raw = Array.isArray(data?.segments) ? data.segments : []
  return raw.map(normalizeSegment).filter((s): s is CaptionSegment => s !== null)
}

export interface SocketClientCallbacks {
  onStateChange: (state: ConnectionState, message?: string) => void
  onEvent: (event: ServerEvent) => void
}

export class HoloVoiceSocketClient {
  private ws: WebSocket | null = null
  private reconnectTimer: ReturnType<typeof setTimeout> | null = null
  private heartbeatTimer: ReturnType<typeof setInterval> | null = null
  private closedManually = false
  private attempt = 0

  constructor(private readonly callbacks: SocketClientCallbacks) {}

  connect(daemonUrl: string, wsPath = '/ws/captions'): void {
    this.disconnect()
    this.closedManually = false
    this.attempt = 0
    this.openSocket(toCaptionsWsUrl(daemonUrl, wsPath))
  }

  disconnect(): void {
    this.closedManually = true
    if (this.reconnectTimer !== null) {
      clearTimeout(this.reconnectTimer)
      this.reconnectTimer = null
    }
    if (this.heartbeatTimer !== null) {
      clearInterval(this.heartbeatTimer)
      this.heartbeatTimer = null
    }
    if (this.ws) {
      this.ws.onopen = null
      this.ws.onmessage = null
      this.ws.onerror = null
      this.ws.onclose = null
      try {
        this.ws.close()
      } catch {
        // Ignore close errors on torn-down sockets
      }
      this.ws = null
    }
  }

  isOpen(): boolean {
    return this.ws !== null && this.ws.readyState === WebSocket.OPEN
  }

  sendJson(payload: Record<string, unknown>): boolean {
    if (!this.isOpen() || !this.ws) return false
    this.ws.send(JSON.stringify(payload))
    return true
  }

  sendPcmChunk(pcm16: Int16Array, pcmB64?: string, sampleRateHz = 16000): boolean {
    if (!this.isOpen() || !this.ws) return false
    if (pcmB64) {
      return this.sendJson({
        type: 'audio.chunk',
        pcm_b64: pcmB64,
        sample_rate_hz: sampleRateHz,
      })
    }
    this.ws.send(pcm16.buffer.slice(pcm16.byteOffset, pcm16.byteOffset + pcm16.byteLength))
    return true
  }

  selectProvider(provider: ProviderId, targetLang: string, bilingual: boolean): boolean {
    return this.sendJson({
      type: 'provider.select',
      provider,
      target_lang: targetLang,
      bilingual,
    })
  }

  sendSpeakerRename(speakerId: string, name: string): boolean {
    return this.sendJson({
      type: 'speaker.rename',
      speaker_id: speakerId,
      name,
    })
  }

  sendSpeakerAnchor(speakerId: string, anchor: SpatialAnchor): boolean {
    return this.sendJson({
      type: 'speaker.anchor',
      speaker_id: speakerId,
      azimuth_deg: anchor.azimuthDeg,
      elevation_deg: anchor.elevationDeg,
      distance_m: anchor.distanceM,
      pinned: anchor.pinned,
    })
  }

  private openSocket(wsUrl: string): void {
    this.callbacks.onStateChange(
      this.attempt === 0 ? 'connecting' : 'reconnecting',
      `Connecting to ${wsUrl}`,
    )

    try {
      const socket = new WebSocket(wsUrl)
      socket.binaryType = 'arraybuffer'
      this.ws = socket

      socket.onopen = () => {
        this.attempt = 0
        this.callbacks.onStateChange('connected', `Connected to ${wsUrl}`)
        this.heartbeatTimer = setInterval(() => {
          this.sendJson({ type: 'ping' })
        }, 15000)
      }

      socket.onmessage = (evt) => {
        if (typeof evt.data !== 'string') return
        const parsed = parseServerMessage(evt.data)
        if (parsed) {
          this.callbacks.onEvent(parsed)
        }
      }

      socket.onerror = () => {
        if (!this.closedManually) {
          this.callbacks.onStateChange('error', 'Daemon unreachable — Offline Demo ready')
        }
      }

      socket.onclose = () => {
        if (this.heartbeatTimer !== null) {
          clearInterval(this.heartbeatTimer)
          this.heartbeatTimer = null
        }
        if (this.closedManually) return
        this.attempt += 1
        if (this.attempt <= 3) {
          const delayMs = Math.min(4000, 800 * this.attempt)
          this.callbacks.onStateChange('reconnecting', `Reconnecting (${this.attempt}/3)...`)
          this.reconnectTimer = setTimeout(() => this.openSocket(wsUrl), delayMs)
        } else {
          this.callbacks.onStateChange('error', 'Daemon unreachable — switched to local state')
        }
      }
    } catch {
      this.callbacks.onStateChange('error', 'Unable to open WebSocket')
    }
  }
}
