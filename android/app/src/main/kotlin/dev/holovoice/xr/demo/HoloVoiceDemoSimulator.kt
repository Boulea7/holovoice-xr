package dev.holovoice.xr.demo

import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.SpatialAnchor3D
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Zero-backend bilingual (EN / ZH / JA) 4-speaker live spatial subtitle simulator
 * matching the canonical speakers (`me`, `alice`, `kenji`, `mina`) so PICO Emulator
 * and standalone headset demos reach full spatial "wow" in < 3 seconds with zero cloud keys.
 */
class HoloVoiceDemoSimulator {

    private data class ScriptLine(
        val speakerId: String,
        val speakerName: String,
        val isSelf: Boolean,
        val lang: String,
        val targetLang: String,
        val partials: List<String>,
        val finalText: String,
        val translation: String,
        val emotion: String,
        val anchor: SpatialAnchor3D,
    )

    private val script: List<ScriptLine> = listOf(
        ScriptLine(
            speakerId = "alice",
            speakerName = "Alice",
            isSelf = false,
            lang = "en",
            targetLang = "zh",
            partials = listOf(
                "Welcome everyone — let's check",
                "Welcome everyone — let's check the spatial subtitle anchors",
            ),
            finalText = "Welcome everyone — let's check the spatial subtitle anchors around the table.",
            translation = "欢迎大家，我们先核对一下桌旁每个人的空间字幕锚点。",
            emotion = "warm",
            anchor = SpatialAnchor3D(azimuthDeg = -24f, elevationDeg = -4f, distanceM = 1.70f, x = -0.69f, y = -0.35f, z = -1.55f),
        ),
        ScriptLine(
            speakerId = "kenji",
            speakerName = "Kenji",
            isSelf = false,
            lang = "ja",
            targetLang = "en",
            partials = listOf(
                "空間アンカーの追従は",
                "空間アンカーの追従はとても滑らかで、",
            ),
            finalText = "空間アンカーの追従はとても滑らかで、72Hzでも全くブレません。",
            translation = "The spatial anchor follow is super smooth — zero jitter even at 72Hz.",
            emotion = "focused",
            anchor = SpatialAnchor3D(azimuthDeg = 14f, elevationDeg = -3f, distanceM = 1.85f, x = 0.45f, y = -0.35f, z = -1.79f),
        ),
        ScriptLine(
            speakerId = "me",
            speakerName = "Me",
            isSelf = true,
            lang = "en",
            targetLang = "zh",
            partials = listOf(
                "Awesome. Notice my own captions",
                "Awesome. Notice my own captions stay docked cleanly",
            ),
            finalText = "Awesome. Notice my own captions stay docked cleanly at the bottom edge.",
            translation = "太棒了。注意我自己的字幕会安静地停靠在底部边缘，不挡视野。",
            emotion = "calm",
            anchor = SpatialAnchor3D(azimuthDeg = 0f, elevationDeg = -18f, distanceM = 1.25f, pinned = true, x = 0f, y = -0.38f, z = -1.25f),
        ),
        ScriptLine(
            speakerId = "mina",
            speakerName = "Mina",
            isSelf = false,
            lang = "zh",
            targetLang = "en",
            partials = listOf(
                "我站在右侧视场外一点，",
                "我站在右侧视场外一点，边缘箭头会轻轻提示",
            ),
            finalText = "我站在右侧视场外一点，边缘箭头会轻轻提示我正在发言。",
            translation = "I'm just outside your right FOV — the subtle edge chevron cues you I'm speaking.",
            emotion = "bright",
            anchor = SpatialAnchor3D(azimuthDeg = 42f, elevationDeg = -5f, distanceM = 1.95f, x = 1.30f, y = -0.35f, z = -1.45f),
        ),
        ScriptLine(
            speakerId = "alice",
            speakerName = "Alice",
            isSelf = false,
            lang = "en",
            targetLang = "zh",
            partials = listOf(
                "Try switching to Galgame mode",
                "Try switching to Galgame mode or opening the Feishu transcript",
            ),
            finalText = "Try switching to Galgame mode or opening the Feishu transcript drawer for SRT export.",
            translation = "试试切换到 Galgame 模式，或打开飞书风格纪要抽屉一键导出 SRT 字幕。",
            emotion = "excited",
            anchor = SpatialAnchor3D(azimuthDeg = -24f, elevationDeg = -4f, distanceM = 1.70f, x = -0.69f, y = -0.35f, z = -1.55f),
        ),
        ScriptLine(
            speakerId = "kenji",
            speakerName = "Kenji",
            isSelf = false,
            lang = "en",
            targetLang = "zh",
            partials = listOf(
                "And every provider — OpenAI Realtime,",
                "And every provider — OpenAI Realtime, Doubao, or local sherpa-onnx",
            ),
            finalText = "And every provider — OpenAI Realtime, Doubao, or local sherpa-onnx — shares this exact HUD.",
            translation = "而且 OpenAI Realtime、豆包实时语音和本地 sherpa-onnx 都共用这套空间字幕界。",
            emotion = "confident",
            anchor = SpatialAnchor3D(azimuthDeg = 14f, elevationDeg = -3f, distanceM = 1.85f, x = 0.45f, y = -0.35f, z = -1.79f),
        ),
    )

