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
 * answer, a couple of seconds for a full scan. A sensor that misses the quick scan (a
 * first packet lost or slow on a busy hotspot) gets a second, more patient one.
 */
object SensorFinder {

    private class Pass(val connectMs: Int, val readMs: Int, val limitMs: Long)

    private val QUICK = Pass(connectMs = 400, readMs = 700, limitMs = 6000L)
    private val PATIENT = Pass(connectMs = 1500, readMs = 2500, limitMs = 15000L)
    private const val SCAN_THREADS = 48

    /**
     * [urls]: base URLs ("http://a.b.c.d") of the wanted sensors that answered.
     * [duplicated]: a unit that two boards both say they are, i.e. one has the wrong sketch.
     */
    class Result(val urls: Map<SensorKind, String>, val duplicated: SensorKind?)

    fun find(context: Context, wanted: Set<SensorKind>): Result {
        val answers = ConcurrentHashMap<String, SensorKind>()   // address to the unit there
        fun complete() = answers.values.containsAll(wanted)

        // 1. Where each was last time.
        for (kind in wanted) {
            val ip = SensorPrefs.lastHotspotIp(context, kind) ?: continue
            probe(ip, QUICK)?.let { answers[ip] = it }
        }

        // 2. Everything on the hotspot's subnet, then again with longer waits.
        for (pass in listOf(QUICK, PATIENT)) {
            if (complete()) break
            val hosts = candidateHosts().filter { !answers.containsKey(it) }
            Log.d(TAG, "scanning ${hosts.size} addresses (${pass.connectMs} ms each), have $answers")
            if (hosts.isEmpty()) break
            val pool = Executors.newFixedThreadPool(SCAN_THREADS)
            for (ip in hosts) {
                pool.execute {
                    if (!complete()) probe(ip, pass)?.let { answers[ip] = it }
                }
            }
            pool.shutdown()
            runCatching { pool.awaitTermination(pass.limitMs, TimeUnit.MILLISECONDS) }
            pool.shutdownNow()
            // Two boards claiming one unit: looking longer won't turn up the other.
            if (duplicated(answers) != null) break
        }

        val found = answers.entries.filter { it.value in wanted }.associate { it.value to it.key }
        found.forEach { (kind, ip) -> SensorPrefs.saveHotspotIp(context, kind, ip) }
        Log.d(TAG, "found: $answers")
        return Result(found.mapValues { (_, ip) -> "http://$ip" }, duplicated(answers))
    }

    private fun duplicated(answers: Map<String, SensorKind>): SensorKind? =
        answers.values.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 }?.key

    /** Which sensor answers at [ip], or null if none does. */
    private fun probe(ip: String, pass: Pass): SensorKind? {
        return try {
            val connection = URL("http://$ip/status").openConnection() as HttpURLConnection
            connection.connectTimeout = pass.connectMs
            connection.readTimeout = pass.readMs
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
