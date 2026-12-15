package com.example.rotationtracker

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

private const val TAG = "WifiSessionManager"

/**
 * Joins the HipSensor's own WiFi AP (no internet -- local-only hotspot, brought
 * up only after BLE hands off, since the ESP32-S3 can't run both radios at once)
 * and issues the HTTP GETs that now drive the whole session (/calibrate,
 * /capture, /status, /end). WifiNetworkSpecifier needs no location permission
 * (that's only required by the older scan-based connect APIs), but it does show
 * the user a system "Connect to network?" confirmation the first time per session.
 */
class WifiSessionManager(context: Context) {

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private var network: Network? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    fun connect(ssid: String, pass: String, onConnected: () -> Unit, onFailed: () -> Unit) {
        disconnect()

        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(ssid)
            .setWpa2Passphrase(pass)
            .build()

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(net: Network) {
                Log.d(TAG, "onAvailable: joined $ssid")
                network = net
                connectivityManager.bindProcessToNetwork(net)
                onConnected()
            }

            override fun onUnavailable() {
                Log.w(TAG, "onUnavailable: failed to join $ssid")
                onFailed()
            }

            override fun onLost(net: Network) {
                Log.w(TAG, "onLost: $ssid")
                if (network == net) {
                    network = null
                    connectivityManager.bindProcessToNetwork(null)
                }
            }
        }
        networkCallback = callback
        connectivityManager.requestNetwork(request, callback)
    }

    /**
     * Generic GET used for every step of the session (/calibrate, /capture, /end) --
     * /capture in particular blocks device-side for the ~2.3s capture window before
     * responding with the CSV body directly, hence the generous read timeout.
     *
     * Reads the body manually in a loop (instead of bufferedReader().readText(),
     * which already loops internally but gives no visibility into it) so a
     * truncated response is diagnosable: logs the declared Content-Length, every
     * chunk read with a running total, and whether the stream ended via a clean
     * EOF (read() returning -1) versus an exception cutting it short mid-transfer.
     */
    fun get(url: String, onResult: (String?) -> Unit) = get(url, quiet = false, onResult = onResult)

    /** [quiet] skips the per-chunk logging -- for /status, which is polled several times a second. */
    fun get(url: String, quiet: Boolean, onResult: (String?) -> Unit) =
        getWithHeaders(url, quiet) { response -> onResult(response?.body) }

    /** A 200 reply: its body, and its headers by lower-case name. */
    class Response(val body: String, private val headers: Map<String, String>) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    /** As [get], keeping the reply's headers too (a swing download's X-Sync-* ones). */
    fun getWithHeaders(url: String, quiet: Boolean = false, onResult: (Response?) -> Unit) {
        val net = network
        Thread {
            var headers: Map<String, String> = emptyMap()
            val body = try {
                val connection = (
                    if (net != null) net.openConnection(URL(url)) else URL(url).openConnection()
                ) as HttpURLConnection
                connection.connectTimeout = 5000
                connection.readTimeout = 15000
                connection.requestMethod = "GET"
                val responseCode = connection.responseCode
                val contentLength = connection.contentLength
                if (!quiet) Log.d(TAG, "GET $url -> HTTP $responseCode, Content-Length=$contentLength")
                if (responseCode == HttpURLConnection.HTTP_OK) {
                    headers = connection.headerFields
                        .filterKeys { it != null }
                        .mapNotNull { (name, values) -> values.firstOrNull()?.let { name.lowercase() to it } }
                        .toMap()
                    val buffer = ByteArray(8192)
                    val output = java.io.ByteArrayOutputStream()
                    connection.inputStream.use { stream ->
                        while (true) {
                            val n = stream.read(buffer)
                            if (n == -1) {
                                if (!quiet) Log.d(TAG, "GET $url: EOF after ${output.size()} bytes (expected $contentLength)")
                                break
                            }
                            output.write(buffer, 0, n)
                            if (!quiet) Log.d(TAG, "GET $url: read $n bytes, total ${output.size()}/$contentLength")
                        }
                    }
                    output.toString(Charsets.UTF_8.name())
                } else {
                    null
                }
            } catch (e: IOException) {
                Log.w(TAG, "GET $url failed mid-transfer: ${e.javaClass.simpleName}: ${e.message}")
                null
            }
            onResult(body?.let { Response(it, headers) })
        }.start()
    }

    fun disconnect() {
        networkCallback?.let {
            try {
                connectivityManager.unregisterNetworkCallback(it)
            } catch (e: IllegalArgumentException) {
                // Already unregistered -- nothing to clean up.
            }
        }
        networkCallback = null
        connectivityManager.bindProcessToNetwork(null)
        network = null
    }
}
