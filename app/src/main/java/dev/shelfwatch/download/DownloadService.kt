package dev.shelfwatch.download

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import dev.shelfwatch.Graph
import dev.shelfwatch.R
import dev.shelfwatch.str

/**
 * Vordergrund-Hülle der [DownloadEngine]. Maßnahmen gegen Abbrüche:
 * - Foreground-Service (dataSync) + Ongoing Activity → System beendet den Prozess nicht
 * - Partial-Wakelock + WLAN-High-Perf-Lock → CPU und WLAN schlafen nicht ein
 * - persistente Warteschlange + START_STICKY → nach Prozess-Neustart geht es weiter
 * Netz-Anforderung und Fortsetzen nach Verbindungsabbrüchen übernimmt die Engine.
 */
class DownloadService : Service() {
    private var lastStartId = 0
    private val hosting by lazy {
        DownloadHosting(this, Graph.downloadEngine, Graph.downloads, Graph.downloadNotifications) { finish() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            ServiceCompat.startForeground(
                this, DownloadNotifications.ONGOING_ID, hosting.notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (e: RuntimeException) {
            // Neustart durch das System aus dem Hintergrund nicht erlaubt (Android 12+) oder Zeitlimit
            // für heute erreicht (Android 15+). Läuft die PC-Verbindung, übernimmt sie.
            if (!hosting.active) {
                if (!Graph.downloadLauncher.launchInCompanion()) {
                    Graph.downloadEngine.pauseWithoutHost(str(R.string.dl_paused))
                    Graph.downloadLauncher.resumeLater()
                }
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
        }
        hosting.start()
        // Neustart durch das System: Der Prozess ist neu, die Warteschlange nur gespeichert
        if (intent == null) Graph.downloadEngine.resumePending()
        return START_STICKY
    }

    /** Kam inzwischen ein neuer Auftrag, bleibt der Dienst bestehen und erhält gleich onStartCommand. */
    private fun finish() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelfResult(lastStartId)
    }

    /** Android 15+: dataSync-Dienste dürfen max. 6 h/Tag laufen. Die Warteschlange bleibt erhalten. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        hosting.stop(str(R.string.dl_time_limit))
        finish()
    }

    override fun onDestroy() {
        hosting.stop()
        super.onDestroy()
    }
}
