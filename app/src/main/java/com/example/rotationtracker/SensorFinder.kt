package com.example.rotationtracker

import android.content.Context
import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val TAG = "SensorFinder"

/**
 * Finds sensors that joined the phone's own hotspot ([SensorKind.HOTSPOT_SSID]).
 *
 * Phones hand hotspot clients addresses from a /24 of their own choosing (and many
 * pick a fresh one each time), and mDNS is unreliable on the phone's own hotspot, so:
 * the address each sensor had last time first, then every address on the hotspot's
 * /24, asking /status, which names the unit. A sensor on the phone's hotspot is
 * reachable without binding the app to any network (the phone routes its own hotspot
 * locally), so this runs with the process unbound.
 *
 * Blocking: call off the main thread. Takes ~0.2 s when the cached addresses still
 * answer, a couple of seconds for a full scan.
 */
object SensorFinder {

    private const val PROBE_CONNECT_MS = 400
    private const val PROBE_READ_MS = 700
    private const val SCAN_THREADS = 48
    private const val SCAN_LIMIT_MS = 6000L

    /** Base URLs ("http://a.b.c.d") of the [wanted] sensors that answered. */
    fun find(context: Context, wanted: Set<SensorKind>): Map<SensorKind, String> {
        val found = ConcurrentHashMap<SensorKind, String>()

        // 1. Where each was last time.
        for (kind in wanted) {
            val ip = SensorPrefs.lastHotspotIp(context, kind) ?: continue
            if (probe(ip) == kind) found[kind] = ip
        }

        // 2. Everything on the hotspot's subnet.
        if (!found.keys.containsAll(wanted)) {
            val hosts = candidateHosts()
            Log.d(TAG, "scanning ${hosts.size} addresses for ${wanted - found.keys}")
            if (hosts.isNotEmpty()) {
                val pool = Executors.newFixedThreadPool(SCAN_THREADS)
                for (ip in hosts) {
                    pool.execute {
                        if (found.keys.containsAll(wanted)) return@execute
                        val kind = probe(ip) ?: return@execute
                        if (kind in wanted) found.putIfAbsent(kind, ip)
                    }
                }
                pool.shutdown()
                runCatching { pool.awaitTermination(SCAN_LIMIT_MS, TimeUnit.MILLISECONDS) }
                pool.shutdownNow()
            }
        }

        found.forEach { (kind, ip) -> SensorPrefs.saveHotspotIp(context, kind, ip) }
        Log.d(TAG, "found: $found")
        return found.mapValues { (_, ip) -> "http://$ip" }
    }

    /** Which sensor answers at [ip], or null if none does. */
    private fun probe(ip: String): SensorKind? {
        return try {
            val connection = URL("http://$ip/status").openConnection() as HttpURLConnection
            connection.connectTimeout = PROBE_CONNECT_MS
            connection.readTimeout = PROBE_READ_MS
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val status = SensorStatus.parse(body) ?: return null
                // Only firmware that names itself: anything on the hotspot could answer /status.
                status.unit?.let { status.kind }
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    /**
     * Every other address on the /24 of each local network that could be the hotspot,
     * most likely first. Mobile data and VPN interfaces are skipped.
     */
    private fun candidateHosts(): List<String> {
        val own = mutableListOf<Pair<String, String>>()   // interface name to own address
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.lowercase()
                if (SKIPPED.any { name.startsWith(it) }) continue
                for (address in nif.interfaceAddresses) {
                    val inet = address.address as? Inet4Address ?: continue
                    if (!inet.isSiteLocalAddress || address.networkPrefixLength < 16) continue
                    own += name to (inet.hostAddress ?: continue)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "couldn't list network interfaces: ${e.message}")
        }
        // The hotspot interface's usual names first, so its sensors turn up soonest.
        val ordered = own.sortedBy { (name, _) -> if (HOTSPOT_NAMES.any { name.startsWith(it) }) 0 else 1 }
        Log.d(TAG, "local networks: $ordered")
        val hosts = LinkedHashSet<String>()
        for ((_, ip) in ordered) {
            val prefix = ip.substringBeforeLast('.')
            for (last in 1..254) {
                val host = "$prefix.$last"
                if (host != ip) hosts += host
            }
        }
        return hosts.toList()
    }

    private val SKIPPED = listOf("rmnet", "ccmni", "tun", "dummy", "ppp", "ipsec", "v4-", "clat")
    private val HOTSPOT_NAMES = listOf("ap", "swlan", "softap", "wlan1", "wlan2", "wigig")
}
