package dev.shelfwatch.net

import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import okhttp3.OkHttpClient

/** Das aktuelle Standardnetz, null = keines. */
fun ConnectivityManager.defaultNetwork(): Flow<Any?> = callbackFlow<Any?> {
    trySend(activeNetwork)
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            trySend(network)
        }

        override fun onLost(network: Network) {
            trySend(null)
        }
    }
    registerDefaultNetworkCallback(callback)
    awaitClose { unregisterNetworkCallback(callback) }
}.conflate()

/** Ruft [action] auf, sobald nach dem Sammeln ein anderes oder wieder ein Netz da ist. */
suspend fun Flow<Any?>.onNewNetwork(action: suspend () -> Unit) =
    distinctUntilChanged().drop(1).filterNotNull().collect { action() }

/**
 * Verwirft offen gehaltene Verbindungen bei jedem Netzwechsel. Sonst ginge die nächste Anfrage über
 * eine tote Verbindung und hinge bis zum Zeitlimit, statt sofort zu scheitern oder neu zu verbinden.
 */
suspend fun OkHttpClient.dropIdleConnectionsOn(network: Flow<Any?>) =
    network.distinctUntilChanged().drop(1).collect { connectionPool.evictAll() }
