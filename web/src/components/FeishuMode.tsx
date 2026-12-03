import type React from 'react'
import { useMemo, useState } from 'react'
import {
  exportSegmentsToMarkdown,
  exportSegmentsToSrt,
  exportSegmentsToVtt,
  filterSegments,
  formatClockTime,
  groupConsecutiveSegments,
  triggerBrowserDownload,
  type TranscriptFilterScope,
} from '../engine/exporters'
import type { Translations } from '../i18n'
import type { CaptionSegment, Speaker } from '../types/holovoice'

interface FeishuModeProps {
  t: Translations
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
  t,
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
    onNotify(`${t.exportSrt} (${filteredSegments.length})`)
  }

  const handleExportVtt = () => {
    const content = exportSegmentsToVtt(filteredSegments, bilingual)
    triggerBrowserDownload('holovoice-xr-transcript.vtt', content, 'text/vtt;charset=utf-8')
    onNotify(`${t.exportVtt} (${filteredSegments.length})`)
  }

  const handleExportMarkdown = () => {
    const content = exportSegmentsToMarkdown(filteredSegments, speakers, bilingual)
    triggerBrowserDownload('holovoice-xr-transcript.md', content, 'text/markdown;charset=utf-8')
    onNotify(`${t.exportMd} (${filteredSegments.length})`)
  }

  return (
    <section
      className="hv-feishu-layout"
      style={detachedOnly ? { gridTemplateColumns: '1fr', padding: '16px' } : undefined}
      aria-label={t.feishuTitle}
      data-testid="feishu-stage"
    >
      {/* Calm bottom live-captions HUD */}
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
                <span>{activeCaption?.speakerName ?? t.feishuTitle}</span>
                {activeCaption?.isSelf && <span className="hv-pin-chip">{t.feishuFilterSelf}</span>}
              </span>

              <button
                type="button"
                className="hv-pill-btn"
                onClick={() => setDrawerOpen((open) => !open)}
                data-testid="feishu-drawer-toggle"
              >
                {drawerOpen ? t.feishuHideTranscript : `${t.navFeishu} (${segments.length})`}
              </button>
            </div>

            <p className={`hv-feishu-hud-text${activeCaption && !activeCaption.isFinal ? ' partial' : ''}`}>
              {activeCaption ? activeCaption.text : t.galgameWaiting}
            </p>

            {bilingual && activeCaption?.translation && (
              <p className="hv-feishu-hud-sub">{activeCaption.translation}</p>
            )}
          </article>
        </div>
      )}

      {/* Searchable Speaker-Grouped Transcript Drawer */}
      {(drawerOpen || detachedOnly) && (
        <aside
          className="hv-feishu-drawer hv-glass-elevated"
          style={detachedOnly ? { width: '100%', height: '100%' } : undefined}
          aria-label={t.feishuTitle}
          data-testid="feishu-transcript-drawer"
          enable-xr
        >
          <div className="hv-drawer-head">
            <div>
              <h2 className="hv-drawer-title">{t.feishuTitle}</h2>
              <span className="hv-card-meta">
                {filteredSegments.length} {t.feishuTurns}
              </span>
            </div>
            {!detachedOnly && onDetachWindow && (
              <button
                type="button"
                className="hv-pill-btn"
                onClick={onDetachWindow}
                data-testid="feishu-detach-window-btn"
              >
                {t.feishuDetach}
              </button>
            )}
          </div>

          <input
            type="search"
            className="hv-search-input"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            placeholder={t.feishuSearchPlaceholder}
            aria-label={t.feishuSearchPlaceholder}
            data-testid="feishu-search-input"
          />

          <div className="hv-filter-row" role="group" aria-label={t.filterRoleAria}>
            {(
              [
                ['all', t.feishuFilterAll],
                ['self', t.feishuFilterSelf],
                ['others', t.feishuFilterOthers],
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

          <div className="hv-filter-row" role="group" aria-label={t.filterSpeakerAria}>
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

          <div className="hv-transcript-list" data-testid="feishu-transcript-list">
            {grouped.length === 0 ? (
              <div className="hv-transcript-group">
                <p className="hv-transcript-line">{t.feishuEmpty}</p>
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
                        {group.isSelf && <span className="hv-pin-chip">{t.feishuFilterSelf}</span>}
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
                            {t.rememberVoice}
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
                          placeholder={t.renamePlaceholder}
                          onChange={(e) => setRenameDraft(e.target.value)}
                          onKeyDown={(e) => {
                            if (e.key === 'Enter') commitRename()
                            if (e.key === 'Escape') cancelRename()
                          }}
                          aria-label={t.renamePlaceholder}
                          data-testid="rename-speaker-input"
                        />
                        <button
                          type="button"
                          className="hv-pill-btn primary"
                          onClick={commitRename}
                          data-testid="rename-speaker-save"
                        >
                          {t.save}
                        </button>
                        <button
                          type="button"
                          className="hv-pill-btn"
                          onClick={cancelRename}
                        >
                          {t.cancel}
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
              {t.exportSrt}
            </button>
            <button
              type="button"
              className="hv-pill-btn"
              onClick={handleExportVtt}
              data-testid="export-vtt-btn"
            >
              {t.exportVtt}
            </button>
            <button
              type="button"
              className="hv-pill-btn"
              onClick={handleExportMarkdown}
              data-testid="export-md-btn"
            >
              {t.exportMd}
            </button>
          </div>
        </aside>
      )}
    </section>
  )
}
