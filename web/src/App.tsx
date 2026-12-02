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
import { startAudioWorkletCapture, type MicStreamHandle } from './engine/audioCapture'
import {
  enrollDaemonSpeaker,
  fetchDaemonHealth,
  HoloVoiceSocketClient,
  patchDaemonConfig,
  pinDaemonSpeakerAnchor,
  renameDaemonSpeaker,
} from './engine/daemonClient'
import {
  createInitialDemoSpeakers,
  createSeededDemoSegments,
  OfflineDemoSimulator,
} from './engine/demoSimulator'
import {
  applyFaceObservationsToSpeakers,
  SpatialMlFaceBoxTracker,
} from './engine/faceAnchorProvider'
import {
  isDetachedTranscriptScene,
  openDetachedTranscriptScene,
  SceneSyncBridge,
} from './engine/spatialWindow'
import {
  DEFAULT_CONFIG,
  type CaptionSegment,
  type ConnectionState,
  type DaemonHealth,
  type DisplayMode,
  type HoloVoiceConfig,
  type ProviderId,
  type ServerEvent,
  type SpatialAnchor,
  type Speaker,
} from './types/holovoice'

const PROVIDER_SHORT_LABELS: Record<ProviderId, string> = {
  demo: 'Demo Sim',
  openai: 'OpenAI RT',
  doubao: 'Doubao v3',
  local: 'sherpa-onnx',
}

