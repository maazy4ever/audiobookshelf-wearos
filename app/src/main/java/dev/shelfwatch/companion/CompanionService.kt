package dev.shelfwatch.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import dev.shelfwatch.Graph
import dev.shelfwatch.R
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.download.DownloadHosting
import dev.shelfwatch.net.WifiConnection
import dev.shelfwatch.net.WifiRequester
import dev.shelfwatch.net.WifiState
import dev.shelfwatch.net.ipv4Of
import dev.shelfwatch.str
import dev.shelfwatch.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import java.io.IOException

/**
 * „PC-Verbindung“: hält WLAN aktiv und stellt die Companion-API im Heimnetz bereit.
 * - TCP 8765: HTTP/JSON-API (geschützt mit 6-stelligem Code)
 * - UDP 8766: Antwort auf "SHELFWATCH_DISCOVER" für die automatische Suche am PC
 * Beendet sich nach [IdleRule] selbst. Der Dienst selbst arbeitet nur im Haupt-Thread.
 */
class CompanionService : Service() {

    data class Info(
        val running: Boolean = false,
        val starting: Boolean = false,
        /** "IP:Port"; null, solange kein WLAN verbunden ist */
        val address: String? = null,
        val error: String? = null,
        val lastClient: String? = null,
        val lastClientAt: Long = 0,
    )

