package dev.holovoice.xr.translate

import dev.holovoice.xr.model.ProviderConfig
import dev.holovoice.xr.model.RuntimeStrings
import dev.holovoice.xr.model.TranslationBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * GMS-free clause-level prefix-commit real-time translator (NEVER uses Google ML Kit Translate!).
 *
 * Supports:
 * - Local on-device / Mac OpenAI-compatible LLM (`127.0.0.1:8080` HY-MT1.5-1.8B / MLX / Mac Ollama `11434`)
 * - Cloud OpenAI Chat Completions (`api.openai.com/v1/chat/completions`)
 * - Cloud Doubao / Volcengine Ark OpenAI-compatible (`ark.cn-beijing.volces.com/api/v3/chat/completions`)
 * - Cloud DeepL REST API (`api-free.deepl.com/v2/translate` / `api.deepl.com/v2/translate`)
 * - Custom OpenAI-compatible endpoints
 *
 * Clause-level prefix-commit locks completed clauses in place so live MR bilingual subtitles
 * stay rock-steady and never flicker while the speaker continues talking.
 */
class ClausePrefixTranslator(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .build(),
    private val transportOverride: (suspend (TranslationRequest) -> String?)? = null,
) {
    data class TranslationRequest(
        val backend: TranslationBackend,
        val endpointUrl: String,
        val model: String,
        val apiKey: String,
        val sourceText: String,
        val sourceLang: String,
        val targetLang: String,
    )

    data class ClauseCommitResult(
        val utteranceId: String,
        val translatedText: String,
        val targetLang: String,
        val isPartial: Boolean,
        val committedPrefixChars: Int,
    )

    private data class UtterancePrefixState(
        val committedSourcePrefix: String = "",
        val committedTranslatedPrefix: String = "",
        val lastDraftSource: String = "",
        val lastDraftTranslation: String = "",
        val lastCallMs: Long = 0L,
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val prefixStates = ConcurrentHashMap<String, UtterancePrefixState>()
    private val translationCache = object : LinkedHashMap<String, String>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 256
    }

    /**
     * Translates a rolling partial or finalized utterance using clause-level prefix-commit.
     * Returns `null` when bilingual is disabled, backend is OFF, or source is already in targetLang.
     */
    suspend fun translateUtterance(
        utteranceId: String,
        text: String,
        sourceLang: String,
        isFinal: Boolean,
        config: ProviderConfig,
        nowMs: Long = System.currentTimeMillis(),
    ): ClauseCommitResult? {
        if (!config.bilingualEnabled || config.translationBackend == TranslationBackend.OFF) {
            if (isFinal) prefixStates.remove(utteranceId)
            return null
        }

        val cleaned = text.trim()
        if (cleaned.isEmpty()) return null

        val effectiveTarget = resolveTargetLanguage(sourceLang = sourceLang, requestedTarget = config.targetLang)
            ?: run {
                if (isFinal) prefixStates.remove(utteranceId)
                return null
            }

        if (isFinal) {
            prefixStates.remove(utteranceId)
            val translated = translateClause(cleaned, sourceLang, effectiveTarget, config) ?: return null
            return ClauseCommitResult(
                utteranceId = utteranceId,
                translatedText = translated,
                targetLang = effectiveTarget,
                isPartial = false,
                committedPrefixChars = cleaned.length,
            )
        }

        val current = prefixStates[utteranceId] ?: UtterancePrefixState()
        val (stablePrefix, unstableTail) = splitStableClauses(cleaned)

        // Commit newly completed clauses once and lock them so they never jump
        var nextCommittedSrc = current.committedSourcePrefix
        var nextCommittedTrans = current.committedTranslatedPrefix

        if (stablePrefix.length > nextCommittedSrc.length && stablePrefix.startsWith(nextCommittedSrc)) {
            val newlyClosedClause = stablePrefix.substring(nextCommittedSrc.length).trim()
            if (newlyClosedClause.isNotEmpty()) {
                val translatedClause = translateClause(newlyClosedClause, sourceLang, effectiveTarget, config)
                if (!translatedClause.isNullOrBlank()) {
                    nextCommittedSrc = stablePrefix
                    nextCommittedTrans = joinTranslatedClauses(nextCommittedTrans, translatedClause, effectiveTarget)
                }
            }
        }

        val shouldTranslateTail = unstableTail.isNotEmpty() && (
            (unstableTail.length >= MIN_TAIL_TRANSLATE_CHARS && nowMs - current.lastCallMs >= PARTIAL_THROTTLE_MS) ||
                (unstableTail.length >= 6 && nowMs - current.lastCallMs >= 1200L)
            )

        var draftTailTrans = current.lastDraftTranslation
        var callTs = current.lastCallMs
        if (shouldTranslateTail && unstableTail != current.lastDraftSource) {
            val translatedTail = translateClause(unstableTail, sourceLang, effectiveTarget, config)
            if (!translatedTail.isNullOrBlank()) {
                draftTailTrans = translatedTail
                callTs = nowMs
            }
        } else if (unstableTail.isEmpty()) {
            draftTailTrans = ""
        }

        prefixStates[utteranceId] = UtterancePrefixState(
            committedSourcePrefix = nextCommittedSrc,
            committedTranslatedPrefix = nextCommittedTrans,
            lastDraftSource = unstableTail,
            lastDraftTranslation = draftTailTrans,
            lastCallMs = callTs,
        )

        val combined = joinTranslatedClauses(nextCommittedTrans, draftTailTrans, effectiveTarget)
        if (combined.isBlank()) return null

        return ClauseCommitResult(
            utteranceId = utteranceId,
            translatedText = combined,
            targetLang = effectiveTarget,
            isPartial = true,
            committedPrefixChars = nextCommittedSrc.length,
        )
    }

    fun clearUtterance(utteranceId: String) {
        prefixStates.remove(utteranceId)
    }

    fun reset() {
        prefixStates.clear()
    }

    /**
     * Truthfully probes whether real-time translation is currently reachable (zero fake fallback).
     * Returns `(reachable, humanReadableDetail)`.
     */
    suspend fun probeTranslator(config: ProviderConfig): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!config.bilingualEnabled || config.translationBackend == TranslationBackend.OFF) {
            return@withContext false to RuntimeStrings.translatorDisabled()
        }
        if ((config.translationBackend == TranslationBackend.CUSTOM || config.translationEndpoint.isNotBlank()) &&
            !validEndpoint(config.translationEndpoint)
        ) return@withContext false to RuntimeStrings.invalidTranslationEndpoint()
        val req = buildRequest("hello", "en", "zh", config)
        if (req == null) {
            return@withContext false to RuntimeStrings.translatorApiKeyRequired(config.translationBackend)
        }
        when (req.backend) {
            TranslationBackend.LOCAL_LLM, TranslationBackend.CUSTOM -> {
                val base = req.endpointUrl.substringBefore("/v1/").trimEnd('/')
                val probeUrl = "$base/v1/models"
                val ok = runCatching {
                    val builder = Request.Builder().url(probeUrl).get()
                    if (req.apiKey.isNotEmpty()) builder.header("Authorization", "Bearer ${req.apiKey}")
                    httpClient.newCall(builder.build()).execute().use { response ->
                        if (!response.isSuccessful) return@use false
                        val available = json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject["data"] as? JsonArray
                        available?.any { row ->
                            val model = (row as? JsonObject)?.get("id") as? JsonPrimitive
                            val id = model?.contentOrNull
                            id != null && modelIdMatches(req.model, id)
                        } == true
                    }
                }.getOrDefault(false)
                if (ok) {
                    true to RuntimeStrings.translatorLocalOnline(req.model, base)
                } else {
                    false to RuntimeStrings.translatorOfflineAirplaneHint(base)
                }
            }
            TranslationBackend.OPENAI, TranslationBackend.DOUBAO, TranslationBackend.DEEPL -> {
                // Configuration alone does not prove that the service can translate a caption.
                false to RuntimeStrings.translatorCloudConfigured(req.backend, req.model)
            }
            TranslationBackend.AUTO, TranslationBackend.OFF -> false to RuntimeStrings.translatorDisabled()
        }
    }

    private suspend fun translateClause(
        clause: String,
        sourceLang: String,
        targetLang: String,
        config: ProviderConfig,
    ): String? {
        val cacheKey = "${config.translationBackend.wireId}|$sourceLang->$targetLang|$clause"
        synchronized(translationCache) {
            translationCache[cacheKey]?.let { return it }
        }

        val req = buildRequest(clause, sourceLang, targetLang, config) ?: return null
        val translated = if (transportOverride != null) {
            transportOverride.invoke(req)
        } else {
            executeHttpTranslation(req)
        }?.trim()?.takeIf { it.isNotEmpty() } ?: return null

        synchronized(translationCache) {
            translationCache[cacheKey] = translated
        }
        return translated
    }

    internal fun buildRequest(
        clause: String,
        sourceLang: String,
        targetLang: String,
        config: ProviderConfig,
    ): TranslationRequest? {
        val apiKey = config.translationApiKey.trim()
        val customUrl = config.translationEndpoint.trim()
        val model = config.translationModel.trim()

        val resolvedBackend = when (config.translationBackend) {
            TranslationBackend.OFF -> return null
            TranslationBackend.AUTO -> {
                when {
                    customUrl.isNotEmpty() && isLoopbackOrLan(customUrl) -> TranslationBackend.LOCAL_LLM
                    apiKey.isNotEmpty() && customUrl.contains("deepl", ignoreCase = true) -> TranslationBackend.DEEPL
                    apiKey.isNotEmpty() && customUrl.contains("volces", ignoreCase = true) -> TranslationBackend.DOUBAO
                    apiKey.isNotEmpty() && customUrl.isNotEmpty() -> TranslationBackend.CUSTOM
                    apiKey.isNotEmpty() -> TranslationBackend.OPENAI
                    else -> TranslationBackend.LOCAL_LLM
                }
            }
            else -> config.translationBackend
        }

        val endpoint = when (resolvedBackend) {
            TranslationBackend.LOCAL_LLM -> customUrl.ifEmpty { DEFAULT_LOCAL_LLM_URL }
            TranslationBackend.OPENAI -> customUrl.ifEmpty { DEFAULT_OPENAI_CHAT_URL }
            TranslationBackend.DOUBAO -> customUrl.ifEmpty { DEFAULT_DOUBAO_ARK_URL }
            TranslationBackend.DEEPL -> customUrl.ifEmpty {
                if (apiKey.endsWith(":fx")) DEFAULT_DEEPL_FREE_URL else DEFAULT_DEEPL_PRO_URL
            }
            TranslationBackend.CUSTOM -> customUrl.takeIf(::validEndpoint) ?: return null
            TranslationBackend.AUTO, TranslationBackend.OFF -> return null
        }

        if (!validEndpoint(endpoint)) return null

        val effectiveModel = when (resolvedBackend) {
            TranslationBackend.LOCAL_LLM -> model.ifEmpty { DEFAULT_LOCAL_MODEL }
            TranslationBackend.OPENAI -> model.takeIf { it.isNotEmpty() && !it.startsWith("HY-MT") } ?: DEFAULT_OPENAI_MODEL
            TranslationBackend.DOUBAO -> model.ifEmpty { DEFAULT_DOUBAO_MODEL }
            TranslationBackend.DEEPL -> "deepl"
            TranslationBackend.CUSTOM -> model.ifEmpty { DEFAULT_LOCAL_MODEL }
            TranslationBackend.AUTO, TranslationBackend.OFF -> return null
        }

        if (resolvedBackend in setOf(TranslationBackend.OPENAI, TranslationBackend.DOUBAO, TranslationBackend.DEEPL) && apiKey.isEmpty()) {
            return null
        }

        return TranslationRequest(
            backend = resolvedBackend,
            endpointUrl = endpoint,
            model = effectiveModel,
            apiKey = apiKey,
            sourceText = clause,
            sourceLang = sourceLang,
            targetLang = targetLang,
        )
    }

    private suspend fun executeHttpTranslation(req: TranslationRequest): String? = withContext(Dispatchers.IO) {
        runCatching {
            when (req.backend) {
                TranslationBackend.DEEPL -> callDeepL(req)
                else -> callOpenAiCompatible(req)
            }
        }.getOrNull()
    }

    private fun callOpenAiCompatible(req: TranslationRequest): String? {
        val targetName = languageDisplayName(req.targetLang)
        val payload = buildJsonObject {
            put("model", req.model)
            put("temperature", 0.1)
            put("max_tokens", 256)
            put("stream", false)
            put(
                "messages",
                buildJsonArray {
                    addJsonObject {
                        put("role", "system")
                        put(
                            "content",
                            "You are a concise real-time AR subtitle interpreter. Translate the user's spoken caption naturally into $targetName. Output ONLY the translation with no notes or quotes.",
                        )
                    }
                    addJsonObject {
                        put("role", "user")
                        put("content", req.sourceText)
                    }
                },
            )
        }.toString()

        val builder = Request.Builder()
            .url(req.endpointUrl)
            .post(payload.toRequestBody(jsonMediaType))
        if (req.apiKey.isNotEmpty()) {
            builder.header("Authorization", "Bearer ${req.apiKey}")
        }
        return httpClient.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body?.string() ?: return@use null
            parseOpenAiTranslation(body)
        }
    }

    private fun callDeepL(req: TranslationRequest): String? {
        val deeplTarget = when (req.targetLang.lowercase()) {
            "zh", "zh-cn", "zh-hans" -> "ZH-HANS"
            "en" -> "EN"
            "ja" -> "JA"
            "ko" -> "KO"
            else -> req.targetLang.uppercase()
        }
        val payload = buildJsonObject {
            put("text", buildJsonArray { add(JsonPrimitive(req.sourceText)) })
            put("target_lang", deeplTarget)
        }.toString()
        val request = Request.Builder()
            .url(req.endpointUrl)
            .header("Authorization", "DeepL-Auth-Key ${req.apiKey}")
            .post(payload.toRequestBody(jsonMediaType))
            .build()
        return httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val body = resp.body?.string() ?: return@use null
            parseDeepLTranslation(body)
        }
    }

    fun parseOpenAiTranslation(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val choices = root["choices"] as? JsonArray ?: return null
        val first = choices.firstOrNull() as? JsonObject ?: return null
        val message = first["message"] as? JsonObject ?: return null
        val content = (message["content"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
        return content.trim('"', '“', '”', '\n', ' ')
    }

    fun parseDeepLTranslation(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val translations = root["translations"] as? JsonArray ?: return null
        val first = translations.firstOrNull() as? JsonObject ?: return null
        return (first["text"] as? JsonPrimitive)?.contentOrNull?.trim()
    }

    companion object {
        const val DEFAULT_LOCAL_LLM_URL = "http://127.0.0.1:8080/v1/chat/completions"
        const val DEFAULT_LOCAL_MODEL = "HY-MT1.5-1.8B"
        const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini"
        const val DEFAULT_DOUBAO_MODEL = "doubao-1-5-lite-32k-250115"
        const val DEFAULT_OPENAI_CHAT_URL = "https://api.openai.com/v1/chat/completions"
        const val DEFAULT_DOUBAO_ARK_URL = "https://ark.cn-beijing.volces.com/api/v3/chat/completions"
        const val DEFAULT_DEEPL_FREE_URL = "https://api-free.deepl.com/v2/translate"
        const val DEFAULT_DEEPL_PRO_URL = "https://api.deepl.com/v2/translate"

        internal fun validEndpoint(value: String): Boolean =
            value.trim().toHttpUrlOrNull()?.let { it.username.isEmpty() && it.password.isEmpty() } == true

        /**
         * U03 / E-T29: matches a configured translation model against an id returned by an
         * OpenAI-compatible `GET /v1/models` endpoint (Ollama, llama.cpp server, MLX, ...).
         * Ollama lists tagged ids such as `llama3:latest`; the user may configure either the
         * bare name `llama3` (implicit `:latest`) or the full `llama3:latest`. The default
         * `:latest` tag is therefore applied symmetrically to both sides and comparison is
         * trim/case-insensitive, so a reachable Ollama server is never reported offline due to
         * tag or case normalization. Explicit non-latest tags (`llama3:8b`) still must match.
         */
        internal fun modelIdMatches(configured: String, listedId: String): Boolean {
            val cfg = configured.trim()
            val listed = listedId.trim()
            if (cfg.isEmpty() || listed.isEmpty()) return false
            if (cfg.equals(listed, ignoreCase = true)) return true
            fun withDefaultLatestTag(id: String): String {
                val namePart = id.substringAfterLast('/')
                return if (':' in namePart) id else "$id:latest"
            }
            return withDefaultLatestTag(cfg).equals(withDefaultLatestTag(listed), ignoreCase = true)
        }

        private const val MIN_TAIL_TRANSLATE_CHARS = 12
        private const val PARTIAL_THROTTLE_MS = 650L
        private val CLAUSE_BOUNDARIES = setOf('。', '！', '？', '，', '；', '：', '.', '!', '?', ',', ';', ':')

        /**
         * Splits an utterance into `(stableClosedPrefix, unstableLiveTail)` at the last clause boundary.
         */
        fun splitStableClauses(text: String): Pair<String, String> {
            var lastBoundary = -1
            for (i in text.indices) {
                if (text[i] in CLAUSE_BOUNDARIES) {
                    lastBoundary = i
                }
            }
            if (lastBoundary < 0) return "" to text.trim()
            val prefix = text.substring(0, lastBoundary + 1).trim()
            val tail = text.substring(lastBoundary + 1).trim()
            return prefix to tail
        }

        /**
         * Resolves target translation language:
         * - `"auto"` automatically pairs Chinese <-> English (and translates JA/KO/YUE -> Simplified Chinese).
         * - Explicit target skips redundant same-language echo.
         */
        fun resolveTargetLanguage(sourceLang: String, requestedTarget: String): String? {
            val src = normalizeLangCode(sourceLang)
            val req = normalizeLangCode(requestedTarget)
            if (req.isEmpty() || req == "auto") {
                return if (src == "zh") "en" else "zh"
            }
            if (src == req) {
                // Auto-flip bilingual pair ZH <-> EN so bilingual subtitles are always useful in mixed rooms
                return when (src) {
                    "zh" -> "en"
                    "en" -> "zh"
                    else -> null
                }
            }
            return req
        }

        private fun normalizeLangCode(lang: String): String = when (lang.trim().lowercase()) {
            "zh", "zh-cn", "zh-hans", "chinese", "cmn" -> "zh"
            "yue", "cantonese" -> "yue"
            "en", "en-us", "en-gb", "english" -> "en"
            "ja", "jp", "japanese" -> "ja"
            "ko", "kr", "korean" -> "ko"
            "auto" -> "auto"
            else -> lang.trim().lowercase()
        }

        private fun joinTranslatedClauses(prefix: String, tail: String, targetLang: String): String {
            val p = prefix.trim()
            val t = tail.trim()
            if (p.isEmpty()) return t
            if (t.isEmpty()) return p
            val sep = if (targetLang in setOf("zh", "ja")) "" else " "
            return "$p$sep$t"
        }

        private fun languageDisplayName(code: String): String = when (code.lowercase()) {
            "zh" -> "Simplified Chinese"
            "en" -> "English"
            "ja" -> "Japanese"
            "ko" -> "Korean"
            else -> code
        }

        private fun isLoopbackOrLan(url: String): Boolean {
            val lower = url.lowercase()
            return lower.contains("127.0.0.1") ||
                lower.contains("localhost") ||
                lower.contains("192.168.") ||
                lower.contains("10.") ||
                lower.contains(".local")
        }
    }
}
