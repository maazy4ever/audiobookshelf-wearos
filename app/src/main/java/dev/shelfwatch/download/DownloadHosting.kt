package dev.shelfwatch.download

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** CPU und WLAN schlafen nicht ein, solange geladen wird. */
private class DownloadLocks(private val context: Context) {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    /** Erneuert auch das Zeitlimit des Wakelocks. */
    @Suppress("DEPRECATION")
    @Synchronized
    fun acquire() {
        val wl = wakeLock ?: context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ShelfWatch:download")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        wl.acquire(WAKELOCK_TIMEOUT_MS)
        if (wifiLock == null) {
            wifiLock = context.getSystemService(WifiManager::class.java)
                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ShelfWatch:download")
                ?.apply { setReferenceCounted(false); acquire() }
        }
    }

    @Synchronized
    fun release() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    private companion object {
        const val WAKELOCK_TIMEOUT_MS = 12 * 60 * 60_000L
    }
}

/**
 * Lässt die [engine] unter einem Vordergrunddienst arbeiten: Locks und laufende Benachrichtigung.
 * [onFinished] läuft im Haupt-Thread, sobald nichts mehr zu tun ist. Alle Methoden nur im
 * Haupt-Thread aufrufen, damit Start und Ende nicht durcheinandergeraten.
 */
class DownloadHosting(
    context: Context,
    private val engine: DownloadEngine,
    private val store: DownloadStore,
    private val notifications: DownloadNotifications,
    private val onFinished: () -> Unit = {},
) : DownloadHost {
    private val locks = DownloadLocks(context)
    private val scope = CoroutineScope(Dispatchers.Main)
    private var notifier: Job? = null

    val active: Boolean get() = notifier != null

    fun notification() = notifications.ongoing(engine.state.value) { store.items.value[it]?.title }

    fun start() {
        if (notifier == null) {
            locks.acquire()
            notifier = scope.launch { engine.state.collect { notifications.show(notification()) } }
        }
        engine.addHost(this)
    }

    /** Der Dienst endet, auch wenn noch geladen wird. */
    fun stop(reason: String? = null) {
        if (active) {
            release()
            engine.removeHost(this, reason)
        }
    }

    override fun onBookStarted() {
        scope.launch { if (active) locks.acquire() }
    }

    override fun onIdle() {
        scope.launch {
            if (active && engine.releaseIfIdle(this@DownloadHosting)) {
                release()
                onFinished()
            }
        }
    }

    private fun release() {
        notifier?.cancel()
        notifier = null
        locks.release()
        notifications.hide()
    }
}
