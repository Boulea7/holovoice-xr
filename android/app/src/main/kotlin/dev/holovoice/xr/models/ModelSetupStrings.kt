package dev.holovoice.xr.models

import java.util.Locale

/**
 * Bilingual copy for the in-app model setup screen (T23). The rest of the app localizes
 * runtime copy through `dev.holovoice.xr.model.RuntimeStrings` (locale switch on
 * `Locale.getDefault()` / context locale); the setup screen is self-contained inside the
 * `models` package because the Android string resources (values and values-zh-rCN) are owned
 * by partition A and the T09/T10 wiring will decide whether to migrate these keys into
 * resources.
 */
data class ModelSetupCopy(
    val title: String,
    val subtitle: String,
    val storageHint: String,
    val advancedHint: String,
    val licenseTitle: String,
    val licenseCheckbox: String,
    val licenseLinksHint: String,
    val start: String,
    val startWithSize: String,
    val cancel: String,
    val retry: String,
    val retryAll: String,
    val done: String,
    val close: String,
    val installed: String,
    val pending: String,
    val downloading: String,
    val verifying: String,
    val extracting: String,
    val installing: String,
    val readyBanner: String,
    val notReadyBanner: String,
    val errorNetwork: String,
    val errorChecksum: String,
    val errorExtract: String,
    val errorInstall: String,
    val errorCancelled: String,
    val errorUnknown: String,
    val sizeFormat: String,
    val percentFormat: String,
) {
    fun phaseLabel(phase: InstallPhase, fallback: String = ""): String = when (phase) {
        InstallPhase.CHECKING -> pending
        InstallPhase.DOWNLOADING -> downloading
        InstallPhase.VERIFYING -> verifying
        InstallPhase.EXTRACTING -> extracting
        InstallPhase.INSTALLING -> installing
        InstallPhase.DONE -> installed
        InstallPhase.FAILED -> fallback
    }

    fun errorText(errorId: String?): String = when (errorId) {
        "network" -> errorNetwork
        "checksum" -> errorChecksum
        "extract" -> errorExtract
        "install_incomplete" -> errorInstall
        "cancelled" -> errorCancelled
        null -> ""
        else -> errorUnknown
    }

    companion object {
        fun forLanguage(chinese: Boolean): ModelSetupCopy = if (chinese) ZH else EN

        fun current(locale: Locale = Locale.getDefault()): ModelSetupCopy =
            forLanguage(locale.language.equals("zh", ignoreCase = true))

        private val ZH = ModelSetupCopy(
            title = "离线模型安装",
            subtitle = "下载约 420 MB 端侧语音模型后，HoloVoice 可在完全断网时进行中英字幕、多语种精修与声纹分离。",
            storageHint = "模型将保存到应用专属外部目录，无需电脑、ADB 或账号。",
            advancedHint = "高级用户仍可在电脑上运行 scripts/push-offline-models.sh 经 ADB 推送同一套模型。",
            licenseTitle = "模型许可",
            licenseCheckbox = "我已阅读并同意上述模型与运行时许可，知悉模型权重的使用条款以来源页面为准。",
            licenseLinksHint = "许可与来源：",
            start = "开始下载并安装",
            startWithSize = "开始下载并安装（约 %s）",
            cancel = "取消",
            retry = "重试",
            retryAll = "重试全部失败项",
            done = "完成",
            close = "关闭",
            installed = "已安装",
            pending = "待下载",
            downloading = "正在下载",
            verifying = "正在校验 SHA-256",
            extracting = "正在解压模型",
            installing = "正在就位",
            readyBanner = "离线模型已就绪，可以返回使用实时空间字幕。",
            notReadyBanner = "核心模型尚未就位；可先使用 Mac 算力或手机伴侣，或完成下方安装。",
            errorNetwork = "下载失败：网络不可达或源站暂时不可用，请检查网络后重试（支持断点续传）。",
            errorChecksum = "校验失败：下载内容的 SHA-256 与清单不一致，已自动丢弃损坏分片，请重试。",
            errorExtract = "解压失败：模型归档可能损坏或存储空间不足，请重试。",
            errorInstall = "安装未完成：解压后缺少必需模型文件，请重试或改用电脑脚本推送。",
            errorCancelled = "已取消安装，已下载的分片会保留以便续传。",
            errorUnknown = "安装遇到未知错误，请重试。",
            sizeFormat = "%.1f MB",
            percentFormat = "%d%%",
        )

        private val EN = ModelSetupCopy(
            title = "Offline model setup",
            subtitle = "Download the ~420 MB on-device speech pack to enable fully offline ZH/EN captions, multilingual refinement and speaker embeddings.",
            storageHint = "Models are stored in the app-specific external directory. No computer, ADB or account is required.",
            advancedHint = "Advanced users can still run scripts/push-offline-models.sh on a computer to push the same pack over ADB.",
            licenseTitle = "Model licenses",
            licenseCheckbox = "I have read and accept the model and runtime licenses above; the weight terms are governed by the source pages.",
            licenseLinksHint = "Licenses and sources:",
            start = "Download and install",
            startWithSize = "Download and install (~%s)",
            cancel = "Cancel",
            retry = "Retry",
            retryAll = "Retry all failed",
            done = "Done",
            close = "Close",
            installed = "Installed",
            pending = "Not downloaded",
            downloading = "Downloading",
            verifying = "Verifying SHA-256",
            extracting = "Extracting models",
            installing = "Placing files",
            readyBanner = "Offline models are ready. You can return to live spatial captions.",
            notReadyBanner = "The core pack is not installed yet. Use Mac LAN or Phone Mic meanwhile, or finish the setup below.",
            errorNetwork = "Download failed: network unreachable or source unavailable. Check the connection and retry (resume supported).",
            errorChecksum = "Checksum failed: the downloaded SHA-256 does not match the manifest; the bad part was discarded. Please retry.",
            errorExtract = "Extraction failed: the archive may be corrupt or storage is full. Please retry.",
            errorInstall = "Install incomplete: required model files are missing after extraction. Retry or use the computer script.",
            errorCancelled = "Setup cancelled. Downloaded parts are kept for resume.",
            errorUnknown = "Setup hit an unexpected error. Please retry.",
            sizeFormat = "%.1f MB",
            percentFormat = "%d%%",
        )
    }
}
