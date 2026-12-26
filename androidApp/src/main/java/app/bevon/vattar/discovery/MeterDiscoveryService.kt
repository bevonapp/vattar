package app.bevon.vattar.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import app.bevon.vattar.core.meter.DiscoveredMeter
import app.bevon.vattar.core.meter.EnergyMeterAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Zero-config local Wi-Fi meter discovery.
 *
 * Discovery pipeline:
 * 1. Re-probes previously known local meter hosts (`host:port`) immediately.
 * 2. Runs Android mDNS (`_shelly._tcp.`):
 *    - API 34+: concurrent `registerServiceInfoCallback` (preferring IPv4 `hostAddresses`).
 *    - API 26-33: serialized `resolveService` via [Mutex] with retry on `FAILURE_ALREADY_ACTIVE`,
 *      preventing concurrent resolutions from silently dropping 2nd+ meters.
 * 3. If no meters were found via mDNS/cache, falls back to a fast `/24` scan strictly on
 *    the active `TRANSPORT_WIFI` IPv4 subnet (never scanning cellular or VPN interfaces).
 */
class MeterDiscoveryService(
    private val context: Context,
    private val adapters: List<EnergyMeterAdapter>
) {

    suspend fun discoverMeters(knownHosts: Set<String> = emptySet()): List<DiscoveredMeter> =
        withContext(Dispatchers.IO) {
            val found = ConcurrentHashMap<String, DiscoveredMeter>()

            coroutineScope {
                val cachedJob = async {
                    knownHosts.map { hostSpec ->
                        async {
                            val (host, port) = parseHostPort(hostSpec)
                            if (isValidLocalHost(host)) {
                                probeWithAdapters(host, port)?.let { found[it.id] = it }
                            }
                        }
                    }.awaitAll()
                }
                val mdnsJob = async {
                    val mdnsCandidates = discoverViaMdns(durationMs = 2800L)
                    mdnsCandidates.map { (host, port) ->
                        async {
                            if (isValidLocalHost(host)) {
                                probeWithAdapters(host, port)?.let { found[it.id] = it }
                            }
                        }
                    }.awaitAll()
                }
                cachedJob.await()
                mdnsJob.await()
            }

            if (found.isEmpty()) {
                val subnetPrefix = detectWifiIpv4SubnetPrefix()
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

    suspend fun probeSingleHost(hostInput: String): DiscoveredMeter? =
        withContext(Dispatchers.IO) {
            val (host, port) = parseHostPort(hostInput)
            if (!isValidLocalHost(host)) {
                throw IllegalArgumentException("Only local LAN IP addresses or .local hostnames are allowed")
            }
            probeWithAdapters(host, port)
        }

    private suspend fun probeWithAdapters(host: String, port: Int): DiscoveredMeter? {
        for (adapter in adapters) {
            val meter = try {
                withTimeoutOrNull(1800L) {
                    adapter.probeDevice(host, port)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (meter != null) return meter
        }
        return null
    }

    private suspend fun discoverViaMdns(durationMs: Long): List<Pair<String, Int>> {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return emptyList()
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("vattar-mdns")?.apply {
            setReferenceCounted(true)
            try {
                acquire()
            } catch (_: Exception) {
            }
        }

        val resolved = ConcurrentHashMap<String, Int>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val resolveMutex = Mutex()
        val stopped = AtomicBoolean(false)
        val api34Callbacks = ConcurrentHashMap.newKeySet<Any>()
        // Direct inline Executor avoids RejectedExecutionException when NsdManager asynchronously
        // dispatches onServiceInfoCallbackUnregistered() after unregisterServiceInfoCallback().
        val callbackExecutor = Executor { runnable ->
            try {
                runnable.run()
            } catch (_: Exception) {
            }
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(service: NsdServiceInfo) = Unit

            override fun onServiceFound(service: NsdServiceInfo) {
                if (stopped.get()) return
                if (Build.VERSION.SDK_INT >= 34) {
                    val cb = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                        override fun onServiceLost() = Unit
                        override fun onServiceInfoCallbackUnregistered() = Unit
                        override fun onServiceUpdated(serviceInfo: NsdServiceInfo) {
                            if (stopped.get()) return
                            val chosen = choosePreferredAddress(serviceInfo.hostAddresses) ?: return
                            val port = if (serviceInfo.port > 0) serviceInfo.port else 80
                            resolved[chosen] = port
                        }
                    }
                    api34Callbacks.add(cb)
                    try {
                        nsdManager.registerServiceInfoCallback(service, callbackExecutor, cb)
                    } catch (_: Exception) {
                        api34Callbacks.remove(cb)
                    }
                } else {
                    scope.launch {
                        resolveLegacySerialized(nsdManager, service, resolveMutex)?.let { (host, port) ->
                            resolved[host] = port
                        }
                    }
                }
            }
        }

        return try {
            nsdManager.discoverServices(SHELLY_MDNS_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            delay(durationMs)
            resolved.entries.map { it.key to it.value }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        } finally {
            stopped.set(true)
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
            if (Build.VERSION.SDK_INT >= 34) {
                for (cb in api34Callbacks) {
                    try {
                        nsdManager.unregisterServiceInfoCallback(cb as NsdManager.ServiceInfoCallback)
                    } catch (_: Exception) {
                    }
                }
                api34Callbacks.clear()
            }
            scope.cancel()
            try {
                if (multicastLock?.isHeld == true) multicastLock.release()
            } catch (_: Exception) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveLegacySerialized(
        nsdManager: NsdManager,
        service: NsdServiceInfo,
        mutex: Mutex
    ): Pair<String, Int>? = mutex.withLock {
        repeat(2) { attempt ->
            val result = withTimeoutOrNull(1200L) {
                suspendCancellableCoroutine<Pair<String, Int>?> { cont ->
                    try {
                        nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                if (cont.isActive) cont.resume(null)
                            }

                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                val host = serviceInfo.host?.let { choosePreferredAddress(listOf(it)) }
                                val port = if (serviceInfo.port > 0) serviceInfo.port else 80
                                if (cont.isActive) cont.resume(host?.let { it to port })
                            }
                        })
                    } catch (_: Exception) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
            if (result != null) return@withLock result
            if (attempt == 0) delay(120L)
        }
        null
    }

    private fun choosePreferredAddress(addresses: List<InetAddress>): String? {
        val ipv4 = addresses.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        if (ipv4 != null) return ipv4.hostAddress
        val ipv6 = addresses.firstOrNull { it is Inet6Address && !it.isLoopbackAddress }
        return ipv6?.hostAddress?.substringBefore('%')
    }

    /**
     * Queries ConnectivityManager strictly for an active Wi-Fi network's IPv4 /24 prefix.
     * Avoids scanning cellular (`rmnet`) or corporate VPN (`tun0`) interfaces.
     */
    private fun detectWifiIpv4SubnetPrefix(): String? {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            val activeNet = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(activeNet) ?: return null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
            val linkProps = cm.getLinkProperties(activeNet) ?: return null
            val ipv4 = linkProps.linkAddresses
                .map { it.address }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && it.isSiteLocalAddress }
                ?: return null
            val parts = (ipv4.hostAddress ?: return null).split(".")
            if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}" else null
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val SHELLY_MDNS_TYPE = "_shelly._tcp."

        fun parseHostPort(raw: String): Pair<String, Int> {
            var cleaned = raw.trim()
            if (cleaned.startsWith("http://", ignoreCase = true)) cleaned = cleaned.substring(7)
            else if (cleaned.startsWith("https://", ignoreCase = true)) cleaned = cleaned.substring(8)
            cleaned = cleaned.trimEnd('/')
            if (cleaned.startsWith('[')) {
                val close = cleaned.indexOf(']')
                if (close > 1) {
                    val h = cleaned.substring(1, close)
                    val rest = cleaned.substring(close + 1)
                    val p = if (rest.startsWith(':')) {
                        rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: 80
                    } else if (rest.isEmpty()) {
                        80
                    } else {
                        return "" to 80
                    }
                    return h to p
                }
            }
            if (cleaned.count { it == ':' } == 1) {
                val idx = cleaned.indexOf(':')
                val h = cleaned.substring(0, idx)
                val p = cleaned.substring(idx + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: 80
                return h to p
            }
            return cleaned to 80
        }

        private val IPV4_LITERAL_REGEX = Regex("^(\\d{1,3}\\.){3}\\d{1,3}$")
        private val IPV6_LITERAL_REGEX = Regex("^[0-9a-fA-F:]+(%[a-zA-Z0-9._-]+)?$")

        fun isValidLocalHost(host: String): Boolean {
            if (host.isBlank()) return false
            if (host.any { it == '/' || it == '?' || it == '#' || it == '@' || it.isWhitespace() }) return false
            val lower = host.lowercase()
            if (lower.endsWith(".local") && lower.matches(Regex("^[a-z0-9-]+\\.local$"))) {
                return true
            }
            // Reject arbitrary external hostnames before calling InetAddress.getByName (prevents DNS rebinding)
            val isIpLiteral = IPV4_LITERAL_REGEX.matches(host) ||
                (host.contains(':') && IPV6_LITERAL_REGEX.matches(host))
            if (!isIpLiteral) return false
            return try {
                val addr = InetAddress.getByName(host)
                !addr.isLoopbackAddress && (addr.isSiteLocalAddress || addr.isLinkLocalAddress || isUniqueLocalIpv6(addr))
            } catch (_: Exception) {
                false
            }
        }

        fun isPrivateLanAddress(addr: InetAddress): Boolean =
            !addr.isLoopbackAddress && (addr.isSiteLocalAddress || addr.isLinkLocalAddress || isUniqueLocalIpv6(addr))

        private fun isUniqueLocalIpv6(addr: InetAddress): Boolean {
            val bytes = addr.address
            return bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
        }
    }
}
