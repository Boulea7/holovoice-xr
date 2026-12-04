package dev.holovoice.xr.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * T03 policy alignment test. Parses the SHIPPED `res/xml/network_security_config.xml`
 * and evaluates it with a small matcher that mirrors AOSP ApplicationConfig's
 * getConfigForHostname rules (exact host match, else longest ".suffix" subdomain
 * rule, else base-config). This proves the URL construction/rewrite produced by
 * [LanEndpoints] is actually permitted by the config the platform enforces in OkHttp.
 *
 * Real-device connectivity through the platform policy is verified in T06.
 */
class NetworkSecurityConfigPolicyTest {

    private fun ip(vararg octets: Int): String = octets.joinToString(".")

    private data class DomainRule(val host: String, val includeSubdomains: Boolean, val cleartext: Boolean)

    private data class NscPolicy(val baseCleartext: Boolean, val rules: List<DomainRule>) {
        // Mirrors android.security.net.config.ApplicationConfig.getConfigForHostname.
        fun allowsCleartext(rawHost: String): Boolean {
            val host = rawHost.lowercase().trimEnd('.')
            var best: DomainRule? = null
            for (rule in rules) {
                val pattern = rule.host.lowercase()
                if (pattern == host) return rule.cleartext
                if (rule.includeSubdomains &&
                    host.endsWith(pattern) &&
                    host.length - pattern.length - 1 >= 0 &&
                    host[host.length - pattern.length - 1] == '.'
                ) {
                    if (best == null || pattern.length > best!!.host.length) best = rule
                }
            }
            return best?.cleartext ?: baseCleartext
        }
    }

    private fun loadShippedPolicy(): NscPolicy {
        val xml = locateNscXml()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml)
        val root = doc.documentElement
        assertEquals("network-security-config", root.tagName)

        var baseCleartext = true // platform default for old targets; the XML sets it explicitly
        val rules = mutableListOf<DomainRule>()
        val nodes = root.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType != org.w3c.dom.Node.ELEMENT_NODE) continue
            val element = node as Element
            when (element.tagName) {
                "base-config" -> baseCleartext = element.getAttribute("cleartextTrafficPermitted") == "true"
                "domain-config" -> {
                    val cleartext = element.getAttribute("cleartextTrafficPermitted") == "true"
                    val domains = element.getElementsByTagName("domain")
                    for (j in 0 until domains.length) {
                        val domain = domains.item(j) as Element
                        // AOSP XmlConfigSource.parseDomain reads the hostname from the
                        // element text and includeSubdomains from the attribute.
                        rules += DomainRule(
                            host = domain.textContent.trim(),
                            includeSubdomains = domain.getAttribute("includeSubdomains") == "true",
                            cleartext = cleartext,
                        )
                    }
                }
            }
        }
        return NscPolicy(baseCleartext, rules)
    }

    private fun locateNscXml(): File {
        val candidates = mutableListOf<File>()
        candidates += File("src/main/res/xml/network_security_config.xml")
        var dir = File(System.getProperty("user.dir"))
        repeat(6) {
            candidates += File(dir, "android/app/src/main/res/xml/network_security_config.xml")
            candidates += File(dir, "app/src/main/res/xml/network_security_config.xml")
            dir = dir.parentFile ?: return@repeat
        }
        return candidates.firstOrNull { it.isFile }
            ?: error("network_security_config.xml not found from user.dir=${System.getProperty("user.dir")}")
    }

    @Test
    fun shippedConfigKeepsStrictBaseAndAllowsLoopbackAndLocalSuffix() {
        val policy = loadShippedPolicy()

        assertFalse("base-config must stay cleartext-disabled for cloud endpoints", policy.baseCleartext)

        assertTrue(policy.allowsCleartext("127.0.0.1"))
        assertTrue(policy.allowsCleartext("localhost"))
        assertTrue(policy.allowsCleartext("localhost."))
        assertTrue(policy.allowsCleartext("holovoice-mac.local"))

        // Public and raw private IP literals fall through to the strict base config.
        assertFalse(policy.allowsCleartext("api.example.com"))
        assertFalse(policy.allowsCleartext(ip(192, 168, 1, 20)))
        assertFalse(policy.allowsCleartext(ip(10, 0, 0, 20)))
        assertFalse(policy.allowsCleartext(ip(172, 16, 0, 20)))
    }

    @Test
    fun rewrittenLanAliasHostsArePermittedByShippedConfig() {
        val policy = loadShippedPolicy()
        val lanAddresses = listOf(
            ip(192, 168, 1, 10),
            ip(10, 20, 30, 40),
            ip(172, 31, 250, 250),
            ip(100, 64, 10, 20),
        )
        for (lanIp in lanAddresses) {
            val rawUrl = "http://$lanIp:9488/ws/captions?channels=1"
            val rewritten = LanEndpoints.rewriteCleartextLanUrl(rawUrl)
            // OkHttp's NSC check uses HttpUrl.host(), i.e. authority without port.
            val transportHost = LanEndpoints.splitHostPort(
                rewritten.substringAfter("://").substringBefore('/'),
            ).first
            assertTrue(
                "rewritten host $transportHost for $lanIp must be cleartext-permitted",
                policy.allowsCleartext(transportHost),
            )
            // And the DNS adapter maps that exact transport host back to the real IP.
            val resolved = LanPolicyDns.policyAliasAddress(transportHost)
            assertNotNull(resolved)
            assertEquals(lanIp, resolved!!.hostAddress)
        }

        // IPv6 alias path as well.
        val v6Url = "ws://[fd00::42]:9488/ws/captions"
        val rewrittenV6 = LanEndpoints.rewriteCleartextLanUrl(v6Url)
        val v6Host = LanEndpoints.splitHostPort(
            rewrittenV6.substringAfter("://").substringBefore('/'),
        ).first
        assertTrue(policy.allowsCleartext(v6Host))
        assertNotNull(LanPolicyDns.policyAliasAddress(v6Host))
    }

    @Test
    fun loopbackUrlsNeedNoRewriteAndRemainPermitted() {
        val policy = loadShippedPolicy()
        val loopbackUrl = "http://127.0.0.1:9488/ws/captions"
        assertEquals(loopbackUrl, LanEndpoints.rewriteCleartextLanUrl(loopbackUrl))
        val host = LanEndpoints.splitHostPort(
            loopbackUrl.substringAfter("://").substringBefore('/'),
        ).first
        assertTrue(policy.allowsCleartext(host))
    }
}
