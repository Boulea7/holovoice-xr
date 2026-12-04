package dev.holovoice.xr.network

import android.content.Context
import android.util.Base64
import dev.holovoice.xr.model.AudioSourceMode
import dev.holovoice.xr.model.ProviderConfig
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.RuntimeStrings
import dev.holovoice.xr.model.SpatialAnchor3D
import dev.holovoice.xr.model.TranslationBackend
import dev.holovoice.xr.protocol.HoloVoiceProtocol
import dev.holovoice.xr.translate.ClausePrefixTranslator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * OkHttp WebSocket (`WS /ws/captions?channels=1|2&source_role=...`) and REST (`/api/v1/...`)
 * client for `holovoice-daemon` (:9488).
 *
 * Fixes `?channels=2` stereo split query propagation, Bearer pairing token auth,
 * Phone Companion `/ws/companion`, and unified 192-dim CAM++ enrollment sync.
 * Never hardcodes API keys, private IPs, or secrets.
 */
open class HoloVoiceDaemonClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        // Maps the NSC policy aliases (hv-lan-*-.local) used for private-IP LAN
        // daemons back to their real addresses; all other hosts use the system DNS.
        .dns(LanPolicyDns())
        .build(),
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    @Volatile
    private var activeSocket: WebSocket? = null

    /**
     * Applies the LAN cleartext policy-alias rewrite at the OkHttp boundary. The
     * stored/configured daemon URL keeps the real address (used for display, QR and
     * credential-origin keying); only the wire request host is aliased when the
     * network security config would otherwise reject a private IP literal.
     */
    private fun wireUrl(url: String): String = LanEndpoints.rewriteCleartextLanUrl(url)

    fun connectWebSocket(
        config: ProviderConfig,
        sourceRole: String = "wearer_mic",
        onConnected: () -> Unit,
        onEvent: (HoloVoiceProtocol.ServerEvent) -> Unit,
        onDisconnected: (String?) -> Unit,
    ) {
        disconnectWebSocket()
        val channels = if (config.dualChannelStereoSplit) 2 else 1
        val wsPath = if (config.provider == ProviderKind.PHONE_COMPANION) "/ws/companion" else "/ws/captions"
        val wsUrl = buildCaptionsWebSocketUrl(
            baseUrl = config.daemonUrl,
            path = wsPath,
            channels = channels,
            sourceRole = if (config.provider == ProviderKind.PHONE_COMPANION) "interlocutor_mic" else sourceRole,
            token = config.pairingToken,
        )
        val builder = Request.Builder().url(wireUrl(wsUrl))
        if (config.pairingToken.isNotBlank()) {
            builder.header("Authorization", "Bearer ${config.pairingToken.trim()}")
        }
        activeSocket = httpClient.newWebSocket(
            builder.build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(
                        HoloVoiceProtocol.encodeSessionHello(
                            sourceRole = if (config.provider == ProviderKind.PHONE_COMPANION) "interlocutor_mic" else sourceRole,
                            channels = channels,
                            sampleRateHz = 16000,
                        ),
                    )
                    if (config.provider != ProviderKind.ON_DEVICE_SHERPA && config.provider != ProviderKind.PHONE_COMPANION) {
                        webSocket.send(
                            HoloVoiceProtocol.encodeProviderSelect(
                                provider = config.provider,
                                targetLang = config.targetLang,
                                bilingual = config.bilingualEnabled,
                            ),
                        )
                    }
                    onConnected()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    HoloVoiceProtocol.parseServerEvent(text)?.let(onEvent)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onDisconnected(RuntimeStrings.daemonConnectionFailed(t.message))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onDisconnected(reason.ifBlank { null })
                }
            },
        )
    }

    fun sendPcmBinary(pcm16Bytes: ByteArray): Boolean {
        val ws = activeSocket ?: return false
        if (pcm16Bytes.isEmpty()) return false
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

    /**
     * Propagates a two-speaker merge to the daemon over the `speaker.merge` WS
     * control frame (contract A-T15). The daemon runs registry.Merge, records the
     * merge, reattributes segments and rebroadcasts `speaker.update`.
     */
    open fun sendSpeakerMerge(sourceId: String, targetId: String): Boolean {
        val ws = activeSocket ?: return false
        return ws.send(HoloVoiceProtocol.encodeSpeakerMerge(sourceId, targetId))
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
                val req = Request.Builder().url(wireUrl(url)).applyAuth(config).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    HoloVoiceProtocol.parseHealth(body)
                }
            }.getOrNull()
        }

    suspend fun claimPairingCode(daemonUrl: String, code: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = toHttpUrl(daemonUrl, "/api/v1/pair/claim")
                val payload = HoloVoiceProtocol.encodePairClaimRequest(code).toRequestBody(jsonMediaType)
                val req = Request.Builder().url(wireUrl(url)).post(payload).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    HoloVoiceProtocol.parsePairingClaimResponse(body)
                }
            }.getOrNull()
        }

    suspend fun requestPairingCode(config: ProviderConfig): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = toHttpUrl(config.daemonUrl, "/api/v1/pair/start")
                val req = Request.Builder()
                    .url(wireUrl(url))
                    .applyAuth(config)
                    .post("{}".toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string() ?: return@use null
                    Regex("\"code\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.getOrNull(1)
                }
            }.getOrNull()
        }

    suspend fun patchConfig(config: ProviderConfig): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val url = toHttpUrl(config.daemonUrl, "/api/v1/config")
            val daemonProvider = when (config.provider) {
                ProviderKind.ON_DEVICE_SHERPA, ProviderKind.PHONE_COMPANION -> ProviderKind.MAC_LAN_DAEMON
                else -> config.provider
            }
            val body = HoloVoiceProtocol.encodeConfigPatch(
                provider = daemonProvider,
                targetLang = config.targetLang,
                bilingual = config.bilingualEnabled,
                translationBackend = config.translationBackend,
                translationEndpoint = config.translationEndpoint,
                translationModel = config.translationModel,
            ).toRequestBody(jsonMediaType)
            val req = Request.Builder().url(wireUrl(url)).applyAuth(config).patch(body).build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun enrollVoiceprint(
        config: ProviderConfig,
        speakerId: String,
        name: String,
        durationMs: Long,
        pcmBytes: ByteArray?,
        embedding: List<Float> = emptyList(),
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val url = toHttpUrl(config.daemonUrl, "/api/v1/speakers/enroll")
            val pcmB64 = pcmBytes?.takeIf { it.isNotEmpty() }?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
            val payload = HoloVoiceProtocol.encodeEnrollRequest(
                speakerId = speakerId,
                name = name,
                durationMs = durationMs,
                pcmBase64 = pcmB64,
                embedding = embedding,
            ).toRequestBody(jsonMediaType)
            val req = Request.Builder().url(wireUrl(url)).applyAuth(config).post(payload).build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    suspend fun patchSpeakerName(config: ProviderConfig, speakerId: String, name: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = toHttpUrl(config.daemonUrl, "/api/v1/speakers/$speakerId")
                val payload = """{"name":"${name.replace("\"", "\\\"")}"}""".toRequestBody(jsonMediaType)
                val req = Request.Builder().url(wireUrl(url)).applyAuth(config).patch(payload).build()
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
            val req = Request.Builder().url(wireUrl(url)).applyAuth(config).post(payload).build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    /**
     * HTTP fallback for [sendSpeakerMerge] on Mac/LAN tiers where the control
     * socket may not carry the frame; mirrors `POST /api/v1/speakers/:id/merge`
     * with `{"target_id":"..."}` (contract A-T15).
     */
    suspend fun postSpeakerMerge(
        config: ProviderConfig,
        sourceId: String,
        targetId: String,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val url = toHttpUrl(config.daemonUrl, "/api/v1/speakers/$sourceId/merge")
            val escapedTarget = targetId.replace("\\", "\\\\").replace("\"", "\\\"")
            val payload = """{"target_id":"$escapedTarget"}""".toRequestBody(jsonMediaType)
            val req = Request.Builder().url(wireUrl(url)).applyAuth(config).post(payload).build()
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
        // Phone browsers can capture audio only in a secure context. Their own loopback
        // address and the headset's raw WebSocket receiver cannot serve this page.
        fun phoneBrowserPage(baseUrl: String): String? {
            val url = asHttpUrl(baseUrl) ?: return null
            if (!url.isHttps || !reachableByPhone(url) || url.query != null || url.fragment != null) return null
            return url.newBuilder().encodedPath(url.encodedPath.trimEnd('/') + "/companion").build().toString()
        }

        fun phoneReceiverAddress(endpoint: String?): String? {
            if (endpoint == null || !(endpoint.startsWith("ws://") || endpoint.startsWith("wss://"))) return null
            val url = asHttpUrl(endpoint) ?: return null
            return endpoint.takeIf { reachableByPhone(url) }
        }

        private fun reachableByPhone(url: HttpUrl): Boolean {
            val host = url.host.trimEnd('.')
            return host != "localhost" && !host.endsWith(".localhost") &&
                !host.startsWith("127.") && host !in setOf("0", "0.0.0.0", "::", "::1")
        }

        internal fun credentialOrigin(url: String): HttpUrl? = asHttpUrl(url)
            ?.newBuilder()?.encodedPath("/")?.query(null)?.fragment(null)?.build()

        fun sameCredentialOrigin(first: String, second: String): Boolean =
            credentialOrigin(first)?.let { it == credentialOrigin(second) } == true

        private fun asHttpUrl(url: String): HttpUrl? {
            val raw = url.trim()
            val http = when {
                raw.startsWith("ws://", ignoreCase = true) -> "http://" + raw.substringAfter("://")
                raw.startsWith("wss://", ignoreCase = true) -> "https://" + raw.substringAfter("://")
                else -> raw
            }
            return http.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
        }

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

        fun buildCaptionsWebSocketUrl(
            baseUrl: String,
            path: String = "/ws/captions",
            channels: Int = 1,
            sourceRole: String = "wearer_mic",
            token: String = "",
        ): String {
            val base = toWebSocketUrl(baseUrl, path)
            val params = mutableListOf<String>()
            params.add("channels=${channels.coerceIn(1, 2)}")
            if (sourceRole.isNotBlank()) {
                params.add("source_role=${URLEncoder.encode(sourceRole, "UTF-8")}")
            }
            if (token.isNotBlank()) {
                params.add("token=${URLEncoder.encode(token.trim(), "UTF-8")}")
            }
            val sep = if (base.contains("?")) "&" else "?"
            return "$base$sep${params.joinToString("&")}"
        }
    }
}

/**
 * Private app-scoped SharedPreferences store for user compute tier, audio source,
 * local pairing token, translator configuration, and optional direct cloud keys.
 */
object HoloVoiceConfigStore {
    private const val PREFS_NAME = "holovoice_xr_user_config_v2"
    private const val KEY_DAEMON_URL = "daemon_url"
    private const val KEY_PROVIDER = "provider"
    private const val KEY_AUTO_ROUTE = "auto_route_tier"
    private const val KEY_AUDIO_SOURCE = "audio_source_mode"
    private const val KEY_TARGET_LANG = "target_lang"
    private const val KEY_BILINGUAL = "bilingual"
    private const val KEY_STEREO_SPLIT = "stereo_split"
    private const val KEY_PAIRING_TOKEN = "pairing_token"
    private const val KEY_PHONE_COMPANION_URL = "phone_companion_url"
    private const val KEY_TRANSLATION_BACKEND = "translation_backend"
    private const val KEY_EXPLICIT_TRANSLATION_ENDPOINT = "translation_endpoint_explicit"
    private const val KEY_TRANSLATION_ENDPOINT = "translation_endpoint"
    private const val KEY_TRANSLATION_MODEL = "translation_model"
    private const val KEY_TRANSLATION_API_KEY = "translation_api_key"
    private const val KEY_CLOUD_API_KEY = "cloud_api_key"
    private const val KEY_CLOUD_APP_KEY = "cloud_app_key"

    fun load(context: Context): ProviderConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val config = ProviderConfig(
            daemonUrl = prefs.getString(KEY_DAEMON_URL, "http://127.0.0.1:9488") ?: "http://127.0.0.1:9488",
            provider = ProviderKind.fromWire(prefs.getString(KEY_PROVIDER, ProviderKind.ON_DEVICE_SHERPA.wireId)),
            autoRouteComputeTier = prefs.getBoolean(KEY_AUTO_ROUTE, true),
            audioSourceMode = AudioSourceMode.fromWire(prefs.getString(KEY_AUDIO_SOURCE, AudioSourceMode.UNPROCESSED.wireId)),
            targetLang = prefs.getString(KEY_TARGET_LANG, "en") ?: "en",
            bilingualEnabled = prefs.getBoolean(KEY_BILINGUAL, true),
            dualChannelStereoSplit = prefs.getBoolean(KEY_STEREO_SPLIT, false),
            pairingToken = prefs.getString(KEY_PAIRING_TOKEN, "") ?: "",
            phoneCompanionUrl = prefs.getString(KEY_PHONE_COMPANION_URL, "") ?: "",
            translationBackend = TranslationBackend.fromWire(
                prefs.getString(KEY_TRANSLATION_BACKEND, TranslationBackend.AUTO.wireId),
            ),
            translationEndpoint = prefs.getString(
                KEY_TRANSLATION_ENDPOINT,
                "http://127.0.0.1:8080/v1/chat/completions",
            ) ?: "http://127.0.0.1:8080/v1/chat/completions",
            translationModel = prefs.getString(KEY_TRANSLATION_MODEL, "HY-MT1.5-1.8B") ?: "HY-MT1.5-1.8B",
            translationApiKey = prefs.getString(KEY_TRANSLATION_API_KEY, "") ?: "",
            cloudApiKey = prefs.getString(KEY_CLOUD_API_KEY, "") ?: "",
            cloudAppKey = prefs.getString(KEY_CLOUD_APP_KEY, "") ?: "",
        )
        return if (prefs.getBoolean(KEY_EXPLICIT_TRANSLATION_ENDPOINT, false)) config else legacyCloudDestination(config)
    }

    // Previously these presets ignored unrelated URLs left behind by the old common form.
    // Preserve the origin that actually received an existing key when opening that configuration.
    internal fun legacyCloudDestination(config: ProviderConfig): ProviderConfig {
        val configured = config.translationEndpoint.trim()
        val (marker, fallback) = when (config.translationBackend) {
            TranslationBackend.OPENAI -> "openai" to ClausePrefixTranslator.DEFAULT_OPENAI_CHAT_URL
            TranslationBackend.DOUBAO -> "volces" to ClausePrefixTranslator.DEFAULT_DOUBAO_ARK_URL
            TranslationBackend.DEEPL -> "deepl" to if (config.translationApiKey.trim().endsWith(":fx")) {
                ClausePrefixTranslator.DEFAULT_DEEPL_FREE_URL
            } else ClausePrefixTranslator.DEFAULT_DEEPL_PRO_URL
            else -> return config
        }
        return if (configured.contains(marker, ignoreCase = true)) config else config.copy(translationEndpoint = fallback)
    }

    fun save(context: Context, config: ProviderConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DAEMON_URL, config.daemonUrl)
            .putString(KEY_PROVIDER, config.provider.wireId)
            .putBoolean(KEY_AUTO_ROUTE, config.autoRouteComputeTier)
            .putString(KEY_AUDIO_SOURCE, config.audioSourceMode.wireId)
            .putString(KEY_TARGET_LANG, config.targetLang)
            .putBoolean(KEY_BILINGUAL, config.bilingualEnabled)
            .putBoolean(KEY_STEREO_SPLIT, config.dualChannelStereoSplit)
            .putString(KEY_PAIRING_TOKEN, config.pairingToken)
            .putString(KEY_PHONE_COMPANION_URL, config.phoneCompanionUrl)
            .putString(KEY_TRANSLATION_BACKEND, config.translationBackend.wireId)
            .putBoolean(KEY_EXPLICIT_TRANSLATION_ENDPOINT, true)
            .putString(KEY_TRANSLATION_ENDPOINT, config.translationEndpoint)
            .putString(KEY_TRANSLATION_MODEL, config.translationModel)
            .putString(KEY_TRANSLATION_API_KEY, config.translationApiKey)
            .putString(KEY_CLOUD_API_KEY, config.cloudApiKey)
            .putString(KEY_CLOUD_APP_KEY, config.cloudAppKey)
            .apply()
    }
}
