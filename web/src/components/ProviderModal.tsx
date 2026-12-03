import { useEffect, useRef, useState } from 'react'
import {
  captureVoiceprintSample,
  MicrophoneUnavailableError,
} from '../engine/audioCapture'
import type { Locale, Translations } from '../i18n'
import type {
  ConnectionState,
  DaemonHealth,
  HoloVoiceConfig,
  ProviderId,
  Speaker,
} from '../types/holovoice'

interface ProviderModalProps {
  open: boolean
  t: Translations
  locale: Locale
  config: HoloVoiceConfig
  connectionState: ConnectionState
  daemonHealth: DaemonHealth | null
  selfSpeaker: Speaker | undefined
  micActive: boolean
  micLevel: number
  onClose: () => void
  onSaveConfig: (nextConfig: HoloVoiceConfig) => Promise<void>
  onTestDaemon: (daemonUrl: string, token?: string) => Promise<DaemonHealth | null>
  onToggleMic: () => Promise<void>
  onCompleteEnrollment: (sample: {
    pcmB64: string
    sampleRateHz: number
    durationMs: number
    speechDurationMs: number
  }) => Promise<void>
  onResetVoiceprint: () => void
}

interface ProviderOption {
  id: ProviderId
  titleZh: string
  titleEn: string
  badge: string
  descZh: string
  descEn: string
  endpointNote: string
}

const PROVIDER_OPTIONS: readonly ProviderOption[] = [
  {
    id: 'local',
    titleZh: '本地 / Mac 算力（sherpa-onnx）',
    titleEn: 'Local / Mac LAN (sherpa-onnx)',
    badge: '离线无云',
    descZh: 'TEN/Silero VAD + Zipformer / SenseVoiceSmall + 192维 CAM++ 声纹分离，零云端依赖。',
    descEn: 'TEN/Silero VAD + Zipformer / SenseVoiceSmall + 192-dim CAM++ diarization, zero cloud dependency.',
    endpointNote: 'holovoice-daemon :9488 + local_asr worker',
  },
  {
    id: 'openai',
    titleZh: 'OpenAI GPT Realtime',
    titleEn: 'OpenAI GPT Realtime',
    badge: 'OPENAI_API_KEY',
    descZh: 'GA 实时转录（gpt-4o-transcribe / gpt-realtime）配合语义 VAD 与实时双语翻译。',
    descEn: 'GA Realtime Transcription (gpt-4o-transcribe) with semantic_vad and real-time translation.',
    endpointNote: 'wss://api.openai.com/v1/realtime?intent=transcription',
  },
  {
    id: 'doubao',
    titleZh: '豆包实时语音（火山引擎 SAUC v3）',
    titleEn: 'Doubao Real-Time (Volcengine SAUC v3)',
    badge: 'DOUBAO_APP_KEY',
    descZh: '火山引擎大模型流式 ASR，16kHz PCM16 极速中英混合定稿与实时翻译。',
    descEn: 'Volcengine BigModel SAUC v3 streaming ASR with 16kHz PCM16 definite locking.',
    endpointNote: 'wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async',
  },
  {
    id: 'deepgram',
    titleZh: 'Deepgram Nova-3 实时流',
    titleEn: 'Deepgram Nova-3 Live',
    badge: 'DEEPGRAM_API_KEY',
    descZh: '低延迟多语种流式识别与端到端说话人分离，适合跨国会议。',
    descEn: 'Ultra-low-latency multilingual streaming ASR and diarization for cross-border meetings.',
    endpointNote: 'wss://api.deepgram.com/v1/listen',
  },
]

