package app.bevon.vattar.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import app.bevon.vattar.core.meter.DiscoveredMeter
import app.bevon.vattar.core.meter.EnergyMeterAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Zero-config local Wi-Fi meter discovery.
 *
 * Discovery pipeline:
 * 1. Re-probes previously known meter hosts immediately (fast path).
 * 2. Runs Android mDNS (`_shelly._tcp.`) with a temporary MulticastLock to find all
 *    Shelly meters on the LAN automatically (just like the official Shelly app).
 * 3. If no meters were found via mDNS/cache, falls back to a fast concurrent `/24`
 *    local subnet probe in case the home router blocks mDNS multicast.
 */
class MeterDiscoveryService(
    private val context: Context,
    private val adapters: List<EnergyMeterAdapter>
) {

    suspend fun discoverMeters(knownHosts: Set<String> = emptySet()): List<DiscoveredMeter> =
        withContext(Dispatchers.IO) {
            val found = ConcurrentHashMap<String, DiscoveredMeter>()

            // 1 & 2: Run cached host probes and mDNS discovery concurrently
            coroutineScope {
                val cachedJob = async {
                    knownHosts.map { host ->
                        async { probeWithAdapters(host)?.let { found[it.id] = it } }
                    }.awaitAll()
                }
                val mdnsJob = async {
                    val mdnsCandidates = discoverViaMdns(durationMs = 2600L)
                    mdnsCandidates.map { (host, port) ->
                        async { probeWithAdapters(host, port)?.let { found[it.id] = it } }
                    }.awaitAll()
                }
                cachedJob.await()
                mdnsJob.await()
            }

            // 3: Fallback LAN /24 scan if mDNS yielded nothing (e.g. router blocks multicast)
            if (found.isEmpty()) {
                val subnetPrefix = detectLocalIpv4SubnetPrefix()
                if (subnetPrefix != null) {
                    val semaphore = Semaphore(32)
                    coroutineScope {
                        (1..254).map { octet ->
                            async {
                                semaphore.withPermit {
                                    val ip = "$subnetPrefix.$octet"
                                    val meter = withTimeoutOrNull(750L) {
                                        probeWithAdapters(ip, 80)
                                    }
                                    if (meter != null) {
                                        found[meter.id] = meter
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }
            }

            found.values.sortedBy { it.name.lowercase() }
        }

    suspend fun probeSingleHost(host: String, port: Int = 80): DiscoveredMeter? =
        withContext(Dispatchers.IO) {
            probeWithAdapters(host.trim(), port)
        }

    private suspend fun probeWithAdapters(host: String, port: Int = 80): DiscoveredMeter? {
        for (adapter in adapters) {
            val meter = withTimeoutOrNull(1800L) {
                adapter.probeDevice(host, port)
            }
            if (meter != null) return meter
        }
        return null
    }

    @Suppress("DEPRECATION")
    private suspend fun discoverViaMdns(durationMs: Long): List<Pair<String, Int>> {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return emptyList()
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("vattar-mdns")?.apply {
            setReferenceCounted(true)
            try {
                acquire()
            } catch (_: Exception) {
                // Continue even if multicast lock cannot be acquired
            }
        }

        val resolved = ConcurrentHashMap<String, Int>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(service: NsdServiceInfo) = Unit

            override fun onServiceFound(service: NsdServiceInfo) {
                try {
                    nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            val hostAddr = serviceInfo.host?.hostAddress ?: return
                            val port = if (serviceInfo.port > 0) serviceInfo.port else 80
                            resolved[hostAddr] = port
                        }
                    })
                } catch (_: Exception) {
                    // Ignore concurrent resolve failures
                }
            }
        }

        return try {
            nsdManager.discoverServices(SHELLY_MDNS_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            delay(durationMs)
            resolved.entries.map { it.key to it.value }
        } catch (_: Exception) {
            emptyList()
        } finally {
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: Exception) {
                // Ignore if discovery never started
            }
            try {
                if (multicastLock?.isHeld == true) multicastLock.release()
            } catch (_: Exception) {
                // Ignore
            }
        }
    }

    private fun detectLocalIpv4SubnetPrefix(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val parts = ip.split(".")
                        if (parts.size == 4) {
                            return "${parts[0]}.${parts[1]}.${parts[2]}"
                        }
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val SHELLY_MDNS_TYPE = "_shelly._tcp."
    }
}
