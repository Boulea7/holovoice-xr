package dev.holovoice.xr.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streams 16kHz PCM16 LE audio from Android `AudioRecord` (mono or optional dual-TX USB stereo L/R)
 * with automatic graceful fallback to an offline loopback synthesizer when mic permission is absent
 * or running in PICO Emulator / Demo Simulator mode.
 *
 * Strictly uses `VOICE_COMMUNICATION` / `MIC` capture — never hijacks `STREAM_MUSIC`.
 */
class PcmAudioStreamer(
    private val sampleRateHz: Int = 16000,
    private val chunkDurationMs: Int = 100,
) {
    data class AudioChunk(
        val pcm16Bytes: ByteArray,
        val samples: ShortArray,
        val rms: Float,
        val leftRms: Float = rms,
        val rightRms: Float = rms,
        val isLoopback: Boolean,
    )

    private var streamJob: Job? = null

    fun hasRecordPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun start(
        scope: CoroutineScope,
        context: Context?,
        preferLoopback: Boolean,
        stereoSplit: Boolean = false,
        onChunk: (AudioChunk) -> Unit,
    ) {
        stop()
        val canUseHardware = !preferLoopback && context != null && hasRecordPermission(context)
        streamJob = scope.launch(Dispatchers.IO) {
            if (canUseHardware) {
                val hardwareStarted = runHardwareCapture(stereoSplit, onChunk)
                if (!hardwareStarted && currentCoroutineContext().isActive) {
                    runLoopbackCapture(onChunk)
                }
            } else {
                runLoopbackCapture(onChunk)
            }
        }
    }

    fun stop() {
        streamJob?.cancel()
        streamJob = null
    }

    private suspend fun runHardwareCapture(
        stereoSplit: Boolean,
        onChunk: (AudioChunk) -> Unit,
    ): Boolean {
        val channelMask = if (stereoSplit) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val channels = if (stereoSplit) 2 else 1
        val samplesPerChunk = (sampleRateHz * chunkDurationMs / 1000) * channels
        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRateHz,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufBytes <= 0) return false

        val bufferBytes = maxOf(minBufBytes * 2, samplesPerChunk * 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRateHz,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes,
            )
        } catch (_: SecurityException) {
            return false
        } catch (_: IllegalArgumentException) {
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }

        val shortBuf = ShortArray(samplesPerChunk)
        try {
            recorder.startRecording()
            while (currentCoroutineContext().isActive) {
                val read = recorder.read(shortBuf, 0, shortBuf.size)
                if (read > 0) {
                    val slice = shortBuf.copyOf(read)
                    val (monoRms, leftRms, rightRms) = computeRms(slice, stereoSplit)
                    onChunk(
                        AudioChunk(
                            pcm16Bytes = shortsToLittleEndianBytes(slice),
                            samples = slice,
                            rms = monoRms,
                            leftRms = leftRms,
                            rightRms = rightRms,
                            isLoopback = false,
                        ),
                    )
                } else {
                    delay(20L)
                }
            }
            return true
        } catch (_: Throwable) {
            return false
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }
    }

    private suspend fun runLoopbackCapture(onChunk: (AudioChunk) -> Unit) {
        val samplesPerChunk = sampleRateHz * chunkDurationMs / 1000
        var phaseStep = 0L
        while (currentCoroutineContext().isActive) {
            val samples = synthesizeVocalFrame(samplesPerChunk, phaseStep, sampleRateHz)
            phaseStep += samplesPerChunk
            val (rms, _, _) = computeRms(samples, stereoSplit = false)
            onChunk(
                AudioChunk(
                    pcm16Bytes = shortsToLittleEndianBytes(samples),
                    samples = samples,
                    rms = rms,
                    leftRms = rms,
                    rightRms = rms * 0.4f,
                    isLoopback = true,
                ),
            )
            delay(chunkDurationMs.toLong())
        }
    }

    companion object {
        /**
         * Synthesizes a smooth multi-harmonic vocal envelope frame for offline voiceprint
         * enrollment and loopback diagnostics without needing live microphone hardware.
         */
        fun synthesizeVocalFrame(
            sampleCount: Int,
            startSampleIndex: Long,
            sampleRateHz: Int = 16000,
        ): ShortArray {
            val out = ShortArray(sampleCount)
            for (i in 0 until sampleCount) {
                val n = startSampleIndex + i
                val t = n.toDouble() / sampleRateHz
                val envelope = 0.45 + 0.35 * sin(2.0 * PI * 2.4 * t)
                val f0 = 158.0 + 18.0 * sin(2.0 * PI * 0.9 * t)
                val signal = (
                    0.55 * sin(2.0 * PI * f0 * t) +
                        0.28 * sin(2.0 * PI * f0 * 2.0 * t) +
                        0.14 * sin(2.0 * PI * f0 * 3.0 * t)
                    ) * envelope * 0.34
                out[i] = (signal * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            return out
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
