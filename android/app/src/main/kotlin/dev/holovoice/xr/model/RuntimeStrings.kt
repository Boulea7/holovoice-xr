package dev.holovoice.xr.model

import android.content.Context
import java.util.Locale

/**
 * Locale-aware runtime copy for Android services, on-device speech pipelines, network failover,
 * and state banners so Simplified Chinese (`zh`) never leaks raw English technical errors while
 * preserving clean English copy on non-Chinese locales.
 */
object RuntimeStrings {

    fun isChinese(context: Context? = null): Boolean {
        val locale = runCatching {
            context?.resources?.configuration?.locales?.get(0)
        }.getOrNull() ?: Locale.getDefault()
        return locale.language.equals("zh", ignoreCase = true)
    }

    fun tierLabel(tier: ComputeTier, context: Context? = null): String =
        if (isChinese(context)) tier.labelZh else tier.labelEn

    // ---- Foreground Microphone Service ----

    fun audioChannelName(context: Context? = null): String =
        if (isChinese(context)) "HoloVoice 实时麦克风收音" else "HoloVoice Live Microphone"

    fun audioChannelDescription(context: Context? = null): String =
        if (isChinese(context)) {
            "保持 PICO Space Pro 全空间与共享空间下的实时语音识别持续运行。"
        } else {
            "Keeps real-time spatial speech recognition active on PICO Space Pro."
        }

    fun audioServiceNotificationText(tierLabel: String, context: Context? = null): String =
        if (isChinese(context)) "实时空间字幕运行中 · $tierLabel" else "Live spatial captions active · $tierLabel"

    // ---- AudioRecord Capture ----

    fun micContextUnavailable(): String =
        if (isChinese()) "缺少应用上下文，无法启动麦克风采集" else "Application context unavailable for AudioRecord"

    fun micPermissionRequired(): String =
        if (isChinese()) "需要麦克风权限以开启真实人声识别" else "Microphone permission required to capture real speech"

    fun micPermissionRevoked(): String =
        if (isChinese()) "麦克风权限已被系统收回，请重新授权" else "Microphone permission revoked"

    fun micConfigRejected(channels: Int, code: Int): String =
        if (isChinese()) "麦克风不支持 16kHz PCM16 配置（声道=$channels，错误码=$code）"
        else "AudioRecord rejected 16kHz PCM16 config (channels=$channels, code=$code)"

    fun micInitFailed(preferredWire: String): String =
        if (isChinese()) "无法初始化麦克风（已尝试 $preferredWire / 环境麦 / 标准麦）"
        else "Failed to initialize AudioRecord with $preferredWire/camcorder/mic"

    fun systemMicMuted(): String =
        if (isChinese()) "系统已将麦克风静音，请检查麦克风隐私开关及正在使用麦克风的应用。"
        else "The system muted this microphone. Check microphone access and other recording apps."

    fun micStartFailed(): String =
        if (isChinese()) "麦克风未能进入录音状态，请检查是否被其他应用占用"
        else "AudioRecord failed to enter recording state"

    fun micReadError(code: Int): String =
        if (isChinese()) "麦克风音频读取中断（错误码=$code）" else "AudioRecord read error code=$code"

    fun micUnexpectedReadFailure(): String =
        if (isChinese()) "麦克风采集意外中断，请重试" else "Unexpected microphone read failure"

    // ---- On-Device sherpa-onnx Pipeline ----

    fun offlineModelsMissing(dirPath: String, missingList: String): String =
        if (isChinese()) "端侧离线模型缺失（$dirPath）：$missingList"
        else "Offline models missing in $dirPath: $missingList"

    fun offlineModelsMissingBanner(): String =
        if (isChinese()) "端侧离线模型未安装 — 请运行 scripts/push-offline-models.sh 或切换 Mac 算力"
        else "Offline models missing — run scripts/push-offline-models.sh or switch to Mac LAN"

    fun onDeviceArm64Ready(summary: String): String =
        if (isChinese()) "端侧 ARM64 离线引擎就绪：$summary" else "On-Device ARM64 ready: $summary"

    fun sherpaLoadFailed(detail: String): String =
        if (isChinese()) "端侧 sherpa-onnx v2.0.3 模型加载失败：$detail"
        else "Failed to load sherpa-onnx v2.0.3 models: $detail"

