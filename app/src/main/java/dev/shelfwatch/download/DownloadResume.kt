package dev.shelfwatch.download

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.shelfwatch.Graph
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Startet den [DownloadService]; verbietet Android das, springt die laufende PC-Verbindung ein. */
class ServiceDownloadLauncher(private val context: Context) : DownloadLauncher {
    /** Von der PC-Verbindung gesetzt, solange sie läuft: lädt unter ihrem Vordergrunddienst. */
    @Volatile var companion: (() -> Unit)? = null

    override fun launch(): Boolean = try {
        ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
        true
    } catch (e: RuntimeException) {
        // z. B. ForegroundServiceStartNotAllowedException: App ist im Hintergrund (Android 12+)
        launchInCompanion()
    }

    fun launchInCompanion(): Boolean {
        val start = companion ?: return false
        start()
        return true
    }

    override fun resumeLater() {
        val request = OneTimeWorkRequestBuilder<DownloadResumeWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
            .setInitialDelay(15, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    companion object {
        const val WORK_NAME = "download-resume"
    }
}

/** Setzt pausierte Downloads fort, sobald es WLAN gibt. Von WorkManager erzeugt, daher über [Graph]. */
class DownloadResumeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val engine = Graph.downloadEngine
        if (!engine.hasUnfinished || !Graph.prefs.isLoggedIn) return Result.success()
        // Ohne erreichbaren Server würde der Dienst nur 30 min lang Akku verbrauchen
        if (!Graph.api.ping(Graph.api.baseUrl)) return Result.retry()
        if (engine.resumePending()) {
            delay(START_CHECK_MS) // der Dienst kann seinen Start noch ablehnen (Zeitlimit)
            return if (engine.hasUnfinished && !engine.isWorking()) Result.retry() else Result.success()
        }
        // Kein Dienststart aus dem Hintergrund: in diesem Auftrag laden, so lange Android ihn lässt
        return withContext(Dispatchers.Main) {
            val done = CompletableDeferred<Unit>()
            val hosting = DownloadHosting(applicationContext, engine, Graph.downloads, Graph.downloadNotifications) {
                done.complete(Unit)
            }
            try {
                hosting.start()
                done.await()
            } finally {
                withContext(NonCancellable) { hosting.stop() }
            }
            if (engine.hasUnfinished) Result.retry() else Result.success()
        }
    }

    private companion object {
        const val START_CHECK_MS = 5_000L
    }
}
