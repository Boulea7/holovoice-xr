import type React from 'react'
import { useMemo, useState } from 'react'
import {
  exportSegmentsToMarkdown,
  exportSegmentsToSrt,
  filterSegments,
  formatClockTime,
  groupConsecutiveSegments,
  triggerBrowserDownload,
  type TranscriptFilterScope,
} from '../engine/exporters'
import type { CaptionSegment, Speaker } from '../types/holovoice'

interface FeishuModeProps {
  speakers: Speaker[]
  segments: CaptionSegment[]
  livePartial: CaptionSegment | null
  bilingual: boolean
  detachedOnly?: boolean
  onDetachWindow?: () => void
  onRenameSpeaker: (speakerId: string, newName: string) => void
  onNotify: (message: string) => void
}

export function FeishuMode({
  speakers,
  segments,
  livePartial,
  bilingual,
  detachedOnly = false,
  onDetachWindow,
  onRenameSpeaker,
  onNotify,
}: FeishuModeProps) {
  const [drawerOpen, setDrawerOpen] = useState(true)
  const [query, setQuery] = useState('')
  const [scope, setScope] = useState<TranscriptFilterScope>('all')
  const [selectedSpeakerId, setSelectedSpeakerId] = useState<string | null>(null)
  const [renamingSpeakerId, setRenamingSpeakerId] = useState<string | null>(null)
  const [renameDraft, setRenameDraft] = useState('')

  const activeCaption = livePartial ?? segments[segments.length - 1] ?? null
  const activeSpeaker = useMemo(
    () => speakers.find((s) => s.id === activeCaption?.speakerId),
    [speakers, activeCaption],
  )

  const filteredSegments = useMemo(
    () =>
      filterSegments(segments, {
        query,
        scope,
        speakerId: selectedSpeakerId,
      }),
    [segments, query, scope, selectedSpeakerId],
  )

  const grouped = useMemo(
    () => groupConsecutiveSegments(filteredSegments),
    [filteredSegments],
  )

  const speakerMap = useMemo(
    () => new Map(speakers.map((s) => [s.id, s])),
    [speakers],
  )

  const beginRename = (speakerId: string, currentName: string) => {
    setRenamingSpeakerId(speakerId)
    setRenameDraft(currentName)
  }

  const commitRename = () => {
    if (!renamingSpeakerId) return
    const trimmed = renameDraft.trim()
    if (!trimmed) {
      setRenamingSpeakerId(null)
      return
    }
    onRenameSpeaker(renamingSpeakerId, trimmed)
    setRenamingSpeakerId(null)
    setRenameDraft('')
  }

  const cancelRename = () => {
    setRenamingSpeakerId(null)
    setRenameDraft('')
  }

  const handleExportSrt = () => {
    const content = exportSegmentsToSrt(filteredSegments, bilingual)
    triggerBrowserDownload('holovoice-xr-transcript.srt', content, 'application/x-subrip')
    onNotify(`Exported ${filteredSegments.length} captions to SRT`)
  }

  const handleExportMarkdown = () => {
    const content = exportSegmentsToMarkdown(filteredSegments, speakers, bilingual)
    triggerBrowserDownload('holovoice-xr-transcript.md', content, 'text/markdown;charset=utf-8')
    onNotify(`Exported ${filteredSegments.length} captions to Markdown`)
  }

  return (
    <section
      className="hv-feishu-layout"
      style={detachedOnly ? { gridTemplateColumns: '1fr', padding: '16px' } : undefined}
      aria-label="Feishu Calm Live-Captions and Transcript Drawer"
      data-testid="feishu-stage"
    >
      {/* Calm distraction-free bottom live-captions HUD */}
      {!detachedOnly && (
        <div className="hv-feishu-ambient">
          <article className="hv-feishu-hud hv-glass-elevated" enable-xr data-testid="feishu-live-hud">
            <div className="hv-feishu-hud-head">
              <span className="hv-speaker-tag">
                <span
                  className="hv-speaker-dot"
                  style={
                    {
                      '--speaker-color': activeSpeaker?.colorHex ?? '#56C2FF',
                    } as React.CSSProperties
                  }
                />
                <span>{activeCaption?.speakerName ?? 'Listening'}</span>
                {activeCaption?.isSelf && <span className="hv-pin-chip">Self</span>}
              </span>

              <button
                type="button"
                className="hv-pill-btn"
                onClick={() => setDrawerOpen((open) => !open)}
                data-testid="feishu-drawer-toggle"
              >
                {drawerOpen ? 'Hide Transcript' : `Transcript (${segments.length})`}
              </button>
            </div>

            <p className={`hv-feishu-hud-text${activeCaption && !activeCaption.isFinal ? ' partial' : ''}`}>
              {activeCaption
                ? activeCaption.text
                : 'Calm live captions active. Speech will appear here cleanly.'}
            </p>

            {bilingual && activeCaption?.translation && (
              <p className="hv-feishu-hud-sub">{activeCaption.translation}</p>
            )}
          </article>
        </div>
      )}

      {/* Collapsible Searchable Speaker-Grouped Transcript Drawer */}
      {(drawerOpen || detachedOnly) && (
        <aside
          className="hv-feishu-drawer hv-glass-elevated"
          style={detachedOnly ? { width: '100%', height: '100%' } : undefined}
          aria-label="Speaker-grouped transcript drawer"
          data-testid="feishu-transcript-drawer"
          enable-xr
        >
          <div className="hv-drawer-head">
            <div>
              <h2 className="hv-drawer-title">Live Transcript</h2>
              <span className="hv-card-meta">{filteredSegments.length} turns</span>
            </div>
            {!detachedOnly && onDetachWindow && (
              <button
                type="button"
                className="hv-pill-btn"
                onClick={onDetachWindow}
                data-testid="feishu-detach-window-btn"
              >
                Detach Window
              </button>
            )}
          </div>

          {/* Zero autoFocus search input */}
          <input
            type="search"
            className="hv-search-input"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder="Search captions, speakers, or translations..."
            aria-label="Search transcript"
            data-testid="feishu-search-input"
          />

          {/* Self vs Others filter bar */}
          <div className="hv-filter-row" role="group" aria-label="Filter by speaker role">
            {(
              [
                ['all', 'All'],
                ['self', 'Self'],
                ['others', 'Others'],
              ] as const
            ).map(([value, label]) => (
              <button
                key={value}
                type="button"
                className={`hv-pill-btn${scope === value && !selectedSpeakerId ? ' active' : ''}`}
                onClick={() => {
                  setScope(value)
                  setSelectedSpeakerId(null)
                }}
                data-testid={`feishu-filter-${value}`}
              >
                {label}
              </button>
            ))}
          </div>

          {/* Per-speaker quick filter chips */}
          <div className="hv-filter-row" role="group" aria-label="Filter by individual speaker">
            {speakers.map((spk) => (
              <button
                key={spk.id}
                type="button"
                className={`hv-pill-btn${selectedSpeakerId === spk.id ? ' active' : ''}`}
                onClick={() =>
                  setSelectedSpeakerId((prev) => (prev === spk.id ? null : spk.id))
                }
              >
                <span
                  className="hv-speaker-dot"
                  style={{ '--speaker-color': spk.colorHex } as React.CSSProperties}
                />
                <span>{spk.name}</span>
              </button>
            ))}
          </div>

          {/* Speaker-grouped transcript list with 1-click speaker rename */}
          <div className="hv-transcript-list" data-testid="feishu-transcript-list">
            {grouped.length === 0 ? (
              <div className="hv-transcript-group">
                <p className="hv-transcript-line">No transcript segments match your current filter.</p>
              </div>
            ) : (
              grouped.map((group) => {
                const spk = speakerMap.get(group.speakerId)
                const isEditing = renamingSpeakerId === group.speakerId

                return (
                  <div
                    key={group.groupId}
                    className="hv-transcript-group"
                    style={
                      {
                        '--speaker-color': spk?.colorHex ?? '#56C2FF',
                      } as React.CSSProperties
                    }
                  >
                    <div className="hv-transcript-group-head">
                      <span className="hv-speaker-tag">
                        <span className="hv-speaker-dot" />
                        <span>{spk?.name ?? group.speakerName}</span>
                        {group.isSelf && <span className="hv-pin-chip">Self</span>}
                      </span>

                      <div className="hv-card-meta">
                        <span>{formatClockTime(group.firstStartMs)}</span>
                        {!isEditing && (
                          <button
                            type="button"
                            className="hv-reset-pin-btn"
                            onClick={() =>
                              beginRename(group.speakerId, spk?.name ?? group.speakerName)
                            }
                            data-testid={`rename-speaker-${group.speakerId}`}
                          >
                            Rename
                          </button>
                        )}
                      </div>
                    </div>

                    {isEditing && (
                      <div className="hv-rename-row" data-testid="rename-speaker-form">
                        <input
                          type="text"
                          className="hv-rename-input"
                          value={renameDraft}
                          onChange={(e) => setRenameDraft(e.target.value)}
                          onKeyDown={(e) => {
                            if (e.key === 'Enter') commitRename()
                            if (e.key === 'Escape') cancelRename()
                          }}
                          aria-label="New speaker name"
                          data-testid="rename-speaker-input"
                        />
                        <button
                          type="button"
                          className="hv-pill-btn primary"
                          onClick={commitRename}
                          data-testid="rename-speaker-save"
                        >
                          Save
                        </button>
                        <button
                          type="button"
                          className="hv-pill-btn"
                          onClick={cancelRename}
                        >
                          Cancel
                        </button>
                      </div>
                    )}

                    {group.segments.map((seg) => (
                      <div key={seg.id}>
                        <p className="hv-transcript-line">{seg.text}</p>
                        {bilingual && seg.translation && (
                          <p className="hv-transcript-translation">{seg.translation}</p>
                        )}
                      </div>
                    ))}
                  </div>
                )
              })
            )}
          </div>

          <div className="hv-export-bar">
            <button
              type="button"
              className="hv-pill-btn"
              onClick={handleExportSrt}
              data-testid="export-srt-btn"
            >
              Export SRT
            </button>
            <button
              type="button"
              className="hv-pill-btn"
              onClick={handleExportMarkdown}
              data-testid="export-md-btn"
            >
              Export Markdown
            </button>
          </div>
        </aside>
      )}
    </section>
  )
}
