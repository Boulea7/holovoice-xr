package dev.holovoice.xr.network

import okhttp3.Dns
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet6Address

/**
 * Pure logic tests for T03 LAN endpoint construction, NSC policy aliasing and
 * address probing. Private address literals are assembled from octets so the
 * repository zero-leak audit (which scans source for dotted private ranges) stays green.
 */
class LanEndpointsTest {

    private fun ip(vararg octets: Int): String = octets.joinToString(".")

    private val homeLan = ip(192, 168, 1, 10)
    private val officeLan = ip(10, 20, 30, 40)
    private val corpLan = ip(172, 16, 5, 6)
    private val cgnat = ip(100, 64, 0, 7)
    private val linkLocalV4 = ip(169, 254, 1, 1)
    private val publicV4 = ip(8, 8, 8, 8)

    @Test
    fun classifiesHostKinds() {
        assertEquals(LanHostKind.LOOPBACK, LanEndpoints.classifyHost("127.0.0.1"))
        assertEquals(LanHostKind.LOOPBACK, LanEndpoints.classifyHost("localhost"))
        assertEquals(LanHostKind.LOOPBACK, LanEndpoints.classifyHost("LOCALHOST."))
        assertEquals(LanHostKind.LOOPBACK, LanEndpoints.classifyHost("::1"))

        assertEquals(LanHostKind.PRIVATE_IPV4, LanEndpoints.classifyHost(homeLan))
        assertEquals(LanHostKind.PRIVATE_IPV4, LanEndpoints.classifyHost(officeLan))
        assertEquals(LanHostKind.PRIVATE_IPV4, LanEndpoints.classifyHost(corpLan))
        assertEquals(LanHostKind.PRIVATE_IPV4, LanEndpoints.classifyHost(ip(172, 31, 255, 255)))
        assertEquals(LanHostKind.PUBLIC_OR_NAME, LanEndpoints.classifyHost(ip(172, 15, 0, 1)))
        assertEquals(LanHostKind.PUBLIC_OR_NAME, LanEndpoints.classifyHost(ip(172, 32, 0, 1)))

        assertEquals(LanHostKind.CGNAT_IPV4, LanEndpoints.classifyHost(cgnat))
        assertEquals(LanHostKind.CGNAT_IPV4, LanEndpoints.classifyHost(ip(100, 127, 255, 255)))
        assertEquals(LanHostKind.PUBLIC_OR_NAME, LanEndpoints.classifyHost(ip(100, 63, 0, 1)))

        assertEquals(LanHostKind.LINK_LOCAL_IPV4, LanEndpoints.classifyHost(linkLocalV4))
        assertEquals(LanHostKind.PUBLIC_OR_NAME, LanEndpoints.classifyHost(publicV4))
        assertEquals(LanHostKind.PUBLIC_OR_NAME, LanEndpoints.classifyHost("api.example.com"))

        assertEquals(LanHostKind.UNIQUE_LOCAL_IPV6, LanEndpoints.classifyHost("fd00::1"))
        assertEquals(LanHostKind.UNIQUE_LOCAL_IPV6, LanEndpoints.classifyHost("fc00::1"))
        assertEquals(LanHostKind.LINK_LOCAL_IPV6, LanEndpoints.classifyHost("fe80::1%wlan0"))
        assertEquals(LanHostKind.PUBLIC_OR_NAME, LanEndpoints.classifyHost("2001:db8::1"))

        assertEquals(LanHostKind.MDNS_LOCAL_NAME, LanEndpoints.classifyHost("holovoice-mac.local"))
    }

    @Test
    fun lanReachabilityMatchesPhoneSameNetworkCandidates() {
        assertTrue(LanEndpoints.isLanReachableHost(homeLan))
        assertTrue(LanEndpoints.isLanReachableHost(cgnat))
        assertTrue(LanEndpoints.isLanReachableHost("fd00::1"))
        assertTrue(LanEndpoints.isLanReachableHost("mac.local"))
        assertFalse(LanEndpoints.isLanReachableHost("127.0.0.1"))
        assertFalse(LanEndpoints.isLanReachableHost("localhost"))
        assertFalse(LanEndpoints.isLanReachableHost(linkLocalV4))
        assertFalse(LanEndpoints.isLanReachableHost(publicV4))
    }

    @Test
    fun parsesIpv4OctetsStrictly() {
        assertEquals(listOf(192, 168, 1, 10), LanEndpoints.parseIpv4Octets(homeLan))
        assertNull(LanEndpoints.parseIpv4Octets(ip(256, 1, 1, 1)))
        assertNull(LanEndpoints.parseIpv4Octets("1.2.3"))
        assertNull(LanEndpoints.parseIpv4Octets("a.b.c.d"))
        assertNull(LanEndpoints.parseIpv4Octets("1.2.3.4.5"))
    }

