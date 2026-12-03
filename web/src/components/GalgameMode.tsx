import type React from 'react'
import { useMemo, useState } from 'react'
import { formatClockTime } from '../engine/exporters'
import type { Translations } from '../i18n'
import type { CaptionSegment, Speaker } from '../types/holovoice'

interface GalgameModeProps {
  t: Translations
  speakers: Speaker[]
  segments: CaptionSegment[]
  livePartial: CaptionSegment | null
  bilingual: boolean
  onNotify: (message: string) => void
}

export function GalgameMode({
  t,
  speakers,
  segments,
  livePartial,
  bilingual,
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
    if (!activeSegment) return speakers.find((s) => s.role !== 'self') ?? speakers[0]
    return speakers.find((s) => s.id === activeSegment.speakerId) ?? speakers[0]
  }, [activeSegment, speakers])

  const speakerColor = activeSpeaker?.colorHex ?? '#A78BFA'
  const isBookmarked = activeSegment ? bookmarkedIds.includes(activeSegment.id) : false

  const toggleBookmark = () => {
    if (!activeSegment) return
    setBookmarkedIds((prev) => {
      if (prev.includes(activeSegment.id)) {
        onNotify(`${t.galgamePinQuote}: -1`)
        return prev.filter((id) => id !== activeSegment.id)
      }
      onNotify(`${t.galgameQuoted}: ${activeSegment.speakerName}`)
      return [...prev, activeSegment.id]
    })
  }

  return (
    <section
      className="hv-galgame-stage"
      style={backlogOpen ? undefined : { gridTemplateColumns: 'minmax(0, 1fr)' }}
      aria-label={t.galgameTitle}
      data-testid="galgame-stage"
    >
      <div className="hv-galgame-main">
        {/* Live detected speaker cast presence pills */}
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
                <span className="hv-cast-lang">
                  {spk.role === 'self' ? t.feishuFilterSelf : `${Math.round(spk.anchor.azimuthDeg)}°`}
                </span>
              </div>
            )
          })}
        </div>

        {/* Translucent Cloud Crystal Bilingual Dialogue Frame */}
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
                <div className="hv-vn-crest-name">{activeSpeaker?.name ?? t.appName}</div>
                <div className="hv-vn-crest-role">
                  {activeSpeaker?.role === 'self' ? t.selfDockRole : t.navSpatial}
                </div>
              </div>
            </div>

            <div className="hv-vn-badges">
              {activeSegment?.emotion && (
                <span className="hv-emotion-pill" data-testid="galgame-emotion-pill">
                  <span>{activeSegment.emotion}</span>
                  <span>·</span>
                  <span>{Math.round(activeSegment.confidence * 100)}%</span>
                </span>
              )}
              {activeSegment && (
                <span className="hv-emotion-pill">
                  {activeSegment.lang.toUpperCase()}
                  {bilingual && activeSegment.targetLang
                    ? ` → ${activeSegment.targetLang.toUpperCase()}`
                    : ''}
                </span>
              )}
              <span className="hv-emotion-pill">
                {activeSegment && !activeSegment.isFinal ? t.streaming : t.locked}
              </span>
            </div>
          </div>

          <p
            className={`hv-vn-dialogue${activeSegment && !activeSegment.isFinal ? ' partial' : ''}`}
            data-testid="galgame-dialogue-text"
          >
            {activeSegment ? activeSegment.text : t.galgameWaiting}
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
                disabled={!activeSegment}
              >
                {isBookmarked ? t.galgameQuoted : t.galgamePinQuote} ({bookmarkedIds.length})
              </button>
            </div>

            <button
              type="button"
              className={`hv-pill-btn${backlogOpen ? ' active' : ''}`}
              onClick={() => setBacklogOpen((prev) => !prev)}
              data-testid="galgame-backlog-toggle"
            >
              {backlogOpen ? t.galgameCloseBacklog : `${t.galgameBacklog} (${segments.length})`}
            </button>
          </div>
        </article>
      </div>

      {/* Collapsible Side-by-Side Live Dialogue History Backlog */}
      {backlogOpen && (
        <aside
          className="hv-backlog-panel hv-glass-elevated"
          aria-label={t.galgameBacklog}
          data-testid="galgame-backlog-panel"
          enable-xr
        >
          <div className="hv-backlog-header">
            <h2 className="hv-backlog-title">{t.galgameBacklog}</h2>
            <button
              type="button"
              className="hv-pill-btn"
              onClick={() => setBacklogOpen(false)}
              data-testid="galgame-backlog-close"
            >
              {t.modalClose}
            </button>
          </div>

          <div className="hv-backlog-list">
            {segments.length === 0 ? (
              <div className="hv-backlog-entry">
                <p className="hv-backlog-entry-sub">{t.galgameEmptyBacklog}</p>
              </div>
            ) : (
              [...segments].reverse().map((seg) => {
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
                        {quoted ? `${t.galgameQuoted} · ` : ''}
                        {formatClockTime(seg.startMs)}
                      </span>
                    </div>
                    <p className="hv-backlog-entry-text">{seg.text}</p>
                    {bilingual && seg.translation && (
                      <p className="hv-backlog-entry-sub">{seg.translation}</p>
                    )}
                  </div>
                )
              })
            )}
          </div>
        </aside>
      )}
    </section>
  )
}
