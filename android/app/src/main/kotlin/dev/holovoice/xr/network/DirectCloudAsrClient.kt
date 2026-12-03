package dev.holovoice.xr.network

import android.util.Base64
import dev.holovoice.xr.audio.PcmAudioStreamer
import dev.holovoice.xr.model.CaptionSegment
import dev.holovoice.xr.model.ComputeTier
import dev.holovoice.xr.model.ProviderConfig
import dev.holovoice.xr.model.ProviderKind
import dev.holovoice.xr.model.RuntimeStrings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Tier 4 Direct Cloud Realtime ASR client (when user enters a Cloud API key directly on Space Pro
 * instead of routing through the Mac daemon):
 * - OpenAI Realtime GA (`wss://api.openai.com/v1/realtime?intent=transcription`, 16kHz -> 24kHz PCM16)
 * - Deepgram Nova-3 (`wss://api.deepgram.com/v1/listen`, raw 16kHz PCM16 binary + interim/final + diarize)
 * - ByteDance Volcengine Doubao SAUC v3 (`wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async`, 4-byte BE framing)
 */
class DirectCloudAsrClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    @Volatile
    private var activeSocket: WebSocket? = null
    @Volatile
    private var activeKind: ProviderKind? = null

    private val seqCounter = AtomicInteger(1)
    private val utteranceCounter = AtomicLong(0L)
    private val openAiPartialBuilder = StringBuilder()

    fun connect(
        config: ProviderConfig,
        onConnected: () -> Unit,
        onCaption: (CaptionSegment) -> Unit,
        onDisconnected: (String?) -> Unit,
    ): Boolean {
        disconnect()
        val apiKey = config.cloudApiKey.trim()
        if (apiKey.isEmpty()) return false

        activeKind = config.provider
        seqCounter.set(1)
        openAiPartialBuilder.clear()

        val request = when (config.provider) {
            ProviderKind.OPENAI_REALTIME -> {
                val url = normalizeOpenAiRealtimeUrl(config.openaiBaseUrl)
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $apiKey")
                    .build()
            }

            ProviderKind.DEEPGRAM_NOVA3 -> {
                val base = config.deepgramEndpoint.trim().ifEmpty { "wss://api.deepgram.com/v1/listen" }
                val sep = if (base.contains("?")) "&" else "?"
                val url = "${base}${sep}model=nova-3&encoding=linear16&sample_rate=16000&channels=1&punctuate=true&interim_results=true&diarize=true&language=multi"
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Token $apiKey")
                    .build()
            }

            ProviderKind.DOUBAO_REALTIME -> {
                val url = config.doubaoEndpoint.trim().ifEmpty { "wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async" }
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("X-Api-Resource-Id", "volc.seedasr.sauc.duration")
                    .header("X-Api-Connect-Id", UUID.randomUUID().toString())
                    .header("X-Api-Request-Id", UUID.randomUUID().toString())
                if (config.cloudAppKey.isNotBlank()) {
                    reqBuilder.header("X-Api-App-Key", config.cloudAppKey.trim())
                    reqBuilder.header("X-Api-Access-Key", apiKey)
                } else {
                    reqBuilder.header("X-Api-Key", apiKey)
                }
                reqBuilder.build()
            }

            else -> return false
        }

        activeSocket = httpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    when (config.provider) {
                        ProviderKind.OPENAI_REALTIME -> sendOpenAiSessionUpdate(webSocket, config)
                        ProviderKind.DOUBAO_REALTIME -> sendDoubaoFullClientRequest(webSocket)
                        else -> Unit
                    }
                    onConnected()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    when (config.provider) {
                        ProviderKind.OPENAI_REALTIME -> handleOpenAiText(text, config, onCaption)
                        ProviderKind.DEEPGRAM_NOVA3 -> handleDeepgramText(text, config, onCaption)
                        else -> Unit
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (config.provider == ProviderKind.DOUBAO_REALTIME) {
                        handleDoubaoBinary(bytes.toByteArray(), config, onCaption)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    onDisconnected(RuntimeStrings.cloudConnectionFailed(t.message))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    onDisconnected(reason.ifBlank { null })
                }
            },
        )
        return true
    }

    fun sendPcm16kMono(pcm16kBytes: ByteArray): Boolean {
        val ws = activeSocket ?: return false
        return when (activeKind) {
            ProviderKind.OPENAI_REALTIME -> {
                val resampled24k = resample16kTo24kPcm16(pcm16kBytes)
                val b64 = Base64.encodeToString(resampled24k, Base64.NO_WRAP)
                val frame = buildJsonObject {
                    put("type", "input_audio_buffer.append")
                    put("audio", b64)
                }.toString()
                ws.send(frame)
            }

            ProviderKind.DEEPGRAM_NOVA3 -> ws.send(pcm16kBytes.toByteString(0, pcm16kBytes.size))

            ProviderKind.DOUBAO_REALTIME -> {
                val seq = seqCounter.incrementAndGet()
                val packet = encodeDoubaoPacket(
                    msgType = 0x2,
                    flags = 0x1,
                    serialization = 0x0,
                    gzip = true,
                    seq = seq,
                    payload = pcm16kBytes,
                )
                ws.send(packet.toByteString(0, packet.size))
            }

            else -> false
        }
    }

    fun disconnect() {
        runCatching { activeSocket?.close(1000, "Client closed") }
        activeSocket = null
        activeKind = null
    }

    private fun sendOpenAiSessionUpdate(ws: WebSocket, config: ProviderConfig) {
        val model = config.openaiModel.ifBlank { "gpt-4o-transcribe" }
        val payload = buildJsonObject {
            put("type", "session.update")
            put(
                "session",
                buildJsonObject {
                    put("type", "transcription")
                    put(
                        "audio",
                        buildJsonObject {
                            put(
                                "input",
                                buildJsonObject {
                                    put("format", buildJsonObject { put("type", "audio/pcm"); put("rate", 24000) })
                                    put("transcription", buildJsonObject { put("model", model) })
                                    put("turn_detection", buildJsonObject { put("type", "semantic_vad") })
                                },
                            )
                        },
                    )
                },
            )
        }.toString()
        ws.send(payload)
    }

    private fun handleOpenAiText(raw: String, config: ProviderConfig, onCaption: (CaptionSegment) -> Unit) {
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: return
        val now = System.currentTimeMillis()
        when (type) {
            "conversation.item.input_audio_transcription.delta" -> {
                val delta = (obj["delta"] as? JsonPrimitive)?.contentOrNull ?: return
                openAiPartialBuilder.append(delta)
                val itemId = (obj["item_id"] as? JsonPrimitive)?.contentOrNull ?: "oai-${utteranceCounter.get()}"
                val text = openAiPartialBuilder.toString().trim()
                if (text.isNotEmpty()) {
                    onCaption(
                        CaptionSegment(
                            id = "$itemId-p",
                            utteranceId = itemId,
                            speakerId = "speaker-1",
                            speakerName = "Speaker 1",
                            isSelf = false,
                            text = text,
                            lang = detectSimpleLang(text),
                            targetLang = config.targetLang,
                            isFinal = false,
                            confidence = 0.90f,
                            startMs = now,
                            endMs = now,
                            computeTier = ComputeTier.CLOUD_REALTIME,
                        ),
                    )
                }
            }

            "conversation.item.input_audio_transcription.completed" -> {
                val transcript = (obj["transcript"] as? JsonPrimitive)?.contentOrNull?.trim()
                    ?: openAiPartialBuilder.toString().trim()
                openAiPartialBuilder.clear()
                if (transcript.isEmpty()) return
                val itemId = (obj["item_id"] as? JsonPrimitive)?.contentOrNull
                    ?: "oai-${utteranceCounter.incrementAndGet()}"
                onCaption(
                    CaptionSegment(
                        id = itemId,
                        utteranceId = itemId,
                        speakerId = "speaker-1",
                        speakerName = "Speaker 1",
                        isSelf = false,
                        text = transcript,
                        lang = detectSimpleLang(transcript),
                        targetLang = config.targetLang,
                        isFinal = true,
                        confidence = 0.96f,
                        startMs = now - 1500L,
                        endMs = now,
                        computeTier = ComputeTier.CLOUD_REALTIME,
                    ),
                )
            }
        }
    }

    private fun handleDeepgramText(raw: String, config: ProviderConfig, onCaption: (CaptionSegment) -> Unit) {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return
        val channel = root["channel"] as? JsonObject ?: return
        val alts = channel["alternatives"] as? JsonArray ?: return
        val best = alts.firstOrNull() as? JsonObject ?: return
        val transcript = (best["transcript"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (transcript.isEmpty()) return

        val isFinal = (root["is_final"] as? JsonPrimitive)?.booleanOrNull ?: false
        val conf = (best["confidence"] as? JsonPrimitive)?.floatOrNull ?: 0.92f
        val words = best["words"] as? JsonArray
        val speakerIdx = (words?.firstOrNull() as? JsonObject)?.get("speaker")?.let {
            (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        }
        val speakerNum = (speakerIdx ?: 0) + 1
        val now = System.currentTimeMillis()
        val uttId = if (isFinal) "dg-${utteranceCounter.incrementAndGet()}" else "dg-live-${utteranceCounter.get() + 1}"

        onCaption(
            CaptionSegment(
                id = if (isFinal) uttId else "$uttId-p",
                utteranceId = uttId,
                speakerId = "speaker-$speakerNum",
                speakerName = "Speaker $speakerNum",
                isSelf = false,
                text = transcript,
                lang = detectSimpleLang(transcript),
                targetLang = config.targetLang,
                isFinal = isFinal,
                confidence = conf,
                startMs = now - 1000L,
                endMs = now,
                computeTier = ComputeTier.CLOUD_REALTIME,
            ),
        )
    }

    private fun sendDoubaoFullClientRequest(ws: WebSocket) {
        val reqJson = buildJsonObject {
            put("user", buildJsonObject { put("uid", "holovoice-spacepro") })
            put(
                "audio",
                buildJsonObject {
                    put("format", "pcm")
                    put("rate", 16000)
                    put("bits", 16)
                    put("channel", 1)
                },
            )
            put(
                "request",
                buildJsonObject {
                    put("model_name", "bigmodel")
                    put("enable_itn", true)
                    put("enable_punc", true)
                    put("enable_nonstream", true)
                    put("show_utterances", true)
                },
            )
        }.toString()
        val packet = encodeDoubaoPacket(
            msgType = 0x1,
            flags = 0x1,
            serialization = 0x1,
            gzip = true,
            seq = 1,
            payload = reqJson.toByteArray(Charsets.UTF_8),
        )
        ws.send(packet.toByteString(0, packet.size))
    }

    private fun handleDoubaoBinary(raw: ByteArray, config: ProviderConfig, onCaption: (CaptionSegment) -> Unit) {
        if (raw.size < 8) return
        val headerSizeBytes = (raw[0].toInt() and 0x0F) * 4
        val msgType = (raw[1].toInt() ushr 4) and 0x0F
        val flags = raw[1].toInt() and 0x0F
        val compression = raw[2].toInt() and 0x0F
        if (msgType != 0x9) return

        var offset = headerSizeBytes
        if ((flags and 0x1) != 0) offset += 4 // sequence number
        if (offset + 4 > raw.size) return
        val payloadSize = ByteBuffer.wrap(raw, offset, 4).order(ByteOrder.BIG_ENDIAN).int
        offset += 4
        if (payloadSize <= 0 || offset + payloadSize > raw.size) return

        val bodyBytes = raw.copyOfRange(offset, offset + payloadSize)
        val decoded = if (compression == 0x1) gunzip(bodyBytes) else bodyBytes
        val root = runCatching { json.parseToJsonElement(decoded.toString(Charsets.UTF_8)).jsonObject }.getOrNull() ?: return
        val result = root["result"] as? JsonObject ?: return
        val utterances = result["utterances"] as? JsonArray
        val now = System.currentTimeMillis()

        if (!utterances.isNullOrEmpty()) {
            val latest = utterances.lastOrNull() as? JsonObject ?: return
            val text = (latest["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (text.isEmpty()) return
            val definite = (latest["definite"] as? JsonPrimitive)?.booleanOrNull ?: false
            val uttId = if (definite) "db-${utteranceCounter.incrementAndGet()}" else "db-live-${utteranceCounter.get() + 1}"
            onCaption(
                CaptionSegment(
                    id = if (definite) uttId else "$uttId-p",
                    utteranceId = uttId,
                    speakerId = "speaker-1",
                    speakerName = "Speaker 1",
                    isSelf = false,
                    text = text,
                    lang = detectSimpleLang(text),
                    targetLang = config.targetLang,
                    isFinal = definite,
                    confidence = 0.94f,
                    startMs = now - 1200L,
                    endMs = now,
                    computeTier = ComputeTier.CLOUD_REALTIME,
                ),
            )
        }
    }

    companion object {
        fun normalizeOpenAiRealtimeUrl(raw: String): String {
            val trimmed = raw.trim().ifEmpty { "wss://api.openai.com/v1/realtime?intent=transcription" }
            val base = trimmed.substringBefore('?')
            return "$base?intent=transcription"
        }

        fun resample16kTo24kPcm16(pcm16kBytes: ByteArray): ByteArray {
            val src = PcmAudioStreamer.littleEndianBytesToShorts(pcm16kBytes)
            if (src.isEmpty()) return ByteArray(0)
            val dstLen = (src.size * 3) / 2
            val dst = ShortArray(dstLen)
            for (i in 0 until dstLen) {
                val srcPos = (i * 2.0) / 3.0
                val idx0 = srcPos.toInt().coerceIn(0, src.lastIndex)
                val idx1 = (idx0 + 1).coerceIn(0, src.lastIndex)
                val frac = srcPos - idx0
                val interp = src[idx0] * (1.0 - frac) + src[idx1] * frac
                dst[i] = interp.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            return PcmAudioStreamer.shortsToLittleEndianBytes(dst)
        }

        fun encodeDoubaoPacket(
            msgType: Int,
            flags: Int,
            serialization: Int,
            gzip: Boolean,
            seq: Int,
            payload: ByteArray,
        ): ByteArray {
            val body = if (gzip) gzip(payload) else payload
            val out = ByteArrayOutputStream(12 + body.size)
            out.write(0x11) // version=1, header=1 word (4 bytes)
            out.write(((msgType and 0x0F) shl 4) or (flags and 0x0F))
            out.write(((serialization and 0x0F) shl 4) or (if (gzip) 0x1 else 0x0))
            out.write(0x00)
            if ((flags and 0x1) != 0) {
                out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(seq).array())
            }
            out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(body.size).array())
            out.write(body)
            return out.toByteArray()
        }

        private fun gzip(data: ByteArray): ByteArray {
            val bos = ByteArrayOutputStream()
            GZIPOutputStream(bos).use { it.write(data) }
            return bos.toByteArray()
        }

        private fun gunzip(data: ByteArray): ByteArray =
            GZIPInputStream(ByteArrayInputStream(data)).use { it.readBytes() }

        private fun detectSimpleLang(text: String): String {
            var cjk = 0
            var latin = 0
            for (c in text) {
                when {
                    c.code in 0x3040..0x30FF -> return "ja"
                    c.code in 0xAC00..0xD7AF -> return "ko"
                    c.code in 0x4E00..0x9FFF -> cjk++
                    c in 'A'..'Z' || c in 'a'..'z' -> latin++
                }
            }
            return if (cjk >= latin && cjk > 0) "zh" else "en"
        }
    }
}