export function App() {
  const spatialReady = useSpatialReady()
  const [mode, setMode] = useState<DisplayMode>('spatial')
  const [railExpanded, setRailExpanded] = useState(false)
  const [providerModalOpen, setProviderModalOpen] = useState(false)
  const [config, setConfig] = useState<HoloVoiceConfig>(DEFAULT_CONFIG)
  const [connectionState, setConnectionState] = useState<ConnectionState>('offline-demo')
  const [daemonHealth, setDaemonHealth] = useState<DaemonHealth | null>(null)
  const [demoRunning, setDemoRunning] = useState(true)
  const [faceTrackingActive, setFaceTrackingActive] = useState(true)
  const [headYawDeg, setHeadYawDeg] = useState(0)
  const [toast, setToast] = useState<string | null>(null)
  const detachedScene = useMemo(() => isDetachedTranscriptScene(), [])

  const initialSpeakersRef = useRef<Speaker[] | null>(null)
  if (!initialSpeakersRef.current) {
    initialSpeakersRef.current = createInitialDemoSpeakers()
  }

  const [speakers, setSpeakers] = useState<Speaker[]>(() => initialSpeakersRef.current!)
  const [segments, setSegments] = useState<CaptionSegment[]>(() =>
    createSeededDemoSegments(initialSpeakersRef.current!),
  )
  const [livePartial, setLivePartial] = useState<CaptionSegment | null>(null)

  const [micActive, setMicActive] = useState(false)
  const [micSimulated, setMicSimulated] = useState(false)
  const [micLevel, setMicLevel] = useState(0)

  const speakersRef = useRef<Speaker[]>(speakers)
  speakersRef.current = speakers
  const segmentsRef = useRef<CaptionSegment[]>(segments)
  segmentsRef.current = segments
  const livePartialRef = useRef<CaptionSegment | null>(livePartial)
  livePartialRef.current = livePartial
  const bilingualRef = useRef<boolean>(config.bilingual)
  bilingualRef.current = config.bilingual

  const simulatorRef = useRef<OfflineDemoSimulator | null>(null)
  const socketRef = useRef<HoloVoiceSocketClient | null>(null)
  const micHandleRef = useRef<MicStreamHandle | null>(null)
  const syncBridgeRef = useRef<SceneSyncBridge | null>(null)
  const faceTrackerRef = useRef<SpatialMlFaceBoxTracker>(new SpatialMlFaceBoxTracker())
  const toastTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null)

  const notify = useCallback((message: string) => {
    setToast(message)
    if (toastTimerRef.current !== null) clearTimeout(toastTimerRef.current)
    toastTimerRef.current = setTimeout(() => setToast(null), 3200)
  }, [])

  useEffect(() => {
    if (spatialReady) {
      document.documentElement.classList.add('is-spatial')
    } else {
      document.documentElement.classList.remove('is-spatial')
    }
  }, [spatialReady])

  const applyPartialSegment = useCallback((segment: CaptionSegment) => {
    setLivePartial(segment)
    setSpeakers((prev) =>
      prev.map((spk) => ({
        ...spk,
        active: spk.id === segment.speakerId,
        lastSpokeMs: spk.id === segment.speakerId ? segment.endMs : spk.lastSpokeMs,
      })),
    )
  }, [])

  const applyFinalSegment = useCallback((segment: CaptionSegment) => {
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
      return [...prev.slice(-119), segment]
    })
    setSpeakers((prev) =>
      prev.map((spk) => ({
        ...spk,
        active: spk.id === segment.speakerId,
        confidence: spk.id === segment.speakerId ? segment.confidence : spk.confidence,
        lastSpokeMs: spk.id === segment.speakerId ? segment.endMs : spk.lastSpokeMs,
      })),
    )
  }, [])

  const handleServerEvent = useCallback(
    (event: ServerEvent) => {
      if (event.type === 'snapshot') {
        if (event.speakers.length > 0) setSpeakers(event.speakers)
        if (event.segments.length > 0) setSegments(event.segments)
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
    [applyFinalSegment, applyPartialSegment, notify],
  )

  // Initialize Offline Demo Simulator (main scene only; detached transcript syncs via BroadcastChannel)
  useEffect(() => {
    if (detachedScene) return
    const sim = new OfflineDemoSimulator({
      onPartial: applyPartialSegment,
      onFinal: applyFinalSegment,
      getSpeakerById: (id) => speakersRef.current.find((s) => s.id === id),
    })
    simulatorRef.current = sim
    sim.start()

    return () => {
      sim.stop()
      socketRef.current?.disconnect()
      micHandleRef.current?.stop()
      if (toastTimerRef.current !== null) clearTimeout(toastTimerRef.current)
    }
  }, [applyFinalSegment, applyPartialSegment, detachedScene])

  // SpatialML FaceBox gentle EMA smoothing loop for unpinned interlocutors
  useEffect(() => {
    if (detachedScene || !faceTrackingActive) return
    const timer = setInterval(() => {
      setSpeakers((prev) => {
        const observations = faceTrackerRef.current.observe(prev, Date.now())
        return applyFaceObservationsToSpeakers(prev, observations)
      })
    }, 1800)
    return () => clearInterval(timer)
  }, [detachedScene, faceTrackingActive])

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

  // Start/stop simulator based on live connection state and demoRunning flag
  useEffect(() => {
    const sim = simulatorRef.current
    if (!sim) return
    if (connectionState === 'connected') {
      sim.stop()
      return
    }
    if (demoRunning) {
      sim.start()
    } else {
      sim.stop()
    }
  }, [connectionState, demoRunning])

  const connectToDaemon = useCallback(
    async (targetConfig: HoloVoiceConfig) => {
      try {
        const health = await fetchDaemonHealth(targetConfig.daemonUrl)
        setDaemonHealth(health)
        if (!health.ok) {
          setConnectionState('offline-demo')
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

        socketRef.current.connect(targetConfig.daemonUrl, health.wsPath)
        await patchDaemonConfig(targetConfig.daemonUrl, {
          provider: targetConfig.provider,
          targetLang: targetConfig.targetLang,
          bilingual: targetConfig.bilingual,
          vadMode: targetConfig.vadMode,
          sampleRateHz: targetConfig.sampleRateHz,
        }).catch(() => undefined)
        return true
      } catch {
        setConnectionState('offline-demo')
        return false
      }
    },
    [handleServerEvent],
  )

  const handleTestDaemon = useCallback(async (daemonUrl: string): Promise<DaemonHealth | null> => {
    try {
      const health = await fetchDaemonHealth(daemonUrl)
      setDaemonHealth(health)
      return health
    } catch {
      return null
    }
  }, [])

  const handleSaveConfig = useCallback(
    async (nextConfig: HoloVoiceConfig) => {
      setConfig(nextConfig)
      if (nextConfig.provider === 'demo') {
        socketRef.current?.disconnect()
        setConnectionState('offline-demo')
        setDemoRunning(true)
        notify('Switched to Built-in Multi-Speaker Demo')
        return
      }

      const ok = await connectToDaemon(nextConfig)
      if (ok) {
        socketRef.current?.selectProvider(
          nextConfig.provider,
          nextConfig.targetLang,
          nextConfig.bilingual,
        )
        notify(`Connected ${PROVIDER_SHORT_LABELS[nextConfig.provider]} via holovoice-daemon`)
      } else {
        notify(
          `${PROVIDER_SHORT_LABELS[nextConfig.provider]} selected — start holovoice-daemon to stream live (Offline Demo continues)`,
        )
      }
    },
    [connectToDaemon, notify],
  )

  const handleToggleMic = useCallback(async () => {
    if (micHandleRef.current) {
      micHandleRef.current.stop()
      micHandleRef.current = null
      setMicActive(false)
      setMicSimulated(false)
      setMicLevel(0)
      notify('Stopped browser microphone capture')
      return
    }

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
    setMicSimulated(handle.simulated)
    notify(
      handle.simulated
        ? 'Mic active in synthetic PCM16 loopback mode'
        : 'Streaming 16kHz PCM16 via AudioWorklet',
    )
  }, [config.sampleRateHz, notify])

  const handlePinAnchor = useCallback(
    (speakerId: string, anchor: SpatialAnchor) => {
      setSpeakers((prev) =>
        prev.map((spk) => (spk.id === speakerId ? { ...spk, anchor } : spk)),
      )
      if (socketRef.current?.isOpen()) {
        socketRef.current.sendSpeakerAnchor(speakerId, anchor)
        void pinDaemonSpeakerAnchor(config.daemonUrl, speakerId, anchor).catch(() => undefined)
      }
    },
    [config.daemonUrl],
  )

  const handleResetAnchor = useCallback(
    (speakerId: string) => {
      const defaults = createInitialDemoSpeakers()
      const baseline = defaults.find((s) => s.id === speakerId)
      if (!baseline) return
      handlePinAnchor(speakerId, baseline.anchor)
      notify(`Unpinned ${baseline.name}'s subtitle card`)
    },
    [handlePinAnchor, notify],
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
        void renameDaemonSpeaker(config.daemonUrl, speakerId, newName).catch(() => undefined)
      }
      notify(`Renamed speaker to ${newName}`)
    },
    [config.daemonUrl, detachedScene, notify],
  )

  const handleDetachTranscriptWindow = useCallback(() => {
    const opened = openDetachedTranscriptScene()
    notify(
      opened
        ? 'Detached WebSpatial Transcript Window launched'
        : 'Prepared WebSpatial Transcript scene (popup blocked by browser)',
    )
  }, [notify])

  const handleCompleteEnrollment = useCallback(
    async (sample: {
      pcmB64: string
      sampleRateHz: number
      durationMs: number
      usedRealMic: boolean
    }) => {
      setSpeakers((prev) =>
        prev.map((spk) =>
          spk.role === 'self' ? { ...spk, enrolled: true, confidence: 0.98 } : spk,
        ),
      )
      if (connectionState === 'connected') {
        await enrollDaemonSpeaker(config.daemonUrl, {
          speakerId: 'me',
          name: speakersRef.current.find((s) => s.role === 'self')?.name ?? 'Me',
          durationMs: sample.durationMs,
          pcmB64: sample.pcmB64,
          sampleRateHz: sample.sampleRateHz,
        }).catch(() => undefined)
      }
      notify('Voiceprint enrolled for Me (98% match)')
    },
    [config.daemonUrl, connectionState, notify],
  )

  const handleResetVoiceprint = useCallback(() => {
    setSpeakers((prev) =>
      prev.map((spk) =>
        spk.role === 'self' ? { ...spk, enrolled: false, confidence: 0.5 } : spk,
      ),
    )
    notify('Cleared local voiceprint enrollment')
  }, [notify])

  const handleStepDemo = useCallback(() => {
    simulatorRef.current?.triggerNextFinal()
  }, [])

  const selfSpeaker = useMemo(
    () => speakers.find((s) => s.role === 'self'),
    [speakers],
  )

  if (detachedScene) {
    return (
      <div className="hv-shell" data-testid="holovoice-detached-transcript">
        <FeishuMode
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
      {/* Ambient spatial studio perspective backdrop (hidden when true XR passthrough active) */}
      {!spatialReady && (
        <div className="hv-ambient-room" aria-hidden="true">
          <div className="hv-ambient-horizon" />
          <div className="hv-ambient-grid" />
        </div>
      )}

      {/* Collapsed Leading Vertical Rail (<=3 display modes + provider trigger) */}
      <nav
        className={`hv-rail hv-glass${railExpanded ? ' expanded' : ''}`}
        aria-label="HoloVoice XR Display Modes"
        data-testid="leading-rail"
        enable-xr
      >
        <button
          type="button"
          className="hv-rail-brand"
          onClick={() => setRailExpanded((prev) => !prev)}
          aria-expanded={railExpanded}
          aria-label={railExpanded ? 'Collapse navigation rail' : 'Expand navigation rail'}
        >
          <BrandWaveIcon />
          {railExpanded && <span className="hv-rail-label">HoloVoice XR</span>}
        </button>

        <div className="hv-rail-divider" />

        <button
          type="button"
          className={`hv-rail-btn${mode === 'spatial' ? ' active' : ''}`}
          onClick={() => setMode('spatial')}
          aria-current={mode === 'spatial' ? 'page' : undefined}
          aria-label="Spatial Per-Speaker MR Mode"
          data-testid="rail-mode-spatial"
        >
          <SpatialModeIcon />
          {railExpanded && <span className="hv-rail-label">Spatial MR</span>}
        </button>

        <button
          type="button"
          className={`hv-rail-btn${mode === 'galgame' ? ' active' : ''}`}
          onClick={() => setMode('galgame')}
          aria-current={mode === 'galgame' ? 'page' : undefined}
          aria-label="Galgame Visual-Novel MR Mode"
          data-testid="rail-mode-galgame"
        >
          <GalgameModeIcon />
          {railExpanded && <span className="hv-rail-label">Galgame VN</span>}
        </button>

        <button
          type="button"
          className={`hv-rail-btn${mode === 'feishu' ? ' active' : ''}`}
          onClick={() => setMode('feishu')}
          aria-current={mode === 'feishu' ? 'page' : undefined}
          aria-label="Feishu Calm Transcript Mode"
          data-testid="rail-mode-feishu"
        >
          <FeishuModeIcon />
          {railExpanded && <span className="hv-rail-label">Transcript</span>}
        </button>

        <div className="hv-rail-divider" />

        <button
          type="button"
          className={`hv-rail-btn${providerModalOpen ? ' active' : ''}`}
          onClick={() => setProviderModalOpen(true)}
          aria-label="Open Provider and Voiceprint Settings"
          data-testid="rail-open-providers"
        >
          <SlidersIcon />
          {railExpanded && <span className="hv-rail-label">Providers</span>}
        </button>
      </nav>

      {/* Main Active Mode Stage */}
      <main className={`hv-stage-main${railExpanded ? ' rail-expanded' : ''}`}>
        {mode === 'spatial' && (
          <SpatialStage
            speakers={speakers}
            segments={segments}
            livePartial={livePartial}
            bilingual={config.bilingual}
            spatialReady={spatialReady}
            faceTrackingActive={faceTrackingActive}
            headYawDeg={headYawDeg}
            onHeadYawChange={setHeadYawDeg}
            onToggleFaceTracking={() => {
              setFaceTrackingActive((prev) => {
                const next = !prev
                notify(
                  next
                    ? 'SpatialML FaceBox EMA (α=0.15) enabled'
                    : 'SpatialML FaceBox tracking paused (static anchors)',
                )
                return next
              })
            }}
            onPinAnchor={handlePinAnchor}
            onResetAnchor={handleResetAnchor}
          />
        )}

        {mode === 'galgame' && (
          <GalgameMode
            speakers={speakers}
            segments={segments}
            livePartial={livePartial}
            bilingual={config.bilingual}
            onStepDemo={handleStepDemo}
            onNotify={notify}
          />
        )}

        {mode === 'feishu' && (
          <FeishuMode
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
        aria-label="Live Captions Controls"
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
                : connectionState === 'error'
                  ? ' warn'
                  : ' demo'
            }`}
          />
          <span>{PROVIDER_SHORT_LABELS[config.provider]}</span>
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
          <span>{config.bilingual ? 'Bilingual' : 'Mono'}</span>
        </button>

        <button
          type="button"
          className={`hv-pill-btn${micActive ? ' active' : ''}`}
          onClick={() => void handleToggleMic()}
          data-testid="ornament-mic-btn"
        >
          {micActive && <span className="hv-status-dot live-mic" />}
          <MicIcon />
          <span>{micActive ? 'Mic Live' : 'Mic'}</span>
        </button>

        <button
          type="button"
          className="hv-pill-btn primary"
          onClick={() => {
            if (connectionState === 'connected') {
              handleStepDemo()
            } else {
              setDemoRunning((prev) => !prev)
            }
          }}
          data-testid="ornament-playback-btn"
        >
          {connectionState === 'connected' ? 'Sync' : demoRunning ? 'Pause Demo' : 'Resume Demo'}
        </button>
      </footer>

      {/* Provider & 3s Voiceprint Modal */}
      <ProviderModal
        open={providerModalOpen}
        config={config}
        connectionState={connectionState}
        daemonHealth={daemonHealth}
        selfSpeaker={selfSpeaker}
        micActive={micActive}
        micSimulated={micSimulated}
        micLevel={micLevel}
        onClose={() => setProviderModalOpen(false)}
        onSaveConfig={handleSaveConfig}
        onTestDaemon={handleTestDaemon}
        onToggleMic={handleToggleMic}
        onCompleteEnrollment={handleCompleteEnrollment}
        onResetVoiceprint={handleResetVoiceprint}
      />

      {/* Calm Transient Toast */}
      {toast && (
        <div className="hv-toast hv-glass-elevated" role="status" aria-live="polite">
          {toast}
        </div>
      )}
    </div>
  )
}