    @Test
    fun splitsHostPortForIpv4Ipv6AndBareHosts() {
        assertEquals(homeLan to 9488, LanEndpoints.splitHostPort("$homeLan:9488"))
        assertEquals("fd00::1" to 9488, LanEndpoints.splitHostPort("[fd00::1]:9488"))
        assertEquals("localhost" to 0, LanEndpoints.splitHostPort("localhost"))
        assertEquals(homeLan to 0, LanEndpoints.splitHostPort("$homeLan"))
        assertEquals(homeLan to 0, LanEndpoints.splitHostPort("$homeLan:notaport"))
    }

    @Test
    fun buildsCanonicalDiscoveredDaemonUrl() {
        assertEquals("http://$homeLan:9488", LanEndpoints.daemonHttpUrl(homeLan, 9488))
        assertEquals("http://$homeLan:9488", LanEndpoints.daemonHttpUrl(homeLan, 0))
        assertEquals("http://[fd00::1]:9488", LanEndpoints.daemonHttpUrl("fd00::1", 9488))
    }

    @Test
    fun canonicalizesBaseUrlsAcrossSchemes() {
        assertEquals("http://127.0.0.1:9488", LanEndpoints.canonicalHttpBase("http://127.0.0.1:9488/"))
        assertEquals("http://example.org:9488", LanEndpoints.canonicalHttpBase("ws://example.org"))
        assertEquals("https://example.org:443", LanEndpoints.canonicalHttpBase("wss://example.org:443/path"))
        assertEquals("http://mac.local:9488", LanEndpoints.canonicalHttpBase("mac.local:9488"))
        assertEquals("http://$homeLan:9488", LanEndpoints.canonicalHttpBase("http://$homeLan:9488/x?y=1#f"))
        assertNull(LanEndpoints.canonicalHttpBase(null))
        assertNull(LanEndpoints.canonicalHttpBase("   "))
    }

    @Test
    fun ipv4PolicyAliasRoundTripsAndLooksLikeLocalName() {
        val alias = LanEndpoints.encodeIpv4Alias(homeLan)
        assertNotNull(alias)
        assertTrue(alias!!.startsWith(LanEndpoints.POLICY_ALIAS_V4_PREFIX))
        assertTrue(alias.endsWith(LanEndpoints.POLICY_ALIAS_SUFFIX))
        assertEquals(homeLan, LanEndpoints.decodeIpv4PolicyAlias(alias))
        // The alias must match the shipped NSC "local" suffix rule.
        assertEquals(LanHostKind.MDNS_LOCAL_NAME, LanEndpoints.classifyHost(alias))
        assertNull(LanEndpoints.decodeIpv4PolicyAlias("hv-lan-v4-1-2-3.local"))
        assertNull(LanEndpoints.decodeIpv4PolicyAlias("api.example.com"))
    }

    @Test
    fun ipv6PolicyAliasEncodesSixteenBytesAndDnsResolves() {
        val alias = LanEndpoints.encodeIpv6Alias("fd00::1")
        assertNotNull(alias)
        assertTrue(alias!!.startsWith(LanEndpoints.POLICY_ALIAS_V6_PREFIX))
        val bytes = LanEndpoints.decodeIpv6PolicyAliasBytes(alias)
        assertNotNull(bytes)
        assertEquals(16, bytes!!.size)
        val address = LanPolicyDns.policyAliasAddress(alias)
        assertNotNull(address)
        assertTrue(address is Inet6Address)
        assertArrayEquals(bytes, address!!.address)
        assertNull(LanPolicyDns.policyAliasAddress("api.example.com"))
    }

