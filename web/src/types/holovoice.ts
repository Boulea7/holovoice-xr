export type ProviderId = 'demo' | 'openai' | 'doubao' | 'local'

export type DisplayMode = 'spatial' | 'galgame' | 'feishu'

export type SpeakerRole = 'self' | 'interlocutor'

export type VadMode = 'semantic_vad' | 'server_vad' | 'client_vad'

export type ConnectionState =
  | 'offline-demo'
  | 'connecting'
  | 'connected'
  | 'reconnecting'
  | 'error'

export interface SpatialAnchor {
  azimuthDeg: number
  elevationDeg: number
  distanceM: number
  pinned: boolean
  x: number
  y: number
  z: number
}

export interface Speaker {
  id: string
  name: string
  role: SpeakerRole
  colorHex: string
  enrolled: boolean
  confidence: number
  anchor: SpatialAnchor
  active: boolean
  lastSpokeMs: number
  languageHint?: string
  subtitle?: string
}

export interface CaptionSegment {
  id: string
  utteranceId: string
  speakerId: string
  speakerName: string
  isSelf: boolean
  text: string
  translation?: string
  lang: string
  targetLang?: string
  isFinal: boolean
  confidence: number
  emotion?: string
  startMs: number
  endMs: number
  anchor?: SpatialAnchor
}

export interface ProviderReadiness {
  demo: boolean
  openai: boolean
  doubao: boolean
  local: boolean
}

export interface DaemonHealth {
  ok: boolean
  version: string
  provider: ProviderId
  running: boolean
  sampleRateHz: number
  wsPath: string
  ssePath: string
  speakersCount: number
  segmentsCount: number
  providersReady: ProviderReadiness
}

export interface HoloVoiceConfig {
  provider: ProviderId
  daemonUrl: string
  targetLang: string
  bilingual: boolean
  vadMode: VadMode
  sampleRateHz: 16000 | 24000
  openAiModel: string
  openAiBaseUrl: string
  doubaoEndpoint: string
  localModel: string
}

export type ServerEvent =
  | {
      type: 'snapshot'
      tsMs: number
      provider: ProviderId
      speakers: Speaker[]
      segments: CaptionSegment[]
    }
  | {
      type: 'caption.partial' | 'caption.final'
      tsMs: number
      segment: CaptionSegment
    }
  | {
      type: 'speaker.updated'
      tsMs: number
      speaker: Speaker
    }
  | {
      type: 'provider.status'
      tsMs: number
      provider: ProviderId
      status: string
      message?: string
    }
  | {
      type: 'pong'
      tsMs: number
    }

export const CANONICAL_SPEAKER_COLORS: Record<string, string> = {
  me: '#38BDF8',
  alice: '#A78BFA',
  kenji: '#34D399',
  mina: '#F472B6',
}

export const DEFAULT_CONFIG: HoloVoiceConfig = {
  provider: 'demo',
  daemonUrl: 'http://127.0.0.1:9488',
  targetLang: 'en',
  bilingual: true,
  vadMode: 'semantic_vad',
  sampleRateHz: 16000,
  openAiModel: 'gpt-4o-transcribe',
  openAiBaseUrl: 'wss://api.openai.com/v1/realtime?intent=transcription',
  doubaoEndpoint: 'wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async',
  localModel: 'sherpa-onnx SenseVoiceSmall + 3D-Speaker CAM++',
}

type JsonRecord = Record<string, unknown>

function asRecord(value: unknown): JsonRecord | null {
  if (typeof value === 'object' && value !== null && !Array.isArray(value)) {
    return value as JsonRecord
  }
  return null
}

function readString(rec: JsonRecord | null, keys: string[], fallback = ''): string {
  if (!rec) return fallback
  for (const key of keys) {
    const val = rec[key]
    if (typeof val === 'string' && val.length > 0) return val
  }
  return fallback
}

function readOptionalString(rec: JsonRecord | null, keys: string[]): string | undefined {
  if (!rec) return undefined
  for (const key of keys) {
    const val = rec[key]
    if (typeof val === 'string' && val.length > 0) return val
  }
  return undefined
}

