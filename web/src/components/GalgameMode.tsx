import type React from 'react'
import { useMemo, useState } from 'react'
import { formatClockTime } from '../engine/exporters'
import type { CaptionSegment, Speaker } from '../types/holovoice'

interface GalgameModeProps {
  speakers: Speaker[]
  segments: CaptionSegment[]
  livePartial: CaptionSegment | null
  bilingual: boolean
  onStepDemo: () => void
  onNotify: (message: string) => void
}

export function GalgameMode({
  speakers,
  segments,
  livePartial,
  bilingual,
  onStepDemo,
  onNotify,
}: GalgameModeProps) {
  const [backlogOpen, setBacklogOpen] = useState(false)
  const [bookmarkedIds, setBookmarkedIds] = useState<string[]>([])

  const activeSegment = useMemo(() => {
    if (livePartial) return livePartial
    if (segments.length > 0) return segments[segments.length - 1]
    return null
  }, [livePartial, segments])

  const activeSpeaker = useMemo(() => {
    if (!activeSegment) return speakers[1] ?? speakers[0]
    return speakers.find((s) => s.id === activeSegment.speakerId) ?? speakers[0]
  }, [activeSegment, speakers])

  const speakerColor = activeSpeaker?.colorHex ?? '#A78BFA'
  const isBookmarked = activeSegment ? bookmarkedIds.includes(activeSegment.id) : false

  const toggleBookmark = () => {
    if (!activeSegment) return
    setBookmarkedIds((prev) => {
      if (prev.includes(activeSegment.id)) {
        onNotify('Removed quote from scene memory')
        return prev.filter((id) => id !== activeSegment.id)
      }
      onNotify(`Saved ${activeSegment.speakerName}'s quote to scene memory`)
      return [...prev, activeSegment.id]
    })
  }

  return (
    <section
      className="hv-galgame-stage"
      style={backlogOpen ? undefined : { gridTemplateColumns: 'minmax(0, 1fr)' }}
      aria-label="Galgame Visual-Novel MR Mode"
      data-testid="galgame-stage"
    >
      <div className="hv-galgame-main">
        {/* Subtle spatial cast aura silhouettes floating above the dialogue arc */}
        <div className="hv-galgame-cast" aria-hidden="true">
          {speakers.map((spk) => {
            const isActive = activeSpeaker?.id === spk.id
            return (
              <div
                key={spk.id}
                className={`hv-cast-presence hv-glass${isActive ? ' active' : ''}`}
                style={{ '--speaker-color': spk.colorHex } as React.CSSProperties}
              >
                <div className="hv-cast-sigil">{spk.name.slice(0, 1).toUpperCase()}</div>
                <span className="hv-cast-name">{spk.name}</span>
                <span className="hv-cast-lang">{spk.languageHint ?? spk.role}</span>
              </div>
            )
          })}
        </div>

        {/* Sleek Cloud Crystal Visual-Novel Narrative Box */}
        <article
          className="hv-vn-frame hv-glass-elevated"
          style={{ '--speaker-color': speakerColor } as React.CSSProperties}
          data-testid="galgame-dialogue-box"
          enable-xr
        >
          <div className="hv-vn-crest-row">
            <div className="hv-vn-crest">
              <span className="hv-speaker-dot" />
              <div>
                <div className="hv-vn-crest-name">{activeSpeaker?.name ?? 'Speaker'}</div>
                <div className="hv-vn-crest-role">
                  {activeSpeaker?.role === 'self' ? 'Self · Enrolled Voice' : 'Spatial Interlocutor'}
                </div>
              </div>
            </div>

            <div className="hv-vn-badges">
              <span className="hv-emotion-pill" data-testid="galgame-emotion-pill">
                <span>{activeSegment?.emotion ?? 'Focused'}</span>
                <span>·</span>
                <span>{Math.round((activeSegment?.confidence ?? 0.95) * 100)}%</span>
              </span>
              <span className="hv-emotion-pill">
                {(activeSegment?.lang ?? 'en').toUpperCase()}
                {bilingual && activeSegment?.targetLang
                  ? ` → ${activeSegment.targetLang.toUpperCase()}`
                  : ''}
              </span>
              <span className="hv-emotion-pill">
                {activeSegment && !activeSegment.isFinal ? 'Streaming' : 'Locked'}
              </span>
            </div>
          </div>

          <p
            className={`hv-vn-dialogue${activeSegment && !activeSegment.isFinal ? ' partial' : ''}`}
            data-testid="galgame-dialogue-text"
          >
            {activeSegment
              ? activeSegment.text
              : 'Listening to spatial room audio — live visual-novel dialogue will flow here.'}
          </p>

          {bilingual && activeSegment?.translation && (
            <p className="hv-vn-translation">{activeSegment.translation}</p>
          )}

          <div className="hv-vn-actions">
            <div className="hv-vn-action-group">
              <button
                type="button"
                className={`hv-pill-btn${isBookmarked ? ' active' : ''}`}
                onClick={toggleBookmark}
              >
                {isBookmarked ? 'Quoted' : 'Pin Quote'} ({bookmarkedIds.length})
              </button>
              <button type="button" className="hv-pill-btn" onClick={onStepDemo}>
                Next Line
              </button>
            </div>

            <button
              type="button"
              className={`hv-pill-btn${backlogOpen ? ' active' : ''}`}
              onClick={() => setBacklogOpen((prev) => !prev)}
              data-testid="galgame-backlog-toggle"
            >
              {backlogOpen ? 'Close Backlog' : `History Backlog (${segments.length})`}
            </button>
          </div>
        </article>
      </div>

      {/* Collapsible Side-by-Side Scene History Backlog */}
      {backlogOpen && (
        <aside
          className="hv-backlog-panel hv-glass-elevated"
          aria-label="Dialogue history backlog"
          data-testid="galgame-backlog-panel"
          enable-xr
        >
          <div className="hv-backlog-header">
            <h2 className="hv-backlog-title">Scene Backlog</h2>
            <button
              type="button"
              className="hv-pill-btn"
              onClick={() => setBacklogOpen(false)}
              data-testid="galgame-backlog-close"
            >
              Close
            </button>
          </div>

          <div className="hv-backlog-list">
            {[...segments].reverse().map((seg) => {
              const spk = speakers.find((s) => s.id === seg.speakerId)
              const quoted = bookmarkedIds.includes(seg.id)
              return (
                <div key={seg.id} className="hv-backlog-entry">
                  <div className="hv-backlog-entry-head">
                    <span className="hv-speaker-tag">
                      <span
                        className="hv-speaker-dot"
                        style={{ '--speaker-color': spk?.colorHex ?? '#56C2FF' } as React.CSSProperties}
                      />
                      <span>{seg.speakerName}</span>
                    </span>
                    <span className="hv-card-meta">
                      {quoted ? 'Pinned · ' : ''}
                      {seg.emotion ?? 'Calm'} · {formatClockTime(seg.startMs)}
                    </span>
                  </div>
                  <p className="hv-backlog-entry-text">{seg.text}</p>
                  {bilingual && seg.translation && (
                    <p className="hv-backlog-entry-sub">{seg.translation}</p>
                  )}
                </div>
              )
            })}
          </div>
        </aside>
      )}
    </section>
  )
}
