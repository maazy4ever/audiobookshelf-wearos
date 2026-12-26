package dev.shelfwatch.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.shelfwatch.Graph
import java.util.concurrent.TimeUnit

/** Plant den Hintergrund-Sync ein, der startet, sobald ein Netzwerk verfügbar ist. */
fun interface SyncScheduler {
    /** [restart] = true ersetzt einen wartenden Versuch, false lässt ihn samt Wartezeit bestehen. */
    fun schedule(restart: Boolean)
}

/** Überlebt Prozess- und Geräteneustarts. */
class WorkSyncScheduler(private val context: Context) : SyncScheduler {
    override fun schedule(restart: Boolean) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        val policy = if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, req)
    }

    companion object {
        const val WORK_NAME = "abs-progress-sync"
    }
}

/** Wird von WorkManager erzeugt und greift deshalb selbst auf [Graph] zu. */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result =
        if (Graph.syncer.pushPending()) Result.success() else Result.retry()
}
