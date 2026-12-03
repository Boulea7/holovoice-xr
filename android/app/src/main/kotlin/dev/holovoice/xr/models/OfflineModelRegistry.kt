package dev.holovoice.xr.models

import android.content.Context
import dev.holovoice.xr.model.OnDeviceModelStatus
import java.io.File

/**
 * Discovers and validates the 100% offline, GMS-free ONNX model pack pushed to Space Pro
 * via `scripts/push-offline-models.sh` (canonical path: `/sdcard/Android/data/dev.holovoice.xr/files/models/`).
 */
object OfflineModelRegistry {

    const val TEN_VAD_FILE = "ten-vad.onnx"
    const val SILERO_VAD_FILE = "silero_vad_v5.onnx"
    const val CAMPPLUS_FILE = "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"

    const val XASR_DIR = "sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05"
    const val XASR_ENCODER = "encoder.int8.onnx"
    const val XASR_DECODER = "decoder.onnx"
    const val XASR_JOINER = "joiner.int8.onnx"
    const val XASR_TOKENS = "tokens.txt"
    const val XASR_BPE = "bpe.model"

    const val SENSEVOICE_DIR = "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09"
    const val SENSEVOICE_MODEL = "model.int8.onnx"
    const val SENSEVOICE_TOKENS = "tokens.txt"

    data class ResolvedModelPack(
        val rootDir: File,
        val tenVadPath: String?,
        val sileroVadPath: String?,
        val xasrEncoderPath: String?,
        val xasrDecoderPath: String?,
        val xasrJoinerPath: String?,
        val xasrTokensPath: String?,
        val xasrBpePath: String?,
        val senseVoiceModelPath: String?,
        val senseVoiceTokensPath: String?,
        val campplusPath: String?,
        val status: OnDeviceModelStatus,
    ) {
        val preferredVadPath: String? get() = tenVadPath ?: sileroVadPath
        val usesTenVad: Boolean get() = tenVadPath != null
        val canRunStreamingAsr: Boolean
            get() = xasrEncoderPath != null &&
                xasrDecoderPath != null &&
                xasrJoinerPath != null &&
                xasrTokensPath != null
        val canRunSenseVoice: Boolean
            get() = senseVoiceModelPath != null && senseVoiceTokensPath != null
    }

    fun candidateModelDirs(context: Context): List<File> {
        val dirs = LinkedHashSet<File>()
        context.getExternalFilesDir(null)?.let { dirs.add(File(it, "models")) }
        dirs.add(File(context.filesDir, "models"))
        dirs.add(File("/sdcard/Android/data/dev.holovoice.xr/files/models"))
        dirs.add(File("/sdcard/Android/data/dev.holovoice.xr.debug/files/models"))
        dirs.add(File("/data/local/tmp/holovoice-models"))
        return dirs.toList()
    }

    fun resolve(context: Context): ResolvedModelPack {
        val candidates = candidateModelDirs(context)
        val evaluated = candidates.map { inspectDir(it) }
        return evaluated.firstOrNull { it.status.ready }
            ?: evaluated.maxByOrNull { scorePack(it) }
            ?: inspectDir(candidates.first())
    }

    fun inspectDir(rootDir: File): ResolvedModelPack {
        val tenVad = existingFile(rootDir, TEN_VAD_FILE)
        val sileroVad = existingFile(rootDir, SILERO_VAD_FILE)

        val xasrDir = File(rootDir, XASR_DIR)
        val xasrEncoder = existingFile(xasrDir, XASR_ENCODER)
        val xasrDecoder = existingFile(xasrDir, XASR_DECODER)
        val xasrJoiner = existingFile(xasrDir, XASR_JOINER)
        val xasrTokens = existingFile(xasrDir, XASR_TOKENS)
        val xasrBpe = existingFile(xasrDir, XASR_BPE)

        val senseDir = File(rootDir, SENSEVOICE_DIR)
        val senseModel = existingFile(senseDir, SENSEVOICE_MODEL)
        val senseTokens = existingFile(senseDir, SENSEVOICE_TOKENS)

        val campplus = existingFile(rootDir, CAMPPLUS_FILE)

        val vadReady = tenVad != null || sileroVad != null
        val streamingReady = xasrEncoder != null && xasrDecoder != null && xasrJoiner != null && xasrTokens != null
        val senseVoiceReady = senseModel != null && senseTokens != null
        val speakerIdReady = campplus != null

        val missing = mutableListOf<String>()
        if (!vadReady) {
            missing.add(TEN_VAD_FILE)
            missing.add(SILERO_VAD_FILE)
        }
        if (xasrEncoder == null) missing.add("$XASR_DIR/$XASR_ENCODER")
        if (xasrDecoder == null) missing.add("$XASR_DIR/$XASR_DECODER")
        if (xasrJoiner == null) missing.add("$XASR_DIR/$XASR_JOINER")
        if (xasrTokens == null) missing.add("$XASR_DIR/$XASR_TOKENS")
        if (senseModel == null) missing.add("$SENSEVOICE_DIR/$SENSEVOICE_MODEL")
        if (senseTokens == null) missing.add("$SENSEVOICE_DIR/$SENSEVOICE_TOKENS")
        if (campplus == null) missing.add(CAMPPLUS_FILE)

        val activeVadName = when {
            tenVad != null -> "TEN-VAD"
            sileroVad != null -> "Silero VAD v5"
            else -> "none"
        }

        // Core offline operation requires at least VAD + (streaming X-ASR OR SenseVoice).
        val ready = vadReady && (streamingReady || senseVoiceReady)

        return ResolvedModelPack(
            rootDir = rootDir,
            tenVadPath = tenVad?.absolutePath,
            sileroVadPath = sileroVad?.absolutePath,
            xasrEncoderPath = xasrEncoder?.absolutePath,
            xasrDecoderPath = xasrDecoder?.absolutePath,
            xasrJoinerPath = xasrJoiner?.absolutePath,
            xasrTokensPath = xasrTokens?.absolutePath,
            xasrBpePath = xasrBpe?.absolutePath,
            senseVoiceModelPath = senseModel?.absolutePath,
            senseVoiceTokensPath = senseTokens?.absolutePath,
            campplusPath = campplus?.absolutePath,
            status = OnDeviceModelStatus(
                modelsDir = rootDir.absolutePath,
                ready = ready,
                vadReady = vadReady,
                streamingAsrReady = streamingReady,
                senseVoiceReady = senseVoiceReady,
                speakerIdReady = speakerIdReady,
                missingFiles = missing,
                activeVadName = activeVadName,
            ),
        )
    }

    private fun existingFile(dir: File, relativeName: String): File? {
        val candidate = File(dir, relativeName)
        return if (candidate.isFile && candidate.canRead() && candidate.length() > 0L) candidate else null
    }

    private fun scorePack(pack: ResolvedModelPack): Int {
        var score = 0
        if (pack.status.vadReady) score += 2
        if (pack.status.streamingAsrReady) score += 4
        if (pack.status.senseVoiceReady) score += 3
        if (pack.status.speakerIdReady) score += 2
        if (pack.rootDir.exists()) score += 1
        return score
    }
}
