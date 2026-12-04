package dev.holovoice.xr.network

import android.util.Base64
import dev.holovoice.xr.audio.PcmAudioStreamer
import dev.holovoice.xr.model.RuntimeStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Tier 3 Phone Companion Mic Receiver (standalone LAN RFC 6455 WebSocket server on Space Pro `:9490`).
 *
 * Accepts incoming WebSocket connections from an interlocutor's phone companion app/browser
 * (`ws://<spacepro-ip>:9490/ws/companion`) carrying raw binary 16kHz PCM16 LE frames OR JSON
 * `{"type":"audio.chunk","pcm_b64":"...","source_role":"interlocutor_mic","speaker_name":"..."}`
 * so Space Pro can transcribe & translate interlocutor speech directly on-device with zero Mac required.
 */
class PhoneCompanionReceiver(
    private val listenPort: Int = DEFAULT_PORT,
) {
    data class CompanionAudioPacket(
        val pcm16Bytes: ByteArray,
        val samples: ShortArray,
        val floatSamples: FloatArray,
        val rms: Float,
        val sourceRole: String = "interlocutor_mic",
        val speakerId: String? = null,
        val speakerName: String? = null,
        val timestampMs: Long = System.currentTimeMillis(),
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    val endpointUrl: String
        get() = "ws://${resolveLanIpv4() ?: "127.0.0.1"}:$listenPort/ws/companion"

    fun start(
        scope: CoroutineScope,
        onClientConnected: (String) -> Unit,
        onAudio: (CompanionAudioPacket) -> Unit,
        onClientDisconnected: () -> Unit,
        onError: (String) -> Unit = {},
    ) {
        stop()
        acceptJob = scope.launch(Dispatchers.IO) {
            val server = try {
                ServerSocket(listenPort).apply { reuseAddress = true }
            } catch (t: Throwable) {
                onError(RuntimeStrings.phoneCompanionBindFailed(listenPort, t.message))
                return@launch
            }
            serverSocket = server
            val phones = PhoneConnectionPresence(onClientConnected, onClientDisconnected)
            val clients = ConcurrentHashMap.newKeySet<Socket>()
            try {
                while (isActive && !server.isClosed) {
                    val client = try {
                        server.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    clients.add(client)
                    launch(Dispatchers.IO) {
                        try {
                            handleClient(
                                socket = client,
                                onConnected = { peer -> phones.join(client, peer) },
                                onAudio = onAudio,
                                onDisconnected = { phones.leave(client) },
                            )
                        } finally {
                            clients.remove(client)
                            runCatching { client.close() }
                        }
                    }
                }
            } finally {
                clients.forEach { client -> runCatching { client.close() } }
                runCatching { server.close() }
                if (serverSocket === server) serverSocket = null
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(
        socket: Socket,
        onConnected: (String) -> Unit,
        onAudio: (CompanionAudioPacket) -> Unit,
        onDisconnected: () -> Unit,
    ) {
        var handshakeOk = false
        try {
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            val headers = readHttpHeaders(input) ?: return
            val wsKey = headers["sec-websocket-key"] ?: return
            val accept = computeWebSocketAccept(wsKey)
            val response = buildString {
                append("HTTP/1.1 101 Switching Protocols\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Accept: ").append(accept).append("\r\n\r\n")
            }
            output.write(response.toByteArray(Charsets.US_ASCII))
            output.flush()
            handshakeOk = true

            val peer = socket.inetAddress?.hostAddress ?: "phone"
            onConnected(peer)

            val query = parseQueryParams(headers[":path"].orEmpty())
            val defaultRole = query["source_role"].orEmpty().ifBlank { "interlocutor_mic" }
            val defaultSpeakerId = query["speaker_id"]?.takeIf { it.isNotBlank() }
            val defaultSpeakerName = query["speaker_name"]?.takeIf { it.isNotBlank() }

            while (!socket.isClosed) {
                val frame = readWebSocketFrame(input) ?: break
                when (frame.opcode) {
                    OPCODE_CLOSE -> break
                    OPCODE_PING -> writeControlFrame(output, OPCODE_PONG, frame.payload)
                    OPCODE_BINARY -> {
                        if (frame.payload.size >= 2) {
                            emitPcm(
                                bytes = frame.payload,
                                sourceRole = defaultRole,
                                speakerId = defaultSpeakerId,
                                speakerName = defaultSpeakerName,
                                onAudio = onAudio,
                            )
                        }
                    }
                    OPCODE_TEXT -> {
                        val text = frame.payload.toString(Charsets.UTF_8)
                        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
                        val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
                        if (type == "audio.chunk") {
                            val b64 = (obj["pcm_b64"] as? JsonPrimitive)?.contentOrNull ?: continue
                            val decoded = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: continue
                            emitPcm(
                                bytes = decoded,
                                sourceRole = (obj["source_role"] as? JsonPrimitive)?.contentOrNull ?: defaultRole,
                                speakerId = (obj["speaker_id"] as? JsonPrimitive)?.contentOrNull ?: defaultSpeakerId,
                                speakerName = (obj["speaker_name"] as? JsonPrimitive)?.contentOrNull ?: defaultSpeakerName,
                                onAudio = onAudio,
                            )
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Peer disconnected cleanly or timed out
        } finally {
            runCatching { socket.close() }
            if (handshakeOk) onDisconnected()
        }
    }

    private fun emitPcm(
        bytes: ByteArray,
        sourceRole: String,
        speakerId: String?,
        speakerName: String?,
        onAudio: (CompanionAudioPacket) -> Unit,
    ) {
        val shorts = PcmAudioStreamer.littleEndianBytesToShorts(bytes)
        if (shorts.isEmpty()) return
        val rms = PcmAudioStreamer.computeRms(shorts, stereoSplit = false).first
        onAudio(
            CompanionAudioPacket(
                pcm16Bytes = bytes,
                samples = shorts,
                floatSamples = PcmAudioStreamer.shortsToFloatSamples(shorts),
                rms = rms,
                sourceRole = sourceRole,
                speakerId = speakerId,
                speakerName = speakerName,
            ),
        )
    }

    private data class WsFrame(val opcode: Int, val payload: ByteArray)

    private fun readHttpHeaders(input: InputStream): Map<String, String>? {
        val buf = ByteArrayOutputStream()
        var matched = 0
        while (buf.size() < 8192) {
            val b = input.read()
            if (b == -1) return null
            buf.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        val lines = buf.toString("ISO-8859-1").split("\r\n")
        if (lines.isEmpty()) return null
        val map = HashMap<String, String>()
        val firstParts = lines[0].split(" ")
        if (firstParts.size >= 2) map[":path"] = firstParts[1]
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                map[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
            }
        }
        return map
    }

    private fun readWebSocketFrame(input: InputStream): WsFrame? {
        val b0 = input.read()
        if (b0 == -1) return null
        val b1 = input.read()
        if (b1 == -1) return null
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        var length = (b1 and 0x7F).toLong()
        if (length == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi == -1 || lo == -1) return null
            length = ((hi shl 8) or lo).toLong()
        } else if (length == 127L) {
            length = 0L
            for (i in 0 until 8) {
                val next = input.read()
                if (next == -1) return null
                length = (length shl 8) or (next.toLong() and 0xFFL)
            }
        }
        if (length < 0L || length > MAX_FRAME_BYTES) return null
        val maskKey = if (masked) readExact(input, 4) else null
        val payload = readExact(input, length.toInt())
        if (maskKey != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
            }
        }
        return WsFrame(opcode, payload)
    }

    private fun writeControlFrame(output: BufferedOutputStream, opcode: Int, payload: ByteArray) {
        val len = payload.size.coerceAtMost(125)
        output.write(0x80 or (opcode and 0x0F))
        output.write(len)
        if (len > 0) output.write(payload, 0, len)
        output.flush()
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(out, offset, count - offset)
            if (n <= 0) throw EOFException("Unexpected EOF in WebSocket frame")
            offset += n
        }
        return out
    }

    companion object {
        const val DEFAULT_PORT = 9490
        private const val OPCODE_TEXT = 0x1
        private const val OPCODE_BINARY = 0x2
        private const val OPCODE_CLOSE = 0x8
        private const val OPCODE_PING = 0x9
        private const val OPCODE_PONG = 0xA
        private const val MAX_FRAME_BYTES = 1_048_576L
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        fun computeWebSocketAccept(secWebSocketKey: String): String {
            val sha1 = MessageDigest.getInstance("SHA-1")
                .digest((secWebSocketKey.trim() + WS_GUID).toByteArray(Charsets.US_ASCII))
            return java.util.Base64.getEncoder().encodeToString(sha1)
        }

        fun parseQueryParams(path: String): Map<String, String> {
            val qIdx = path.indexOf('?')
            if (qIdx < 0 || qIdx + 1 >= path.length) return emptyMap()
            return path.substring(qIdx + 1).split('&').mapNotNull { pair ->
                val eq = pair.indexOf('=')
                if (eq <= 0) null
                else pair.substring(0, eq) to pair.substring(eq + 1)
            }.toMap()
        }

        fun resolveLanIpv4(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?.hostAddress
        }.getOrNull()
    }
}

/** A reconnect can finish its handshake before the old socket reports its close. */
internal class PhoneConnectionPresence(
    private val onFirst: (String) -> Unit,
    private val onLast: () -> Unit,
) {
    private val connected = mutableSetOf<Socket>()

    @Synchronized
    fun join(client: Socket, peer: String) {
        if (connected.add(client) && connected.size == 1) onFirst(peer)
    }

    @Synchronized
    fun leave(client: Socket) {
        if (connected.remove(client) && connected.isEmpty()) onLast()
    }
}