function readNumber(rec: JsonRecord | null, keys: string[], fallback = 0): number {
  if (!rec) return fallback
  for (const key of keys) {
    const val = rec[key]
    if (typeof val === 'number' && Number.isFinite(val)) return val
  }
  return fallback
}

function readBoolean(rec: JsonRecord | null, keys: string[], fallback = false): boolean {
  if (!rec) return fallback
  for (const key of keys) {
    const val = rec[key]
    if (typeof val === 'boolean') return val
  }
  return fallback
}

export function normalizeProviderId(value: unknown): ProviderId {
  if (value === 'openai' || value === 'doubao' || value === 'local' || value === 'demo') {
    return value
  }
  return 'demo'
}

export function normalizeAnchor(raw: unknown): SpatialAnchor {
  const rec = asRecord(raw)
  const azimuthDeg = readNumber(rec, ['azimuth_deg', 'azimuthDeg'], 0)
  const elevationDeg = readNumber(rec, ['elevation_deg', 'elevationDeg'], 0)
  const distanceM = Math.max(0.6, readNumber(rec, ['distance_m', 'distanceM'], 1.8))
  const azRad = (azimuthDeg * Math.PI) / 180
  const elRad = (elevationDeg * Math.PI) / 180
  const defaultX = Number((Math.sin(azRad) * Math.cos(elRad) * distanceM).toFixed(3))
  const defaultY = Number((Math.sin(elRad) * distanceM).toFixed(3))
  const defaultZ = Number((-Math.cos(azRad) * Math.cos(elRad) * distanceM).toFixed(3))

  return {
    azimuthDeg,
    elevationDeg,
    distanceM,
    pinned: readBoolean(rec, ['pinned'], false),
    x: readNumber(rec, ['x'], defaultX),
    y: readNumber(rec, ['y'], defaultY),
    z: readNumber(rec, ['z'], defaultZ),
  }
}

export function normalizeSpeaker(raw: unknown): Speaker | null {
  const rec = asRecord(raw)
  if (!rec) return null
  const id = readString(rec, ['id', 'speaker_id', 'speakerId'])
  if (!id) return null
  const roleRaw = readString(rec, ['role'], id === 'me' ? 'self' : 'interlocutor')
  const role: SpeakerRole = roleRaw === 'self' ? 'self' : 'interlocutor'

  return {
    id,
    name: readString(rec, ['name', 'speaker_name', 'speakerName'], id),
    role,
    colorHex: readString(
      rec,
      ['color_hex', 'colorHex'],
      CANONICAL_SPEAKER_COLORS[id] ?? '#60A5FA',
    ),
    enrolled: readBoolean(rec, ['enrolled'], role === 'self'),
    confidence: readNumber(rec, ['confidence'], 0.92),
    anchor: normalizeAnchor(rec.anchor),
    active: readBoolean(rec, ['active'], false),
    lastSpokeMs: readNumber(rec, ['last_spoke_ms', 'lastSpokeMs'], Date.now()),
    languageHint: readOptionalString(rec, ['language_hint', 'languageHint']),
    subtitle: readOptionalString(rec, ['subtitle']),
  }
}

export function normalizeSegment(raw: unknown): CaptionSegment | null {
  const rec = asRecord(raw)
  if (!rec) return null
  const id = readString(rec, ['id'], `seg-${Date.now()}`)
  const speakerId = readString(rec, ['speaker_id', 'speakerId'], 'unknown')
  const text = readString(rec, ['text'])
  if (!text) return null

  const startMs = readNumber(rec, ['start_ms', 'startMs'], Date.now())
  const endMs = readNumber(rec, ['end_ms', 'endMs'], startMs + 1600)

  return {
    id,
    utteranceId: readString(rec, ['utterance_id', 'utteranceId'], id),
    speakerId,
    speakerName: readString(rec, ['speaker_name', 'speakerName'], speakerId),
    isSelf: readBoolean(rec, ['is_self', 'isSelf'], speakerId === 'me'),
    text,
    translation: readOptionalString(rec, ['translation']),
    lang: readString(rec, ['lang'], 'en'),
    targetLang: readOptionalString(rec, ['target_lang', 'targetLang']),
    isFinal: readBoolean(rec, ['is_final', 'isFinal'], true),
    confidence: readNumber(rec, ['confidence'], 0.94),
    emotion: readOptionalString(rec, ['emotion']),
    startMs,
    endMs,
    anchor: rec.anchor ? normalizeAnchor(rec.anchor) : undefined,
  }
}

