import type React from 'react'
import { useCallback, useMemo, useRef, useState } from 'react'
import {
  Entity,
  Reality,
  SceneGraph,
  SphereEntity,
  UnlitMaterial,
} from '@webspatial/react-sdk'
import {
  CRANIUM_UPPER_CHEST_OFFSET_M,
  RADIAL_SEAT_PRESETS,
  projectSpeakerToStage,
  radialSeatToAnchor,
  stagePointToAnchor,
} from '../engine/spatialMath'
import type { Translations } from '../i18n'
import type {
  AnchoringMode,
  CaptionSegment,
  ComputeTier,
  ConnectionState,
  SpatialAnchor,
  Speaker,
} from '../types/holovoice'

interface SpatialStageProps {
  t: Translations
  speakers: Speaker[]
  segments: CaptionSegment[]
  livePartial: CaptionSegment | null
  bilingual: boolean
  spatialReady: boolean
  connectionState: ConnectionState
  computeTier: ComputeTier
  anchoringMode: AnchoringMode
  headYawDeg: number
  onAnchoringModeChange: (mode: AnchoringMode) => void
  onFocusSpeakerAzimuth: (azimuthDeg: number) => void
  onPinAnchor: (speakerId: string, anchor: SpatialAnchor) => void
  onUnpinAnchor: (speakerId: string) => void
  onRenameSpeaker: (speakerId: string, newName: string) => void
  onConnectNow: () => void
  onOpenSettings: () => void
}

interface DragState {
  speakerId: string
  pointerId: number
}

const ANCHORING_MODES: readonly AnchoringMode[] = [
  'face_stage',
  'gaze_pin',
  'radial_seat',
  'peripheral_hud',
]

