package dev.holovoice.xr.models

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Minimal HTTP transport used by [ModelSetupRunner]. Abstracted behind an interface so the
 * download state machine is unit-tested with an in-memory fake (no network, no Android).
 */
interface ModelHttpTransport {
    /**
     * Opens [url], optionally requesting a byte range starting at [rangeStart] (inclusive).
     * Implementations must follow redirects and return a response whose [ModelHttpResponse.close]
     * releases the underlying connection.
     */
    fun open(url: String, rangeStart: Long? = null): ModelHttpResponse
}

data class ModelHttpResponse(
    val code: Int,
    /** Body length in bytes for this response (Content-Length), or -1 when unknown. */
    val contentLength: Long,
    /** Total entity size when the response is a 206 Partial Content (Content-Range total). */
    val rangeTotal: Long?,
    val body: InputStream,
    private val onClose: (() -> Unit)? = null,
) : AutoCloseable {
    val isSuccessful: Boolean get() = code in 200..299
    val isPartialContent: Boolean get() = code == 206

    override fun close() {
        runCatching { body.close() }
        onClose?.invoke()
    }
}

/**
 * Production transport backed by OkHttp. Timeouts are generous because model archives are
 * hundreds of MiB on a headset Wi-Fi link; reads are streamed so progress is reported while
 * bytes flow.
 */
class OkHttpModelHttpTransport(
    private val client: OkHttpClient = defaultClient(),
) : ModelHttpTransport {

    override fun open(url: String, rangeStart: Long?): ModelHttpResponse {
        val builder = Request.Builder().url(url)
        if (rangeStart != null && rangeStart > 0L) {
            builder.header("Range", "bytes=$rangeStart-")
        }
        val response = try {
            client.newCall(builder.build()).execute()
        } catch (t: Throwable) {
            throw IOException("Model download request failed: ${t.message ?: t::class.java.simpleName}", t)
        }
        val responseBody = response.body
            ?: run {
                response.close()
                throw IOException("Model download response has no body (HTTP ${response.code})")
            }
        val stream = responseBody.byteStream()
        val contentRangeTotal = response.header("Content-Range")
            ?.substringAfterLast('/')
            ?.trim()
            ?.toLongOrNull()
        return ModelHttpResponse(
            code = response.code,
            contentLength = responseBody.contentLength(),
            rangeTotal = contentRangeTotal,
            body = stream,
            onClose = { runCatching { response.close() } },
        )
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
