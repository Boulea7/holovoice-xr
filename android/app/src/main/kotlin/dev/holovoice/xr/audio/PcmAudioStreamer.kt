package dev.holovoice.xr.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import dev.holovoice.xr.model.AudioSourceMode
import dev.holovoice.xr.model.RuntimeStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Real-microphone 16 kHz PCM16 LE streamer backed strictly by Android `AudioRecord`.
 *
 * Uses selectable `UNPROCESSED` / `CAMCORDER` / `MIC` capture so PICO headset far-field
 * beamforming (`VOICE_COMMUNICATION`) does NOT cancel interlocutors talking in front of the wearer.
 * Contains ZERO synthetic sine-wave / fake loopback fallbacks.
 */
class PcmAudioStreamer(
    private val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    private val chunkDurationMs: Int = DEFAULT_CHUNK_DURATION_MS,
) {
    enum class CaptureError {
        PERMISSION_REQUIRED,
        CONTEXT_MISSING,
        AUDIO_RECORD_UNAVAILABLE,
        SYSTEM_MUTED,
        READ_FAILURE,
    }

    data class AudioChunk(
        val pcm16Bytes: ByteArray,
        val samples: ShortArray,
        val floatSamples: FloatArray,
        val rms: Float,
        val leftRms: Float = rms,
        val rightRms: Float = rms,
        val channels: Int = 1,
        val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
        val timestampMs: Long = System.currentTimeMillis(),
        val activeAudioSource: AudioSourceMode = AudioSourceMode.UNPROCESSED,
    )

    private var streamJob: Job? = null

    fun hasRecordPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun start(
        scope: CoroutineScope,
        context: Context?,
        sourceMode: AudioSourceMode = AudioSourceMode.UNPROCESSED,
        stereoSplit: Boolean = false,
        onChunk: (AudioChunk) -> Unit,
        onError: (CaptureError, String) -> Unit = { _, _ -> },
    ) {
        stop()
        if (context == null) {
            onError(CaptureError.CONTEXT_MISSING, RuntimeStrings.micContextUnavailable())
            return
        }
        if (!hasRecordPermission(context)) {
            onError(CaptureError.PERMISSION_REQUIRED, RuntimeStrings.micPermissionRequired())
            return
        }

        val audioManager = context.getSystemService(AudioManager::class.java)
        if (audioManager?.isMicrophoneMute == true) {
            onError(CaptureError.SYSTEM_MUTED, RuntimeStrings.systemMicMuted())
            return
        }
        streamJob = scope.launch(Dispatchers.IO) {
            runHardwareCapture(
                preferredMode = sourceMode,
                stereoSplit = stereoSplit,
                onChunk = onChunk,
                onError = onError,
            )
        }
    }

    fun stop() {
        streamJob?.cancel()
        streamJob = null
    }

    private suspend fun runHardwareCapture(
        preferredMode: AudioSourceMode,
        stereoSplit: Boolean,
        onChunk: (AudioChunk) -> Unit,
        onError: (CaptureError, String) -> Unit,
    ) {
        val channelMask = if (stereoSplit) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val channels = if (stereoSplit) 2 else 1
        val samplesPerChunk = (sampleRateHz * chunkDurationMs / 1000) * channels
        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRateHz,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufBytes <= 0) {
            onError(
                CaptureError.AUDIO_RECORD_UNAVAILABLE,
                RuntimeStrings.micConfigRejected(channels, minBufBytes),
            )
            return
        }

        val bufferBytes = maxOf(minBufBytes * 2, samplesPerChunk * 2 * 2)
        val openResult = openAudioRecordWithFallback(
            preferredMode = preferredMode,
            channelMask = channelMask,
            bufferBytes = bufferBytes,
        )
        if (openResult == null) {
            onError(
                CaptureError.AUDIO_RECORD_UNAVAILABLE,
                RuntimeStrings.micInitFailed(preferredMode.wireId),
            )
            return
        }

        val (recorder, resolvedMode) = openResult
        val shortBuf = ShortArray(samplesPerChunk)
        try {
            recorder.startRecording()
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                onError(CaptureError.AUDIO_RECORD_UNAVAILABLE, RuntimeStrings.micStartFailed())
                return
            }

            var nextSilenceCheckMs = 0L
            while (currentCoroutineContext().isActive) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now >= nextSilenceCheckMs) {
                    if (recorder.activeRecordingConfiguration?.isClientSilenced == true) {
                        onError(CaptureError.SYSTEM_MUTED, RuntimeStrings.systemMicMuted())
                        break
                    }
                    nextSilenceCheckMs = now + 500
                }
                val read = recorder.read(shortBuf, 0, shortBuf.size)
                when {
                    read > 0 -> {
                        val slice = shortBuf.copyOf(read)
                        val (monoRms, leftRms, rightRms) = computeRms(slice, stereoSplit)
                        val monoForAsr = if (stereoSplit) downmixStereoToMono(slice) else slice
                        onChunk(
                            AudioChunk(
                                pcm16Bytes = shortsToLittleEndianBytes(slice),
                                samples = slice,
                                floatSamples = shortsToFloatSamples(monoForAsr),
                                rms = monoRms,
                                leftRms = leftRms,
                                rightRms = rightRms,
                                channels = channels,
                                sampleRateHz = sampleRateHz,
                                timestampMs = System.currentTimeMillis(),
                                activeAudioSource = resolvedMode,
                            ),
                        )
                    }
                    read == AudioRecord.ERROR_INVALID_OPERATION ||
                        read == AudioRecord.ERROR_BAD_VALUE ||
                        read == AudioRecord.ERROR_DEAD_OBJECT -> {
                        onError(CaptureError.READ_FAILURE, RuntimeStrings.micReadError(read))
                        return
                    }
                    else -> delay(15L)
                }
            }
        } catch (_: SecurityException) {
            onError(CaptureError.PERMISSION_REQUIRED, RuntimeStrings.micPermissionRevoked())
        } catch (_: Throwable) {
            if (currentCoroutineContext().isActive) {
                onError(CaptureError.READ_FAILURE, RuntimeStrings.micUnexpectedReadFailure())
            }
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
    }

    private fun openAudioRecordWithFallback(
        preferredMode: AudioSourceMode,
        channelMask: Int,
        bufferBytes: Int,
    ): Pair<AudioRecord, AudioSourceMode>? {
        val cascade = sourceCascade(preferredMode)
        for (mode in cascade) {
            val androidSource = toAndroidAudioSource(mode)
            val recorder = try {
                AudioRecord(
                    androidSource,
                    sampleRateHz,
                    channelMask,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            } catch (_: SecurityException) {
                return null
            } catch (_: IllegalArgumentException) {
                null
            }
            if (recorder != null) {
                if (recorder.state == AudioRecord.STATE_INITIALIZED) {
                    return recorder to mode
                }
                runCatching { recorder.release() }
            }
        }
        return null
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ = 16_000
        const val DEFAULT_CHUNK_DURATION_MS = 64

        fun sourceCascade(preferred: AudioSourceMode): List<AudioSourceMode> = when (preferred) {
            AudioSourceMode.UNPROCESSED -> listOf(AudioSourceMode.UNPROCESSED, AudioSourceMode.CAMCORDER, AudioSourceMode.MIC)
            AudioSourceMode.CAMCORDER -> listOf(AudioSourceMode.CAMCORDER, AudioSourceMode.MIC)
            AudioSourceMode.MIC -> listOf(AudioSourceMode.MIC)
        }

        fun toAndroidAudioSource(mode: AudioSourceMode): Int = when (mode) {
            AudioSourceMode.UNPROCESSED -> MediaRecorder.AudioSource.UNPROCESSED
            AudioSourceMode.CAMCORDER -> MediaRecorder.AudioSource.CAMCORDER
            AudioSourceMode.MIC -> MediaRecorder.AudioSource.MIC
        }

        fun shortsToLittleEndianBytes(samples: ShortArray): ByteArray {
            val bytes = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val v = samples[i].toInt()
                bytes[i * 2] = (v and 0xFF).toByte()
                bytes[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            return bytes
        }

        fun littleEndianBytesToShorts(bytes: ByteArray): ShortArray {
            val count = bytes.size / 2
            val out = ShortArray(count)
            for (i in 0 until count) {
                val lo = bytes[i * 2].toInt() and 0xFF
                val hi = bytes[i * 2 + 1].toInt()
                out[i] = ((hi shl 8) or lo).toShort()
            }
            return out
        }

        fun shortsToFloatSamples(samples: ShortArray): FloatArray {
            val out = FloatArray(samples.size)
            for (i in samples.indices) {
                out[i] = (samples[i].toFloat() / 32768f).coerceIn(-1f, 1f)
            }
            return out
        }

        fun downmixStereoToMono(interleaved: ShortArray): ShortArray {
            val frames = interleaved.size / 2
            if (frames <= 0) return interleaved
            val mono = ShortArray(frames)
            for (i in 0 until frames) {
                val l = interleaved[i * 2].toInt()
                val r = interleaved[i * 2 + 1].toInt()
                mono[i] = ((l + r) / 2).toShort()
            }
            return mono
        }

        fun splitStereoInterleaved(interleaved: ShortArray): Pair<ShortArray, ShortArray> {
            val frames = interleaved.size / 2
            val left = ShortArray(frames)
            val right = ShortArray(frames)
            for (i in 0 until frames) {
                left[i] = interleaved[i * 2]
                right[i] = interleaved[i * 2 + 1]
            }
            return left to right
        }

        fun computeRms(samples: ShortArray, stereoSplit: Boolean): Triple<Float, Float, Float> {
            if (samples.isEmpty()) return Triple(0f, 0f, 0f)
            if (!stereoSplit || samples.size < 2) {
                var sum = 0.0
                for (s in samples) {
                    val v = s.toDouble() / 32768.0
                    sum += v * v
                }
                val rms = sqrt(sum / samples.size).toFloat().coerceIn(0f, 1f)
                return Triple(rms, rms, rms)
            }
            var sumL = 0.0
            var sumR = 0.0
            var pairs = 0
            var i = 0
            while (i + 1 < samples.size) {
                val l = samples[i].toDouble() / 32768.0
                val r = samples[i + 1].toDouble() / 32768.0
                sumL += l * l
                sumR += r * r
                pairs++
                i += 2
            }
            val rmsL = sqrt(sumL / pairs.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
            val rmsR = sqrt(sumR / pairs.coerceAtLeast(1)).toFloat().coerceIn(0f, 1f)
            return Triple(maxOf(rmsL, rmsR), rmsL, rmsR)
        }
    }
}

/**
 * Thread-safe fixed-capacity PCM16 ring buffer retaining the most recent 1.0 second of microphone audio
 * (32,000 bytes at 16 kHz mono PCM16, or 64,000 bytes stereo) for seamless zero-word-loss replay
 * when failing over between Mac LAN / Cloud / On-Device tiers.
 */
class PcmReplayRingBuffer(
    private val maxBytes: Int = 32_000,
) {
    private val chunks = ArrayDeque<ByteArray>()
    private var bufferedBytes = 0

    @Synchronized
    fun append(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        val copy = if (pcmBytes.size > maxBytes) {
            pcmBytes.copyOfRange(pcmBytes.size - maxBytes, pcmBytes.size)
        } else {
            pcmBytes.copyOf()
        }
        chunks.addLast(copy)
        bufferedBytes += copy.size
        while (bufferedBytes > maxBytes && chunks.isNotEmpty()) {
            val removed = chunks.removeFirst()
            bufferedBytes -= removed.size
        }
    }

    @Synchronized
    fun snapshotBytes(): ByteArray {
        if (bufferedBytes <= 0) return ByteArray(0)
        val out = ByteArray(bufferedBytes)
        var offset = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, out, offset, chunk.size)
            offset += chunk.size
        }
        return out
    }

    @Synchronized
    fun sizeBytes(): Int = bufferedBytes

    @Synchronized
    fun clear() {
        chunks.clear()
        bufferedBytes = 0
    }
}
