package dev.holovoice.xr.network

import java.net.NetworkInterface

/**
 * Classification of a network host literal or DNS name used by LAN daemon addressing.
 *
 * The ranges are evaluated numerically so this file never contains dotted private
 * address literals (the repository zero-leak audit scans source for them).
 */
enum class LanHostKind {
    /** Loopback: 127.0.0.0/8, ::1, localhost. Already allowed by the NSC loopback rule. */
    LOOPBACK,

    /** RFC1918 private IPv4: 10/8, 172.16/12, 192.168/16 — the normal mDNS LAN case. */
    PRIVATE_IPV4,

    /** Carrier-grade NAT 100.64/10, seen on some guest/carrier networks. */
    CGNAT_IPV4,

    /** Link-local IPv4 169.254/16 (APIPA). Not usable for phone QR pairing. */
    LINK_LOCAL_IPV4,

    /** IPv6 unique local addresses fc00::/7. */
    UNIQUE_LOCAL_IPV6,

    /** IPv6 link-local fe80::/10 (often with a zone id). */
    LINK_LOCAL_IPV6,

    /** mDNS name ending in .local. */
    MDNS_LOCAL_NAME,

    /** Public IP literal or ordinary DNS name. */
    PUBLIC_OR_NAME,
}

/**
 * Pure, JVM-testable LAN endpoint logic: host classification, daemon base-URL
 * canonicalization, the NSC policy-alias encoding used to make private-IP mDNS
 * addresses reachable under the strict network security config, and local
 * interface address probing for the pairing QR (consumed by partition A's T13).
 *
 * The Android network security config matches domain rules by exact host or
 * ".suffix" only and has no CIDR/range rule for IPv4 literals (verified against
 * AOSP ApplicationConfig). The headset's OkHttp stack enforces that policy per
 * request host, so cleartext requests to a private IP literal would be rejected
 * while base-config stays `cleartextTrafficPermitted="false"`. The transport layer
 * therefore rewrites private LAN IP URLs to a deterministic `hv-lan-*-.local`
 * alias that the shipped `local` domain rule permits; [LanPolicyDns] maps the
 * alias back to the real IP at connect time. Phone-facing QR URLs keep the real
 * LAN address (the phone browser is not subject to the headset NSC).
 */
object LanEndpoints {
    const val DEFAULT_DAEMON_PORT = 9488

    const val POLICY_ALIAS_SUFFIX = ".local"
    const val POLICY_ALIAS_V4_PREFIX = "hv-lan-v4-"
    const val POLICY_ALIAS_V6_PREFIX = "hv-lan-v6-"

    /** Classifies [rawHost], accepting bracketed IPv6 and a trailing DNS dot. */
    fun classifyHost(rawHost: String): LanHostKind {
        val host = rawHost.trim().trimEnd('.').removeSurrounding("[", "]")
        if (host.isEmpty()) return LanHostKind.PUBLIC_OR_NAME
        if (host.equals("localhost", ignoreCase = true)) return LanHostKind.LOOPBACK

        parseIpv4Octets(host)?.let { octets ->
            val a = octets[0]
            val b = octets[1]
            return when {
                a == 127 -> LanHostKind.LOOPBACK
                a == 10 -> LanHostKind.PRIVATE_IPV4
                a == 192 && b == 168 -> LanHostKind.PRIVATE_IPV4
                a == 172 && b in 16..31 -> LanHostKind.PRIVATE_IPV4
                a == 100 && b in 64..127 -> LanHostKind.CGNAT_IPV4
                a == 169 && b == 254 -> LanHostKind.LINK_LOCAL_IPV4
                else -> LanHostKind.PUBLIC_OR_NAME
            }
        }

        if (host.contains(':')) {
            val addr = host.substringBefore('%')
            return when {
                addr.equals("::1", ignoreCase = true) ||
                    addr.equals("0:0:0:0:0:0:0:1", ignoreCase = true) -> LanHostKind.LOOPBACK
                addr.startsWith("fe80", ignoreCase = true) ||
                    addr.startsWith("fec0", ignoreCase = true) -> LanHostKind.LINK_LOCAL_IPV6
                addr.startsWith("fc", ignoreCase = true) ||
                    addr.startsWith("fd", ignoreCase = true) -> LanHostKind.UNIQUE_LOCAL_IPV6
                else -> LanHostKind.PUBLIC_OR_NAME
            }
        }

        if (host.endsWith(POLICY_ALIAS_SUFFIX, ignoreCase = true)) return LanHostKind.MDNS_LOCAL_NAME
        return LanHostKind.PUBLIC_OR_NAME
    }

