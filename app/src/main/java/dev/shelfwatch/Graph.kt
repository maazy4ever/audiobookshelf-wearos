package dev.shelfwatch

import android.app.Application
import dev.shelfwatch.data.AbsApi
import dev.shelfwatch.data.Auth
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.data.ProgressStore
import dev.shelfwatch.data.ProgressSyncer
import dev.shelfwatch.data.ServerClock
import dev.shelfwatch.data.WorkSyncScheduler
import dev.shelfwatch.data.buildHttpClient
import dev.shelfwatch.download.DownloadStore
import dev.shelfwatch.playback.PlayableItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient

/** Lokalisierter Text aus res/values(-de)/strings.xml – nutzbar in UI und Diensten. */
fun str(@androidx.annotation.StringRes id: Int, vararg args: Any): String = Graph.app.getString(id, *args)

/** Einfacher Service-Locator – alles läuft in einem Prozess. */
object Graph {
    lateinit var app: Application
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var http: OkHttpClient
        private set
    lateinit var api: AbsApi
        private set
    lateinit var downloads: DownloadStore
        private set
    lateinit var progress: ProgressStore
        private set
    lateinit var syncer: ProgressSyncer
        private set
    lateinit var auth: Auth
        private set

    val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        encodeDefaults = true
    }

    /** Scope für Arbeit, die einen Screen/Service überleben soll (z. B. finaler Sync). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val loggedIn: StateFlow<Boolean> get() = auth.loggedIn
    val authExpired: StateFlow<Boolean> get() = auth.authExpired
    val nowPlaying = MutableStateFlow<PlayableItem?>(null)
    val playbackError = MutableStateFlow<String?>(null)
    val playbackLoading = MutableStateFlow(false)
    val isPlaying = MutableStateFlow(false)

    /** Vom laufenden Wiedergabedienst gesetzt: meldet den letzten Stand und stoppt (Haupt-Thread). */
    @Volatile
    var stopPlayback: (() -> Unit)? = null

    fun init(application: Application) {
        app = application
        prefs = Prefs(application)
        val clock = ServerClock()
        http = buildHttpClient(prefs, clock, apiProvider = { api }, onAuthExpired = { auth.onExpired() })
        api = AbsApi(prefs, http, json)
        downloads = DownloadStore(application, json)
        progress = ProgressStore(application, json, prefs)
        syncer = ProgressSyncer(api, prefs, progress, clock, WorkSyncScheduler(application), appScope)
        auth = Auth(application, api, prefs, syncer) { withContext(Dispatchers.Main) { stopPlayback?.invoke() } }
    }
}
