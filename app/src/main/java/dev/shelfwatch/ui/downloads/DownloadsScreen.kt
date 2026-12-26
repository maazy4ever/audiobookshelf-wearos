package dev.shelfwatch.ui.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.MaterialTheme
import dev.shelfwatch.R
import dev.shelfwatch.ui.Routes
import dev.shelfwatch.ui.common.BodyText
import dev.shelfwatch.ui.common.BookButton
import dev.shelfwatch.ui.common.ButtonStyle
import dev.shelfwatch.ui.common.ConfirmDialog
import dev.shelfwatch.ui.common.Header
import dev.shelfwatch.ui.common.ListButton
import dev.shelfwatch.ui.common.ListScreen
import dev.shelfwatch.ui.common.Spinner
import dev.shelfwatch.ui.common.formatBytes

@Composable
fun DownloadsScreen(vm: DownloadsViewModel, open: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    var askedId by rememberSaveable { mutableStateOf<String?>(null) }

    ListScreen {
        item("title") { Header(stringResource(R.string.downloads)) }
        if (state.loading) item("spinner") { Spinner() }

        // Je Download: Buch mit Zustand, darunter „Fortsetzen“ und „Löschen“
        state.incomplete.forEach { row ->
            item("open-${row.id}") {
                val percent = stringResource(R.string.percent, row.percent)
                val size = if (row.totalBytes > 0) {
                    stringResource(R.string.n_of_total, formatBytes(row.loadedBytes), formatBytes(row.totalBytes))
                } else null
                ListButton(
                    label = row.title ?: stringResource(R.string.audiobook),
                    secondary = listOfNotNull(downloadText(row.state), percent, size).joinToString(" · "),
                    icon = R.drawable.ic_download,
                    onClick = { open(Routes.item(row.id, row.title)) },
                )
            }
            if (row.state.resumable) {
                item("resume-${row.id}") {
                    ListButton(
                        label = stringResource(R.string.dl_resume),
                        icon = R.drawable.ic_play,
                        style = ButtonStyle.Quiet,
                        onClick = { vm.resume(row.id) },
                    )
                }
            }
            item("delete-${row.id}") {
                ListButton(
                    label = stringResource(R.string.delete),
                    icon = R.drawable.ic_delete,
                    style = ButtonStyle.Quiet,
                    onClick = { askedId = row.id },
                )
            }
        }

        if (state.done.isNotEmpty() && state.incomplete.isNotEmpty()) {
            item("h-done") { Header(stringResource(R.string.on_watch)) }
        }
        items(state.done, key = { "done-${it.id}" }) { row -> BookButton(row) { open(Routes.item(row.id, row.title)) } }
        if (!state.loading && state.done.isEmpty() && state.incomplete.isEmpty()) {
            item("empty") { BodyText(stringResource(R.string.nothing_downloaded)) }
        }
        state.storage?.let { storage ->
            item("storage") {
                BodyText(
                    stringResource(R.string.storage, formatBytes(storage.used), formatBytes(storage.free)),
                    style = MaterialTheme.typography.bodyExtraSmall,
                )
            }
        }
    }

    ConfirmDialog(
        visible = askedId != null,
        title = stringResource(R.string.confirm_delete_download),
        text = state.incomplete.firstOrNull { it.id == askedId }?.title,
        onConfirm = {
            askedId?.let(vm::delete)
            askedId = null
        },
        onDismiss = { askedId = null },
    )
}
