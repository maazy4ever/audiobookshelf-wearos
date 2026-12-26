package dev.shelfwatch

import android.app.Application
import android.net.ConnectivityManager
import dev.shelfwatch.companion.Uploads
import dev.shelfwatch.data.AbsApi
import dev.shelfwatch.data.Auth
import dev.shelfwatch.data.HomeCache
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.data.ProgressStore
import dev.shelfwatch.data.ProgressSyncer
import dev.shelfwatch.data.ServerClock
import dev.shelfwatch.data.WorkSyncScheduler
import dev.shelfwatch.data.buildHttpClient
import dev.shelfwatch.download.DownloadEngine
import dev.shelfwatch.download.DownloadNotifications
import dev.shelfwatch.download.DownloadStore
import dev.shelfwatch.download.FileDownloader
import dev.shelfwatch.download.ServiceDownloadLauncher
import dev.shelfwatch.download.WifiDownloadNetwork
import dev.shelfwatch.net.WifiRequester
import dev.shelfwatch.net.defaultNetwork
import dev.shelfwatch.net.dropIdleConnectionsOn
import dev.shelfwatch.playback.LocalAudio
import dev.shelfwatch.playback.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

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
    lateinit var downloadEngine: DownloadEngine
        private set
    lateinit var downloadLauncher: ServiceDownloadLauncher
        private set
    lateinit var downloadNotifications: DownloadNotifications
        private set
    lateinit var uploads: Uploads
        private set
    lateinit var progress: ProgressStore
        private set
    lateinit var syncer: ProgressSyncer
        private set
    lateinit var auth: Auth
        private set
    lateinit var playback: PlaybackState
        private set
    lateinit var homeCache: HomeCache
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

    /** Vom laufenden Wiedergabedienst gesetzt: meldet den letzten Stand und stoppt (Haupt-Thread). */
    @Volatile
    var stopPlayback: (() -> Unit)? = null

    fun init(application: Application) {
        app = application
        prefs = Prefs(application)
        playback = PlaybackState(prefs)
        val clock = ServerClock()
        http = buildHttpClient(prefs, clock, apiProvider = { api }, onAuthExpired = { auth.onExpired() })
        // Kurze Antworten: nicht so lange warten wie beim Streamen
        api = AbsApi(prefs, http.newBuilder().readTimeout(20, TimeUnit.SECONDS).build(), json)
        downloads = DownloadStore(application, json)
        downloadLauncher = ServiceDownloadLauncher(application)
        downloadNotifications = DownloadNotifications(application)
        val cm = application.getSystemService(ConnectivityManager::class.java)
        appScope.launch { http.dropIdleConnectionsOn(cm.defaultNetwork()) }
        downloadEngine = DownloadEngine(
            application, api, prefs, downloads,
            files = FileDownloader(downloads::freeBytes),
            network = WifiDownloadNetwork(cm, http, WifiRequester(cm)) { prefs.preferWifiDownloads },
            launcher = downloadLauncher,
            scope = appScope,
            onFinished = { item ->
                downloadNotifications.finished(item)
                // Damit das Buch auch beim ersten Öffnen ohne Netz an der richtigen Stelle beginnt
                withTimeoutOrNull(10_000) { syncer.fetchProgress(item.itemId) }
            },
        )
        uploads = Uploads(application)
        homeCache = HomeCache(application, json)
        progress = ProgressStore(application, json, prefs)
        syncer = ProgressSyncer(
            api, prefs, progress, clock, WorkSyncScheduler(application), appScope,
            downloaded = { downloads.items.value.filterValues { it.complete }.keys },
        )
        auth = Auth(application, api, prefs, syncer) { withContext(Dispatchers.Main) { stopPlayback?.invoke() } }
        appScope.launch {
            LocalAudio.removals.collect { if (!it.replaced) playback.forget(it.itemId) }
        }
    }

    /** Verwaiste Reste abgebrochener Übertragungen löschen. Fortsetzbare Downloads bleiben. */
    fun removeLeftovers() {
        appScope.launch {
            downloads.removeLeftovers()
            uploads.removeLeftovers()
        }
    }
}
