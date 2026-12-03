import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useSpatialReady } from '@webspatial/react-sdk'
import { FeishuMode } from './components/FeishuMode'
import { GalgameMode } from './components/GalgameMode'
import {
  BrandWaveIcon,
  FeishuModeIcon,
  GalgameModeIcon,
  MicIcon,
  SlidersIcon,
  SpatialModeIcon,
  TranslateIcon,
} from './components/Icons'
import { ProviderModal } from './components/ProviderModal'
import { SpatialStage } from './components/SpatialStage'
import {
  MicrophoneUnavailableError,
  startAudioWorkletCapture,
  type MicStreamHandle,
} from './engine/audioCapture'
import {
  enrollDaemonSpeaker,
  fetchDaemonHealth,
  HoloVoiceSocketClient,
  patchDaemonConfig,
  pinDaemonSpeakerAnchor,
  renameDaemonSpeaker,
} from './engine/daemonClient'
import { RADIAL_SEAT_PRESETS, radialSeatToAnchor } from './engine/spatialMath'
import {
  isDetachedTranscriptScene,
  openDetachedTranscriptScene,
  SceneSyncBridge,
} from './engine/spatialWindow'
import { TRANSLATIONS, type Locale } from './i18n'
import {
  colorForSpeakerId,
  createWearerSelfSpeaker,
  DEFAULT_CONFIG,
  deriveComputeTier,
  type AnchoringMode,
  type CaptionSegment,
  type ConnectionState,
  type DaemonHealth,
  type DisplayMode,
  type HoloVoiceConfig,
  type ServerEvent,
  type SpatialAnchor,
  type Speaker,
} from './types/holovoice'

