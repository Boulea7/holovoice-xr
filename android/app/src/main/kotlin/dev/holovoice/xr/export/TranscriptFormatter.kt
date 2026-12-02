package dev.holovoice.xr.export

import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ExportFormat
import java.util.Locale

/**
 * Pure-Kotlin SRT, WebVTT, and speaker-grouped Markdown meeting transcript exporters.
 */
object TranscriptFormatter {

    fun format(
        segments: List<CaptionSegment>,
        format: ExportFormat,
        includeTranslation: Boolean = true,
        sessionTitle: String = "HoloVoice XR Session",
    ): String = when (format) {
        ExportFormat.SRT -> toSrt(segments, includeTranslation)
        ExportFormat.VTT -> toVtt(segments, includeTranslation)
        ExportFormat.MARKDOWN -> toMarkdown(segments, includeTranslation, sessionTitle)
    }

    fun toSrt(segments: List<CaptionSegment>, includeTranslation: Boolean = true): String {
        val finalized = normalizedSegments(segments)
        if (finalized.isEmpty()) return ""
        val sb = StringBuilder()
        finalized.forEachIndexed { idx, seg ->
            val start = seg.startMs.coerceAtLeast(0L)
            val end = if (seg.endMs > start) seg.endMs else start + 2200L
            sb.append(idx + 1).append('\n')
            sb.append(formatTimestamp(start, ',')).append(" --> ").append(formatTimestamp(end, ',')).append('\n')
            sb.append('[').append(seg.speakerName).append("] ").append(seg.text.trim()).append('\n')
            if (includeTranslation && !seg.translation.isNullOrBlank()) {
                sb.append(seg.translation.trim()).append('\n')
            }
            sb.append('\n')
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun toVtt(segments: List<CaptionSegment>, includeTranslation: Boolean = true): String {
        val finalized = normalizedSegments(segments)
        val sb = StringBuilder("WEBVTT\n\n")
        finalized.forEach { seg ->
            val start = seg.startMs.coerceAtLeast(0L)
            val end = if (seg.endMs > start) seg.endMs else start + 2200L
            sb.append(formatTimestamp(start, '.')).append(" --> ").append(formatTimestamp(end, '.')).append('\n')
            sb.append("<v ").append(seg.speakerName).append(">").append(seg.text.trim()).append('\n')
            if (includeTranslation && !seg.translation.isNullOrBlank()) {
                sb.append(seg.translation.trim()).append('\n')
            }
            sb.append('\n')
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun toMarkdown(
        segments: List<CaptionSegment>,
        includeTranslation: Boolean = true,
        sessionTitle: String = "HoloVoice XR Session",
    ): String {
        val finalized = normalizedSegments(segments)
        val sb = StringBuilder()
        sb.append("# ").append(sessionTitle).append("\n\n")
        if (finalized.isEmpty()) {
            sb.append("_No captions captured yet._\n")
            return sb.toString()
        }

        val participants = finalized.map { it.speakerName }.distinct()
        sb.append("- **Participants:** ").append(participants.joinToString(", ")).append('\n')
        sb.append("- **Utterances:** ").append(finalized.size).append("\n\n")
        sb.append("## Transcript\n\n")

        var lastSpeakerId: String? = null
        finalized.forEach { seg ->
            val ts = formatShortClock(seg.startMs.coerceAtLeast(0L))
            if (seg.speakerId != lastSpeakerId) {
                val roleBadge = if (seg.isSelf) " _(Self)_" else ""
                sb.append("### ").append(seg.speakerName).append(roleBadge).append(" · `").append(ts).append("`\n\n")
                lastSpeakerId = seg.speakerId
            }
            sb.append("- ").append(seg.text.trim()).append('\n')
            if (includeTranslation && !seg.translation.isNullOrBlank()) {
                sb.append("  > ").append(seg.translation.trim()).append('\n')
            }
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun formatTimestamp(ms: Long, millisSeparator: Char): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val minutes = (clamped % 3_600_000L) / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(
            Locale.US,
            "%02d:%02d:%02d%c%03d",
            hours,
            minutes,
            seconds,
            millisSeparator,
            millis,
        )
    }

    fun formatShortClock(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val minutes = clamped / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        return String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }

    private fun normalizedSegments(segments: List<CaptionSegment>): List<CaptionSegment> =
        segments
            .filter { it.text.isNotBlank() }
            .sortedBy { it.startMs }
}
