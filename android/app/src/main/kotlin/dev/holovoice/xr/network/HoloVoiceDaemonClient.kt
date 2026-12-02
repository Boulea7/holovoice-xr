package dev.holovoice.xr.network

import android.content.Context
import android.util.Base64
import dev.holovoice.xr.model.ProviderConfig
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.protocol.HoloVoiceProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

/**
 * OkHttp WebSocket (`WS /ws/captions`) and REST (`/api/v1/...`) client for `holovoice-daemon` (:9488).
 * Never hardcodes API keys, private IPs, or secrets — reads only user-supplied daemon URL / pairing token.
 */
class HoloVoiceDaemonClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build(),
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    @Volatile
    private var activeSocket: WebSocket? = null

    fun connectWebSocket(
        config: ProviderConfig,
        onConnected: () -> Unit,
        onEvent: (HoloVoiceProtocol.ServerEvent) -> Unit,
        onDisconnected: (String?) -> Unit,
    ) {
        disconnectWebSocket()
        val wsUrl = toWebSocketUrl(config.daemonUrl, "/ws/captions")
        val builder = Request.Builder().url(wsUrl)
        if (config.pairingToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${config.pairingToken.trim()}")
        }
        activeSocket = httpClient.newWebSocket(
            builder.build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    onConnected()
                    webSocket.send(
                        HoloVoiceProtocol.encodeProviderSelect(
                            provider = config.provider,
                            targetLang = config.targetLang,
                            bilingual = config.bilingualEnabled,
                        ),
                    )
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    HoloVoiceProtocol.parseServerEvent(text)?.let(onEvent)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onDisconnected(t.message ?: "Connection failed")
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onDisconnected(reason.ifBlank { null })
                }
            },
        )
    }

    fun sendPcmBinary(pcm16Bytes: ByteArray): Boolean {
        val ws = activeSocket ?: return false
        return ws.send(pcm16Bytes.toByteString(0, pcm16Bytes.size))
    }

    fun sendSpeakerAnchor(speakerId: String, anchor: SpatialAnchor3D): Boolean {
        val ws = activeSocket ?: return false
        return ws.send(HoloVoiceProtocol.encodeSpeakerAnchor(speakerId, anchor))
    }

    fun sendSpeakerRename(speakerId: String, newName: String): Boolean {
        val ws = activeSocket ?: return false
        return ws.send(HoloVoiceProtocol.encodeSpeakerRename(speakerId, newName))
    }

    fun sendProviderSelect(provider: ProviderKind, targetLang: String, bilingual: Boolean): Boolean {
        val ws = activeSocket ?: return false
        return ws.send(HoloVoiceProtocol.encodeProviderSelect(provider, targetLang, bilingual))
    }

    fun disconnectWebSocket() {
        runCatching { activeSocket?.close(1000, "Client closed") }
        activeSocket = null
    }

    suspend fun fetchHealth(config: ProviderConfig): HoloVoiceProtocol.DaemonHealth? =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = toHttpUrl(config.daemonUrl, "/api/v1/health")
                val req = Request.Builder().url(url).applyAuth(config).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    HoloVoiceProtocol.parseHealth(body)
                }
            }.getOrNull()
        }

    suspend fun patchConfig(config: ProviderConfig): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val url = toHttpUrl(config.daemonUrl, "/api/v1/config")
            val body = HoloVoiceProtocol.encodeConfigPatch(
                provider = config.provider,
                targetLang = config.targetLang,
                bilingual = config.bilingualEnabled,
            ).toRequestBody(jsonMediaType)
            val req = Request.Builder().url(url).applyAuth(config).patch(body).build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun enrollVoiceprint(
        config: ProviderConfig,
        speakerId: String,
        name: String,
        durationMs: Long,
        pcmBytes: ByteArray?,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val url = toHttpUrl(config.daemonUrl, "/api/v1/speakers/enroll")
            val pcmB64 = pcmBytes?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
            val payload = HoloVoiceProtocol.encodeEnrollRequest(
                speakerId = speakerId,
                name = name,
                durationMs = durationMs,
                pcmBase64 = pcmB64,
            ).toRequestBody(jsonMediaType)
            val req = Request.Builder().url(url).applyAuth(config).post(payload).build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun patchSpeakerName(config: ProviderConfig, speakerId: String, name: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = toHttpUrl(config.daemonUrl, "/api/v1/speakers/$speakerId")
                val payload = """{"name":"${name.replace("\"", "\\\"")}"}""".toRequestBody(jsonMediaType)
                val req = Request.Builder().url(url).applyAuth(config).patch(payload).build()
                httpClient.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }

    suspend fun postSpeakerAnchor(
        config: ProviderConfig,
        speakerId: String,
        anchor: SpatialAnchor3D,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val url = toHttpUrl(config.daemonUrl, "/api/v1/speakers/$speakerId/anchor")
            val payload = HoloVoiceProtocol.encodeSpeakerAnchor(speakerId, anchor).toRequestBody(jsonMediaType)
            val req = Request.Builder().url(url).applyAuth(config).post(payload).build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private fun Request.Builder.applyAuth(config: ProviderConfig): Request.Builder {
        if (config.pairingToken.isNotBlank()) {
            header("Authorization", "Bearer ${config.pairingToken.trim()}")
        }
        return this
    }

    companion object {
        fun toHttpUrl(baseUrl: String, path: String): String {
            val cleaned = baseUrl.trim().trimEnd('/')
            val httpBase = when {
                cleaned.startsWith("wss://") -> "https://" + cleaned.removePrefix("wss://")
                cleaned.startsWith("ws://") -> "http://" + cleaned.removePrefix("ws://")
                cleaned.startsWith("http://") || cleaned.startsWith("https://") -> cleaned
                else -> "http://$cleaned"
            }
            return "$httpBase$path"
        }

        fun toWebSocketUrl(baseUrl: String, path: String): String {
            val cleaned = baseUrl.trim().trimEnd('/')
            val wsBase = when {
                cleaned.startsWith("https://") -> "wss://" + cleaned.removePrefix("https://")
                cleaned.startsWith("http://") -> "ws://" + cleaned.removePrefix("http://")
                cleaned.startsWith("ws://") || cleaned.startsWith("wss://") -> cleaned
                else -> "ws://$cleaned"
            }
            return if (wsBase.endsWith(path)) wsBase else "$wsBase$path"
        }
    }
}

/**
 * Private app-scoped SharedPreferences store for non-secret user config & local pairing token.
 */
object HoloVoiceConfigStore {
    private const val PREFS_NAME = "holovoice_xr_user_config"
    private const val KEY_DAEMON_URL = "daemon_url"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_TARGET_LANG = "target_lang"
    private const val KEY_BILINGUAL = "bilingual"
    private const val KEY_STEREO_SPLIT = "stereo_split"
    private const val KEY_PAIRING_TOKEN = "pairing_token"

    fun load(context: Context): ProviderConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ProviderConfig(
            daemonUrl = prefs.getString(KEY_DAEMON_URL, "http://127.0.0.1:9488") ?: "http://127.0.0.1:9488",
            provider = ProviderKind.fromWire(prefs.getString(KEY_PROVIDER, ProviderKind.DEMO.wireId)),
            targetLang = prefs.getString(KEY_TARGET_LANG, "zh") ?: "zh",
            bilingualEnabled = prefs.getBoolean(KEY_BILINGUAL, true),
            dualChannelStereoSplit = prefs.getBoolean(KEY_STEREO_SPLIT, false),
            pairingToken = prefs.getString(KEY_PAIRING_TOKEN, "") ?: "",
        )
    }

    fun save(context: Context, config: ProviderConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DAEMON_URL, config.daemonUrl)
            .putString(KEY_PROVIDER, config.provider.wireId)
            .putString(KEY_TARGET_LANG, config.targetLang)
            .putBoolean(KEY_BILINGUAL, config.bilingualEnabled)
            .putBoolean(KEY_STEREO_SPLIT, config.dualChannelStereoSplit)
            .putString(KEY_PAIRING_TOKEN, config.pairingToken)
            .apply()
    }
}
