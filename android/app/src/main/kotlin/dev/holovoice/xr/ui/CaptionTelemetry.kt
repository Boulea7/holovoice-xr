package dev.holovoice.xr.ui

import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.SpeakerProfile
import java.util.Locale

/**
 * T16 — the galgame performance frame keeps only the speaker name, the line and the translation.
 * Operational telemetry (compute tier, streaming/locked state, confidence, language pair,
 * azimuth, emotion and non-speech events) is moved behind the long-press/info metadata panel.
 *
 * This builder is pure so the row ordering and value formatting are JVM-testable; the Compose
 * overlay only maps [CaptionTelemetryKind] to localized labels.
 */
enum class CaptionTelemetryKind {
    TIER,
    STATE,
    CONFIDENCE,
    LANGUAGE_PAIR,
    AZIMUTH,
    ANCHOR_SOURCE,
    EMOTION,
    EVENTS,
}

data class CaptionTelemetryLine(
    val kind: CaptionTelemetryKind,
    val value: String,
)

object CaptionTelemetry {

    fun lines(
        segment: CaptionSegment?,
        speaker: SpeakerProfile?,
        tier: ComputeTier,
        streamingLabel: String = "Streaming",
        lockedLabel: String = "Locked",
    ): List<CaptionTelemetryLine> {
        if (segment == null) return emptyList()
        val lines = mutableListOf(
            CaptionTelemetryLine(CaptionTelemetryKind.TIER, tier.wireId),
            CaptionTelemetryLine(
                CaptionTelemetryKind.STATE,
                if (segment.isFinal) lockedLabel else streamingLabel,
            ),
            CaptionTelemetryLine(
                CaptionTelemetryKind.CONFIDENCE,
                String.format(Locale.US, "%d%%", (segment.confidence * 100).toInt()),
            ),
            CaptionTelemetryLine(
                CaptionTelemetryKind.LANGUAGE_PAIR,
                buildString {
                    append(segment.lang.uppercase(Locale.US))
                    if (!segment.targetLang.isNullOrBlank()) {
                        append(" → ")
                        append(segment.targetLang.uppercase(Locale.US))
                    }
                },
            ),
        )
        speaker?.anchor?.let { anchor ->
            lines += CaptionTelemetryLine(
                CaptionTelemetryKind.AZIMUTH,
                String.format(Locale.US, "%d°", anchor.azimuthDeg.toInt()),
            )
            lines += CaptionTelemetryLine(CaptionTelemetryKind.ANCHOR_SOURCE, anchor.anchorSource)
        }
        segment.emotion?.takeIf { it.isNotBlank() && it != "neutral" && it != "emo_unknown" }?.let {
            lines += CaptionTelemetryLine(CaptionTelemetryKind.EMOTION, it)
        }
        if (segment.events.isNotEmpty()) {
            lines += CaptionTelemetryLine(CaptionTelemetryKind.EVENTS, segment.events.joinToString(", "))
        }
        return lines
    }
}