export function normalizeHealth(raw: unknown): DaemonHealth {
  const rec = asRecord(raw)
  const readinessRec =
    asRecord(rec?.providers_ready) ??
    asRecord(rec?.providersReady) ??
    asRecord(rec?.providers_available) ??
    asRecord(rec?.providersAvailable)

  return {
    ok: readBoolean(rec, ['ok'], false),
    version: readString(rec, ['version'], '0.1.0'),
    provider: normalizeProviderId(rec?.provider),
    running: readBoolean(rec, ['running'], true),
    sampleRateHz: readNumber(rec, ['sample_rate_hz', 'sampleRateHz'], 16000),
    wsPath: readString(rec, ['ws_path', 'wsPath'], '/ws/captions'),
    ssePath: readString(rec, ['sse_path', 'ssePath'], '/api/v1/events'),
    speakersCount: readNumber(rec, ['speakers_count', 'speakersCount'], 0),
    segmentsCount: readNumber(rec, ['segments_count', 'segmentsCount'], 0),
    providersReady: {
      demo: readBoolean(readinessRec, ['demo'], true),
      openai: readBoolean(readinessRec, ['openai'], false),
      doubao: readBoolean(readinessRec, ['doubao'], false),
      local: readBoolean(readinessRec, ['local'], false),
    },
  }
}

export function parseServerMessage(raw: unknown): ServerEvent | null {
  let parsed: unknown = raw
  if (typeof raw === 'string') {
    try {
      parsed = JSON.parse(raw)
    } catch {
      return null
    }
  }

  const root = asRecord(parsed)
  if (!root) return null

  const type = readString(root, ['type'])
  const payload = asRecord(root.payload) ?? root
  const tsMs = readNumber(root, ['ts_ms', 'tsMs'], Date.now())

  if (type === 'snapshot') {
    const rawSpeakers = Array.isArray(payload.speakers) ? payload.speakers : []
    const rawSegments = Array.isArray(payload.segments) ? payload.segments : []
    const speakers = rawSpeakers
      .map(normalizeSpeaker)
      .filter((s): s is Speaker => s !== null)
    const segments = rawSegments
      .map(normalizeSegment)
      .filter((s): s is CaptionSegment => s !== null)

    return {
      type: 'snapshot',
      tsMs,
      provider: normalizeProviderId(payload.provider ?? root.provider),
      speakers,
      segments,
    }
  }

  if (type === 'caption.partial' || type === 'caption.final') {
    const segRaw = payload.segment ?? root.segment ?? payload
    const segment = normalizeSegment(segRaw)
    if (!segment) return null
    return {
      type,
      tsMs,
      segment: {
        ...segment,
        isFinal: type === 'caption.final' ? true : segment.isFinal,
      },
    }
  }

  if (type === 'speaker.updated') {
    const spk = normalizeSpeaker(payload.speaker ?? root.speaker ?? payload)
    if (!spk) return null
    return {
      type: 'speaker.updated',
      tsMs,
      speaker: spk,
    }
  }

  if (type === 'provider.status') {
    return {
      type: 'provider.status',
      tsMs,
      provider: normalizeProviderId(payload.provider ?? root.provider),
      status: readString(payload, ['status'], 'ready'),
      message: readOptionalString(payload, ['message']),
    }
  }

  if (type === 'pong') {
    return { type: 'pong', tsMs }
  }

  return null
}
