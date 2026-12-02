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
  CARD_VERTICAL_OFFSET_M,
  clamp,
  projectSpeakerToStage,
  stagePointToAnchor,
} from '../engine/spatialMath'
import type { CaptionSegment, SpatialAnchor, Speaker } from '../types/holovoice'

interface SpatialStageProps {
  speakers: Speaker[]
  segments: CaptionSegment[]
  livePartial: CaptionSegment | null
  bilingual: boolean
  spatialReady: boolean
  faceTrackingActive: boolean
  headYawDeg: number
  onHeadYawChange: (yawDeg: number) => void
  onToggleFaceTracking: () => void
  onPinAnchor: (speakerId: string, anchor: SpatialAnchor) => void
  onResetAnchor: (speakerId: string) => void
}

interface DragState {
  speakerId: string
  pointerId: number
  startClientX: number
  startClientY: number
}

export function SpatialStage({
  speakers,
  segments,
  livePartial,
  bilingual,
  spatialReady,
  faceTrackingActive,
  headYawDeg,
  onHeadYawChange,
  onToggleFaceTracking,
  onPinAnchor,
  onResetAnchor,
}: SpatialStageProps) {
  const stageRef = useRef<HTMLDivElement | null>(null)
  const [dragState, setDragState] = useState<DragState | null>(null)
  const [stagePanPointerId, setStagePanPointerId] = useState<number | null>(null)
  const panOriginRef = useRef<{ x: number; yaw: number }>({ x: 0, yaw: 0 })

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
    () => speakers.find((s) => s.role === 'self') ?? speakers[0],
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

  const visibleSpeakers = projectedInterlocutors.filter((item) => item.projection.visible)
  const leftOffFov = projectedInterlocutors.filter(
    (item) => item.projection.offFovDirection === 'left',
  )
  const rightOffFov = projectedInterlocutors.filter(
    (item) => item.projection.offFovDirection === 'right',
  )

  const selfCaption = selfSpeaker ? latestBySpeaker.get(selfSpeaker.id) : undefined

  const handleCardPointerDown = useCallback(
    (speakerId: string, event: React.PointerEvent<HTMLDivElement>) => {
      if ((event.target as HTMLElement).closest('button')) return
      event.stopPropagation()
      event.currentTarget.setPointerCapture(event.pointerId)
      setDragState({
        speakerId,
        pointerId: event.pointerId,
        startClientX: event.clientX,
        startClientY: event.clientY,
      })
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

  const handleStagePointerDown = useCallback(
    (event: React.PointerEvent<HTMLDivElement>) => {
      if ((event.target as HTMLElement).closest('button, .hv-speaker-anchor, .hv-self-dock')) {
        return
      }
      event.currentTarget.setPointerCapture(event.pointerId)
      setStagePanPointerId(event.pointerId)
      panOriginRef.current = { x: event.clientX, yaw: headYawDeg }
    },
    [headYawDeg],
  )

  const handleStagePointerMove = useCallback(
    (event: React.PointerEvent<HTMLDivElement>) => {
      if (stagePanPointerId !== event.pointerId) return
      const dx = event.clientX - panOriginRef.current.x
      const nextYaw = clamp(Math.round(panOriginRef.current.yaw - dx * 0.14), -60, 60)
      onHeadYawChange(nextYaw)
    },
    [stagePanPointerId, onHeadYawChange],
  )

  const handleStagePointerUp = useCallback(
    (event: React.PointerEvent<HTMLDivElement>) => {
      if (stagePanPointerId !== event.pointerId) return
      if (event.currentTarget.hasPointerCapture(event.pointerId)) {
        event.currentTarget.releasePointerCapture(event.pointerId)
      }
      setStagePanPointerId(null)
    },
    [stagePanPointerId],
  )

  return (
    <section
      ref={stageRef}
      className="hv-spatial-stage"
      aria-label="Spatial Per-Speaker MR Stage"
      data-testid="spatial-stage"
      enable-xr-monitor
      onPointerDown={handleStagePointerDown}
      onPointerMove={handleStagePointerMove}
      onPointerUp={handleStagePointerUp}
    >
      {/* True 3D volumetric speaker anchor beacons when booted in WebSpatial SpaceWebAppRuntime */}
      {spatialReady && (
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
                    y: spk.anchor.y * 0.25 + CARD_VERTICAL_OFFSET_M * 0.15,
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

      {/* Compact single spatial orientation compass strip */}
      <div className="hv-compass-bar hv-glass" enable-xr>
        <button
          type="button"
          className="hv-compass-btn"
          onClick={() => onHeadYawChange(clamp(headYawDeg - 20, -60, 60))}
          aria-label="Turn head view left"
        >
          ← 20°
        </button>
        <div className="hv-compass-meta" data-testid="head-yaw-readout">
          <span>Head Yaw {headYawDeg > 0 ? `+${headYawDeg}°` : `${headYawDeg}°`}</span>
          <span>·</span>
          <span>FOV ±32°</span>
          <span>·</span>
          <span>Drop -0.35m</span>
        </div>
        <button
          type="button"
          className="hv-compass-btn"
          onClick={() => onHeadYawChange(0)}
          aria-label="Recenter spatial view"
        >
          Center
        </button>
        <button
          type="button"
          className="hv-compass-btn"
          onClick={() => onHeadYawChange(clamp(headYawDeg + 20, -60, 60))}
          aria-label="Turn head view right"
        >
          20° →
        </button>
        <button
          type="button"
          className={`hv-compass-btn${faceTrackingActive ? ' active' : ''}`}
          onClick={onToggleFaceTracking}
          aria-pressed={faceTrackingActive}
          data-testid="facebox-toggle-btn"
        >
          {faceTrackingActive ? 'FaceBox EMA: On' : 'FaceBox EMA: Off'}
        </button>
      </div>

      {/* Left Off-FOV indicator chips */}
      {leftOffFov.length > 0 && (
        <div className="hv-off-fov-stack left" data-testid="off-fov-left">
          {leftOffFov.map(({ speaker, projection }) => (
            <button
              key={speaker.id}
              type="button"
              className={`hv-off-fov-chip hv-glass-elevated${speaker.active ? ' speaking' : ''}`}
              style={{ '--speaker-color': speaker.colorHex } as React.CSSProperties}
              onClick={() => onHeadYawChange(clamp(Math.round(speaker.anchor.azimuthDeg), -60, 60))}
              data-testid={`off-fov-chip-${speaker.id}`}
            >
              <span aria-hidden="true">←</span>
              <span className="hv-speaker-dot" />
              <span>
                {speaker.name} · {projection.offFovAngleDeg}°
              </span>
            </button>
          ))}
        </div>
      )}

      {/* Right Off-FOV indicator chips */}
      {rightOffFov.length > 0 && (
        <div className="hv-off-fov-stack right" data-testid="off-fov-right">
          {rightOffFov.map(({ speaker, projection }) => (
            <button
              key={speaker.id}
              type="button"
              className={`hv-off-fov-chip hv-glass-elevated${speaker.active ? ' speaking' : ''}`}
              style={{ '--speaker-color': speaker.colorHex } as React.CSSProperties}
              onClick={() => onHeadYawChange(clamp(Math.round(speaker.anchor.azimuthDeg), -60, 60))}
              data-testid={`off-fov-chip-${speaker.id}`}
            >
              <span className="hv-speaker-dot" />
              <span>
                {speaker.name} · {projection.offFovAngleDeg}°
              </span>
              <span aria-hidden="true">→</span>
            </button>
          ))}
        </div>
      )}

      {/* Visible 3D-anchored Interlocutor Glass Subtitle Cards */}
      {visibleSpeakers.map(({ speaker, projection, caption }) => {
        const isDragging = dragState?.speakerId === speaker.id
        const isLivePartial = Boolean(caption && !caption.isFinal)
        const isSpeaking =
          speaker.active || (livePartial !== null && livePartial.speakerId === speaker.id)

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
              aria-label={`${speaker.name} spatial subtitle card`}
            >
              <div className="hv-caption-card-head">
                <div className="hv-speaker-tag">
                  <span className="hv-speaker-dot" />
                  <span>{speaker.name}</span>
                  {speaker.anchor.pinned && <span className="hv-pin-chip">Pinned</span>}
                </div>
                <div className="hv-card-meta">
                  <span>{Math.round(speaker.confidence * 100)}%</span>
                  <span>·</span>
                  <span>{speaker.anchor.distanceM.toFixed(1)}m</span>
                </div>
              </div>

              <p className={`hv-caption-text${isLivePartial ? ' partial' : ''}`}>
                {caption
                  ? caption.text
                  : `${speaker.name} anchored at ${Math.round(speaker.anchor.azimuthDeg)}° — listening...`}
              </p>

              {bilingual && caption?.translation && (
                <p className="hv-caption-translation">{caption.translation}</p>
              )}

              <div className="hv-caption-foot">
                <span>
                  {isLivePartial
                    ? 'Streaming hypothesis...'
                    : `Locked · ${Math.round(speaker.anchor.azimuthDeg)}°`}
                </span>
                {speaker.anchor.pinned ? (
                  <button
                    type="button"
                    className="hv-reset-pin-btn"
                    onClick={() => onResetAnchor(speaker.id)}
                  >
                    Unpin
                  </button>
                ) : (
                  <span>Drag to pin</span>
                )}
              </div>
            </div>
          </article>
        )
      })}

      {/* Compact Docked Self ("Me") Caption Pill */}
      {selfSpeaker && (
        <aside
          className="hv-self-dock hv-glass"
          aria-label="Self voice caption"
          data-testid="self-caption-dock"
          enable-xr
        >
          <div className="hv-self-dock-head">
            <span className="hv-speaker-tag">
              <span
                className="hv-speaker-dot"
                style={{ '--speaker-color': selfSpeaker.colorHex } as React.CSSProperties}
              />
              <span>{selfSpeaker.name} (Self)</span>
            </span>
            <span>
              {selfSpeaker.enrolled
                ? `Voiceprint Enrolled · ${Math.round(selfSpeaker.confidence * 100)}%`
                : 'Voiceprint Not Enrolled'}
            </span>
          </div>
          <p className={`hv-self-dock-text${selfCaption && !selfCaption.isFinal ? ' partial' : ''}`}>
            {selfCaption
              ? selfCaption.text
              : 'Your own voice appears calmly here so interlocutor cards stay uncluttered.'}
          </p>
          {bilingual && selfCaption?.translation && (
            <p className="hv-self-dock-sub">{selfCaption.translation}</p>
          )}
        </aside>
      )}
    </section>
  )
}
