package dev.holovoice.xr.state

import dev.holovoice.xr.network.LanAddressProbe
import dev.holovoice.xr.network.LanEndpoints
import java.net.URLEncoder

/**
 * T13 — trust model and pure planning for the phone companion QR sheet.
 *
 * The old QR was assembled from the configured daemon URL, which defaulted to a loopback
 * address (`http://127.0.0.1:9488`) and was therefore unreachable from a phone. T13 resolves
 * the QR base through partition B's T03 contract ([LanAddressProbe]): configured LAN URL ->
 * mDNS-discovered LAN URL -> headset NIC best RFC1918 address. Loopback is never encoded.
 * The six-digit pairing code entered in Speech and translation remains the primary path.
 */
enum class PairingQrHint {
    /** QR built over plaintext LAN HTTP and the base shares the headset's /24 (or health probe ok). */
    QR_READY_LAN_SAME_SUBNET,
    /** QR built over a LAN base but the same-subnet hint is negative and no health probe succeeded. */
    QR_READY_LAN_UNVERIFIED,
    /** QR built from a configured HTTPS daemon (secure context; phone microphone allowed). */
    QR_READY_HTTPS,
    /** A base was resolved but the one-time pairing code could not be requested. */
    CODE_UNAVAILABLE,
    /** No LAN-reachable base exists; the sheet must show the manual six-digit code path. */
    NO_LAN_BASE,
}

/** Observable QR reachability state rendered by [dev.holovoice.xr.ui.PhoneCompanionQrSheet]. */
data class PairingQrState(
    val baseUrl: String? = null,
    val hint: PairingQrHint = PairingQrHint.NO_LAN_BASE,
    val sameSubnet: Boolean = false,
    val healthReachable: Boolean = false,
)

/**
 * Result of resolving which origin the QR should point at.
 *
 * @param baseUrl origin used for the pairing-code request and status display (real address, never alias).
 * @param pageUrl full companion page URL without the one-time code query.
 * @param viaHttpsConfigured true when the user configured an HTTPS daemon (preserves the old
 *   secure-context phone-mic path via `HoloVoiceDaemonClient.phoneBrowserPage`).
 * @param sameSubnet cheap /24 hint for LAN bases.
 */
data class PairingQrResolution(
    val baseUrl: String?,
    val pageUrl: String?,
    val viaHttpsConfigured: Boolean,
    val sameSubnet: Boolean,
)

object PairingQrPlanner {

    /** QR payloads are embedded in a QR matrix; the legacy 134-byte budget is kept. */
    const val MAX_QR_CONTENT_BYTES = 134

    /**
     * Resolves the QR target. [configuredHttpsPage] is the result of
     * `HoloVoiceDaemonClient.phoneBrowserPage(configuredDaemonUrl)` (non-null only for an
     * HTTPS, phone-reachable configured origin); when present it takes precedence so the
     * secure-context companion flow is not regressed.
     */
    fun resolve(
        configuredDaemonUrl: String?,
        discoveredDaemonUrls: List<String>,
        configuredHttpsPage: String? = null,
    ): PairingQrResolution {
        if (!configuredHttpsPage.isNullOrBlank()) {
            val base = configuredHttpsPage.trimEnd('/').removeSuffix("/companion")
            return PairingQrResolution(
                baseUrl = base.ifBlank { configuredDaemonUrl },
                pageUrl = configuredHttpsPage,
                viaHttpsConfigured = true,
                sameSubnet = true,
            )
        }
        val lanBase = LanAddressProbe.resolvePairingBaseUrl(configuredDaemonUrl, discoveredDaemonUrls)
        return PairingQrResolution(
            baseUrl = lanBase,
            pageUrl = companionPageUrl(lanBase),
            viaHttpsConfigured = false,
            sameSubnet = sharesLocalSubnet(lanBase),
        )
    }

    /** Real `http://<lan-host>:<port>/companion` page URL for a LAN base, or null. */
    fun companionPageUrl(baseUrl: String?): String? {
        val base = LanEndpoints.canonicalHttpBase(baseUrl) ?: return null
        return base.trimEnd('/') + "/companion"
    }

    /** Whether the host of [baseUrl] shares a local IPv4 /24 with this headset. Never throws. */
    fun sharesLocalSubnet(baseUrl: String?): Boolean {
        val host = hostOf(baseUrl) ?: return false
        return LanAddressProbe.sharesLocalSubnet(host)
    }

    /** Builds the QR payload `companion page?code=<one-time code>` with the byte budget. */
    fun qrContent(pageUrl: String?, code: String?): String? {
        val page = pageUrl?.takeIf { it.isNotBlank() } ?: return null
        val trimmedCode = code?.trim().orEmpty()
        if (trimmedCode.isEmpty()) return null
        val separator = if (page.contains("?")) "&" else "?"
        val content = "$page${separator}code=${URLEncoder.encode(trimmedCode, "UTF-8")}"
        return content.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_QR_CONTENT_BYTES }
    }

    fun classify(
        resolution: PairingQrResolution,
        qrContent: String?,
        healthReachable: Boolean,
    ): PairingQrHint = when {
        resolution.baseUrl == null -> PairingQrHint.NO_LAN_BASE
        qrContent == null -> PairingQrHint.CODE_UNAVAILABLE
        resolution.viaHttpsConfigured -> PairingQrHint.QR_READY_HTTPS
        resolution.sameSubnet || healthReachable -> PairingQrHint.QR_READY_LAN_SAME_SUBNET
        else -> PairingQrHint.QR_READY_LAN_UNVERIFIED
    }

    fun state(
        resolution: PairingQrResolution,
        qrContent: String?,
        healthReachable: Boolean,
    ): PairingQrState = PairingQrState(
        baseUrl = resolution.baseUrl,
        hint = classify(resolution, qrContent, healthReachable),
        sameSubnet = resolution.sameSubnet,
        healthReachable = healthReachable,
    )

    private fun hostOf(baseUrl: String?): String? =
        LanEndpoints.canonicalHttpBase(baseUrl)?.let { base ->
            val authority = base.substringAfter("://", base).substringBefore('/')
            if (authority.startsWith("[")) {
                authority.substringAfter('[').substringBefore(']')
            } else {
                authority.substringBefore(':')
            }
        }
}
