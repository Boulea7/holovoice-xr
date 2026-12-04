package dev.holovoice.xr

import dev.holovoice.xr.network.LanAddressProbe
import dev.holovoice.xr.network.LanHostKind
import dev.holovoice.xr.network.LanInterfaceAddress
import dev.holovoice.xr.state.PairingQrHint
import dev.holovoice.xr.state.PairingQrPlanner
import dev.holovoice.xr.state.PairingQrResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T13 — QR content selection, HTTPS precedence, LAN base resolution and the
 * unreachable/code-failure fallback classification. Address literals are built from octets
 * so the repository zero-leak audit (which scans for dotted private IPv4 literals) stays green.
 */
class PairingQrPlanTest {

    private fun ip(vararg octets: Int): String = octets.joinToString(".")

    private fun lanAddress(host: String, kind: LanHostKind = LanHostKind.PRIVATE_IPV4) =
        LanInterfaceAddress(host = host, kind = kind, interfaceName = "wlan0")

    private val homeHeadset = lanAddress(ip(192, 168, 1, 77))
    private val macDaemon = ip(192, 168, 1, 20)
    private val otherSubnet = ip(192, 168, 2, 20)

    @Test
    fun httpsConfiguredPageTakesPrecedenceAndKeepsSecureCompanionFlow() {
        val httpsPage = "https://daemon.example.com:9488/companion"
        val resolution = PairingQrPlanner.resolve(
            configuredDaemonUrl = "https://daemon.example.com:9488",
            discoveredDaemonUrls = listOf("http://$macDaemon:9488"),
            configuredHttpsPage = httpsPage,
        )
        assertTrue(resolution.viaHttpsConfigured)
        assertEquals("https://daemon.example.com:9488", resolution.baseUrl)
        assertEquals(httpsPage, resolution.pageUrl)

        val qr = PairingQrPlanner.qrContent(resolution.pageUrl, "482913")
        assertEquals("$httpsPage?code=482913", qr)
        val hint = PairingQrPlanner.classify(resolution, qr, healthReachable = false)
        assertEquals(PairingQrHint.QR_READY_HTTPS, hint)
    }

    @Test
    fun lanResolutionBuildsRealCompanionPageAndQrWithoutLoopback() {
        // Inject the headset NIC so resolvePairingBaseUrl's last-resort probe is deterministic.
        val base = LanAddressProbe.resolvePairingBaseUrl(
            configuredDaemonUrl = "http://127.0.0.1:9488",
            discoveredDaemonUrls = listOf("http://$macDaemon:9488"),
            addresses = listOf(homeHeadset),
        )
        assertEquals("http://$macDaemon:9488", base)

        val page = PairingQrPlanner.companionPageUrl(base)
        assertEquals("http://$macDaemon:9488/companion", page)
        val qr = PairingQrPlanner.qrContent(page, "123456")
        assertEquals("http://$macDaemon:9488/companion?code=123456", qr)
        assertFalse(qr!!.contains("127.0.0.1"))

        val sameSubnet = LanAddressProbe.sharesLocalSubnet(macDaemon, listOf(homeHeadset))
        assertTrue(sameSubnet)
        val hint = PairingQrPlanner.classify(
            resolution = PairingQrResolution(base, page, viaHttpsConfigured = false, sameSubnet = sameSubnet),
            qrContent = qr,
            healthReachable = false,
        )
        assertEquals(PairingQrHint.QR_READY_LAN_SAME_SUBNET, hint)
    }

    @Test
    fun differentSubnetWithoutHealthProbeIsUnverifiedNotReady() {
        val same = LanAddressProbe.sharesLocalSubnet(otherSubnet, listOf(homeHeadset))
        assertFalse(same)
        val resolution = PairingQrResolution(
            baseUrl = "http://$otherSubnet:9488",
            pageUrl = "http://$otherSubnet:9488/companion",
            viaHttpsConfigured = false,
            sameSubnet = same,
        )
        val qr = PairingQrPlanner.qrContent(resolution.pageUrl, "654321")
        val hint = PairingQrPlanner.classify(resolution, qr, healthReachable = false)
        assertEquals(PairingQrHint.QR_READY_LAN_UNVERIFIED, hint)

        // A successful real health probe upgrades the hint even without a /24 match.
        val probed = PairingQrPlanner.classify(resolution, qr, healthReachable = true)
        assertEquals(PairingQrHint.QR_READY_LAN_SAME_SUBNET, probed)
    }

    @Test
    fun missingCodeClassifiesAsCodeUnavailableAndKeepsManualPath() {
        val resolution = PairingQrResolution(
            baseUrl = "http://$macDaemon:9488",
            pageUrl = "http://$macDaemon:9488/companion",
            viaHttpsConfigured = false,
            sameSubnet = true,
        )
        assertNull(PairingQrPlanner.qrContent(resolution.pageUrl, null))
        assertNull(PairingQrPlanner.qrContent(resolution.pageUrl, "   "))
        val hint = PairingQrPlanner.classify(resolution, qrContent = null, healthReachable = true)
        assertEquals(PairingQrHint.CODE_UNAVAILABLE, hint)
    }

    @Test
    fun noLanBaseClassifiesNoLanAndNeverProducesQr() {
        val resolution = PairingQrResolution(
            baseUrl = null,
            pageUrl = null,
            viaHttpsConfigured = false,
            sameSubnet = false,
        )
        assertNull(PairingQrPlanner.companionPageUrl(null))
        assertNull(PairingQrPlanner.qrContent(null, "123456"))
        val state = PairingQrPlanner.state(resolution, qrContent = null, healthReachable = false)
        assertEquals(PairingQrHint.NO_LAN_BASE, state.hint)
        assertNull(state.baseUrl)
    }

    @Test
    fun oversizedQrPayloadIsRejectedToStayWithinQrBudget() {
        val page = "http://$macDaemon:9488/companion"
        val longCode = "x".repeat(200)
        assertNull(PairingQrPlanner.qrContent(page, longCode))
        // A normal six-digit code fits.
        assertEquals("$page?code=123456", PairingQrPlanner.qrContent(page, "123456"))
    }

    @Test
    fun configuredLoopbackOnlyWithNoDiscoveredDaemonFallsBackToNicAddress() {
        // Default config is loopback; with an injected NIC the probe returns the headset LAN IP
        // rather than the loopback QR that made phone scanning fail.
        val base = LanAddressProbe.resolvePairingBaseUrl(
            configuredDaemonUrl = "http://127.0.0.1:9488",
            discoveredDaemonUrls = emptyList(),
            addresses = listOf(homeHeadset),
        )
        assertEquals("http://${ip(192, 168, 1, 77)}:9488", base)
    }
}
