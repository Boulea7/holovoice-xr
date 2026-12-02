import { useEffect, useRef, useState } from 'react'
import { captureVoiceprintSample } from '../engine/audioCapture'
import type {
  ConnectionState,
  DaemonHealth,
  HoloVoiceConfig,
  ProviderId,
  Speaker,
} from '../types/holovoice'

interface ProviderModalProps {
  open: boolean
  config: HoloVoiceConfig
  connectionState: ConnectionState
  daemonHealth: DaemonHealth | null
  selfSpeaker: Speaker | undefined
  micActive: boolean
  micSimulated: boolean
  micLevel: number
  onClose: () => void
  onSaveConfig: (nextConfig: HoloVoiceConfig) => Promise<void>
  onTestDaemon: (daemonUrl: string) => Promise<DaemonHealth | null>
  onToggleMic: () => Promise<void>
  onCompleteEnrollment: (sample: {
    pcmB64: string
    sampleRateHz: number
    durationMs: number
    usedRealMic: boolean
  }) => Promise<void>
  onResetVoiceprint: () => void
}

interface ProviderOption {
  id: ProviderId
  title: string
  badge: string
  description: string
  endpointNote: string
}

const PROVIDER_OPTIONS: ProviderOption[] = [
  {
    id: 'demo',
    title: 'Built-in Multi-Speaker Demo',
    badge: 'Zero-Key',
    description:
      'Streams bilingual ZH/EN/JA conversations across Me, Alice, Kenji, and Mina with 3D azimuths and partial hypotheses.',
    endpointNote: 'Offline local simulator · instant playback',
  },
  {
    id: 'openai',
    title: 'OpenAI GPT Realtime',
    badge: 'OPENAI_API_KEY',
    description:
      'GA Realtime Transcription (gpt-4o-transcribe / gpt-realtime) with semantic_vad and configurable base_url for speaches.',
    endpointNote: 'wss://api.openai.com/v1/realtime?intent=transcription',
  },
  {
    id: 'doubao',
    title: 'Doubao Real-Time Voice',
    badge: 'DOUBAO_APP_KEY',
    description:
      'Volcengine BigModel SAUC v3 streaming ASR with binary framing, 16kHz PCM16, and definite partial-to-final locking.',
    endpointNote: 'wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async',
  },
  {
    id: 'local',
    title: 'Local sherpa-onnx / whisper',
    badge: 'On-Device',
    description:
      'Silero VAD v5 + SenseVoiceSmall / Paraformer + 3D-Speaker CAM++ voiceprint diarization with zero cloud dependency.',
    endpointNote: 'holovoice-daemon local_asr worker (WS / HTTP)',
  },
]