    companion object {
        const val TCP_PORT = 8765
        const val UDP_PORT = 8766
        private const val CHANNEL = "companion"
        private const val NOTIF_ID = 3001
        private const val WIFI_TIMEOUT_MS = 20_000L

        private val _info = MutableStateFlow(Info())
        val info = _info.asStateFlow()

        /** Was der Nutzer zuletzt wollte. Nur im Haupt-Thread, wie auch [instance]. */
        private var wanted = false
        /** Der Dienst, dem [info] gehört; ein auslaufender Vorgänger ändert sie nicht mehr. */
        private var instance: CompanionService? = null

        /** Im Haupt-Thread aufrufen. */
        fun start(ctx: Context) {
            if (wanted) return
            wanted = true
            _info.value = Info(starting = true)
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, CompanionService::class.java))
            } catch (e: RuntimeException) {
                wanted = false
                _info.value = Info(error = str(R.string.err_start, e.message.orEmpty()))
            }
        }

        /**
         * Im Haupt-Thread aufrufen. Startet der Dienst gerade erst, beendet er sich in onStartCommand:
         * Ihn vorher zu stoppen, ließe Android die App beenden (startForeground stünde noch aus).
         */
        fun stop() {
            wanted = false
            _info.value = Info()
            instance?.shutDown()
        }
    }

    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nm by lazy { getSystemService(NotificationManager::class.java) }
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    private var lastStartId = 0
    private var server: HttpServer? = null
    private var wifi: WifiConnection? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var lastActivity = 0L

    /** Lädt weiter, wenn Android den Download-Dienst nicht aus dem Hintergrund starten lässt. */
    private val hosting by lazy {
        DownloadHosting(this, Graph.downloadEngine, Graph.downloads, Graph.downloadNotifications)
    }
    private val hostDownloads: () -> Unit = {
        main.launch { if (instance === this@CompanionService) hosting.start() }
    }

    // Feld nötig: Prefs hält nur schwache Referenzen
    private val pinListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.K_COMPANION_PIN) showNotification()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, str(R.string.pc_connection), NotificationManager.IMPORTANCE_LOW))
            ServiceCompat.startForeground(
                this, NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: RuntimeException) {
            if (instance == null) fail(str(R.string.err_start, e.message.orEmpty()))
            return START_NOT_STICKY
        }
        when {
            !wanted -> stopNow()
            instance == null -> {
                instance = this
                main.launch { run() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Vom System beendet; sonst hat shutDown() schon aufgeräumt
        if (instance === this) {
            wanted = false
            _info.value = Info()
        }
        release()
        super.onDestroy()
    }

    private fun fail(message: String) {
        wanted = false
        _info.value = Info(error = message)
        if (instance === this) shutDown() else stopNow()
    }

    private fun shutDown() {
        release()
        stopNow()
    }

    private fun stopNow() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // Wurde inzwischen wieder eingeschaltet, folgt noch ein onStartCommand und der Dienst bleibt
        stopSelfResult(lastStartId)
    }

    private fun release() {
        if (instance !== this) return
        instance = null
        main.coroutineContext.cancelChildren()
        io.coroutineContext.cancelChildren()
        server?.close()
        server = null
        wifi?.close()
        wifi = null
        multicastLock?.let { if (it.isHeld) it.release() }
        multicastLock = null
        Graph.prefs.unregister(pinListener)
        Graph.downloadLauncher.companion = null
        if (hosting.active) {
            hosting.stop()
            // Der eigene Dienst darf starten, wenn die App gerade offen ist; sonst später
            Graph.downloadEngine.resumePending()
        }
    }

    private suspend fun run() {
        val connection = WifiRequester(cm).open()
        wifi = connection
        withTimeoutOrNull(WIFI_TIMEOUT_MS) { connection?.state?.first { it.address != null } }
        // Ohne WLAN das Standardnetz, z. B. eine Kabelverbindung am Ladedock
        val fallback = cm.activeNetwork?.let { WifiState(it, cm.ipv4Of(it)) }
        val initial = connection?.state?.value?.takeIf { it.address != null } ?: fallback
        if (initial?.address == null) return fail(str(R.string.err_no_wifi))

        val routes = CompanionRoutes(
            this, Graph.json, Graph.prefs, Graph.auth, Graph.downloads, Graph.downloadEngine,
            Graph.progress, Graph.syncer, Graph.playback, Graph.uploads, onRequest = ::onRequest,
        )
        val http = HttpServer(io, handler = routes::handle)
        server = http
        try {
            withContext(Dispatchers.IO) { bind(http) }
        } catch (e: IOException) {
            return fail(str(R.string.err_port, TCP_PORT, e.message.orEmpty()))
        }
        lastActivity = SystemClock.elapsedRealtime()
        _info.value = Info(running = true, address = "${initial.address}:$TCP_PORT")
        showNotification()
        Graph.prefs.register(pinListener)
        Graph.downloadLauncher.companion = hostDownloads
        multicastLock = getSystemService(WifiManager::class.java)
            ?.createMulticastLock("ShelfWatch:discovery")
            ?.apply { setReferenceCounted(false); acquire() }

        coroutineScope {
            launch { watchIdle() }
            val states = connection?.state ?: MutableStateFlow(initial)
            states.map { if (it.network == null && initial === fallback) fallback else it }
                .distinctUntilChanged()
                .collectLatest { serveOn(it) }
        }
    }

    /** Direkt nach dem Ausschalten kann der Port noch kurz belegt sein. */
    private suspend fun bind(http: HttpServer) {
        repeat(5) {
            try {
                http.start(TCP_PORT)
                return
            } catch (e: IOException) {
                delay(300)
            }
        }
        http.start(TCP_PORT)
    }

    /** Gilt, bis sich Netz oder Adresse ändern: Anzeige und Suchantwort passen immer dazu. */
    private suspend fun serveOn(state: WifiState) {
        val address = state.address
        _info.update { it.copy(address = address?.let { ip -> "$ip:$TCP_PORT" }) }
        showNotification()
        if (address == null) return
        val reply = Graph.json.encodeToString(DiscoveryReply("ShelfWatch", deviceName(this), address, TCP_PORT))
        val responder = withContext(Dispatchers.IO) { DiscoveryResponder.open(UDP_PORT, state.network, reply) } ?: return
        responder.use {
            io.launch { it.run() }
            awaitCancellation()
        }
    }

    /** Aus den Threads des HTTP-Servers. */
    private fun onRequest(ip: String) {
        lastActivity = SystemClock.elapsedRealtime()
        main.launch {
            if (instance === this@CompanionService) {
                _info.update { it.copy(lastClient = ip, lastClientAt = System.currentTimeMillis()) }
            }
        }
    }

    private suspend fun watchIdle() {
        while (true) {
            delay(60_000)
            val now = SystemClock.elapsedRealtime()
            if (IdleRule.shouldTurnOff(now, lastActivity, Graph.uploads.count, Graph.downloadEngine.isWorking())) {
                stop()
                return
            }
        }
    }

    private fun showNotification() {
        if (instance === this) nm.notify(NOTIF_ID, notification())
    }

    private fun notification(): Notification {
        val info = _info.value
        val ip = info.address?.substringBefore(':')
        val text = when {
            !info.running -> str(R.string.starting)
            ip == null -> str(R.string.companion_connecting)
            else -> "$ip · Code ${Graph.prefs.companionPin}"
        }
        val pi = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_computer)
            .setContentTitle(str(R.string.pc_connection_active))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pi)
        OngoingActivity.Builder(this, NOTIF_ID, builder)
            .setStaticIcon(R.drawable.ic_computer)
            .setTouchIntent(pi)
            .setStatus(Status.Builder().addTemplate("#t#").addPart("t", Status.TextPart("PC")).build())
            .build()
            .apply(this)
        return builder.build()
    }
}
