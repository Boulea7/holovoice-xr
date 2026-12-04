package dev.holovoice.xr.network

import okhttp3.Dns
import java.net.InetAddress

/**
 * OkHttp [Dns] that resolves the deterministic NSC policy aliases produced by
 * [LanEndpoints.rewriteCleartextLanUrl] back to the real LAN IP literal.
 *
 * The network security config permits cleartext only for the loopback domains and
 * the `.local` suffix (no CIDR rules for private IPv4 literals), so private-LAN
 * daemon requests ride under an `hv-lan-*-.local` host that this resolver maps to
 * the actual discovered address. All other hostnames use the system resolver.
 */
class LanPolicyDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        policyAliasAddress(hostname)?.let { return listOf(it) }
        return Dns.SYSTEM.lookup(hostname)
    }

    companion object {
        /** Returns the real [InetAddress] for a policy alias, or null for ordinary hosts. */
        fun policyAliasAddress(hostname: String): InetAddress? {
            val ipv4 = LanEndpoints.decodeIpv4PolicyAlias(hostname)
            if (ipv4 != null) {
                return runCatching { InetAddress.getByName(ipv4) }.getOrNull()
            }
            val ipv6Bytes = LanEndpoints.decodeIpv6PolicyAliasBytes(hostname)
            if (ipv6Bytes != null) {
                return runCatching { InetAddress.getByAddress(ipv6Bytes) }.getOrNull()
            }
            return null
        }
    }
}
