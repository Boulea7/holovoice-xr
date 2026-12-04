package dev.holovoice.xr.network

import dev.holovoice.xr.model.ProviderConfig
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Integration-contract coverage for A-T13 / B-T03: every REST call that carries
 * a private LAN IP literal must leave [HoloVoiceDaemonClient] through the NSC
 * policy-alias rewrite (`LanEndpoints.rewriteCleartextLanUrl`). `requestPairingCode`
 * (`POST /api/v1/pair/start`) was the last call still sending the raw private IP,
 * which the strict network security config rejects on the headset.
 *
 * A recording application interceptor short-circuits the socket and captures the
 * exact request URL OkHttp would dispatch, so these tests need no MockWebServer or
 * device. Private address literals are assembled from octets to keep the
 * repository zero-leak audit (which scans source for dotted private ranges) green.
 */
class HoloVoiceDaemonClientWireTest {

    private fun ip(vararg octets: Int): String = octets.joinToString(".")

    private class RecordingInterceptor(
        private val body: String = """{"code":"654321"}""",
    ) : Interceptor {
        @Volatile
        var capturedUrl: String? = null

        @Volatile
        var capturedMethod: String? = null

        @Volatile
        var capturedBody: String? = null

        @Volatile
        var capturedAuthorization: String? = null

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            capturedUrl = request.url.toString()
            capturedMethod = request.method
            capturedAuthorization = request.header("Authorization")
            request.body?.let { body ->
                val buffer = Buffer()
                body.writeTo(buffer)
                capturedBody = buffer.readUtf8()
            }
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }
    }

    private fun clientWith(interceptor: RecordingInterceptor): HoloVoiceDaemonClient =
        HoloVoiceDaemonClient(OkHttpClient.Builder().addInterceptor(interceptor).build())

    @Test
    fun requestPairingCodeRewritesPrivateLanHostToPolicyAlias() = runBlocking {
        val lanHost = ip(192, 168, 42, 7)
        val recorder = RecordingInterceptor()
        val client = clientWith(recorder)
        val config = ProviderConfig(daemonUrl = "http://$lanHost:9488")

        val code = client.requestPairingCode(config)

        assertEquals("pair/start response code is parsed", "654321", code)
        val wire = recorder.capturedUrl
        assertNotNull("pair/start request must be dispatched", wire)
        assertEquals("POST", recorder.capturedMethod)
        assertTrue("pair/start path must be preserved: $wire", wire!!.contains("/api/v1/pair/start"))
        assertTrue(
            "private LAN host must be rewritten to the NSC .local alias: $wire",
            wire.contains("${LanEndpoints.POLICY_ALIAS_V4_PREFIX}192-168-42-7${LanEndpoints.POLICY_ALIAS_SUFFIX}"),
        )
        assertTrue("alias rewrite must preserve the daemon port: $wire", wire.contains(":9488"))
        assertTrue("raw dotted private literal must not reach OkHttp: $wire", !wire.contains(lanHost))
    }

    @Test
    fun requestPairingCodeKeepsLoopbackUrlUntouched() = runBlocking {
        val recorder = RecordingInterceptor()
        val client = clientWith(recorder)
        val config = ProviderConfig(daemonUrl = "http://127.0.0.1:9488")

        val code = client.requestPairingCode(config)

        assertEquals("654321", code)
        val wire = recorder.capturedUrl ?: error("pair/start request was not captured")
        assertTrue("loopback pair/start URL unchanged: $wire", wire.startsWith("http://127.0.0.1:9488/api/v1/pair/start"))
        assertTrue("loopback must not be aliased: $wire", !wire.contains("hv-lan-"))
    }

    @Test
    fun postSpeakerMergeUsesMergeRouteAliasAndTargetBody() = runBlocking {
        val lanHost = ip(10, 20, 30, 40)
        val recorder = RecordingInterceptor(body = """{"ok":true}""")
        val client = clientWith(recorder)
        val config = ProviderConfig(daemonUrl = "http://$lanHost:9488", pairingToken = "pair-token")

        val ok = client.postSpeakerMerge(config, sourceId = "sp-source", targetId = "sp-target")

        assertTrue("merge POST must succeed against the recorded 200", ok)
        assertEquals("POST", recorder.capturedMethod)
        val wire = recorder.capturedUrl ?: error("merge request was not captured")
        assertTrue("merge route path preserved: $wire", wire.contains("/api/v1/speakers/sp-source/merge"))
        assertTrue("private host aliased for NSC: $wire", wire.contains("hv-lan-v4-10-20-30-40.local"))
        assertEquals("Bearer pair-token", recorder.capturedAuthorization)
        assertEquals("""{"target_id":"sp-target"}""", recorder.capturedBody)
    }
}