    fun vadNotReadyForEnroll(): String =
        if (isChinese()) "端侧 VAD 引擎未就绪，请先推送离线模型。"
        else "On-device VAD engine is not ready. Push offline models first."

    fun campplusModelMissing(filename: String): String =
        if (isChinese()) "缺少 CAM++ 声纹模型（$filename），请先推送离线模型。"
        else "CAM++ speaker model missing ($filename)."

    fun enrollExtractionFailed(): String =
        if (isChinese()) "未能从人声中提取 192 维 CAM++ 声纹，请靠近麦克风清晰朗读后重试。"
        else "Could not extract 192-dim CAM++ voiceprint from microphone speech; please speak closer and retry."

    fun senseVoiceSecondPassWarning(detail: String?): String =
        if (isChinese()) "SenseVoice 二阶段精修提示：${detail ?: "已回退流式结果"}"
        else "SenseVoice 2nd-pass warning: ${detail ?: "using streaming text"}"

    // ---- Network / Multi-Tier / Failover ----

    fun daemonConnectionFailed(detail: String?): String =
        if (isChinese()) {
            if (detail.isNullOrBlank()) "Mac 引擎连接失败" else "Mac 引擎连接失败（$detail）"
        } else {
            detail?.takeIf { it.isNotBlank() } ?: "Connection failed"
        }

    fun cloudConnectionFailed(detail: String?): String =
        if (isChinese()) {
            if (detail.isNullOrBlank()) "云端实时语音连接失败" else "云端实时语音连接失败（$detail）"
        } else {
            detail?.takeIf { it.isNotBlank() } ?: "Cloud realtime connection failed"
        }

    fun daemonUnreachable(): String =
        if (isChinese()) "Mac 引擎暂不可达" else "Daemon unreachable"

    fun cloudRealtimeClosed(): String =
        if (isChinese()) "云端实时通道已断开" else "Cloud realtime closed"

    fun phoneCompanionBindFailed(port: Int, detail: String?): String =
        if (isChinese()) "无法监听手机伴侣麦端口 :$port（${detail ?: "端口被占用"}）"
        else "Failed to bind Phone Companion WS port $port: ${detail ?: "port busy"}"

    fun phoneCompanionReady(endpoint: String): String =
        if (isChinese()) "手机伴侣麦已就绪：$endpoint" else "Phone Companion ready on $endpoint"

    fun phoneCompanionConnected(peer: String): String =
        if (isChinese()) "手机伴侣麦已连接（$peer）" else "Phone Companion mic connected ($peer)"

    fun phoneCompanionDisconnected(): String =
        if (isChinese()) "手机伴侣麦已断开" else "Phone Companion mic disconnected"

    fun selectedMdnsDaemon(name: String, url: String): String =
        if (isChinese()) "已选择局域网 Mac 引擎：$name（$url）" else "Selected Mac LAN daemon: $name ($url)"

    fun pairedWithDaemon(): String =
        if (isChinese()) "已通过 Bearer 令牌完成 Mac 引擎配对" else "Paired with Mac daemon via Bearer token"

    fun pairingRejected(): String =
        if (isChinese()) "配对码无效或 Mac 引擎不可达" else "Pairing code rejected or daemon unreachable"

    fun connectedToDaemon(version: String, providerLabel: String): String =
        if (isChinese()) "已连接 holovoice-daemon v$version（$providerLabel）"
        else "Connected to holovoice-daemon v$version ($providerLabel)"

    fun directCloudConnected(providerLabel: String): String =
        if (isChinese()) "云端实时语音直连成功（$providerLabel）"
        else "Direct Cloud Realtime connected ($providerLabel)"

    fun failoverToOnDevice(reason: String): String =
        if (isChinese()) "$reason — 已无缝切回离线端侧（1 秒人声缓冲已回放）"
        else "$reason — seamlessly failed over to On-Device Offline (1s PCM replayed)"

    fun reconnectingNeedOfflineModels(reason: String): String =
        if (isChinese()) "$reason — 推送端侧离线模型即可在断网时零丢字兜底"
        else "$reason — push offline models for zero-network failover"

    // ---- Translator Status ----

