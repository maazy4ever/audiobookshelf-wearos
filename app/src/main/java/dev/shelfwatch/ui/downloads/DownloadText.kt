package dev.shelfwatch.ui.downloads

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.shelfwatch.R
import dev.shelfwatch.download.DlState

/** Verständlicher Zustand eines unvollständigen Downloads; null = in einer früheren Sitzung gescheitert. */
@Composable
fun downloadText(state: DlState?): String = when (state?.status) {
    DlState.Status.QUEUED -> stringResource(R.string.dl_queued)
    DlState.Status.RUNNING -> stringResource(if (state.waitingForNetwork) R.string.dl_waiting else R.string.dl_running)
    DlState.Status.PAUSED -> state.error ?: stringResource(R.string.dl_paused_wifi)
    DlState.Status.FAILED -> state.error ?: stringResource(R.string.dl_failed)
    null -> stringResource(R.string.dl_incomplete)
}

/** Kann der Download von Hand fortgesetzt werden? */
val DlState?.resumable: Boolean
    get() = this == null || status == DlState.Status.PAUSED || status == DlState.Status.FAILED
