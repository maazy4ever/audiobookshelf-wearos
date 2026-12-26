package dev.shelfwatch.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.MaterialTheme
import dev.shelfwatch.R
import dev.shelfwatch.data.SyncStatus
import kotlinx.coroutines.delay

/** Aktuelle Zeit für „vor x min“; ruht im Hintergrund und im Always-on-Modus. */
@Composable
fun rememberNow(): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ambient = LocalAmbient.current
    val now by produceState(System.currentTimeMillis(), lifecycle, ambient) {
        if (ambient) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(30_000)
            }
        }
    }
    return now
}

/** Ist der letzte Versuch gescheitert und seither nichts mehr angekommen? */
val SyncStatus.failed: Boolean get() = lastError != null && lastAttemptAt >= lastSuccessAt

/** Letzter echter Datenaustausch, offene Stände und der letzte Fehler. */
@Composable
fun SyncLine(status: SyncStatus, pending: Int) {
    val now = maxOf(rememberNow(), status.lastSuccessAt)
    val last = if (status.lastSuccessAt > 0) {
        stringResource(R.string.sync_last, formatAgo(LocalResources.current, status.lastSuccessAt, now))
    } else {
        stringResource(R.string.sync_never)
    }
    val lines = listOfNotNull(
        last,
        if (pending > 0) pluralStringResource(R.plurals.sync_pending, pending, pending) else null,
        if (status.failed) stringResource(R.string.sync_failed, status.lastError.orEmpty()) else null,
    )
    BodyText(
        lines.joinToString("\n"),
        color = when {
            status.failed -> MaterialTheme.colorScheme.error
            pending > 0 -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        style = MaterialTheme.typography.bodyExtraSmall,
    )
}