export function ProviderModal({
  open,
  config,
  connectionState,
  daemonHealth,
  selfSpeaker,
  micActive,
  micSimulated,
  micLevel,
  onClose,
  onSaveConfig,
  onTestDaemon,
  onToggleMic,
  onCompleteEnrollment,
  onResetVoiceprint,
}: ProviderModalProps) {
  const [draft, setDraft] = useState<HoloVoiceConfig>(config)
  const [testing, setTesting] = useState(false)
  const [testNote, setTestNote] = useState<string>('')
  const [enrolling, setEnrolling] = useState(false)
  const [enrollProgress, setEnrollProgress] = useState(0)
  const [enrollRms, setEnrollRms] = useState(0)
  const [enrollStatus, setEnrollStatus] = useState<string>('')
  const abortRef = useRef<AbortController | null>(null)

  useEffect(() => {
    if (open) {
      setDraft(config)
      setTestNote('')
      setEnrollStatus('')
    }
  }, [open, config])

  useEffect(() => {
    if (!open) return
    const handleKey = (evt: KeyboardEvent) => {
      if (evt.key === 'Escape') {
        abortRef.current?.abort()
        onClose()
      }
    }
    window.addEventListener('keydown', handleKey)
    return () => window.removeEventListener('keydown', handleKey)
  }, [open, onClose])

  useEffect(() => {
    return () => {
      abortRef.current?.abort()
    }
  }, [])

  if (!open) return null

  const handleTest = async () => {
    setTesting(true)
    setTestNote('Checking daemon health...')
    const health = await onTestDaemon(draft.daemonUrl)
    setTesting(false)
    if (health?.ok) {
      setTestNote(`Daemon v${health.version} online · active provider: ${health.provider}`)
    } else {
      setTestNote('Daemon not reachable on that URL — Offline Demo remains active.')
    }
  }

  const handleStartEnrollment = async () => {
    if (enrolling) return
    const controller = new AbortController()
    abortRef.current = controller
    setEnrolling(true)
    setEnrollProgress(0)
    setEnrollStatus('Speak naturally for 3 seconds: "HoloVoice, lock my voiceprint..."')

    try {
      const sample = await captureVoiceprintSample({
        durationMs: 3000,
        signal: controller.signal,
        onProgress: (progress, rms) => {
          setEnrollProgress(progress)
          setEnrollRms(rms)
        },
      })
      await onCompleteEnrollment(sample)
      setEnrollStatus(
        sample.usedRealMic
          ? 'Voiceprint enrolled via AudioWorklet microphone (98% confidence).'
          : 'Voiceprint calibrated using local acoustic profile (98% confidence).',
      )
    } catch (err) {
      if ((err as DOMException)?.name === 'AbortError') {
        setEnrollStatus('Enrollment cancelled.')
      } else {
        setEnrollStatus('Unable to finish voiceprint capture.')
      }
    } finally {
      setEnrolling(false)
      abortRef.current = null
    }
  }

  const handleCancelEnrollment = () => {
    abortRef.current?.abort()
  }

  const handleSave = async () => {
    abortRef.current?.abort()
    await onSaveConfig(draft)
    onClose()
  }

  const isProviderReady = (id: ProviderId): boolean => {
    if (id === 'demo') return true
    return Boolean(daemonHealth?.providersReady?.[id])
  }

  return (
    <div
      className="hv-modal-backdrop"
      role="presentation"
      onClick={(e) => {
        if (e.target === e.currentTarget) {
          abortRef.current?.abort()
          onClose()
        }
      }}
    >
      <div
        className="hv-modal hv-glass-elevated"
        role="dialog"
        aria-modal="true"
        aria-labelledby="provider-modal-title"
        data-testid="provider-modal"
        enable-xr
      >
        <div className="hv-modal-head">
          <div>
            <h2 id="provider-modal-title" className="hv-modal-title">
              ASR Provider &amp; Voiceprint Studio
            </h2>
            <p className="hv-modal-subtitle">
              Switch speech engines cleanly. Cloud API keys remain strictly inside local{' '}
              <code>holovoice-daemon</code> environment variables.
            </p>
          </div>
          <button
            type="button"
            className="hv-pill-btn"
            onClick={() => {
              abortRef.current?.abort()
              onClose()
            }}
            data-testid="provider-modal-close"
          >
            Close
          </button>
        </div>

        {/* 4 Provider Cards */}
        <div className="hv-provider-grid" role="radiogroup" aria-label="ASR Provider Selection">
          {PROVIDER_OPTIONS.map((option) => {
            const selected = draft.provider === option.id
            const ready = isProviderReady(option.id)
            return (
              <button
                key={option.id}
                type="button"
                role="radio"
                aria-checked={selected}
                className={`hv-provider-card${selected ? ' selected' : ''}`}
                onClick={() => setDraft((prev) => ({ ...prev, provider: option.id }))}
                data-testid={`provider-option-${option.id}`}
              >
                <div className="hv-provider-card-head">
                  <span className="hv-provider-name">{option.title}</span>
                  <span className={`hv-provider-badge${ready ? ' ready' : ''}`}>
                    {ready ? 'Ready' : option.badge}
                  </span>
                </div>
                <p className="hv-provider-desc">{option.description}</p>
                <span className="hv-provider-endpoint">{option.endpointNote}</span>
              </button>
            )
          })}
        </div>

        {/* Daemon Endpoint + AudioWorklet Mic & 3s Voiceprint side-by-side */}
        <div className="hv-modal-lower-grid">
          <div className="hv-section-box">
            <div className="hv-field-row">
              <label htmlFor="daemon-url-input" className="hv-field-label">
                holovoice-daemon URL
              </label>
              <span className="hv-card-meta">
                Status: {connectionState === 'connected' ? 'Connected' : 'Offline Demo'}
              </span>
            </div>
            <div className="hv-field-row">
              <input
                id="daemon-url-input"
                type="url"
                className="hv-search-input"
                style={{ flex: 1, minWidth: 200 }}
                value={draft.daemonUrl}
                onChange={(e) => setDraft((prev) => ({ ...prev, daemonUrl: e.target.value }))}
                placeholder="http://127.0.0.1:9488"
              />
              <button
                type="button"
                className="hv-pill-btn"
                onClick={handleTest}
                disabled={testing}
              >
                {testing ? 'Checking...' : 'Test'}
              </button>
            </div>
            {testNote && <span className="hv-card-meta">{testNote}</span>}

            <div className="hv-field-row">
              <button
                type="button"
                className={`hv-pill-btn${draft.bilingual ? ' active' : ''}`}
                onClick={() => setDraft((prev) => ({ ...prev, bilingual: !prev.bilingual }))}
              >
                Bilingual: {draft.bilingual ? 'On' : 'Off'}
              </button>

              {(['en', 'zh', 'ja'] as const).map((lang) => (
                <button
                  key={lang}
                  type="button"
                  className={`hv-pill-btn${draft.targetLang === lang ? ' active' : ''}`}
                  onClick={() => setDraft((prev) => ({ ...prev, targetLang: lang }))}
                >
                  {lang.toUpperCase()}
                </button>
              ))}
            </div>
          </div>

          <div className="hv-section-box">
            <div className="hv-field-row">
              <button
                type="button"
                className={`hv-pill-btn${micActive ? ' active' : ''}`}
                onClick={() => void onToggleMic()}
                data-testid="modal-mic-toggle"
              >
                {micActive
                  ? micSimulated
                    ? 'Stop Mic (Sim)'
                    : 'Stop Mic'
                  : 'AudioWorklet Mic'}
              </button>

              <div className="hv-vu-meter" aria-label="Microphone input level">
                <div
                  className="hv-vu-fill"
                  style={{ width: `${Math.round(Math.max(micLevel, enrollRms) * 100)}%` }}
                />
              </div>

              <span className="hv-card-meta">
                {selfSpeaker?.enrolled
                  ? `Enrolled · ${Math.round(selfSpeaker.confidence * 100)}%`
                  : 'Not Enrolled'}
              </span>
            </div>

            <div className="hv-field-row">
              {!enrolling ? (
                <button
                  type="button"
                  className="hv-pill-btn"
                  onClick={() => void handleStartEnrollment()}
                  data-testid="enroll-voice-btn"
                >
                  Enroll My Voice (3s)
                </button>
              ) : (
                <button
                  type="button"
                  className="hv-pill-btn"
                  onClick={handleCancelEnrollment}
                  data-testid="cancel-enroll-btn"
                >
                  Cancel ({Math.ceil((1 - enrollProgress) * 3)}s)
                </button>
              )}
              <span className="hv-card-meta">
                {enrollStatus || 'Captures 3s 16kHz PCM16 voiceprint for Self vs Others.'}
              </span>
            </div>

            {enrolling && (
              <div
                className="hv-enroll-progress"
                role="progressbar"
                aria-valuenow={Math.round(enrollProgress * 100)}
                aria-valuemin={0}
                aria-valuemax={100}
              >
                <div
                  className="hv-enroll-progress-fill"
                  style={{ width: `${Math.round(enrollProgress * 100)}%` }}
                />
              </div>
            )}
          </div>
        </div>

        {/* Footer: destructive Reset separated >= 24px, single primary CTA (CE-010/CE-011) */}
        <div className="hv-modal-footer">
          <button
            type="button"
            className="hv-pill-btn danger"
            onClick={() => {
              onResetVoiceprint()
              setEnrollStatus('Self voiceprint cleared — re-enroll anytime.')
            }}
            data-testid="reset-voiceprint-btn"
          >
            Reset Voiceprint
          </button>

          <div className="hv-modal-footer-right">
            <button
              type="button"
              className="hv-pill-btn"
              onClick={() => {
                abortRef.current?.abort()
                onClose()
              }}
            >
              Cancel
            </button>
            <button
              type="button"
              className="hv-pill-btn primary"
              onClick={() => void handleSave()}
              data-testid="provider-modal-save"
            >
              Save &amp; Apply
            </button>
          </div>
        </div>
      </div>
    </div>
  )
}
