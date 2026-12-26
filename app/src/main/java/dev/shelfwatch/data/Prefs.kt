package dev.shelfwatch.data

import android.content.Context
import android.content.SharedPreferences
import dev.shelfwatch.BuildConfig
import dev.shelfwatch.playback.LastPlayed
import dev.shelfwatch.playback.LocalAudio
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString(K_SERVER, null) ?: BuildConfig.DEFAULT_SERVER
        set(v) { sp.edit().putString(K_SERVER, v).commit() }

    var accessToken: String?
        get() = sp.getString(K_ACCESS, null)
        set(v) { sp.edit().putString(K_ACCESS, v).commit() }

    var refreshToken: String?
        get() = sp.getString(K_REFRESH, null)
        set(v) { sp.edit().putString(K_REFRESH, v).commit() }

    var username: String?
        get() = sp.getString("username", null)
        set(v) { sp.edit().putString("username", v).apply() }

    /** Konto-ID des Servers; null, solange sie nach dem Update auf 2.0 noch nicht bekannt ist. */
    var userId: String?
        get() = sp.getString(K_USER_ID, null)
        set(v) { sp.edit().putString(K_USER_ID, v).commit() }

    /** Ersatzschlüssel für das Konto, solange die [userId] unbekannt ist. */
    val nameKey: String
        get() = nameKeyOf(username)

    /** Schlüssel, an den der Hörfortschritt gebunden ist. Bleibt nach dem Abmelden bestehen. */
    val accountKey: String
        get() = userId?.takeIf { it.isNotBlank() } ?: nameKey

    /** Letzter erfolgreicher Abgleich mit dem Server (ms), 0 = noch nie. */
    var lastSyncAt: Long
        get() = sp.getLong("lastSyncAt", 0L)
        set(v) { sp.edit().putLong("lastSyncAt", v).apply() }

    /** Übernimmt alle Angaben einer Anmeldung in einem Schritt. */
    @Synchronized
    fun saveLogin(server: String, access: String, refresh: String?, username: String, userId: String?) {
        sp.edit()
            .putString(K_SERVER, server)
            .putString(K_ACCESS, access)
            .putString(K_REFRESH, refresh)
            .putString("username", username)
            .putString(K_USER_ID, userId?.takeIf { it.isNotBlank() })
            .apply { if (!isSameAccount(username, userId)) forgetServerBook() }
            .commit()
    }

    /** Vergleicht mit dem bisher gespeicherten Konto; nach Möglichkeit über die Konto-ID. */
    private fun isSameAccount(username: String, userId: String?): Boolean {
        val known = this.userId
        return if (known.isNullOrBlank() || userId.isNullOrBlank()) nameKeyOf(username) == nameKey else known == userId
    }

    /** Speichert erneuerte Tokens, aber nur, wenn inzwischen kein anderes Konto angemeldet wurde. */
    @Synchronized
    fun replaceTokens(expectedRefresh: String, access: String, refresh: String?): Boolean {
        if (refreshToken != expectedRefresh) return false
        sp.edit().putString(K_ACCESS, access).putString(K_REFRESH, refresh ?: expectedRefresh).commit()
        return true
    }

    /** Abmelden: Name und Konto-ID bleiben, damit offene Stände zugeordnet bleiben. */
    @Synchronized
    fun clearTokens() {
        sp.edit().remove(K_ACCESS).remove(K_REFRESH).apply { forgetServerBook() }.commit()
    }

    /** Zuletzt gehört, zum Fortsetzen nach beendetem Dienst. Abmelden und Kontowechsel vergessen Bücher vom Server. */
    var lastPlayed: LastPlayed?
        get() = sp.getString(K_LAST_PLAYED, null)?.let { runCatching { json.decodeFromString<LastPlayed>(it) }.getOrNull() }
        @Synchronized
        set(v) { sp.edit().putString(K_LAST_PLAYED, v?.let { json.encodeToString(it) }).apply() }

    private fun SharedPreferences.Editor.forgetServerBook() {
        if (lastPlayed?.let { LocalAudio.isLocalId(it.itemId) } != true) remove(K_LAST_PLAYED)
    }

    val deviceId: String
        get() = sp.getString("deviceId", null) ?: UUID.randomUUID().toString().also {
            sp.edit().putString("deviceId", it).apply()
        }

    var speed: Float
        get() = sp.getFloat("speed", 1f)
        set(v) { sp.edit().putFloat("speed", v).apply() }

    var skipBackSec: Int
        get() = sp.getInt(K_SKIP_BACK, 15)
        set(v) { sp.edit().putInt(K_SKIP_BACK, v).apply() }

    var skipForwardSec: Int
        get() = sp.getInt(K_SKIP_FORWARD, 30)
        set(v) { sp.edit().putInt(K_SKIP_FORWARD, v).apply() }

    var pauseOnDisconnect: Boolean
        get() = sp.getBoolean(K_PAUSE_ON_DISCONNECT, true)
        set(v) { sp.edit().putBoolean(K_PAUSE_ON_DISCONNECT, v).apply() }

    var alwaysOn: Boolean
        get() = sp.getBoolean("alwaysOn", true)
        set(v) { sp.edit().putBoolean("alwaysOn", v).apply() }

    var preferWifiDownloads: Boolean
        get() = sp.getBoolean("preferWifi", true)
        set(v) { sp.edit().putBoolean("preferWifi", v).apply() }

    /** 6-stelliger Code für die PC-Companion-App. */
    val companionPin: String
        get() = sp.getString(K_COMPANION_PIN, null) ?: newCompanionPin()

    fun newCompanionPin(): String {
        val pin = (100_000 + java.security.SecureRandom().nextInt(900_000)).toString()
        sp.edit().putString(K_COMPANION_PIN, pin).commit()
        return pin
    }

    var askedBatteryExemption: Boolean
        get() = sp.getBoolean("askedBattery", false)
        set(v) { sp.edit().putBoolean("askedBattery", v).apply() }

    /** Persistente Download-Warteschlange – überlebt Prozess-Neustarts. */
    var downloadQueue: List<String>
        get() = sp.getString("dlQueue", "").orEmpty().split(',').filter { it.isNotBlank() }
        set(v) { sp.edit().putString("dlQueue", v.joinToString(",")).commit() }

    @Synchronized
    fun addToDownloadQueue(id: String) {
        val q = downloadQueue
        if (id !in q) downloadQueue = q + id
    }

    @Synchronized
    fun removeFromDownloadQueue(id: String) {
        downloadQueue = downloadQueue - id
    }

    private val json = Json { ignoreUnknownKeys = true }

    val isLoggedIn: Boolean
        get() = !accessToken.isNullOrEmpty() && serverUrl.isNotEmpty()

    /**
     * Hält die Listener fest: SharedPreferences selbst merkt sie sich nur schwach, und ein Feld beim
     * Aufrufer, das niemand mehr liest, entfernt R8.
     */
    private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()

    fun register(l: SharedPreferences.OnSharedPreferenceChangeListener) {
        listeners += l
        sp.registerOnSharedPreferenceChangeListener(l)
    }

    fun unregister(l: SharedPreferences.OnSharedPreferenceChangeListener) {
        sp.unregisterOnSharedPreferenceChangeListener(l)
        listeners -= l
    }

    companion object {
        const val K_SERVER = "server"
        const val K_ACCESS = "accessToken"
        const val K_REFRESH = "refreshToken"
        const val K_USER_ID = "userId"
        const val K_PAUSE_ON_DISCONNECT = "pauseOnDisconnect"
        const val K_SKIP_BACK = "skipBack"
        const val K_SKIP_FORWARD = "skipForward"
        const val K_LAST_PLAYED = "lastPlayed"
        const val K_COMPANION_PIN = "companionPin"

        /** ABS unterscheidet bei Benutzernamen nicht zwischen Groß- und Kleinschreibung. */
        fun nameKeyOf(username: String?) = "name:" + username.orEmpty().trim().lowercase()
    }
}