export function ProviderModal({
  open,
  t,
  locale,
  config,
  connectionState,
  daemonHealth,
  selfSpeaker,
  micActive,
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
  const [testNote, setTestNote] = useState('')
  const [enrolling, setEnrolling] = useState(false)
  const [enrollProgress, setEnrollProgress] = useState(0)
  const [enrollRms, setEnrollRms] = useState(0)
  const [enrollStatus, setEnrollStatus] = useState('')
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
    setTestNote(t.modalChecking)
    const health = await onTestDaemon(draft.daemonUrl, draft.pairingToken)
    setTesting(false)
    if (health?.ok) {
      setTestNote(
        locale === 'zh-CN'
          ? `引擎 v${health.version} 在线 · 当前引擎：${health.provider}`
          : `Daemon v${health.version} online · active provider: ${health.provider}`,
      )
    } else {
      setTestNote(
        locale === 'zh-CN'
          ? '无法连接该地址，请确认 holovoice-daemon 已启动并放行对应端口。'
          : 'Daemon unreachable on that URL — confirm holovoice-daemon is running.',
      )
    }
  }

  const handleStartEnrollment = async () => {
    if (enrolling) return
    const controller = new AbortController()
    abortRef.current = controller
    setEnrolling(true)
    setEnrollProgress(0)
    setEnrollStatus(t.modalEnrollHint)

    try {
      const sample = await captureVoiceprintSample({
        durationMs: 3000,
        minSpeechMs: 1200,
        signal: controller.signal,
        onProgress: (progress, rms) => {
          setEnrollProgress(progress)
          setEnrollRms(rms)
        },
      })
      await onCompleteEnrollment(sample)
      setEnrollStatus(
        locale === 'zh-CN'
          ? `真实麦克风声纹录入完成（有效人声 ${(sample.speechDurationMs / 1000).toFixed(1)}s）`
          : `Voiceprint enrolled from live microphone (${(sample.speechDurationMs / 1000).toFixed(1)}s speech)`,
      )
    } catch (err) {
      if ((err as DOMException)?.name === 'AbortError') {
        setEnrollStatus(locale === 'zh-CN' ? '已取消声纹录入。' : 'Enrollment cancelled.')
      } else if (err instanceof MicrophoneUnavailableError) {
        setEnrollStatus(`${t.micErrorPrefix}${t.micErrors[err.code]}`)
      } else {
        setEnrollStatus(`${t.micErrorPrefix}${t.micErrors.UNKNOWN}`)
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

  const isProviderReady = (id: ProviderId): boolean =>
    Boolean(daemonHealth?.providersReady?.[id])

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
              {t.modalTitle}
            </h2>
            <p className="hv-modal-subtitle">{t.modalSubtitle}</p>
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
            {t.modalClose}
          </button>
        </div>

        {/* 4 Real Production ASR Providers (Zero Demo Option) */}
        <div className="hv-provider-grid" role="radiogroup" aria-label={t.modalTitle}>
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
                  <span className="hv-provider-name">
                    {locale === 'zh-CN' ? option.titleZh : option.titleEn}
                  </span>
                  <span className={`hv-provider-badge${ready ? ' ready' : ''}`}>
                    {ready ? (locale === 'zh-CN' ? '就绪' : 'Ready') : option.badge}
                  </span>
                </div>
                <p className="hv-provider-desc">
                  {locale === 'zh-CN' ? option.descZh : option.descEn}
                </p>
                <span className="hv-provider-endpoint">{option.endpointNote}</span>
              </button>
            )
          })}
        </div>

        {/* Daemon Endpoint + Pairing Token + Real Mic & 3s Voiceprint */}
        <div className="hv-modal-lower-grid">
          <div className="hv-section-box">
            <div className="hv-field-row">
              <label htmlFor="daemon-url-input" className="hv-field-label">
                {t.modalDaemonUrl}
              </label>
              <span className="hv-card-meta">
                {connectionState === 'connected' ? t.modalStatusConnected : t.modalStatusOffline}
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
                onClick={() => void handleTest()}
                disabled={testing}
              >
                {testing ? t.modalChecking : t.modalTest}
              </button>
            </div>

            <div className="hv-field-row">
              <input
                id="daemon-token-input"
                type="password"
                className="hv-search-input"
                style={{ flex: 1 }}
                value={draft.pairingToken}
                onChange={(e) => setDraft((prev) => ({ ...prev, pairingToken: e.target.value }))}
                placeholder={t.modalPairingPlaceholder}
                aria-label={t.modalPairingToken}
              />
            </div>
            {testNote && <span className="hv-card-meta">{testNote}</span>}

            <div className="hv-field-row">
              <button
                type="button"
                className={`hv-pill-btn${draft.bilingual ? ' active' : ''}`}
                onClick={() => setDraft((prev) => ({ ...prev, bilingual: !prev.bilingual }))}
              >
                {draft.bilingual ? t.bilingualOn : t.bilingualOff}
              </button>

              {(['zh', 'en', 'ja', 'ko'] as const).map((lang) => (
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
                {micActive ? t.modalStopMic : t.modalAudioMic}
              </button>

              <div className="hv-vu-meter" aria-label={t.micLevelAria}>
                <div
                  className="hv-vu-fill"
                  style={{ width: `${Math.round(Math.max(micLevel, enrollRms) * 100)}%` }}
                />
              </div>

              <span className="hv-card-meta">
                {selfSpeaker?.enrolled ? t.selfEnrolled : t.selfNotEnrolled}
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
                  {t.modalEnrollStart}
                </button>
              ) : (
                <button
                  type="button"
                  className="hv-pill-btn"
                  onClick={handleCancelEnrollment}
                  data-testid="cancel-enroll-btn"
                >
                  {t.modalEnrollCancel} ({Math.ceil((1 - enrollProgress) * 3)}s)
                </button>
              )}
              <span className="hv-card-meta">{enrollStatus || t.modalEnrollHint}</span>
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

        {/* Footer: destructive Reset separated >= 24px, single primary CTA */}
        <div className="hv-modal-footer">
          <button
            type="button"
            className="hv-pill-btn danger"
            onClick={() => {
              onResetVoiceprint()
              setEnrollStatus(locale === 'zh-CN' ? '已清除本地声纹记录。' : 'Local voiceprint cleared.')
            }}
            data-testid="reset-voiceprint-btn"
          >
            {t.modalResetVoice}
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
              {t.cancel}
            </button>
            <button
              type="button"
              className="hv-pill-btn primary"
              onClick={() => void handleSave()}
              data-testid="provider-modal-save"
            >
              {t.modalSaveApply}
            </button>
          </div>
        </div>
      </div>
    </div>
  )
}
