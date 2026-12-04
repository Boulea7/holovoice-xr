package dev.holovoice.xr.models

/**
 * Declarative catalog of the 100% offline model pack that the in-app setup screen
 * ([ModelSetupScreen]) downloads, verifies and installs into the app external files directory.
 *
 * The default source is the same verified upstream release set used by
 * `scripts/push-offline-models.sh` (sizes and SHA--256 digests were recorded from the
 * verified cache on 2026-12-04 and are cross-checked against
 * `docs/OFFLINE_MODELS_AND_LATENCY.md`). A custom [ModelSourceConfig] can point the installer
 * at a HoloVoice-operated mirror or per-artifact overrides once hosting is confirmed.
 *
 * Large binaries are never committed; only this manifest (URLs + digests) lives in git.
 */
object ModelCatalog {

    const val MANIFEST_VERSION = 1

    /** Canonical models directory name under `context.getExternalFilesDir(null)`. */
    const val MODELS_DIR_NAME = "models"

    /** Staging/download subdirectory inside the models root for partial and extracted artifacts. */
    const val DOWNLOAD_DIR_NAME = ".downloads"
    const val STAGING_DIR_NAME = ".staging"

    const val RUNTIME_LICENSE_URL = "https://github.com/k2-fsa/sherpa-onnx/blob/v2.0.3/LICENSE"
    const val SENSEVOICE_LICENSE_URL = "https://github.com/FunAudioLLM/SenseVoice"
    const val X_ASR_SOURCE_URL = "https://github.com/Gilgamesh-J/X-ASR/tree/main"
    const val CAMPPLUS_SOURCE_URL =
        "https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models"

    val ARTIFACTS: List<ModelArtifactSpec> = listOf(
        ModelArtifactSpec(
            id = "ten-vad",
            group = ModelComponentGroup.VAD,
            kind = ModelArtifactKind.LOOSE_FILE,
            artifactFileName = OfflineModelRegistry.TEN_VAD_FILE,
            urls = listOf(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${OfflineModelRegistry.TEN_VAD_FILE}",
            ),
            expectedSizeBytes = 332_211L,
            sha256 = "718cb7eef47e3cf5ddbe7e967a7503f46b8b469c0706872f494dfa921b486206",
            installRelativePath = OfflineModelRegistry.TEN_VAD_FILE,
            requiredEntries = listOf(OfflineModelRegistry.TEN_VAD_FILE),
            licenseNameZh = "sherpa-onnx / TEN-VAD 模型许可（Apache-2.0 生态）",
            licenseNameEn = "sherpa-onnx / TEN-VAD model license (Apache-2.0 ecosystem)",
            licenseUrl = RUNTIME_LICENSE_URL,
        ),
        ModelArtifactSpec(
            id = "silero-vad",
            group = ModelComponentGroup.VAD,
            kind = ModelArtifactKind.LOOSE_FILE,
            artifactFileName = OfflineModelRegistry.SILERO_VAD_FILE,
            urls = listOf(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${OfflineModelRegistry.SILERO_VAD_FILE}",
            ),
            expectedSizeBytes = 2_313_101L,
            sha256 = "6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396",
            installRelativePath = OfflineModelRegistry.SILERO_VAD_FILE,
            requiredEntries = listOf(OfflineModelRegistry.SILERO_VAD_FILE),
            licenseNameZh = "Silero VAD v5 模型许可（MIT）",
            licenseNameEn = "Silero VAD v5 model license (MIT)",
            licenseUrl = "https://github.com/snakers4/silero-vad/blob/master/LICENSE",
        ),
        ModelArtifactSpec(
            id = "x-asr-streaming",
            group = ModelComponentGroup.STREAMING_ASR,
            kind = ModelArtifactKind.TAR_BZ2_ARCHIVE,
            artifactFileName = "${OfflineModelRegistry.XASR_DIR}.tar.bz2",
            urls = listOf(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${OfflineModelRegistry.XASR_DIR}.tar.bz2",
            ),
            expectedSizeBytes = 133_895_136L,
            sha256 = "fa5f63d618e5a01526e275a358bb7772e403f84808a4769fba52cffd8160bf74",
            installRelativePath = OfflineModelRegistry.XASR_DIR,
            archiveTopDir = OfflineModelRegistry.XASR_DIR,
            requiredEntries = listOf(
                "${OfflineModelRegistry.XASR_DIR}/${OfflineModelRegistry.XASR_ENCODER}",
                "${OfflineModelRegistry.XASR_DIR}/${OfflineModelRegistry.XASR_DECODER}",
                "${OfflineModelRegistry.XASR_DIR}/${OfflineModelRegistry.XASR_JOINER}",
                "${OfflineModelRegistry.XASR_DIR}/${OfflineModelRegistry.XASR_TOKENS}",
                "${OfflineModelRegistry.XASR_DIR}/${OfflineModelRegistry.XASR_BPE}",
            ),
            licenseNameZh = "X-ASR 480ms 中英流式模型（来源 Gilgamesh-J/X-ASR，随 sherpa-onnx 发布）",
            licenseNameEn = "X-ASR 480ms ZH-EN streaming model (Gilgamesh-J/X-ASR via sherpa-onnx)",
            licenseUrl = X_ASR_SOURCE_URL,
        ),
        ModelArtifactSpec(
            id = "sensevoice",
            group = ModelComponentGroup.SENSEVOICE,
            kind = ModelArtifactKind.TAR_BZ2_ARCHIVE,
            artifactFileName = "${OfflineModelRegistry.SENSEVOICE_DIR}.tar.bz2",
            urls = listOf(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${OfflineModelRegistry.SENSEVOICE_DIR}.tar.bz2",
            ),
            expectedSizeBytes = 165_783_878L,
            sha256 = "7305f7905bfcf77fa0b39388a313f3da35c68d971661a65475b56fb2162c8e63",
            installRelativePath = OfflineModelRegistry.SENSEVOICE_DIR,
            archiveTopDir = OfflineModelRegistry.SENSEVOICE_DIR,
            requiredEntries = listOf(
                "${OfflineModelRegistry.SENSEVOICE_DIR}/${OfflineModelRegistry.SENSEVOICE_MODEL}",
                "${OfflineModelRegistry.SENSEVOICE_DIR}/${OfflineModelRegistry.SENSEVOICE_TOKENS}",
            ),
            licenseNameZh = "SenseVoiceSmall 多语种模型（FunAudioLLM/SenseVoice，Apache-2.0）",
            licenseNameEn = "SenseVoiceSmall multilingual model (FunAudioLLM/SenseVoice, Apache-2.0)",
            licenseUrl = SENSEVOICE_LICENSE_URL,
        ),
        ModelArtifactSpec(
            id = "campplus",
            group = ModelComponentGroup.SPEAKER_ID,
            kind = ModelArtifactKind.LOOSE_FILE,
            artifactFileName = OfflineModelRegistry.CAMPPLUS_FILE,
            urls = listOf(
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/${OfflineModelRegistry.CAMPPLUS_FILE}",
            ),
            expectedSizeBytes = 28_281_165L,
            sha256 = "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b",
            installRelativePath = OfflineModelRegistry.CAMPPLUS_FILE,
            requiredEntries = listOf(OfflineModelRegistry.CAMPPLUS_FILE),
            licenseNameZh = "3D-Speaker CAM++ 192 维声纹模型（Apache-2.0）",
            licenseNameEn = "3D-Speaker CAM++ 192d speaker embedding model (Apache-2.0)",
            licenseUrl = CAMPPLUS_SOURCE_URL,
        ),
    )

