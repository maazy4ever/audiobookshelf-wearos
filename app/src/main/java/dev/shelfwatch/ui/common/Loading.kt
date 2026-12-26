package dev.shelfwatch.ui.common

import android.net.ConnectivityManager
import android.net.Network
import dev.shelfwatch.data.ApiException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import java.io.IOException

/** Warum etwas nicht geladen werden konnte. */
sealed interface LoadProblem {
    val message: String

    /** Keine Verbindung zum Server */
    data class Offline(override val message: String) : LoadProblem

    /** Der Server antwortet, aber nicht mit dem Gewünschten. */
    data class Server(override val message: String) : LoadProblem
}

fun loadProblem(e: Exception): LoadProblem {
    val message = e.message ?: e.javaClass.simpleName
    return if (e is IOException && e !is ApiException) LoadProblem.Offline(message) else LoadProblem.Server(message)
}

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
