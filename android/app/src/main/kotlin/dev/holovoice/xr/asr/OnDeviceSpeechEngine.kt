package dev.holovoice.xr.asr

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.TenVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import dev.holovoice.xr.diarize.SpeakerClusteringEngine
import dev.holovoice.xr.model.RuntimeStrings
import dev.holovoice.xr.models.OfflineModelRegistry
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

/**
 * 100% offline ARM64 on-device speech pipeline powered by `sherpa-onnx` v2.0.3 static ORT AAR:
 * 1. VAD: TEN-VAD (`ten-vad.onnx`, 256-sample hop) with Silero VAD v5 fallback (`silero_vad_v5.onnx`, 512-sample hop)
 * 2. 1st-Pass Streaming Bilingual ZH-EN + Punctuation ASR: X-ASR 480ms Zipformer Transducer
 * 3. 2nd-Pass Multilingual Refinement + LangID + Emotion: SenseVoiceSmall (zh/en/ja/ko/yue)
 * 4. 192-dim Bilingual Speaker Diarization & Wearer Enrollment: 3D-Speaker CAM++
 *
 * All JNI work runs serialized on a dedicated single-thread executor to avoid native race conditions
 * and guarantee deterministic stream cleanup.
 */
class OnDeviceSpeechEngine(
    private val sampleRateHz: Int = 16_000,
) {
    data class PartialRecognition(
        val utteranceId: String,
        val text: String,
        val lang: String,
        val startMs: Long,
        val timestampMs: Long,
        val rms: Float,
    )

    data class FinalRecognition(
        val utteranceId: String,
        val text: String,
        val lang: String,
        val emotion: String?,
        val events: List<String> = emptyList(),
        val confidence: Float,
        val startMs: Long,
        val endMs: Long,
        val speechDurationMs: Long,
        val rms: Float,
        val speakerEmbedding: List<Float>,
    )

    data class VadFrameSignal(
        val speechActive: Boolean,
        val energy: Float,
        val timestampMs: Long,
    )

    data class EnrollmentProgress(
        val voicedDurationMs: Long,
        val targetDurationMs: Long,
        val vadActive: Boolean,
        val rms: Float,
    )

    data class EnrollmentResult(
        val embedding: List<Float>,
        val voicedDurationMs: Long,
        val pcmSamples: ShortArray,
        val confidence: Float,
    )

    interface Listener {
        fun onVadSignal(signal: VadFrameSignal)
        fun onPartial(partial: PartialRecognition)
        fun onFinal(final: FinalRecognition)
        fun onError(message: String)
    }

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "holovoice-sherpa-ondevice").apply { isDaemon = true }
    }

    private val initialized = AtomicBoolean(false)
    private val utteranceCounter = AtomicLong(0L)

    @Volatile
    private var vad: VadInput? = null

    private var newVadInput: (() -> VadInput)? = null
    private var enrollmentVad: VadInput? = null

    @Volatile
    private var onlineRecognizer: OnlineRecognizer? = null

    @Volatile
    private var onlineStream: OnlineStream? = null

    @Volatile
    private var offlineRecognizer: OfflineRecognizer? = null

    @Volatile
    private var speakerExtractor: SpeakerEmbeddingExtractor? = null

    @Volatile
    private var listener: Listener? = null

    // T24: explicit language + hotword/term bias + non-speech event toggles.
    @Volatile
    private var recognitionSettings: AsrRecognitionSettings = AsrRecognitionSettings()

    // Writable location for the sherpa hotwords file (supplied by the app layer, e.g. filesDir).
    @Volatile
    private var hotwordsFile: File? = null

    @Volatile
    private var currentPack: OfflineModelRegistry.ResolvedModelPack? = null

    @Volatile private var sessionGeneration = 0L
    private var acceptingCaptionAudio = true
    private var workerGeneration = 0L
    private var lastInputTimestampMs = 0L
    private var finishingOnlineInput = false
    @Synchronized
    private fun notifyCaption(action: (Listener) -> Unit) {
        if (workerGeneration == sessionGeneration) listener?.let(action)
    }

    private var activeUtteranceId: String? = null
    private var activeUtteranceStartMs: Long = 0L
    private var lastEmittedPartialText: String = ""
    private var speechRmsAccum = 0.0
    private var speechRmsFrames = 0

    // Real VAD-gated wearer voiceprint enrollment session (>= 2.5s real speech, zero synthetic waves!)
    private var enrollTargetMs = 2500L
    private var enrollVoicedSamples = ArrayList<Float>(48_000)
    private var enrollRawShorts = ArrayList<Short>(48_000)
    private var onEnrollProgress: ((EnrollmentProgress) -> Unit)? = null
    private var onEnrollComplete: ((EnrollmentResult) -> Unit)? = null
    private var onEnrollFailed: ((String) -> Unit)? = null

    val isReady: Boolean get() = initialized.get()
    val hasSpeakerExtractor: Boolean get() = speakerExtractor != null

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    fun initialize(
        pack: OfflineModelRegistry.ResolvedModelPack,
        settings: AsrRecognitionSettings = AsrRecognitionSettings(),
        hotwordsFile: File? = null,
        onReady: (Boolean, String) -> Unit,
    ) {
        recognitionSettings = settings
        this.hotwordsFile = hotwordsFile
        currentPack = pack
        worker.execute {
            releaseInternal()
            // releaseInternal() clears the native handles but keeps the configuration above.
            recognitionSettings = settings
            this.hotwordsFile = hotwordsFile
            currentPack = pack
            writeHotwordsFileIfNeeded()
            if (!pack.status.ready) {
                val missing = pack.status.missingFiles.joinToString(", ")
                onReady(false, RuntimeStrings.offlineModelsMissing(pack.rootDir.absolutePath, missing))
                return@execute
            }

            try {
                // 1. Initialize VAD (prefer TEN-VAD 256-sample window, fallback Silero VAD v5 512-sample window)
                val windowSize = if (pack.tenVadPath != null) 256 else 512
                val vadConfig = if (pack.tenVadPath != null) {
                    VadModelConfig(
                        tenVadModelConfig = TenVadModelConfig(
                            model = pack.tenVadPath,
                            threshold = 0.50f,
                            minSilenceDuration = 0.38f,
                            minSpeechDuration = 0.25f,
                            windowSize = 256,
                            maxSpeechDuration = 12.0f,
                        ),
                        sampleRate = sampleRateHz,
                        numThreads = 1,
                        provider = "cpu",
                        debug = false,
                    )
                } else {
                    VadModelConfig(
                        sileroVadModelConfig = SileroVadModelConfig(
                            model = pack.sileroVadPath!!,
                            threshold = 0.50f,
                            minSilenceDuration = 0.38f,
                            minSpeechDuration = 0.25f,
                            windowSize = 512,
                            maxSpeechDuration = 12.0f,
                        ),
                        sampleRate = sampleRateHz,
                        numThreads = 1,
                        provider = "cpu",
                        debug = false,
                    )
                }
                val createVad = { VadInput(Vad(assetManager = null, config = vadConfig), windowSize) }
                vad = createVad()
                newVadInput = createVad

                // 2. Initialize 1st-Pass Streaming Bilingual ZH-EN + Punctuation ASR (X-ASR 480ms Zipformer)
                if (pack.canRunStreamingAsr) {
                    onlineRecognizer = createOnlineRecognizerLocked(pack)
                    onlineStream = onlineRecognizer?.createStream()
                }

                // 3. Initialize 2nd-Pass Multilingual SenseVoiceSmall (zh/en/ja/ko/yue + LangID + Emotion + Event)
                if (pack.canRunSenseVoice) {
                    offlineRecognizer = createOfflineRecognizerLocked(pack)
                }

                // 4. Initialize 192-dim Bilingual 3D-Speaker CAM++ Extractor
                if (pack.campplusPath != null) {
                    val spkCfg = SpeakerEmbeddingExtractorConfig(
                        model = pack.campplusPath,
                        numThreads = 2,
                        debug = false,
                        provider = "cpu",
                    )
                    speakerExtractor = SpeakerEmbeddingExtractor(assetManager = null, config = spkCfg)
                }

                initialized.set(true)
                val summary = buildString {
                    append(pack.status.activeVadName)
                    if (onlineRecognizer != null) append(" + X-ASR-480ms")
                    if (offlineRecognizer != null) append(" + SenseVoice")
                    if (speakerExtractor != null) append(" + CAM++(${speakerExtractor?.dim() ?: 192}d)")
                }
                onReady(true, RuntimeStrings.onDeviceArm64Ready(summary))
            } catch (t: Throwable) {
                releaseInternal()
                onReady(false, RuntimeStrings.sherpaLoadFailed(t.message ?: t::class.java.simpleName))
            }
        }
    }

    /**
     * Supplies the writable path used for the generated sherpa hotwords file (typically
     * `File(context.filesDir, "holovoice_hotwords.txt")`). Call before or together with
     * [updateRecognitionSettings]; the file is (re)written on the serialized JNI worker.
     */
    fun configureHotwordsFile(file: File?) {
        hotwordsFile = file
    }

    /**
     * Applies a new recognition language / hotword vocabulary / event toggle at runtime.
     * The SenseVoice language and the transducer hotwords file are baked into the native config,
     * so the affected recognizers are rebuilt on the single serialized worker thread.
     * Safe to call before [initialize]; the settings are picked up when models load.
     */
    fun updateRecognitionSettings(settings: AsrRecognitionSettings) {
        recognitionSettings = settings
        worker.execute {
            writeHotwordsFileIfNeeded()
            val pack = currentPack ?: return@execute
            if (!initialized.get()) return@execute
            rebuildConfiguredRecognizersLocked(pack)
        }
    }

    private fun writeHotwordsFileIfNeeded() {
        val file = hotwordsFile ?: return
        val content = AsrConfigPlan.formatHotwordsFileContent(recognitionSettings)
        if (content.isEmpty()) {
            runCatching { if (file.exists()) file.delete() }
            return
        }
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    /** Rebuilds the streaming + 2nd-pass recognizers so new language/hotword config takes effect. */
    private fun rebuildConfiguredRecognizersLocked(pack: OfflineModelRegistry.ResolvedModelPack) {
        runCatching { onlineStream?.release() }
        onlineStream = null
        runCatching { onlineRecognizer?.release() }
        onlineRecognizer = null
        if (pack.canRunStreamingAsr) {
            onlineRecognizer = runCatching { createOnlineRecognizerLocked(pack) }.getOrNull()
            onlineStream = onlineRecognizer?.createStream()
        }

        runCatching { offlineRecognizer?.release() }
        offlineRecognizer = null
        if (pack.canRunSenseVoice) {
            offlineRecognizer = runCatching { createOfflineRecognizerLocked(pack) }.getOrNull()
        }
    }

    /** Builds the 1st-pass streaming X-ASR transducer config with the current hotword bias. */
    private fun createOnlineRecognizerLocked(
        pack: OfflineModelRegistry.ResolvedModelPack,
    ): OnlineRecognizer {
        val settings = recognitionSettings
        val hotwordsPath = AsrConfigPlan.hotwordsFilePath(settings, hotwordsFile)
        val onlineCfg = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = sampleRateHz, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = pack.xasrEncoderPath!!,
                    decoder = pack.xasrDecoderPath!!,
                    joiner = pack.xasrJoinerPath!!,
                ),
                tokens = pack.xasrTokensPath!!,
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(mustContainNonSilence = false, minTrailingSilence = 2.4f, minUtteranceLength = 0f),
                rule2 = EndpointRule(mustContainNonSilence = true, minTrailingSilence = 0.9f, minUtteranceLength = 0f),
                rule3 = EndpointRule(mustContainNonSilence = false, minTrailingSilence = 0f, minUtteranceLength = 15f),
            ),
            enableEndpoint = true,
            decodingMethod = "greedy_search",
            hotwordsFile = hotwordsPath ?: "",
            hotwordsScore = AsrConfigPlan.hotwordsScore(settings),
        )
        return OnlineRecognizer(assetManager = null, config = onlineCfg)
    }

    /** Builds the 2nd-pass SenseVoice config with the explicit recognition language. */
    private fun createOfflineRecognizerLocked(
        pack: OfflineModelRegistry.ResolvedModelPack,
    ): OfflineRecognizer {
        val languageTag = AsrConfigPlan.senseVoiceLanguageTag(recognitionSettings)
        val offlineCfg = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = sampleRateHz, featureDim = 80),
            modelConfig = OfflineModelConfig(
                senseVoice = OfflineSenseVoiceModelConfig(
                    model = pack.senseVoiceModelPath!!,
                    language = languageTag,
                    useInverseTextNormalization = true,
                ),
                tokens = pack.senseVoiceTokensPath!!,
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            decodingMethod = "greedy_search",
        )
        return OfflineRecognizer(assetManager = null, config = offlineCfg)
    }

    /**
     * Begins real VAD-gated wearer voiceprint enrollment.
     * Collects ONLY VAD-confirmed microphone speech until `targetVoicedMs` (>= 2500ms), then
     * computes a real 192-dim CAM++ embedding centroid. Zero synthetic tones or silent shortcuts.
     */
    fun startVoiceprintEnrollment(
        targetVoicedMs: Long = 2500L,
        onProgress: (EnrollmentProgress) -> Unit,
        onComplete: (EnrollmentResult) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        worker.execute {
            if (!initialized.get() || vad == null) {
                onFailed(RuntimeStrings.vadNotReadyForEnroll())
                return@execute
            }
            if (speakerExtractor == null) {
                onFailed(RuntimeStrings.campplusModelMissing(OfflineModelRegistry.CAMPPLUS_FILE))
                return@execute
            }
            clearEnrollment()
            enrollmentVad = runCatching { newVadInput?.invoke() }.getOrNull()
            if (enrollmentVad == null) {
                onFailed(RuntimeStrings.vadNotReadyForEnroll())
                return@execute
            }
            enrollTargetMs = targetVoicedMs.coerceAtLeast(2500L)
            onEnrollProgress = onProgress
            onEnrollComplete = onComplete
            onEnrollFailed = onFailed
        }
    }

    fun cancelVoiceprintEnrollment() {
        worker.execute { clearEnrollment() }
    }

    private fun clearEnrollment() {
        enrollmentVad?.detector?.release()
        enrollmentVad = null
        enrollVoicedSamples.clear()
        enrollRawShorts.clear()
        onEnrollProgress = null
        onEnrollComplete = null
        onEnrollFailed = null
    }

    /** Only the headset recorder supplies these samples. Phone and replay audio use acceptAudio. */
    fun acceptEnrollmentAudio(floatSamples: FloatArray, rawShorts: ShortArray, rms: Float) {
        if (!initialized.get() || floatSamples.isEmpty()) return
        val floats = floatSamples.copyOf()
        val shorts = rawShorts.copyOf()
        worker.execute {
            val input = enrollmentVad ?: return@execute
            val speech = input.detect(floats)
            while (!input.detector.empty()) input.detector.pop()
            handleEnrollmentFrame(floats, shorts, rms, speech)
        }
    }

    /**
     * Feeds a real 16kHz PCM chunk into the serialized on-device pipeline.
     */
    @Synchronized
    fun acceptAudio(
        floatSamples: FloatArray,
        @Suppress("UNUSED_PARAMETER") rawShorts: ShortArray,
        rms: Float,
        timestampMs: Long = System.currentTimeMillis(),
        generation: Long = sessionGeneration,
    ) {
        if (!initialized.get() || floatSamples.isEmpty() || !acceptingCaptionAudio || generation != sessionGeneration) return
        val floatsCopy = floatSamples.copyOf()
        worker.execute {
            if (generation != sessionGeneration) return@execute
            workerGeneration = generation
            lastInputTimestampMs = timestampMs
            processAudioInternal(floatsCopy, rms, timestampMs)
        }
    }

    /**
     * Extracts a single 192-dim CAM++ voiceprint embedding synchronously on the worker thread
     * from a real PCM float buffer (>= 0.8s).
     */
    fun extractSpeakerEmbedding(samples: FloatArray): List<Float> {
        val extractor = speakerExtractor ?: return emptyList()
        if (samples.size < (sampleRateHz * 8 / 10)) return emptyList()
        val stream = extractor.createStream()
        return try {
            stream.acceptWaveform(samples, sampleRateHz)
            stream.inputFinished()
            if (!extractor.isReady(stream)) {
                emptyList()
            } else {
                SpeakerClusteringEngine.l2Normalize(extractor.compute(stream))
            }
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { stream.release() }
        }
    }

    @Synchronized
    fun resetSession(generation: Long = sessionGeneration + 1) {
        sessionGeneration = generation
        acceptingCaptionAudio = true
        worker.execute { resetCaptionDecoder() }
    }

    /** Queue after all accepted PCM. Source changes invalidate this generation immediately. */
    @Synchronized
    fun finishSession(onDrained: () -> Unit) {
        acceptingCaptionAudio = false
        val generation = sessionGeneration
        worker.execute {
            try {
                val input = vad
                if (generation == sessionGeneration && input != null && lastInputTimestampMs != 0L) {
                    workerGeneration = generation
                    val decoder = onlineRecognizer
                    val stream = onlineStream
                    lastEmittedPartialText = ""
                    if (activeUtteranceId != null && decoder != null && stream != null) {
                        finishingOnlineInput = true
                        lastEmittedPartialText = runCatching {
                            stream.inputFinished()
                            while (decoder.isReady(stream)) decoder.decode(stream)
                            cleanAsrText(decoder.getResult(stream).text)
                        }.getOrDefault("")
                    }
                    input.flush()
                    drainVad(input.detector, lastInputTimestampMs)
                }
            } catch (_: Exception) {
                // The controller retained the visible, explicitly unconfirmed hypothesis at stop.
            } finally {
                if (finishingOnlineInput) {
                    runCatching { onlineStream?.release() }
                    onlineStream = runCatching { onlineRecognizer?.createStream() }.getOrNull()
                    finishingOnlineInput = false
                }
                try { resetCaptionDecoder() } finally { onDrained() }
            }
        }
    }

    private fun resetCaptionDecoder() {
        vad?.let { input ->
            if (runCatching { input.reset() }.isFailure) {
                runCatching { input.detector.release() }
                vad = runCatching { newVadInput?.invoke() }.getOrNull()
            }
        }
        onlineStream?.let { stream ->
            if (runCatching { onlineRecognizer?.reset(stream) }.isFailure) {
                runCatching { stream.release() }
                onlineStream = runCatching { onlineRecognizer?.createStream() }.getOrNull()
            }
        }
        activeUtteranceId = null
        activeUtteranceStartMs = 0L
        lastInputTimestampMs = 0L
        lastEmittedPartialText = ""
        speechRmsAccum = 0.0
        speechRmsFrames = 0
    }

    fun release() {
        worker.execute { releaseInternal() }
    }

    private fun releaseInternal() {
        initialized.set(false)
        clearEnrollment()
        newVadInput = null
        runCatching { onlineStream?.release() }
        onlineStream = null
        runCatching { onlineRecognizer?.release() }
        onlineRecognizer = null
        runCatching { offlineRecognizer?.release() }
        offlineRecognizer = null
        runCatching { speakerExtractor?.release() }
        speakerExtractor = null
        runCatching { vad?.detector?.release() }
        vad = null
    }

    /** Each source has a detector and its own unfinished window. JNI access stays on the worker. */
    private class VadInput(val detector: Vad, windowSize: Int) {
        private val window = FloatArray(windowSize)
        private var length = 0

        fun detect(samples: FloatArray): Boolean {
            var offset = 0
            var speech = false
            while (offset < samples.size) {
                val count = minOf(window.size - length, samples.size - offset)
                samples.copyInto(window, length, offset, offset + count)
                length += count
                offset += count
                if (length == window.size) {
                    detector.acceptWaveform(window)
                    length = 0
                    if (detector.isSpeechDetected()) speech = true
                }
            }
            return speech || detector.isSpeechDetected()
        }

        fun reset() {
            length = 0
            detector.reset()
        }

        fun flush() {
            if (length > 0) {
                window.fill(0f, fromIndex = length)
                detector.acceptWaveform(window)
                length = 0
            }
            detector.flush()
        }
    }

    private fun processAudioInternal(samples: FloatArray, rms: Float, timestampMs: Long) {
        val input = vad ?: return
        val activeVad = input.detector
        val vadActive = input.detect(samples)
        notifyCaption { it.onVadSignal(VadFrameSignal(vadActive, rms, timestampMs)) }

        // 1st-Pass Streaming Partial Decode while speech is active
        val rec = onlineRecognizer
        val stream = onlineStream
        if (rec != null && stream != null && (vadActive || activeUtteranceId != null)) {
            if (activeUtteranceId == null && vadActive) {
                activeUtteranceId = "ondev-${utteranceCounter.incrementAndGet()}"
                activeUtteranceStartMs = timestampMs
                lastEmittedPartialText = ""
                speechRmsAccum = 0.0
                speechRmsFrames = 0
            }
            if (vadActive) {
                speechRmsAccum += rms.toDouble()
                speechRmsFrames++
            }
            stream.acceptWaveform(samples, sampleRateHz)
            while (rec.isReady(stream)) {
                rec.decode(stream)
            }
            val partialText = cleanAsrText(rec.getResult(stream).text)
            val uttId = activeUtteranceId
            if (uttId != null && partialText.isNotEmpty() && partialText != lastEmittedPartialText) {
                lastEmittedPartialText = partialText
                val partial =
                    PartialRecognition(
                        utteranceId = uttId,
                        text = partialText,
                        lang = detectPrimaryLangFromText(partialText),
                        startMs = activeUtteranceStartMs,
                        timestampMs = timestampMs,
                        rms = rms,
                    )
                notifyCaption { it.onPartial(partial) }
            }
        }

        // Drain completed VAD speech segments -> 2nd-Pass SenseVoiceSmall + 192-dim CAM++ Embedding
        drainVad(activeVad, timestampMs)
    }

    private fun drainVad(activeVad: Vad, timestampMs: Long) {
        while (!activeVad.empty()) {
            val segment = activeVad.front()
            activeVad.pop()
            finalizeSpeechSegment(segment.samples, timestampMs)
        }
    }

    private fun handleEnrollmentFrame(
        samples: FloatArray,
        rawShorts: ShortArray,
        rms: Float,
        vadActive: Boolean,
    ) {
        // Strictly gate on REAL VAD-confirmed human speech above ambient floor
        val isCleanSpeech = vadActive && rms >= 0.015f
        if (isCleanSpeech) {
            for (f in samples) enrollVoicedSamples.add(f)
            for (s in rawShorts) enrollRawShorts.add(s)
        }
        val voicedMs = (enrollVoicedSamples.size.toLong() * 1000L) / sampleRateHz
        onEnrollProgress?.invoke(
            EnrollmentProgress(
                voicedDurationMs = voicedMs,
                targetDurationMs = enrollTargetMs,
                vadActive = isCleanSpeech,
                rms = rms,
            ),
        )

        if (voicedMs >= enrollTargetMs) {
            val capturedFloats = FloatArray(enrollVoicedSamples.size) { enrollVoicedSamples[it] }
            val capturedShorts = ShortArray(enrollRawShorts.size) { enrollRawShorts[it] }
            // Split into overlapping windows to compute a robust 192-dim CAM++ centroid
            val embeddings = mutableListOf<List<Float>>()
            val fullEmb = extractSpeakerEmbedding(capturedFloats)
            if (fullEmb.isNotEmpty()) embeddings.add(fullEmb)
            if (capturedFloats.size >= sampleRateHz * 2) {
                val half = capturedFloats.size / 2
                val firstHalf = extractSpeakerEmbedding(capturedFloats.copyOfRange(0, half))
                val secondHalf = extractSpeakerEmbedding(capturedFloats.copyOfRange(half, capturedFloats.size))
                if (firstHalf.isNotEmpty()) embeddings.add(firstHalf)
                if (secondHalf.isNotEmpty()) embeddings.add(secondHalf)
            }

            val centroid = SpeakerClusteringEngine.averageAndNormalizeEmbeddings(embeddings)
            val completeCb = onEnrollComplete
            val failCb = onEnrollFailed
            clearEnrollment()

            if (centroid.isEmpty()) {
                failCb?.invoke(RuntimeStrings.enrollExtractionFailed())
            } else {
                val consistency = if (embeddings.size >= 3) {
                    val sim = SpeakerClusteringEngine().cosineSimilarity(embeddings[1], embeddings[2])
                    (0.80f + (sim.coerceIn(0f, 1f) * 0.18f)).coerceIn(0.82f, 0.98f)
                } else {
                    0.92f
                }
                completeCb?.invoke(
                    EnrollmentResult(
                        embedding = centroid,
                        voicedDurationMs = voicedMs,
                        pcmSamples = capturedShorts,
                        confidence = consistency,
                    ),
                )
            }
        }
    }

    private fun finalizeSpeechSegment(segmentSamples: FloatArray, endMs: Long) {
        val durationMs = (segmentSamples.size.toLong() * 1000L) / sampleRateHz
        val uttId = activeUtteranceId ?: "ondev-${utteranceCounter.incrementAndGet()}"
        val startMs = if (activeUtteranceStartMs > 0L) activeUtteranceStartMs else (endMs - durationMs).coerceAtLeast(0L)
        val streamingDraft = lastEmittedPartialText
        val avgRms = if (speechRmsFrames > 0) (speechRmsAccum / speechRmsFrames).toFloat() else computeFloatRms(segmentSamples)

        // Reset streaming state cleanly for next utterance
        if (!finishingOnlineInput) onlineRecognizer?.let { rec ->
            onlineStream?.let { st -> rec.reset(st) }
        }
        activeUtteranceId = null
        activeUtteranceStartMs = 0L
        lastEmittedPartialText = ""
        speechRmsAccum = 0.0
        speechRmsFrames = 0

        if (durationMs < 220L) return

        // 2nd-Pass SenseVoiceSmall multilingual decode + LangID + Emotion + non-speech events
        var finalText = streamingDraft
        var detectedLang = detectPrimaryLangFromText(streamingDraft)
        var emotion: String? = null
        val events = LinkedHashSet<String>()
        var confidence = 0.92f
        val settings = recognitionSettings
        val forcedLang = settings.language

        val offlineRec = offlineRecognizer
        if (offlineRec != null) {
            val offStream = offlineRec.createStream()
            try {
                offStream.acceptWaveform(segmentSamples, sampleRateHz)
                offlineRec.decode(offStream)
                val res = offlineRec.getResult(offStream)
                val embedded = SenseVoiceTags.extractFromText(res.text)
                val svText = cleanAsrText(res.text)
                val svLang = normalizeSenseVoiceTag(res.lang)
                // Structured emotion/event tags are authoritative; embedded tags are the fallback.
                emotion = SenseVoiceTags.normalizeEmotion(res.emotion) ?: embedded.emotion
                SenseVoiceTags.normalizeEvent(res.event)?.let { events.add(it) }
                embedded.events.forEach { events.add(it) }
                // An explicit user language wins over model LangID and script heuristics.
                detectedLang = when {
                    forcedLang != AsrLanguage.AUTO -> forcedLang.wireId
                    svLang.isNotEmpty() -> svLang
                    else -> detectedLang
                }
                if (svText.isNotEmpty()) {
                    // Prefer SenseVoice for non-ZH/EN languages (ja/ko/yue) or when streaming text is empty/shorter.
                    val preferSenseVoiceLanguage = svLang in setOf("ja", "ko", "yue") ||
                        forcedLang in setOf(AsrLanguage.JA, AsrLanguage.KO, AsrLanguage.YUE)
                    finalText = when {
                        streamingDraft.isBlank() -> svText
                        preferSenseVoiceLanguage -> svText
                        svText.length >= streamingDraft.length -> svText
                        else -> streamingDraft
                    }
                    confidence = 0.95f
                }
            } catch (t: Throwable) {
                notifyCaption { it.onError(RuntimeStrings.senseVoiceSecondPassWarning(t.message)) }
            } finally {
                runCatching { offStream.release() }
            }
        } else if (forcedLang != AsrLanguage.AUTO) {
            detectedLang = forcedLang.wireId
        }

        if (finalText.isBlank()) return

        // Extract 192-dim CAM++ speaker embedding (clustering engine enforces >= 1.0s clean speech rule)
        val embedding = if (durationMs >= 800L) extractSpeakerEmbedding(segmentSamples) else emptyList()

        val final =
            FinalRecognition(
                utteranceId = uttId,
                text = finalText,
                lang = detectedLang.ifBlank { detectPrimaryLangFromText(finalText) },
                emotion = emotion,
                events = if (settings.emitNonSpeechEvents) events.toList() else emptyList(),
                confidence = confidence,
                startMs = startMs,
                endMs = endMs,
                speechDurationMs = durationMs,
                rms = avgRms,
                speakerEmbedding = embedding,
            )
        notifyCaption { it.onFinal(final) }
    }

    companion object {
        private val SENSEVOICE_TAG_REGEX = Regex("<\\|[^|]+\\|>")

        fun cleanAsrText(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return raw
                .replace(SENSEVOICE_TAG_REGEX, "")
                .replace("▁", " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        fun normalizeSenseVoiceTag(raw: String?): String {
            if (raw.isNullOrBlank()) return ""
            return raw.trim()
                .removePrefix("<|")
                .removeSuffix("|>")
                .trim()
                .lowercase()
        }

        fun detectPrimaryLangFromText(text: String): String {
            if (text.isBlank()) return "zh"
            var cjk = 0
            var kana = 0
            var hangul = 0
            var latin = 0
            for (ch in text) {
                val code = ch.code
                when {
                    code in 0x3040..0x30FF -> kana++
                    code in 0xAC00..0xD7AF -> hangul++
                    code in 0x4E00..0x9FFF -> cjk++
                    ch in 'A'..'Z' || ch in 'a'..'z' -> latin++
                }
            }
            return when {
                kana > 0 -> "ja"
                hangul > 0 -> "ko"
                cjk >= latin && cjk > 0 -> "zh"
                latin > 0 -> "en"
                else -> "zh"
            }
        }

        private fun computeFloatRms(samples: FloatArray): Float {
            if (samples.isEmpty()) return 0f
            var sum = 0.0
            for (s in samples) sum += s.toDouble() * s.toDouble()
            return sqrt(sum / samples.size).toFloat().coerceIn(0f, 1f)
        }
    }
}
