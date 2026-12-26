package dev.shelfwatch.net

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address

/** Das aktuelle WLAN-Netz und die Adresse der Uhr darin. */
data class WifiState(val network: Network? = null, val address: String? = null)

/**
 * Wear OS leitet Traffic standardmäßig über Bluetooth zum Handy und schaltet WLAN bei
 * Display-aus ab. Ein explizit angefordertes Netz bleibt aktiv, solange die Anfrage besteht.
 */
class WifiRequester(private val cm: ConnectivityManager) {

    /** Fordert WLAN an, bis die Verbindung geschlossen wird. null = vom System abgelehnt. */
    fun open(): WifiConnection? {
        val connection = WifiConnection(cm)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        return try {
            cm.requestNetwork(request, connection.callback)
            connection
        } catch (e: RuntimeException) {
            null
        }
    }
}

class WifiConnection internal constructor(private val cm: ConnectivityManager) : AutoCloseable {
    private val _state = MutableStateFlow(WifiState())
    /** Leer, solange kein WLAN verbunden ist; ändert sich auch bei einem Wechsel der Adresse. */
    val state = _state.asStateFlow()

    internal val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _state.value = WifiState(network, cm.ipv4Of(network))
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            // Kommt direkt nach onAvailable, deshalb auch für ein neues Netz übernehmen
            _state.value = WifiState(network, linkProperties.ipv4())
        }

        override fun onLost(network: Network) {
            if (_state.value.network == network) _state.value = WifiState()
        }
    }

    /** Wartet, bis ein WLAN verbunden ist. */
    suspend fun await(timeoutMs: Long): Network? =
        withTimeoutOrNull(timeoutMs) { state.map { it.network }.filterNotNull().first() }

    override fun close() {
        try {
            cm.unregisterNetworkCallback(callback)
        } catch (e: IllegalArgumentException) {
            // schon freigegeben
        }
        _state.value = WifiState()
    }
}

fun ConnectivityManager.ipv4Of(network: Network): String? = getLinkProperties(network)?.ipv4()

private fun LinkProperties.ipv4(): String? =
    linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