    fun translatorChecking(): String =
        if (isChinese()) "正在检测实时翻译后端…" else "Checking local translator…"

    fun translatorDisabled(): String =
        if (isChinese()) "双语翻译已关闭" else "Translation disabled"

    fun invalidTranslationEndpoint(): String =
        if (isChinese()) "请输入 HTTP 或 HTTPS 翻译服务地址。" else "Enter an HTTP or HTTPS translation endpoint."

    fun translatorApiKeyRequired(backend: TranslationBackend): String =
        if (isChinese()) "请为 ${backend.labelZh} 填写 API Key" else "API key required for ${backend.labelEn}"

    fun translatorLocalOnline(model: String, baseUrl: String): String =
        if (isChinese()) "本地实时翻译在线（$model @ $baseUrl）" else "Local translator online ($model @ $baseUrl)"

    fun translatorOfflineAirplaneHint(baseUrl: String): String =
        if (isChinese()) "离线飞行模式：在 $baseUrl 启动本地 HY-MT1.5-1.8B / Ollama 即可开启端侧翻译"
        else "Offline airplane mode: start local HY-MT1.5-1.8B/Ollama at $baseUrl for offline translation"

    fun translatorCloudConfigured(backend: TranslationBackend, model: String): String =
        if (isChinese()) "${backend.labelZh}已配置（$model）" else "${backend.labelEn} configured ($model)"

    fun translatorDaemonActive(provider: String): String =
        if (isChinese()) "已启用 Mac 引擎实时翻译（$provider）" else "Daemon translator active ($provider)"

    // ---- State Banners & Modals ----

    fun pinnedSpeakerBanner(name: String, azimuthDeg: Int, distanceText: String): String =
        if (isChinese()) "已将「$name」钉选在 ${azimuthDeg}°（${distanceText}m）"
        else "Pinned $name at ${azimuthDeg}° (${distanceText}m)"

    fun rememberedSpeakerBanner(name: String): String =
        if (isChinese()) "已记住此人声音：$name" else "Remembered voice as $name"

    fun speakersMergedBanner(sourceName: String, targetName: String): String =
        if (isChinese()) "已将「$sourceName」合并到「$targetName」"
        else "Merged \"$sourceName\" into \"$targetName\""

    fun voiceEnrolledBanner(dim: Int, percent: Int): String =
        if (isChinese()) "我的声纹已录入（CAM++ ${dim}维 · ${percent}%）"
        else "My Voice enrolled (CAM++ ${dim}d · ${percent}%)"

    fun voiceClearedBanner(): String =
        if (isChinese()) "已清除本人声纹" else "Self voiceprint cleared"

    fun invalidDaemonUrlError(): String =
        if (isChinese()) "请输入有效的 http(s) 或 ws(s) 引擎地址"
        else "Enter a valid http(s) or ws(s) daemon URL"

    fun computeTierSwitchedBanner(tier: ComputeTier, providerName: String): String =
        if (isChinese()) "已切换算力层级：${tier.labelZh}（$providerName）"
        else "Compute tier switched to $providerName"

    fun savedExportBanner(formatLabel: String, fileName: String): String =
        if (isChinese()) "已保存 $formatLabel 纪要（$fileName）" else "Saved $formatLabel export ($fileName)"

    fun unconfirmedAtStop(text: String): String =
        if (isChinese()) "〔结束时未定稿〕$text" else "[Unconfirmed at stop] $text"

    fun enrollNeedsMicPermission(): String =
        if (isChinese()) "请先授予麦克风权限后再录入真实声纹。"
        else "Grant RECORD_AUDIO permission to enroll your real voice."

    fun enrollNeedsCamppOrDaemon(): String =
        if (isChinese()) "请先推送 3dspeaker CAM++ 离线模型（scripts/push-offline-models.sh）或连接 Mac 引擎。"
        else "Push 3dspeaker CAM++ offline model (scripts/push-offline-models.sh) or connect Mac daemon to enroll your voice."

    fun enrollDaemonRejected(): String =
        if (isChinese()) "Mac 引擎拒绝了本次声纹录入，请清晰朗读后重试。"
        else "Mac daemon rejected voiceprint enrollment; speak clearly and retry."
}