    private var job: Job? = null
    private var counter = 0

    fun seedInitialSegments(): List<CaptionSegment> {
        val base = listOf(script[0], script[1], script[3])
        return base.mapIndexed { idx, line ->
            val start = (idx * 4200L) + 1200L
            CaptionSegment(
                id = "seed-$idx",
                utteranceId = "seed-$idx",
                speakerId = line.speakerId,
                speakerName = line.speakerName,
                isSelf = line.isSelf,
                text = line.finalText,
                translation = line.translation,
                lang = line.lang,
                targetLang = line.targetLang,
                isFinal = true,
                confidence = 0.95f,
                emotion = line.emotion,
                startMs = start,
                endMs = start + 3400L,
                anchor = line.anchor,
            )
        }
    }

    fun start(
        scope: CoroutineScope,
        stepDelayMs: Long = 820L,
        onSegment: (CaptionSegment) -> Unit,
    ) {
        stop()
        job = scope.launch {
            var timelineMs = 15_000L
            var index = 0
            while (currentCoroutineContext().isActive) {
                val line = script[index % script.size]
                val uttId = "demo-utt-${++counter}"
                val startMs = timelineMs

                for (partial in line.partials) {
                    onSegment(
                        CaptionSegment(
                            id = "$uttId-p",
                            utteranceId = uttId,
                            speakerId = line.speakerId,
                            speakerName = line.speakerName,
                            isSelf = line.isSelf,
                            text = partial,
                            translation = null,
                            lang = line.lang,
                            targetLang = line.targetLang,
                            isFinal = false,
                            confidence = 0.87f,
                            emotion = line.emotion,
                            startMs = startMs,
                            endMs = startMs + 900L,
                            anchor = line.anchor,
                        ),
                    )
                    delay(stepDelayMs)
                }

                val endMs = startMs + 3200L
                onSegment(
                    CaptionSegment(
                        id = uttId,
                        utteranceId = uttId,
                        speakerId = line.speakerId,
                        speakerName = line.speakerName,
                        isSelf = line.isSelf,
                        text = line.finalText,
                        translation = line.translation,
                        lang = line.lang,
                        targetLang = line.targetLang,
                        isFinal = true,
                        confidence = 0.96f,
                        emotion = line.emotion,
                        startMs = startMs,
                        endMs = endMs,
                        anchor = line.anchor,
                    ),
                )
                timelineMs = endMs + 1100L
                index++
                delay(stepDelayMs * 2)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