    /** True for addresses a phone on the same LAN could plausibly reach. */
    fun isLanReachableHost(rawHost: String): Boolean = when (classifyHost(rawHost)) {
        LanHostKind.PRIVATE_IPV4,
        LanHostKind.CGNAT_IPV4,
        LanHostKind.UNIQUE_LOCAL_IPV6,
        LanHostKind.MDNS_LOCAL_NAME,
        -> true
        else -> false
    }

    /** Returns the four decimal octets of an IPv4 literal, or null if not an IPv4 literal. */
    fun parseIpv4Octets(host: String): List<Int>? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = parts.map { part ->
            if (part.isEmpty() || part.any { !it.isDigit() }) return null
            val value = part.toInt()
            if (value !in 0..255) return null
            value
        }
        return octets
    }

    /**
     * Splits an authority (`host:port`, `[ipv6]:port`, or bare host) into host and
     * port. Port is 0 when absent or invalid; callers apply their own default.
     * Userinfo (if any) is stripped.
     */
    fun splitHostPort(authority: String): Pair<String, Int> {
        val hostPort = authority.substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@')
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close > 0) {
                val host = hostPort.substring(1, close)
                val port = hostPort.substring(close + 1).removePrefix(":").toIntOrNull()
                    ?.takeIf { it in 1..65535 } ?: 0
                return host to port
            }
        }
        val lastColon = hostPort.lastIndexOf(':')
        if (lastColon > 0) {
            val host = hostPort.substring(0, lastColon)
            val port = hostPort.substring(lastColon + 1).toIntOrNull()
                ?.takeIf { it in 1..65535 } ?: 0
            return host to port
        }
        return hostPort to 0
    }

    /** Formats an IP literal for use in a URL authority (brackets IPv6). */
    fun formatAuthorityHost(host: String): String =
        if (host.contains(':')) "[${host.trim('[', ']')}]" else host

    /** Builds the canonical `http://host:port` URL for an mDNS-resolved daemon endpoint. */
    fun daemonHttpUrl(host: String, port: Int, defaultPort: Int = DEFAULT_DAEMON_PORT): String {
        val resolvedPort = port.takeIf { it in 1..65535 } ?: defaultPort
        return "http://${formatAuthorityHost(host)}:$resolvedPort"
    }

    /**
     * Canonicalizes a daemon base URL to an absolute `http(s)://host[:port]` origin,
     * accepting `http(s)://`, `ws(s)://`, bare `host`, `host:port`, and bracketed
     * IPv6. Paths, queries, fragments and credentials are dropped. Returns null when
     * the input is blank or the host cannot be parsed.
     */
    fun canonicalHttpBase(raw: String?, defaultPort: Int = DEFAULT_DAEMON_PORT): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        val scheme = when {
            trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("wss://", ignoreCase = true) -> "https"
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("ws://", ignoreCase = true) -> "http"
            else -> "http"
        }
        val withoutScheme = trimmed.substringAfter("://", trimmed)
        val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isBlank()) return null
        val (host, port) = splitHostPort(authority)
        if (host.isBlank()) return null
        val resolvedPort = port.takeIf { it in 1..65535 } ?: defaultPort
        return "$scheme://${formatAuthorityHost(host)}:$resolvedPort"
    }

    /** Deterministic NSC policy alias for a private LAN host, or null when no alias is needed. */
    fun policyAliasForHost(host: String): String? = when (classifyHost(host)) {
        LanHostKind.PRIVATE_IPV4, LanHostKind.CGNAT_IPV4 -> encodeIpv4Alias(host)
        LanHostKind.UNIQUE_LOCAL_IPV6, LanHostKind.LINK_LOCAL_IPV6 -> encodeIpv6Alias(host)
        else -> null
    }

    /** Encodes an IPv4 literal as `hv-lan-v4-o-o-o-o.local`; null if not an IPv4 literal. */
    fun encodeIpv4Alias(host: String): String? {
        val octets = parseIpv4Octets(host.trim().trimEnd('.')) ?: return null
        return POLICY_ALIAS_V4_PREFIX + octets.joinToString("-") + POLICY_ALIAS_SUFFIX
    }

    /** Encodes an IPv6 literal as `hv-lan-v6-<32 hex>.local`; null if it cannot be parsed. */
    fun encodeIpv6Alias(host: String): String? {
        val literal = host.trim().trimEnd('.').removeSurrounding("[", "]").substringBefore('%')
        if (!literal.contains(':')) return null
        val bytes = runCatching { java.net.InetAddress.getByName(literal).address }.getOrNull()
            ?: return null
        if (bytes.size != 16) return null
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return POLICY_ALIAS_V6_PREFIX + hex + POLICY_ALIAS_SUFFIX
    }

    /**
     * Rewrites a cleartext `http://`/`ws://` URL whose host is a private LAN IP
     * literal into the NSC policy-alias form. Loopback, localhost, `.local` names,
     * public hosts and all TLS URLs are returned unchanged. The path/query/fragment
     * and port are preserved.
     */
    fun rewriteCleartextLanUrl(rawUrl: String): String {
        val url = rawUrl.trim()
        val scheme = when {
            url.startsWith("http://", ignoreCase = true) -> "http"
            url.startsWith("ws://", ignoreCase = true) -> "ws"
            else -> return url
        }
        val prefixLen = scheme.length + 3
        val rest = url.substring(prefixLen)
        val delimiter = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        val authority = if (delimiter < 0) rest else rest.substring(0, delimiter)
        val tail = if (delimiter < 0) "" else rest.substring(delimiter)
        val (host, port) = splitHostPort(authority)
        val alias = policyAliasForHost(host) ?: return url
        val portPart = if (port > 0) ":$port" else ""
        return "$scheme://$alias$portPart$tail"
    }

    /** Decodes an IPv4 policy alias back to its dotted literal, or null. */
    fun decodeIpv4PolicyAlias(aliasHost: String): String? {
        val label = aliasHost.lowercase().trimEnd('.')
        if (!label.startsWith(POLICY_ALIAS_V4_PREFIX) || !label.endsWith(POLICY_ALIAS_SUFFIX)) return null
        val body = label.removePrefix(POLICY_ALIAS_V4_PREFIX).removeSuffix(POLICY_ALIAS_SUFFIX)
        val octets = body.split("-")
        if (octets.size != 4) return null
        val values = octets.map { it.toIntOrNull() ?: return null }
        if (values.any { it !in 0..255 }) return null
        return values.joinToString(".")
    }

    /** Decodes an IPv6 policy alias back to its 16 raw address bytes, or null. */
    fun decodeIpv6PolicyAliasBytes(aliasHost: String): ByteArray? {
        val label = aliasHost.lowercase().trimEnd('.')
        if (!label.startsWith(POLICY_ALIAS_V6_PREFIX) || !label.endsWith(POLICY_ALIAS_SUFFIX)) return null
        val hex = label.removePrefix(POLICY_ALIAS_V6_PREFIX).removeSuffix(POLICY_ALIAS_SUFFIX)
        if (hex.length != 32 || hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
        return ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}

/** One enumerated local interface address, kept as data so selection is unit-testable. */
data class LanInterfaceAddress(
    val host: String,
    val kind: LanHostKind,
    val interfaceName: String?,
)

/**
 * Probes the headset's own network interfaces for the LAN-reachable address that
 * should be embedded in the pairing QR so a phone on the same Wi-Fi can open the
 * daemon companion page. The enumeration seam is injectable for JVM tests.
 */
object LanAddressProbe {
    /** Enumerates addresses on up, non-loopback interfaces. Never throws. */
    fun enumerate(): List<LanInterfaceAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { iface ->
                iface.inetAddresses.toList().mapNotNull { addr ->
                    val host = addr.hostAddress?.substringBefore('%') ?: return@mapNotNull null
                    LanInterfaceAddress(host, LanEndpoints.classifyHost(host), iface.name)
                }
            }
    }.getOrDefault(emptyList())

    /**
     * Picks the best RFC1918 IPv4 for phone pairing: common home `192.168`
     * prefixes first, then `10`, then `172.16/12`; ties keep enumeration order.
     */
    fun bestLanIpv4(addresses: List<LanInterfaceAddress> = enumerate()): String? {
        val candidates = addresses
            .filter { it.kind == LanHostKind.PRIVATE_IPV4 }
            .map { it.host }
        return candidates.minByOrNull { ipv4Preference(it) }
    }

    private fun ipv4Preference(host: String): Int {
        val octets = LanEndpoints.parseIpv4Octets(host) ?: return 99
        return when (octets[0]) {
            192 -> 0
            10 -> 1
            172 -> 2
            else -> 3
        }
    }

    /** Returns a real `http://<best LAN IPv4>:<port>` base URL for the QR, or null. */
    fun bestLanBaseUrl(
        port: Int = LanEndpoints.DEFAULT_DAEMON_PORT,
        addresses: List<LanInterfaceAddress> = enumerate(),
    ): String? = bestLanIpv4(addresses)?.let { LanEndpoints.daemonHttpUrl(it, port) }

    /**
     * Whether [host] shares a local IPv4 /24 subnet with one of [addresses].
     * This is a cheap same-network hint for the pairing QR reachability state; it
     * is not a substitute for an actual health probe. IPv6/name hosts return false.
     */
    fun sharesLocalSubnet(host: String, addresses: List<LanInterfaceAddress> = enumerate()): Boolean {
        val target = LanEndpoints.parseIpv4Octets(host.trim().trimEnd('.')) ?: return false
        return addresses.any { local ->
            val octets = LanEndpoints.parseIpv4Octets(local.host) ?: return@any false
            octets[0] == target[0] && octets[1] == target[1] && octets[2] == target[2]
        }
    }

    /**
     * Resolves the pairing base URL for the phone QR. The QR points at the daemon
     * (usually the Mac/LAN host discovered over mDNS), so preference order is:
     * 1. the configured daemon URL when its host is itself LAN-reachable (the user
     *    selected an mDNS daemon or typed a LAN address);
     * 2. a LAN-reachable URL from the discovered mDNS daemon list;
     * 3. this device's own best LAN address (last resort for headset-hosted links).
     * Returns null only when no LAN address is available; the caller then shows the
     * unreachable/fallback state (partition A's T13).
     */
    fun resolvePairingBaseUrl(
        configuredDaemonUrl: String?,
        discoveredDaemonUrls: List<String> = emptyList(),
        port: Int = LanEndpoints.DEFAULT_DAEMON_PORT,
        addresses: List<LanInterfaceAddress> = enumerate(),
    ): String? {
        LanEndpoints.canonicalHttpBase(configuredDaemonUrl, port)?.let { canonical ->
            val (host, _) = LanEndpoints.splitHostPort(canonical.substringAfter("://").substringBefore('/'))
            if (LanEndpoints.isLanReachableHost(host)) return canonical
        }
        discoveredDaemonUrls.forEach { candidate ->
            LanEndpoints.canonicalHttpBase(candidate, port)?.let { canonical ->
                val (host, _) = LanEndpoints.splitHostPort(canonical.substringAfter("://").substringBefore('/'))
                if (LanEndpoints.isLanReachableHost(host)) return canonical
            }
        }
        return bestLanBaseUrl(port, addresses)
    }
}
