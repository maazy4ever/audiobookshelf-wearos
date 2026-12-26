package dev.shelfwatch.companion

import kotlinx.serialization.Serializable

// Schnittstelle zur Windows-App: Felder nur ergänzen, nie umbenennen oder entfernen.

@Serializable
data class CHello(val app: String, val device: String, val version: String)

@Serializable
data class CNowPlaying(
    val itemId: String,
    val title: String,
    val positionSec: Double,
    val durationSec: Double,
    val playing: Boolean,
)

@Serializable
data class CStatus(
    val device: String,
    val appVersion: String,
    val loggedIn: Boolean,
    val authExpired: Boolean,
    val server: String,
    val username: String,
    val freeBytes: Long,
    val usedBytes: Long,
    val pendingSync: Int,
    val lastSyncAt: Long,
    val nowPlaying: CNowPlaying? = null,
)

@Serializable
data class CDownload(
    val itemId: String,
    val title: String,
    val author: String,
    val durationSec: Double,
    val sizeBytes: Long,
    /** complete | queued | running | waiting | failed | incomplete */
    val status: String,
    val progress: Double,
    val error: String? = null,
)

@Serializable
data class CLocalFile(val name: String, val sizeBytes: Long)

@Serializable
data class CEnqueue(val itemId: String)

@Serializable
data class CLogin(val server: String, val username: String, val password: String)

@Serializable
data class CResult(val ok: Boolean, val error: String? = null)

/** Antwort auf die UDP-Suche. */
@Serializable
data class DiscoveryReply(val app: String, val device: String, val ip: String, val port: Int)
