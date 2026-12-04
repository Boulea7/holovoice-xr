package dev.holovoice.xr.export

import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ExportFormat
import java.util.Locale

/**
 * Formats the transcript using the same relative timeline as the phone companion.
 */
object TranscriptFormatter {

    fun format(
        segments: List<CaptionSegment>,
        format: ExportFormat,
        includeTranslation: Boolean = true,
        sessionTitle: String = "HoloVoice XR Session Transcript",
        bookmarkedIds: Set<String> = emptySet(),
    ): String = when (format) {
        ExportFormat.SRT -> toSrt(segments, includeTranslation)
        ExportFormat.VTT -> toVtt(segments, includeTranslation)
        ExportFormat.MARKDOWN -> toMarkdown(segments, includeTranslation, sessionTitle, bookmarkedIds)
        ExportFormat.SCREENPLAY -> toScreenplay(segments, includeTranslation, sessionTitle, bookmarkedIds)
    }

    fun toSrt(segments: List<CaptionSegment>, includeTranslation: Boolean = true): String =
        subtitles(segments, includeTranslation, vtt = false)

    fun toVtt(segments: List<CaptionSegment>, includeTranslation: Boolean = true): String =
        subtitles(segments, includeTranslation, vtt = true)

    private fun subtitles(segments: List<CaptionSegment>, includeTranslation: Boolean, vtt: Boolean): String {
        val final = normalizedSegments(segments)
        val origin = final.firstOrNull()?.startMs ?: 0L
        val separator = if (vtt) '.' else ','
        return buildString {
            if (vtt) append("WEBVTT\n\n")
            final.forEachIndexed { index, segment ->
                val start = (segment.startMs - origin).coerceAtLeast(0L)
                val end = (segment.endMs - origin).coerceAtLeast(start + 800L)
                appendLine(index + 1)
                append(formatTimestamp(start, separator)).append(" --> ").appendLine(formatTimestamp(end, separator))
                if (vtt) append("<v ").append(speaker(segment)).append('>')
                else append(speaker(segment)).append(": ")
                appendLine(segment.text.trim())
                if (includeTranslation && !segment.translation.isNullOrBlank()) appendLine(segment.translation.trim())
                appendLine()
            }
        }
    }

    fun toMarkdown(
        segments: List<CaptionSegment>,
        includeTranslation: Boolean = true,
        sessionTitle: String = "HoloVoice XR Session Transcript",
        bookmarkedIds: Set<String> = emptySet(),
    ): String {
        val final = normalizedSegments(segments)
        val origin = final.firstOrNull()?.startMs ?: 0L
        return buildString {
            append("# ").appendLine(sessionTitle).appendLine()
            if (final.isEmpty()) appendLine("_No captions recorded yet._")
            for (segment in final) {
                append("- **[").append(formatShortClock(segment.startMs - origin)).append("] ").append(speaker(segment))
                if (segment.isSelf) append(" (Self)")
                append("**")
                if (segment.lang.isNotEmpty()) append(" `[").append(segment.lang).append("]`")
                if (segment.id in bookmarkedIds) append(" ★")
                append(": ").appendLine(segment.text.trim())
                if (includeTranslation && !segment.translation.isNullOrBlank()) append("  > ").appendLine(segment.translation.trim())
            }
        }
    }

    /**
     * T17 — screenplay / 台词本 format: one speaker block per finalized turn with the original
     * line, the translation indented beneath, stable non-speech event ids in brackets and the T16
     * bookmark star. Plain UTF-8 text (`.txt`) opens in any notes/script app and is shareable via
     * the system share sheet. Event ids are the protocol-stable ids from the T24 engine
     * (`laughter/applause/music/...`), kept language-neutral in the document.
     */
    fun toScreenplay(
        segments: List<CaptionSegment>,
        includeTranslation: Boolean = true,
        sessionTitle: String = "HoloVoice XR Screenplay",
        bookmarkedIds: Set<String> = emptySet(),
    ): String {
        val final = normalizedSegments(segments)
        return buildString {
            append("# ").appendLine(sessionTitle)
            appendLine()
            if (final.isEmpty()) {
                appendLine("_No captions recorded yet._")
                return@buildString
            }
            for (segment in final) {
                val star = if (segment.id in bookmarkedIds) " ★" else ""
                append("【").append(speaker(segment)).append("】").append(star).appendLine()
                appendLine(segment.text.trim())
                if (includeTranslation && !segment.translation.isNullOrBlank()) {
                    append("    ").appendLine(segment.translation.trim())
                }
                if (segment.events.isNotEmpty()) {
                    append("    [").append(segment.events.joinToString(" / ")).appendLine("]")
                }
                appendLine()
            }
        }
    }

    private fun speaker(segment: CaptionSegment): String =
        segment.speakerName.ifBlank { segment.speakerId.ifBlank { "Speaker" } }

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
            .filter { (it.isFinal || it.retainedAtStop) && it.text.isNotBlank() }
            .sortedBy { it.startMs }
}
