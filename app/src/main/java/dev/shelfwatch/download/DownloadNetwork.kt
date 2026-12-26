package dev.shelfwatch.download

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import dev.shelfwatch.net.WifiConnection
import dev.shelfwatch.net.WifiRequester
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** Netzzugang der Downloads (in Tests ersetzbar). Wird nur von einem Lauf zur selben Zeit benutzt. */
interface DownloadNetwork {
    /** HTTP-Client für die nächste Datei; fordert dafür bei Bedarf WLAN an. */
    suspend fun client(): OkHttpClient

    /** Eine Datei ist angekommen. */
    fun succeeded()

    /** Verbindungsfehler mit dem zuletzt gelieferten [client]. */
    fun failed()

    /** Wartet, bis es irgendein Netz mit Internet gibt, höchstens [timeoutMs]. */
    suspend fun awaitOnline(timeoutMs: Long)

    /** Gibt das WLAN wieder frei. */
    fun release()
}

/** Lädt über WLAN, falls möglich, sonst über das Standardnetz. */
class WifiDownloadNetwork(
    private val cm: ConnectivityManager,
    private val http: OkHttpClient,
    private val wifi: WifiRequester,
    private val preferWifi: () -> Boolean,
) : DownloadNetwork {
    private class Bound(val connection: WifiConnection, val network: Network, val client: OkHttpClient)

    private var bound: Bound? = null
    private var failures = 0

    override suspend fun client(): OkHttpClient {
        if (!preferWifi() || failures >= MAX_FAILURES) {
            unbind()
            return http
        }
        bound?.let {
            // Netz verloren oder gewechselt → neu anfordern
            if (it.connection.state.value.network == it.network) return it.client
            unbind()
        }
        val connection = wifi.open() ?: return http
        var network: Network? = null
        try {
            network = connection.await(WIFI_TIMEOUT_MS)
        } finally {
            if (network == null) connection.close() // auch bei Abbruch
        }
        if (network == null) {
            failures++
            return http
        }
        return Bound(connection, network, clientFor(network)).also { bound = it }.client
    }

    private fun clientFor(network: Network) = http.newBuilder()
        .socketFactory(network.socketFactory)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
        })
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    override fun succeeded() {
        if (bound != null) failures = 0
    }

    /** Nach drei Fehlschlägen in Folge nutzt der Rest des Laufs das Standardnetz. */
    override fun failed() {
        if (bound == null) return
        failures++
        unbind()
    }

    override suspend fun awaitOnline(timeoutMs: Long) {
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) return
        val available = CompletableDeferred<Unit>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                available.complete(Unit)
            }
        }
        try {
            cm.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            return // zu viele Anfragen: Der Aufrufer versucht es nach kurzer Pause erneut
        }
        try {
            withTimeoutOrNull(timeoutMs) { available.await() }
        } finally {
            cm.unregisterNetworkCallback(callback)
        }
    }

    private fun unbind() {
        bound?.connection?.close()
        bound = null
    }

    override fun release() {
        unbind()
        failures = 0
    }

    private companion object {
        const val WIFI_TIMEOUT_MS = 15_000L
        const val MAX_FAILURES = 3
    }
}