    fun byId(id: String): ModelArtifactSpec? = ARTIFACTS.firstOrNull { it.id == id }

    /** Total compressed download size of the full verified pack (bytes). */
    val totalDownloadBytes: Long get() = ARTIFACTS.sumOf { it.expectedSizeBytes }

    /**
     * Resolves the download URLs for an artifact under an optional source configuration.
     * Per-artifact overrides win; otherwise a mirror base replaces the common GitHub release
     * prefix so a mirror can host the same `asr-models/...` and `speaker-recongition-models/...`
     * layout.
     */
    fun resolveUrls(spec: ModelArtifactSpec, source: ModelSourceConfig = ModelSourceConfig.DEFAULT): List<String> {
        source.overrides[spec.id]?.takeIf { it.isNotEmpty() }?.let { return it }
        val mirror = source.mirrorBaseUrl?.trimEnd('/')
        if (mirror.isNullOrBlank()) return spec.urls
        return spec.urls.map { url ->
            url.replace(DEFAULT_RELEASE_PREFIX, mirror + "/")
        }
    }

    private const val DEFAULT_RELEASE_PREFIX =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/"
}

enum class ModelArtifactKind { LOOSE_FILE, TAR_BZ2_ARCHIVE }

enum class ModelComponentGroup(
    val id: String,
    val titleZh: String,
    val titleEn: String,
) {
    VAD("vad", "语音活动检测", "Voice activity detection"),
    STREAMING_ASR("streaming_asr", "流式中英识别 X-ASR", "Streaming ZH-EN X-ASR"),
    SENSEVOICE("sensevoice", "多语种精修与情绪 SenseVoice", "Multilingual SenseVoice"),
    SPEAKER_ID("speaker_id", "声纹分离 CAM++", "CAM++ speaker embedding");

    fun title(isChinese: Boolean): String = if (isChinese) titleZh else titleEn
}

/**
 * One downloadable model artifact. Digests cover the exact bytes fetched from [urls]
 * (the loose `.onnx` file or the `.tar.bz2` archive).
 */
data class ModelArtifactSpec(
    val id: String,
    val group: ModelComponentGroup,
    val kind: ModelArtifactKind,
    /** File name used inside the download staging directory. */
    val artifactFileName: String,
    val urls: List<String>,
    val expectedSizeBytes: Long,
    val sha256: String?,
    /** Relative path of the installed file/dir under the models root. */
    val installRelativePath: String,
    /** For archives: the single top-level directory inside the tar.bz2. */
    val archiveTopDir: String? = null,
    /** Paths that must exist (relative to models root) after a successful install. */
    val requiredEntries: List<String>,
    val licenseNameZh: String,
    val licenseNameEn: String,
    val licenseUrl: String,
) {
    val sizeMiB: Double get() = expectedSizeBytes / (1024.0 * 1024.0)
    fun licenseName(isChinese: Boolean): String = if (isChinese) licenseNameZh else licenseNameEn
}

/**
 * Download source configuration. The default uses the verified upstream GitHub release URLs.
 * A future HoloVoice-hosted mirror only needs [mirrorBaseUrl] (same relative layout) or
 * per-artifact [overrides].
 */
data class ModelSourceConfig(
    val mirrorBaseUrl: String? = null,
    val overrides: Map<String, List<String>> = emptyMap(),
) {
    companion object {
        val DEFAULT = ModelSourceConfig()
    }
}