export function SpatialStage({
  t,
  speakers,
  segments,
  livePartial,
  bilingual,
  spatialReady,
  connectionState,
  computeTier,
  anchoringMode,
  headYawDeg,
  onAnchoringModeChange,
  onFocusSpeakerAzimuth,
  onPinAnchor,
  onUnpinAnchor,
  onRenameSpeaker,
  onConnectNow,
  onOpenSettings,
}: SpatialStageProps) {
  const stageRef = useRef<HTMLDivElement | null>(null)
  const [dragState, setDragState] = useState<DragState | null>(null)
  const [renamingId, setRenamingId] = useState<string | null>(null)
  const [renameDraft, setRenameDraft] = useState('')
  const [selectedSeatSpeakerId, setSelectedSeatSpeakerId] = useState<string | null>(null)

  const latestBySpeaker = useMemo(() => {
    const map = new Map<string, CaptionSegment>()
    for (const seg of segments) {
      map.set(seg.speakerId, seg)
    }
    if (livePartial) {
      map.set(livePartial.speakerId, livePartial)
    }
    return map
  }, [segments, livePartial])

  const selfSpeaker = useMemo(
    () => speakers.find((s) => s.role === 'self'),
    [speakers],
  )

  const interlocutors = useMemo(
    () => speakers.filter((s) => s.role !== 'self'),
    [speakers],
  )

  const projectedInterlocutors = useMemo(
    () =>
      interlocutors.map((speaker) => ({
        speaker,
        projection: projectSpeakerToStage(speaker.anchor, headYawDeg, 0),
        caption: latestBySpeaker.get(speaker.id),
      })),
    [interlocutors, headYawDeg, latestBySpeaker],
  )

  const visibleSpeakers =
    anchoringMode === 'peripheral_hud'
      ? projectedInterlocutors
      : projectedInterlocutors.filter((item) => item.projection.visible)

  const leftOffFov =
    anchoringMode === 'peripheral_hud'
      ? []
      : projectedInterlocutors.filter((item) => item.projection.offFovDirection === 'left')

  const rightOffFov =
    anchoringMode === 'peripheral_hud'
      ? []
      : projectedInterlocutors.filter((item) => item.projection.offFovDirection === 'right')

  const selfCaption = selfSpeaker ? latestBySpeaker.get(selfSpeaker.id) : undefined

  const activeSeatSpeaker = useMemo(() => {
    if (selectedSeatSpeakerId) {
      const found = interlocutors.find((s) => s.id === selectedSeatSpeakerId)
      if (found) return found
    }
    return interlocutors.find((s) => s.active) ?? interlocutors[0] ?? null
  }, [interlocutors, selectedSeatSpeakerId])

  const handleCardPointerDown = useCallback(
    (speakerId: string, event: React.PointerEvent<HTMLDivElement>) => {
      if ((event.target as HTMLElement).closest('button, input')) return
      event.stopPropagation()
      event.currentTarget.setPointerCapture(event.pointerId)
      setDragState({ speakerId, pointerId: event.pointerId })
    },
    [],
  )

  const handleCardPointerMove = useCallback(
    (speaker: Speaker, event: React.PointerEvent<HTMLDivElement>) => {
      if (!dragState || dragState.speakerId !== speaker.id || dragState.pointerId !== event.pointerId) {
        return
      }
      const rect = stageRef.current?.getBoundingClientRect()
      if (!rect || rect.width <= 0 || rect.height <= 0) return
      const xPct = ((event.clientX - rect.left) / rect.width) * 100
      const yPct = ((event.clientY - rect.top) / rect.height) * 100
      const updatedAnchor = stagePointToAnchor(xPct, yPct, headYawDeg, speaker.anchor)
      onPinAnchor(speaker.id, updatedAnchor)
    },
    [dragState, headYawDeg, onPinAnchor],
  )

  const handleCardPointerUp = useCallback(
    (speakerId: string, event: React.PointerEvent<HTMLDivElement>) => {
      if (!dragState || dragState.speakerId !== speakerId) return
      if (event.currentTarget.hasPointerCapture(event.pointerId)) {
        event.currentTarget.releasePointerCapture(event.pointerId)
      }
      setDragState(null)
    },
    [dragState],
  )

  const beginInlineRename = (speaker: Speaker) => {
    setRenamingId(speaker.id)
    setRenameDraft(speaker.name)
  }

  const commitInlineRename = () => {
    if (!renamingId) return
    const cleaned = renameDraft.trim()
    if (cleaned) {
      onRenameSpeaker(renamingId, cleaned)
    }
    setRenamingId(null)
    setRenameDraft('')
  }

  const hasLiveInterlocutors = interlocutors.length > 0

  return (
    <section
      ref={stageRef}
      className="hv-spatial-stage"
      aria-label={t.navSpatial}
      data-testid="spatial-stage"
      enable-xr-monitor
    >
      {/* True 3D volumetric speaker anchor beacons when running inside WebSpatial OS */}
      {spatialReady && hasLiveInterlocutors && (
        <div className="hv-reality-layer" aria-hidden="true">
          <Reality
            style={
              {
                width: '100%',
                height: '100%',
                '--xr-depth': 220,
                '--xr-back': 40,
              } as React.CSSProperties
            }
          >
            {interlocutors.map((spk) => (
              <UnlitMaterial key={`mat-${spk.id}`} id={`spk-mat-${spk.id}`} color={spk.colorHex} />
            ))}
            <SceneGraph>
              {interlocutors.map((spk) => (
                <Entity
                  key={`ent-${spk.id}`}
                  position={{
                    x: spk.anchor.x * 0.25,
                    y: spk.anchor.y * 0.25 + CRANIUM_UPPER_CHEST_OFFSET_M * 0.15,
                    z: spk.anchor.z * 0.12,
                  }}
                >
                  <SphereEntity
                    radius={spk.active ? 0.042 : 0.028}
                    materials={[`spk-mat-${spk.id}`]}
                  />
                </Entity>
              ))}
            </SceneGraph>
          </Reality>
        </div>
      )}

      {/* Multi-Mode 3D Anchoring Selector + Live Compute Tier Pill (ZERO manual yaw simulation buttons!) */}
      {hasLiveInterlocutors && (
        <div className="hv-compass-bar hv-glass" enable-xr data-testid="anchoring-mode-bar">
          <span className="hv-tier-pill" data-testid="compute-tier-pill">
            <span
              className={`hv-status-dot${
                connectionState === 'connected'
                  ? ''
                  : connectionState === 'connecting' || connectionState === 'reconnecting'
                    ? ' warn'
                    : ' offline'
              }`}
            />
            <span>{t.computeTier[computeTier]}</span>
          </span>

          <div className="hv-mode-pill-group" role="tablist" aria-label={t.anchoringModeAria}>
            {ANCHORING_MODES.map((m) => (
              <button
                key={m}
                type="button"
                role="tab"
                aria-selected={anchoringMode === m}
                className={`hv-compass-btn${anchoringMode === m ? ' active' : ''}`}
                onClick={() => onAnchoringModeChange(m)}
                data-testid={`anchor-mode-${m}`}
              >
                {t.anchoringModes[m]}
              </button>
            ))}
          </div>
        </div>
      )}

      {/* Radial Seat Map Quick Assignment Panel (10 / 12 / 2 o'clock + 9 / 3 o'clock) */}
      {anchoringMode === 'radial_seat' && hasLiveInterlocutors && (
        <div className="hv-radial-panel hv-glass-elevated" data-testid="radial-seat-panel" enable-xr>
          <div className="hv-radial-head">
            <span className="hv-radial-title">{t.radialSeatTitle}</span>
            <span className="hv-card-meta">{t.radialSeatHint}</span>
          </div>
          <div className="hv-radial-speakers">
            {interlocutors.map((spk) => (
              <button
                key={spk.id}
                type="button"
                className={`hv-pill-btn${activeSeatSpeaker?.id === spk.id ? ' active' : ''}`}
                onClick={() => setSelectedSeatSpeakerId(spk.id)}
              >
                <span
                  className="hv-speaker-dot"
                  style={{ '--speaker-color': spk.colorHex } as React.CSSProperties}
                />
                <span>{spk.name}</span>
              </button>
            ))}
          </div>
          {activeSeatSpeaker && (
            <div className="hv-radial-seats">
              {RADIAL_SEAT_PRESETS.map((preset) => (
                <button
                  key={preset.clockHour}
                  type="button"
                  className={`hv-compass-btn${
                    Math.abs(activeSeatSpeaker.anchor.azimuthDeg - preset.azimuthDeg) <= 6 ? ' active' : ''
                  }`}
                  onClick={() => onPinAnchor(activeSeatSpeaker.id, radialSeatToAnchor(preset))}
                  data-testid={`radial-seat-${preset.clockHour}`}
                >
                  {t.seatLabels[preset.clockHour]}
                </button>
              ))}
            </div>
          )}
        </div>
      )}

      {/* Truthful Empty / Setup Guide when disconnected or waiting for live speakers */}
      {!hasLiveInterlocutors && (
        <div className="hv-setup-wrap">
          {connectionState !== 'connected' ? (
            <div className="hv-setup-card hv-glass-elevated" data-testid="daemon-setup-guide" enable-xr>
              <div className="hv-setup-header">
                <span className="hv-tier-pill" data-testid="compute-tier-pill">
                  <span className="hv-status-dot offline" />
                  <span>{t.computeTier[computeTier]} · {t.offline}</span>
                </span>
                <h1 className="hv-setup-title">{t.setupTitle}</h1>
                <p className="hv-setup-subtitle">{t.setupSubtitle}</p>
              </div>

              <details className="hv-setup-details">
                <summary>{t.setupInstructions}</summary>
                <div className="hv-setup-steps">
                  <div className="hv-setup-step">
                    <div className="hv-setup-step-title">{t.setupStep1Title}</div>
                    <code className="hv-setup-code">{t.setupStep1Cmd}</code>
                  </div>
                  <div className="hv-setup-step">
                    <div className="hv-setup-step-title">{t.setupStep2Title}</div>
                    <p className="hv-setup-step-desc">{t.setupStep2Desc}</p>
                  </div>
                  <div className="hv-setup-step">
                    <div className="hv-setup-step-title">{t.setupStep3Title}</div>
                    <p className="hv-setup-step-desc">{t.setupStep3Desc}</p>
                  </div>
                </div>
              </details>

              <div className="hv-setup-actions">
                <button
                  type="button"
                  className="hv-pill-btn primary"
                  onClick={onConnectNow}
                  data-testid="setup-connect-btn"
                >
                  {connectionState === 'connecting' ? t.connecting : t.setupConnectNow}
                </button>
                <button
                  type="button"
                  className="hv-pill-btn"
                  onClick={onOpenSettings}
                  data-testid="setup-settings-btn"
                >
                  {t.setupOpenSettings}
                </button>
              </div>
            </div>
          ) : (
            <div className="hv-setup-card hv-glass-elevated" data-testid="live-listening-empty" enable-xr>
              <div className="hv-setup-header">
                <span className="hv-tier-pill">
                  <span className="hv-status-dot" />
                  <span>{t.connected} · {t.computeTier[computeTier]}</span>
                </span>
                <h2 className="hv-setup-title">{t.listeningTitle}</h2>
                <p className="hv-setup-subtitle">{t.listeningSubtitle}</p>
              </div>
            </div>
          )}
        </div>
      )}

      {/* Left Off-FOV Directional Chevrons */}
      {leftOffFov.length > 0 && (
        <div className="hv-off-fov-stack left" data-testid="off-fov-left">
          {leftOffFov.map(({ speaker, projection }) => (
            <button
              key={speaker.id}
              type="button"
              className={`hv-off-fov-chip hv-glass-elevated${speaker.active ? ' speaking' : ''}`}
              style={{ '--speaker-color': speaker.colorHex } as React.CSSProperties}
              onClick={() => onFocusSpeakerAzimuth(Math.round(speaker.anchor.azimuthDeg))}
              data-testid={`off-fov-chip-${speaker.id}`}
            >
              <span aria-hidden="true">‹</span>
              <span className="hv-speaker-dot" />
              <span>
                {speaker.name} · {projection.offFovAngleDeg}°
              </span>
            </button>
          ))}
        </div>
      )}

      {/* Right Off-FOV Directional Chevrons */}
      {rightOffFov.length > 0 && (
        <div className="hv-off-fov-stack right" data-testid="off-fov-right">
          {rightOffFov.map(({ speaker, projection }) => (
            <button
              key={speaker.id}
              type="button"
              className={`hv-off-fov-chip hv-glass-elevated${speaker.active ? ' speaking' : ''}`}
              style={{ '--speaker-color': speaker.colorHex } as React.CSSProperties}
              onClick={() => onFocusSpeakerAzimuth(Math.round(speaker.anchor.azimuthDeg))}
              data-testid={`off-fov-chip-${speaker.id}`}
            >
              <span className="hv-speaker-dot" />
              <span>
                {speaker.name} · {projection.offFovAngleDeg}°
              </span>
              <span aria-hidden="true">›</span>
            </button>
          ))}
        </div>
      )}

      {/* Visible 3D-Anchored Interlocutor Bilingual Subtitle Cards */}
      {hasLiveInterlocutors && anchoringMode === 'peripheral_hud' ? (
        <div className="hv-peripheral-hud-row" data-testid="peripheral-hud-row">
          {visibleSpeakers.map(({ speaker, caption }) => {
            const isLivePartial = Boolean(caption && !caption.isFinal)
            const isSpeaking =
              speaker.active || (livePartial !== null && livePartial.speakerId === speaker.id)
            return (
              <article
                key={speaker.id}
                className={`hv-caption-card hv-glass-elevated hv-peripheral-card${isSpeaking ? ' speaking' : ''}`}
                style={{ '--speaker-color': speaker.colorHex } as React.CSSProperties}
                data-testid={`speaker-card-${speaker.id}`}
                enable-xr
              >
                <div className="hv-caption-card-head">
                  <div className="hv-speaker-tag">
                    <span className="hv-speaker-dot" />
                    <span>{speaker.name}</span>
                  </div>
                  <button
                    type="button"
                    className="hv-reset-pin-btn"
                    onClick={() => beginInlineRename(speaker)}
                    data-testid={`inline-rename-${speaker.id}`}
                  >
                    {t.rememberVoice}
                  </button>
                </div>
                <p className={`hv-caption-text${isLivePartial ? ' partial' : ''}`}>
                  {caption ? caption.text : t.streaming}
                </p>
                {bilingual && caption?.translation && (
                  <p className="hv-caption-translation">{caption.translation}</p>
                )}
              </article>
            )
          })}
        </div>
      ) : (
        visibleSpeakers.map(({ speaker, projection, caption }) => {
          const isDragging = dragState?.speakerId === speaker.id
          const isLivePartial = Boolean(caption && !caption.isFinal)
          const isSpeaking =
            speaker.active || (livePartial !== null && livePartial.speakerId === speaker.id)
          const isRenaming = renamingId === speaker.id

          return (
            <article
              key={speaker.id}
              className={`hv-speaker-anchor${isSpeaking ? ' speaking' : ''}${isDragging ? ' dragging' : ''}`}
              style={
                {
                  left: `${projection.xPct}%`,
                  top: `${projection.yPct}%`,
                  '--speaker-color': speaker.colorHex,
                } as React.CSSProperties
              }
              data-testid={`speaker-card-${speaker.id}`}
              enable-xr
            >
              <div className="hv-speaker-halo-row" aria-hidden="true">
                <div className="hv-speaker-avatar">{speaker.name.slice(0, 1).toUpperCase()}</div>
                <div className="hv-speaker-stem" />
              </div>

              <div
                className="hv-caption-card hv-glass-elevated"
                onPointerDown={(e) => handleCardPointerDown(speaker.id, e)}
                onPointerMove={(e) => handleCardPointerMove(speaker, e)}
                onPointerUp={(e) => handleCardPointerUp(speaker.id, e)}
                role="region"
                aria-label={`${speaker.name} ${t.speakerCardAriaSuffix}`}
              >
                <div className="hv-caption-card-head">
                  <div className="hv-speaker-tag">
                    <span className="hv-speaker-dot" />
                    <span>{speaker.name}</span>
                    {speaker.anchor.pinned && <span className="hv-pin-chip">{t.pinned}</span>}
                  </div>
                  <div className="hv-card-meta">
                    <span>{Math.round(speaker.confidence * 100)}%</span>
                    <span>·</span>
                    <span>{speaker.anchor.distanceM.toFixed(1)}m</span>
                  </div>
                </div>

                {isRenaming && (
                  <div className="hv-rename-row" data-testid={`inline-rename-form-${speaker.id}`}>
                    <input
                      type="text"
                      className="hv-rename-input"
                      value={renameDraft}
                      placeholder={t.renamePlaceholder}
                      onChange={(e) => setRenameDraft(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter') commitInlineRename()
                        if (e.key === 'Escape') setRenamingId(null)
                      }}
                      data-testid={`inline-rename-input-${speaker.id}`}
                    />
                    <button
                      type="button"
                      className="hv-pill-btn primary"
                      onClick={commitInlineRename}
                      data-testid={`inline-rename-save-${speaker.id}`}
                    >
                      {t.save}
                    </button>
                    <button
                      type="button"
                      className="hv-pill-btn"
                      onClick={() => setRenamingId(null)}
                    >
                      {t.cancel}
                    </button>
                  </div>
                )}

                <p className={`hv-caption-text${isLivePartial ? ' partial' : ''}`}>
                  {caption ? caption.text : t.streaming}
                </p>

                {bilingual && caption?.translation && (
                  <p className="hv-caption-translation">{caption.translation}</p>
                )}

                <div className="hv-caption-foot">
                  <span>
                    {isLivePartial
                      ? t.streaming
                      : `${t.locked} · ${Math.round(speaker.anchor.azimuthDeg)}°`}
                  </span>
                  <div className="hv-caption-foot-actions">
                    <button
                      type="button"
                      className="hv-reset-pin-btn"
                      onClick={() => beginInlineRename(speaker)}
                      data-testid={`inline-rename-${speaker.id}`}
                    >
                      {t.rememberVoice}
                    </button>
                    {speaker.anchor.pinned ? (
                      <button
                        type="button"
                        className="hv-reset-pin-btn"
                        onClick={() => onUnpinAnchor(speaker.id)}
                        data-testid={`unpin-speaker-${speaker.id}`}
                      >
                        {t.unpin}
                      </button>
                    ) : (
                      <button
                        type="button"
                        className="hv-reset-pin-btn"
                        onClick={() =>
                          onPinAnchor(speaker.id, {
                            ...speaker.anchor,
                            pinned: true,
                            source: 'gaze_pin',
                          })
                        }
                        data-testid={`pin-speaker-${speaker.id}`}
                      >
                        {t.pinHere}
                      </button>
                    )}
                  </div>
                </div>
              </div>
            </article>
          )
        })
      )}

      {/* Subtle Wearer ("ME") Docked Lower-Peripheral Pill */}
      {selfSpeaker && selfCaption && (
        <aside
          className="hv-self-dock hv-glass"
          aria-label={t.selfDockRole}
          data-testid="self-caption-dock"
          enable-xr
        >
          <div className="hv-self-dock-head">
            <span className="hv-speaker-tag">
              <span
                className="hv-speaker-dot"
                style={{ '--speaker-color': selfSpeaker.colorHex } as React.CSSProperties}
              />
              <span>
                {selfSpeaker.name} · {t.selfDockRole}
              </span>
            </span>
            <span>
              {selfSpeaker.enrolled
                ? `${t.selfEnrolled} · ${Math.round(selfSpeaker.confidence * 100)}%`
                : t.selfNotEnrolled}
            </span>
          </div>
          <p className={`hv-self-dock-text${!selfCaption.isFinal ? ' partial' : ''}`}>
            {selfCaption.text}
          </p>
          {bilingual && selfCaption?.translation && (
            <p className="hv-self-dock-sub">{selfCaption.translation}</p>
          )}
        </aside>
      )}
    </section>
  )
}
