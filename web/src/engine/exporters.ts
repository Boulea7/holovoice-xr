import type { CaptionSegment, Speaker } from '../types/holovoice'

export type TranscriptFilterScope = 'all' | 'self' | 'others'

export interface TranscriptFilterOptions {
  query: string
  scope: TranscriptFilterScope
  speakerId: string | null
}

export interface SpeakerTranscriptGroup {
  groupId: string
  speakerId: string
  speakerName: string
  isSelf: boolean
  firstStartMs: number
  segments: CaptionSegment[]
}

function pad(value: number, width = 2): string {
  return String(Math.max(0, Math.floor(value))).padStart(width, '0')
}

export function formatSrtTimestamp(ms: number): string {
  const safe = Math.max(0, Math.floor(ms))
  const hours = Math.floor(safe / 3_600_000)
  const minutes = Math.floor((safe % 3_600_000) / 60_000)
  const seconds = Math.floor((safe % 60_000) / 1000)
  const millis = safe % 1000
  return `${pad(hours)}:${pad(minutes)}:${pad(seconds)},${pad(millis, 3)}`
}

export function formatVttTimestamp(ms: number): string {
  return formatSrtTimestamp(ms).replace(',', '.')
}

export function formatClockTime(ms: number): string {
  const date = new Date(ms)
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
}

export function exportSegmentsToSrt(
  segments: CaptionSegment[],
  includeTranslation = true,
): string {
  const finalized = segments.filter((s) => s.isFinal)
  if (finalized.length === 0) return ''
  const originMs = finalized[0].startMs

  return finalized
    .map((seg, idx) => {
      const startOffset = Math.max(0, seg.startMs - originMs)
      const endOffset = Math.max(startOffset + 800, seg.endMs - originMs)
      const lines = [`[${seg.speakerName}] ${seg.text}`]
      if (includeTranslation && seg.translation) {
        lines.push(seg.translation)
      }
      return `${idx + 1}\n${formatSrtTimestamp(startOffset)} --> ${formatSrtTimestamp(endOffset)}\n${lines.join('\n')}`
    })
    .join('\n\n')
}

export function exportSegmentsToVtt(
  segments: CaptionSegment[],
  includeTranslation = true,
): string {
  const finalized = segments.filter((s) => s.isFinal)
  if (finalized.length === 0) return 'WEBVTT\n'
  const originMs = finalized[0].startMs

  const cues = finalized
    .map((seg) => {
      const startOffset = Math.max(0, seg.startMs - originMs)
      const endOffset = Math.max(startOffset + 800, seg.endMs - originMs)
      const lines = [`<v ${seg.speakerName}>${seg.text}`]
      if (includeTranslation && seg.translation) {
        lines.push(seg.translation)
      }
      return `${formatVttTimestamp(startOffset)} --> ${formatVttTimestamp(endOffset)}\n${lines.join('\n')}`
    })
    .join('\n\n')

  return `WEBVTT\n\n${cues}\n`
}

export function exportSegmentsToMarkdown(
  segments: CaptionSegment[],
  speakers: Speaker[],
  includeTranslation = true,
): string {
  const finalized = segments.filter((s) => s.isFinal)
  const groups = groupConsecutiveSegments(finalized)
  const lines: string[] = [
    '# HoloVoice XR · Live Spatial Transcript',
    '',
    '## Participants',
    ...speakers.map(
      (s) =>
        `- **${s.name}** (${s.role === 'self' ? 'Self' : 'Interlocutor'}, ${s.enrolled ? 'Voiceprint Enrolled' : 'Unenrolled'}, Azimuth ${Math.round(s.anchor.azimuthDeg)}°)`,
    ),
    '',
    '## Transcript',
    '',
  ]

  for (const group of groups) {
    lines.push(
      `### ${group.speakerName}${group.isSelf ? ' (Self)' : ''} · ${formatClockTime(group.firstStartMs)}`,
    )
    for (const seg of group.segments) {
      lines.push(`- ${seg.text}`)
      if (includeTranslation && seg.translation) {
        lines.push(`  > ${seg.translation}`)
      }
    }
    lines.push('')
  }

  return lines.join('\n')
}

export function filterSegments(
  segments: CaptionSegment[],
  options: TranscriptFilterOptions,
): CaptionSegment[] {
  const normalizedQuery = options.query.trim().toLowerCase()
  return segments.filter((seg) => {
    if (options.scope === 'self' && !seg.isSelf) return false
    if (options.scope === 'others' && seg.isSelf) return false
    if (options.speakerId && seg.speakerId !== options.speakerId) return false
    if (!normalizedQuery) return true
    const haystack = [seg.speakerName, seg.text, seg.translation ?? '', seg.emotion ?? '']
      .join(' ')
      .toLowerCase()
    return haystack.includes(normalizedQuery)
  })
}

export function groupConsecutiveSegments(
  segments: CaptionSegment[],
): SpeakerTranscriptGroup[] {
  const groups: SpeakerTranscriptGroup[] = []

  for (const seg of segments) {
    const last = groups[groups.length - 1]
    if (last && last.speakerId === seg.speakerId) {
      last.segments.push(seg)
    } else {
      groups.push({
        groupId: `${seg.speakerId}-${seg.id}`,
        speakerId: seg.speakerId,
        speakerName: seg.speakerName,
        isSelf: seg.isSelf,
        firstStartMs: seg.startMs,
        segments: [seg],
      })
    }
  }

  return groups
}

export function triggerBrowserDownload(
  filename: string,
  content: string,
  mimeType: string,
): void {
  if (typeof document === 'undefined' || typeof URL.createObjectURL !== 'function') return
  const blob = new Blob([content], { type: mimeType })
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  document.body.appendChild(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