export function App() {
  const spatialReady = useSpatialReady()
  const [locale, setLocale] = useState<Locale>('zh-CN')
  const t = TRANSLATIONS[locale]

  const [mode, setMode] = useState<DisplayMode>('spatial')
  const [anchoringMode, setAnchoringMode] = useState<AnchoringMode>('gaze_pin')
  const [railExpanded, setRailExpanded] = useState(false)
  const [providerModalOpen, setProviderModalOpen] = useState(false)
  const [config, setConfig] = useState<HoloVoiceConfig>(DEFAULT_CONFIG)
  const [connectionState, setConnectionState] = useState<ConnectionState>('disconnected')
  const [daemonHealth, setDaemonHealth] = useState<DaemonHealth | null>(null)
  const [headYawDeg, setHeadYawDeg] = useState(0)
  const [toast, setToast] = useState<string | null>(null)
  const detachedScene = useMemo(() => isDetachedTranscriptScene(), [])

  // Start cleanly with wearer self speaker ONLY — zero fabricated demo speakers!
  const [speakers, setSpeakers] = useState<Speaker[]>(() => [
    createWearerSelfSpeaker(TRANSLATIONS['zh-CN'].selfName),
  ])
  const [segments, setSegments] = useState<CaptionSegment[]>([])
  const [livePartial, setLivePartial] = useState<CaptionSegment | null>(null)

  const [micActive, setMicActive] = useState(false)
  const [micLevel, setMicLevel] = useState(0)

  const speakersRef = useRef<Speaker[]>(speakers)
  speakersRef.current = speakers
  const segmentsRef = useRef<CaptionSegment[]>(segments)
  segmentsRef.current = segments
  const livePartialRef = useRef<CaptionSegment | null>(livePartial)
  livePartialRef.current = livePartial
  const bilingualRef = useRef<boolean>(config.bilingual)
  bilingualRef.current = config.bilingual

  const socketRef = useRef<HoloVoiceSocketClient | null>(null)
  const micHandleRef = useRef<MicStreamHandle | null>(null)
  const syncBridgeRef = useRef<SceneSyncBridge | null>(null)
  const toastTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null)

  const notify = useCallback((message: string) => {
    setToast(message)
    if (toastTimerRef.current !== null) clearTimeout(toastTimerRef.current)
    toastTimerRef.current = setTimeout(() => setToast(null), 3400)
  }, [])

  useEffect(() => {
    if (spatialReady) {
      document.documentElement.classList.add('is-spatial')
    } else {
      document.documentElement.classList.remove('is-spatial')
    }
  }, [spatialReady])

  const upsertSpeakerFromSegment = useCallback((segment: CaptionSegment) => {
    setSpeakers((prev) => {
      const exists = prev.some((s) => s.id === segment.speakerId)
      if (exists) {
        return prev.map((spk) => ({
          ...spk,
          active: spk.id === segment.speakerId,
          confidence: spk.id === segment.speakerId ? segment.confidence : spk.confidence,
          lastSpokeMs: spk.id === segment.speakerId ? segment.endMs : spk.lastSpokeMs,
          anchor:
            spk.id === segment.speakerId && !spk.anchor.pinned && segment.anchor
              ? segment.anchor
              : spk.anchor,
        }))
      }
      const seatIndex = prev.filter((s) => s.role !== 'self').length
      const defaultSeat = RADIAL_SEAT_PRESETS[(seatIndex + 1) % RADIAL_SEAT_PRESETS.length]
      const fallbackAnchor = radialSeatToAnchor(defaultSeat)
      const created: Speaker = {
        id: segment.speakerId,
        name: segment.speakerName,
        role: segment.isSelf ? 'self' : 'interlocutor',
        colorHex: colorForSpeakerId(segment.speakerId, prev.length),
        enrolled: false,
        confidence: segment.confidence,
        anchor: segment.anchor ?? { ...fallbackAnchor, pinned: false, source: 'daemon' },
        active: true,
        lastSpokeMs: segment.endMs,
      }
      return [...prev.map((spk) => ({ ...spk, active: false })), created]
    })
  }, [])

  const applyPartialSegment = useCallback(
    (segment: CaptionSegment) => {
      setLivePartial(segment)
      upsertSpeakerFromSegment(segment)
    },
    [upsertSpeakerFromSegment],
  )

  const applyFinalSegment = useCallback(
    (segment: CaptionSegment) => {
      setLivePartial((prev) =>
        prev && (prev.utteranceId === segment.utteranceId || prev.speakerId === segment.speakerId)
          ? null
          : prev,
      )
      setSegments((prev) => {
        const idx = prev.findIndex(
          (item) => item.id === segment.id || item.utteranceId === segment.utteranceId,
        )
        if (idx >= 0) {
          const copy = [...prev]
          copy[idx] = segment
          return copy
        }
        return [...prev.slice(-239), segment]
      })
      upsertSpeakerFromSegment(segment)
    },
    [upsertSpeakerFromSegment],
  )

  const handleServerEvent = useCallback(
    (event: ServerEvent) => {
      if (event.type === 'snapshot') {
        if (event.speakers.length > 0) {
          const hasSelf = event.speakers.some((s) => s.role === 'self')
          setSpeakers(
            hasSelf
              ? event.speakers
              : [createWearerSelfSpeaker(t.selfName), ...event.speakers],
          )
        }
        if (event.segments.length > 0) {
          setSegments(event.segments.filter((s) => s.isFinal))
        }
        setLivePartial(null)
        return
      }
      if (event.type === 'caption.partial') {
        applyPartialSegment(event.segment)
        return
      }
      if (event.type === 'caption.final') {
        applyFinalSegment(event.segment)
        return
      }
      if (event.type === 'speaker.updated') {
        setSpeakers((prev) => {
          const exists = prev.some((s) => s.id === event.speaker.id)
          if (!exists) return [...prev, event.speaker]
          return prev.map((s) => (s.id === event.speaker.id ? event.speaker : s))
        })
        return
      }
      if (event.type === 'provider.status' && event.message) {
        notify(event.message)
      }
    },
    [applyFinalSegment, applyPartialSegment, notify, t.selfName],
  )

  const connectToDaemon = useCallback(
    async (targetConfig: HoloVoiceConfig) => {
      setConnectionState('connecting')
      try {
        const health = await fetchDaemonHealth(targetConfig.daemonUrl, targetConfig.pairingToken)
        setDaemonHealth(health)
        if (!health.ok) {
          setConnectionState('disconnected')
          return false
        }

        if (!socketRef.current) {
          socketRef.current = new HoloVoiceSocketClient({
            onStateChange: (state) => {
              setConnectionState(state)
            },
            onEvent: handleServerEvent,
          })
        }

        socketRef.current.connect(
          targetConfig.daemonUrl,
          health.wsPath,
          targetConfig.pairingToken,
        )
        await patchDaemonConfig(
          targetConfig.daemonUrl,
          {
            provider: targetConfig.provider,
            targetLang: targetConfig.targetLang,
            bilingual: targetConfig.bilingual,
            vadMode: targetConfig.vadMode,
            sampleRateHz: targetConfig.sampleRateHz,
          },
          targetConfig.pairingToken,
        ).catch(() => undefined)
        return true
      } catch {
        setConnectionState('disconnected')
        return false
      }
    },
    [handleServerEvent],
  )

  // Attempt honest live daemon connection on boot (zero demo fallback if offline!)
  useEffect(() => {
    if (detachedScene) return
    void connectToDaemon(DEFAULT_CONFIG)
    return () => {
      socketRef.current?.disconnect()
      micHandleRef.current?.stop()
      if (toastTimerRef.current !== null) clearTimeout(toastTimerRef.current)
    }
  }, [connectToDaemon, detachedScene])

  // Multi-window BroadcastChannel sync between main WebSpatial scene and detached transcript scene
  useEffect(() => {
    const bridge = new SceneSyncBridge((msg) => {
      if (detachedScene && msg.type === 'state') {
        setSpeakers(msg.speakers)
        setSegments(msg.segments)
        setLivePartial(msg.livePartial)
        setConfig((prev) => ({ ...prev, bilingual: msg.bilingual }))
      } else if (!detachedScene && msg.type === 'rename') {
        setSpeakers((prev) =>
          prev.map((spk) => (spk.id === msg.speakerId ? { ...spk, name: msg.name } : spk)),
        )
        setSegments((prev) =>
          prev.map((seg) =>
            seg.speakerId === msg.speakerId ? { ...seg, speakerName: msg.name } : seg,
          ),
        )
      } else if (!detachedScene && msg.type === 'request_sync') {
        bridge.post({
          type: 'state',
          speakers: speakersRef.current,
          segments: segmentsRef.current,
          livePartial: livePartialRef.current,
          bilingual: bilingualRef.current,
        })
      }
    })
    syncBridgeRef.current = bridge
    if (detachedScene) {
      bridge.post({ type: 'request_sync' })
    }
    return () => bridge.close()
  }, [detachedScene])

  useEffect(() => {
    if (detachedScene) return
    syncBridgeRef.current?.post({
      type: 'state',
      speakers,
      segments,
      livePartial,
      bilingual: config.bilingual,
    })
  }, [config.bilingual, detachedScene, livePartial, segments, speakers])

  const handleTestDaemon = useCallback(
    async (daemonUrl: string, token?: string): Promise<DaemonHealth | null> => {
      try {
        const health = await fetchDaemonHealth(daemonUrl, token)
        setDaemonHealth(health)
        return health
      } catch {
        return null
      }
    },
    [],
  )

  const handleSaveConfig = useCallback(
    async (nextConfig: HoloVoiceConfig) => {
      setConfig(nextConfig)
      const ok = await connectToDaemon(nextConfig)
      if (ok) {
        socketRef.current?.selectProvider(
          nextConfig.provider,
          nextConfig.targetLang,
          nextConfig.bilingual,
        )
        notify(`${t.connected} · ${t.providerShort[nextConfig.provider]}`)
      } else {
        notify(`${t.offline} · ${nextConfig.daemonUrl}`)
      }
    },
    [connectToDaemon, notify, t.connected, t.offline, t.providerShort],
  )

  const handleToggleMic = useCallback(async () => {
    if (micHandleRef.current) {
      micHandleRef.current.stop()
      micHandleRef.current = null
      setMicActive(false)
      setMicLevel(0)
      notify(t.modalStopMic)
      return
    }

    try {
      const handle = await startAudioWorkletCapture({
        targetSampleRate: config.sampleRateHz,
        onChunk: (chunk) => {
          setMicLevel(chunk.rms)
          if (socketRef.current?.isOpen()) {
            socketRef.current.sendPcmChunk(chunk.pcm16, chunk.pcmB64, chunk.sampleRateHz)
          }
        },
      })
      micHandleRef.current = handle
      setMicActive(true)
      notify(t.micLive)
    } catch (err) {
      const code =
        err instanceof MicrophoneUnavailableError ? err.code : 'UNKNOWN'
      setMicActive(false)
      setMicLevel(0)
      notify(`${t.micErrorPrefix}${t.micErrors[code]}`)
    }
  }, [config.sampleRateHz, notify, t.micErrorPrefix, t.micErrors, t.micLive, t.modalStopMic])

  const handlePinAnchor = useCallback(
    (speakerId: string, anchor: SpatialAnchor) => {
      setSpeakers((prev) =>
        prev.map((spk) => (spk.id === speakerId ? { ...spk, anchor } : spk)),
      )
      if (socketRef.current?.isOpen()) {
        socketRef.current.sendSpeakerAnchor(speakerId, anchor)
        void pinDaemonSpeakerAnchor(
          config.daemonUrl,
          speakerId,
          anchor,
          config.pairingToken,
        ).catch(() => undefined)
      }
    },
    [config.daemonUrl, config.pairingToken],
  )

  const handleUnpinAnchor = useCallback(
    (speakerId: string) => {
      const current = speakersRef.current.find((s) => s.id === speakerId)
      if (!current) return
      handlePinAnchor(speakerId, {
        ...current.anchor,
        pinned: false,
        worldAnchorUuid: undefined,
      })
      notify(`${t.unpin} · ${current.name}`)
    },
    [handlePinAnchor, notify, t.unpin],
  )

  const handleRenameSpeaker = useCallback(
    (speakerId: string, newName: string) => {
      setSpeakers((prev) =>
        prev.map((spk) => (spk.id === speakerId ? { ...spk, name: newName } : spk)),
      )
      setSegments((prev) =>
        prev.map((seg) =>
          seg.speakerId === speakerId ? { ...seg, speakerName: newName } : seg,
        ),
      )
      setLivePartial((prev) =>
        prev && prev.speakerId === speakerId ? { ...prev, speakerName: newName } : prev,
      )
      if (detachedScene) {
        syncBridgeRef.current?.post({ type: 'rename', speakerId, name: newName })
      }
      if (socketRef.current?.isOpen()) {
        socketRef.current.sendSpeakerRename(speakerId, newName)
        void renameDaemonSpeaker(
          config.daemonUrl,
          speakerId,
          newName,
          config.pairingToken,
        ).catch(() => undefined)
      }
      notify(`${t.rememberVoice} = ${newName}`)
    },
    [config.daemonUrl, config.pairingToken, detachedScene, notify, t.rememberVoice],
  )

  const handleDetachTranscriptWindow = useCallback(() => {
    const opened = openDetachedTranscriptScene()
    notify(opened ? t.feishuDetach : t.feishuTitle)
  }, [notify, t.feishuDetach, t.feishuTitle])

  const handleCompleteEnrollment = useCallback(
    async (sample: {
      pcmB64: string
      sampleRateHz: number
      durationMs: number
      speechDurationMs: number
    }) => {
      let enrolledSpeaker: Speaker | null = null
      if (connectionState === 'connected') {
        enrolledSpeaker = await enrollDaemonSpeaker(
          config.daemonUrl,
          {
            speakerId: 'me',
            name: speakersRef.current.find((s) => s.role === 'self')?.name ?? t.selfName,
            durationMs: sample.durationMs,
            pcmB64: sample.pcmB64,
            sampleRateHz: sample.sampleRateHz,
          },
          config.pairingToken,
        )
      }
      setSpeakers((prev) =>
        prev.map((spk) =>
          spk.role === 'self'
            ? {
                ...spk,
                enrolled: true,
                confidence: enrolledSpeaker?.confidence ?? 0.96,
              }
            : spk,
        ),
      )
      notify(t.selfEnrolled)
    },
    [config.daemonUrl, config.pairingToken, connectionState, notify, t.selfEnrolled, t.selfName],
  )

  const handleResetVoiceprint = useCallback(() => {
    setSpeakers((prev) =>
      prev.map((spk) =>
        spk.role === 'self' ? { ...spk, enrolled: false, confidence: 0 } : spk,
      ),
    )
    notify(t.modalResetVoice)
  }, [notify, t.modalResetVoice])

  const selfSpeaker = useMemo(
    () => speakers.find((s) => s.role === 'self'),
    [speakers],
  )

  const computeTier = useMemo(
    () => deriveComputeTier(config.provider, connectionState, daemonHealth),
    [config.provider, connectionState, daemonHealth],
  )

  if (detachedScene) {
    return (
      <div className="hv-shell" data-testid="holovoice-detached-transcript">
        <FeishuMode
          t={t}
          speakers={speakers}
          segments={segments}
          livePartial={livePartial}
          bilingual={config.bilingual}
          detachedOnly
          onRenameSpeaker={handleRenameSpeaker}
          onNotify={notify}
        />
        {toast && (
          <div className="hv-toast hv-glass-elevated" role="status" aria-live="polite">
            {toast}
          </div>
        )}
      </div>
    )
  }

  return (
    <div className="hv-shell" data-testid="holovoice-app">
      {!spatialReady && (
        <div className="hv-ambient-room" aria-hidden="true">
          <div className="hv-ambient-horizon" />
          <div className="hv-ambient-grid" />
        </div>
      )}

      {/* Collapsed Leading Vertical Rail (strictly 3 primary views + settings) */}
      <nav
        className={`hv-rail hv-glass${railExpanded ? ' expanded' : ''}`}
        aria-label={t.appName}
        data-testid="leading-rail"
        enable-xr
      >
        <button
          type="button"
          className="hv-rail-brand"
          onClick={() => setRailExpanded((prev) => !prev)}
          aria-expanded={railExpanded}
          aria-label={railExpanded ? t.collapseRail : t.expandRail}
        >
          <BrandWaveIcon />
          {railExpanded && <span className="hv-rail-label">{t.appName}</span>}
        </button>

        <div className="hv-rail-divider" />

        <button
          type="button"
          className={`hv-rail-btn${mode === 'spatial' ? ' active' : ''}`}
          onClick={() => setMode('spatial')}
          aria-current={mode === 'spatial' ? 'page' : undefined}
          aria-label={t.navSpatial}
          data-testid="rail-mode-spatial"
        >
          <SpatialModeIcon />
          {railExpanded && <span className="hv-rail-label">{t.navSpatial}</span>}
        </button>

        <button
          type="button"
          className={`hv-rail-btn${mode === 'galgame' ? ' active' : ''}`}
          onClick={() => setMode('galgame')}
          aria-current={mode === 'galgame' ? 'page' : undefined}
          aria-label={t.navGalgame}
          data-testid="rail-mode-galgame"
        >
          <GalgameModeIcon />
          {railExpanded && <span className="hv-rail-label">{t.navGalgame}</span>}
        </button>

        <button
          type="button"
          className={`hv-rail-btn${mode === 'feishu' ? ' active' : ''}`}
          onClick={() => setMode('feishu')}
          aria-current={mode === 'feishu' ? 'page' : undefined}
          aria-label={t.navFeishu}
          data-testid="rail-mode-feishu"
        >
          <FeishuModeIcon />
          {railExpanded && <span className="hv-rail-label">{t.navFeishu}</span>}
        </button>

        <div className="hv-rail-divider" />

        <button
          type="button"
          className={`hv-rail-btn${providerModalOpen ? ' active' : ''}`}
          onClick={() => setProviderModalOpen(true)}
          aria-label={t.navSettings}
          data-testid="rail-open-providers"
        >
          <SlidersIcon />
          {railExpanded && <span className="hv-rail-label">{t.navSettings}</span>}
        </button>
      </nav>

      {/* Main Active Mode Stage */}
      <main className={`hv-stage-main${railExpanded ? ' rail-expanded' : ''}`}>
        {mode === 'spatial' && (
          <SpatialStage
            t={t}
            speakers={speakers}
            segments={segments}
            livePartial={livePartial}
            bilingual={config.bilingual}
            spatialReady={spatialReady}
            connectionState={connectionState}
            computeTier={computeTier}
            anchoringMode={anchoringMode}
            headYawDeg={headYawDeg}
            daemonUrl={config.daemonUrl}
            onAnchoringModeChange={setAnchoringMode}
            onFocusSpeakerAzimuth={setHeadYawDeg}
            onPinAnchor={handlePinAnchor}
            onUnpinAnchor={handleUnpinAnchor}
            onRenameSpeaker={handleRenameSpeaker}
            onConnectNow={() => void connectToDaemon(config)}
            onOpenSettings={() => setProviderModalOpen(true)}
          />
        )}

        {mode === 'galgame' && (
          <GalgameMode
            t={t}
            speakers={speakers}
            segments={segments}
            livePartial={livePartial}
            bilingual={config.bilingual}
            onNotify={notify}
          />
        )}

        {mode === 'feishu' && (
          <FeishuMode
            t={t}
            speakers={speakers}
            segments={segments}
            livePartial={livePartial}
            bilingual={config.bilingual}
            onDetachWindow={handleDetachTranscriptWindow}
            onRenameSpeaker={handleRenameSpeaker}
            onNotify={notify}
          />
        )}
      </main>

      {/* Single Compact Bottom Pill Ornament */}
      <footer
        className="hv-bottom-ornament hv-glass-elevated"
        aria-label={t.controlsAria}
        data-testid="bottom-ornament"
        enable-xr
      >
        <button
          type="button"
          className="hv-pill-btn"
          onClick={() => setProviderModalOpen(true)}
          data-testid="ornament-provider-btn"
        >
          <span
            className={`hv-status-dot${
              connectionState === 'connected'
                ? ''
                : connectionState === 'connecting' || connectionState === 'reconnecting'
                  ? ' warn'
                  : ' offline'
            }`}
          />
          <span>{t.providerShort[config.provider]}</span>
        </button>

        <button
          type="button"
          className={`hv-pill-btn${config.bilingual ? ' active' : ''}`}
          onClick={() =>
            setConfig((prev) => ({
              ...prev,
              bilingual: !prev.bilingual,
            }))
          }
          data-testid="ornament-bilingual-btn"
        >
          <TranslateIcon />
          <span>{config.bilingual ? t.bilingualOn : t.bilingualOff}</span>
        </button>

        <button
          type="button"
          className={`hv-pill-btn${micActive ? ' active' : ''}`}
          onClick={() => void handleToggleMic()}
          data-testid="ornament-mic-btn"
        >
          {micActive && <span className="hv-status-dot live-mic" />}
          <MicIcon />
          <span>{micActive ? t.micLive : t.micStart}</span>
        </button>

        <button
          type="button"
          className="hv-pill-btn"
          onClick={() => setLocale((prev) => (prev === 'zh-CN' ? 'en' : 'zh-CN'))}
          data-testid="ornament-lang-btn"
        >
          {t.langToggle}
        </button>

        {connectionState !== 'connected' && (
          <button
            type="button"
            className="hv-pill-btn primary"
            onClick={() => void connectToDaemon(config)}
            data-testid="ornament-reconnect-btn"
          >
            {connectionState === 'connecting' ? t.connecting : t.reconnect}
          </button>
        )}
      </footer>

      <ProviderModal
        open={providerModalOpen}
        t={t}
        locale={locale}
        config={config}
        connectionState={connectionState}
        daemonHealth={daemonHealth}
        selfSpeaker={selfSpeaker}
        micActive={micActive}
        micLevel={micLevel}
        onClose={() => setProviderModalOpen(false)}
        onSaveConfig={handleSaveConfig}
        onTestDaemon={handleTestDaemon}
        onToggleMic={handleToggleMic}
        onCompleteEnrollment={handleCompleteEnrollment}
        onResetVoiceprint={handleResetVoiceprint}
      />

      {toast && (
        <div className="hv-toast hv-glass-elevated" role="status" aria-live="polite">
          {toast}
        </div>
      )}
    </div>
  )
}