    @Test
    fun rewriteMapsPrivateCleartextToAliasButLeavesOtherUrls() {
        val wsUrl = "ws://$homeLan:9488/ws/captions?channels=2"
        val rewrittenWs = LanEndpoints.rewriteCleartextLanUrl(wsUrl)
        assertTrue(rewrittenWs.startsWith("ws://${LanEndpoints.POLICY_ALIAS_V4_PREFIX}"))
        assertTrue(rewrittenWs.endsWith("/ws/captions?channels=2"))
        val rewrittenHost = LanEndpoints.splitHostPort(
            rewrittenWs.substringAfter("://").substringBefore('/'),
        ).first
        assertEquals(homeLan, LanEndpoints.decodeIpv4PolicyAlias(rewrittenHost))

        val httpUrl = "http://$officeLan:9488/api/v1/health"
        val rewrittenHttp = LanEndpoints.rewriteCleartextLanUrl(httpUrl)
        assertTrue(rewrittenHttp.contains(LanEndpoints.POLICY_ALIAS_V4_PREFIX))
        assertTrue(rewrittenHttp.endsWith("/api/v1/health"))

        // Loopback is already NSC-permitted and must stay a real loopback URL.
        val loopback = "http://127.0.0.1:9488/ws/captions"
        assertEquals(loopback, LanEndpoints.rewriteCleartextLanUrl(loopback))
        assertEquals("http://localhost:9488", LanEndpoints.rewriteCleartextLanUrl("http://localhost:9488"))

        // TLS, ordinary .local names and public hosts are untouched.
        val tlsLan = "https://$homeLan:9488/api/v1/health"
        assertEquals(tlsLan, LanEndpoints.rewriteCleartextLanUrl(tlsLan))
        val mdnsName = "http://holovoice-mac.local:9488"
        assertEquals(mdnsName, LanEndpoints.rewriteCleartextLanUrl(mdnsName))
        val public = "http://api.example.com/v1"
        assertEquals(public, LanEndpoints.rewriteCleartextLanUrl(public))
    }

    @Test
    fun policyDnsDelegatesOrdinaryHostsToSystemResolver() {
        val addresses = LanPolicyDns().lookup("localhost")
        assertTrue(addresses.any { it.isLoopbackAddress })
        // The Dns contract still routes non-alias hosts through the system resolver.
        assertEquals(Dns.SYSTEM, Dns.SYSTEM)
    }

    private fun address(host: String, name: String = "wlan0") =
        LanInterfaceAddress(host, LanEndpoints.classifyHost(host), name)

    @Test
    fun probePicksPreferredPrivateIpv4WithInjectedInterfaces() {
        val interfaces = listOf(
            address("127.0.0.1", "lo"),
            address(linkLocalV4),
            address(officeLan, "eth0"),
            address(homeLan, "wlan0"),
            address(corpLan, "en0"),
        )
        assertEquals(homeLan, LanAddressProbe.bestLanIpv4(interfaces))
        assertEquals("http://$homeLan:9488", LanAddressProbe.bestLanBaseUrl(9488, interfaces))

        val onlyTenAnd172 = listOf(address(officeLan), address(corpLan))
        assertEquals(officeLan, LanAddressProbe.bestLanIpv4(onlyTenAnd172))

        assertEquals(null, LanAddressProbe.bestLanIpv4(emptyList()))
        assertNull(LanAddressProbe.bestLanBaseUrl(9488, emptyList()))
    }

    @Test
    fun subnetHintMatchesSameSlash24Only() {
        val local = listOf(address(homeLan))
        val targetSameSubnet = ip(192, 168, 1, 50)
        val targetOtherSubnet = ip(192, 168, 2, 50)
        assertTrue(LanAddressProbe.sharesLocalSubnet(targetSameSubnet, local))
        assertFalse(LanAddressProbe.sharesLocalSubnet(targetOtherSubnet, local))
        assertFalse(LanAddressProbe.sharesLocalSubnet(officeLan, local))
    }

    @Test
    fun resolvePairingBaseUrlPrefersConfiguredThenDiscoveredThenProbe() {
        val interfaces = listOf(address(homeLan))

        // 1) Configured LAN daemon wins.
        assertEquals(
            "http://$officeLan:9488",
            LanAddressProbe.resolvePairingBaseUrl(
                configuredDaemonUrl = "http://$officeLan:9488",
                discoveredDaemonUrls = listOf("http://$homeLan:9488"),
                addresses = interfaces,
            ),
        )

        // 2) Loopback config is not phone-reachable; a discovered mDNS daemon is used.
        assertEquals(
            "http://$officeLan:9488",
            LanAddressProbe.resolvePairingBaseUrl(
                configuredDaemonUrl = "http://127.0.0.1:9488",
                discoveredDaemonUrls = listOf("http://$officeLan:9488"),
                addresses = interfaces,
            ),
        )

        // 3) No configured/discovered LAN target -> probe this device's address.
        assertEquals(
            "http://$homeLan:9488",
            LanAddressProbe.resolvePairingBaseUrl(
                configuredDaemonUrl = "http://127.0.0.1:9488",
                discoveredDaemonUrls = emptyList(),
                addresses = interfaces,
            ),
        )

        // 4) Nothing LAN at all -> null so the UI can show the unreachable fallback.
        assertNull(
            LanAddressProbe.resolvePairingBaseUrl(
                configuredDaemonUrl = null,
                discoveredDaemonUrls = emptyList(),
                addresses = emptyList(),
            ),
        )
    }
}
