package dev.holovoice.xr.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import dev.holovoice.xr.model.DiscoveredDaemon
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * Discovers Mac / PC `holovoice-daemon` instances advertised on LAN via mDNS `_holovoice._tcp.`.
 * Safely handles Android 13-16 NsdManager resolve callbacks without blocking the main thread.
 */
class MdnsDaemonDiscovery(
    private val context: Context,
) {
    private val nsdManager: NsdManager? = runCatching {
        context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    }.getOrNull()

    private val discovered = ConcurrentHashMap<String, DiscoveredDaemon>()
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun start(onUpdated: (List<DiscoveredDaemon>) -> Unit) {
        stop()
        val manager = nsdManager ?: return

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("holovoice", ignoreCase = true)) return
                resolveServiceCompat(manager, serviceInfo, onUpdated)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                discovered.remove(serviceInfo.serviceName)
                onUpdated(discovered.values.sortedBy { it.name })
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { manager.stopServiceDiscovery(this) }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }

        discoveryListener = listener
        runCatching {
            manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    fun stop() {
        val manager = nsdManager ?: return
        val active = discoveryListener ?: return
        discoveryListener = null
        runCatching { manager.stopServiceDiscovery(active) }
    }

    @Suppress("DEPRECATION")
    private fun resolveServiceCompat(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo,
        onUpdated: (List<DiscoveredDaemon>) -> Unit,
    ) {
        runCatching {
            manager.resolveService(
                serviceInfo,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host?.hostAddress ?: return
                        val port = info.port.takeIf { it > 0 } ?: LanEndpoints.DEFAULT_DAEMON_PORT
                        val attrs = info.attributes.orEmpty()
                        val provider = attrs["provider"]?.toString(StandardCharsets.UTF_8) ?: "local"
                        val version = attrs["version"]?.toString(StandardCharsets.UTF_8).orEmpty()
                        val auth = attrs["auth"]?.toString(StandardCharsets.UTF_8).orEmpty()
                        // Canonical construction (IPv6 brackets + default port) shared with
                        // the URL/policy tests; the transport rewrites private IP literals
                        // to NSC policy aliases before OkHttp enforces cleartext policy.
                        val daemon = DiscoveredDaemon(
                            name = info.serviceName,
                            host = host,
                            port = port,
                            url = LanEndpoints.daemonHttpUrl(host, port),
                            provider = provider,
                            version = version,
                            authRequired = auth.equals("bearer", ignoreCase = true),
                        )
                        discovered[info.serviceName] = daemon
                        onUpdated(discovered.values.sortedBy { it.name })
                    }
                },
            )
        }
    }

    companion object {
        const val SERVICE_TYPE = "_holovoice._tcp."
    }
}
