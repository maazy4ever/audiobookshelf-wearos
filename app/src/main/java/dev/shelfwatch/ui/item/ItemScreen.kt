package dev.shelfwatch.ui.item

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.MaterialTheme
import dev.shelfwatch.Graph
import dev.shelfwatch.R
import dev.shelfwatch.ui.Routes
import dev.shelfwatch.ui.common.BodyText
import dev.shelfwatch.ui.common.ButtonStyle
import dev.shelfwatch.ui.common.ConfirmDialog
import dev.shelfwatch.ui.common.Cover
import dev.shelfwatch.ui.common.ErrorText
import dev.shelfwatch.ui.common.ListButton
import dev.shelfwatch.ui.common.ListScreen
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.common.Spinner
import dev.shelfwatch.ui.common.formatBytes
import dev.shelfwatch.ui.common.formatDuration
import dev.shelfwatch.ui.common.progressText
import dev.shelfwatch.ui.downloads.downloadText
import dev.shelfwatch.ui.downloads.resumable
import dev.shelfwatch.ui.player.PlayerViewModel
import dev.shelfwatch.ui.settings.isBatteryExempt
import dev.shelfwatch.ui.settings.requestBatteryExemption

@Composable
fun ItemScreen(vm: ItemViewModel, player: PlayerViewModel, open: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val playbackError by player.error.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.keepFresh() }
    }

    fun download() {
        vm.download()
        // Einmalig fragen: Akku-Optimierung aus, damit Doze den Download nicht drosselt
        if (!isBatteryExempt(context) && !Graph.prefs.askedBatteryExemption) {
            Graph.prefs.askedBatteryExemption = true
            requestBatteryExemption(context)
        }
    }

    ListScreen {
        item("cover") { Cover(vm.id, Modifier.size(72.dp).clip(RoundedCornerShape(12.dp))) }
        item("title") {
            BodyText(
                state.title ?: stringResource(if (state.loading) R.string.loading else R.string.audiobook),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (state.author.isNotBlank()) item("author") { BodyText(state.author) }
        if (state.durationSec > 0) {
            item("duration") {
                BodyText(listOfNotNull(formatDuration(state.durationSec), progressText(state.progress)).joinToString(" · "))
            }
        }

        state.problem?.let { problem ->
            item("problem") {
                ErrorText(
                    when (problem) {
                        is LoadProblem.Offline -> stringResource(R.string.unreachable, problem.message)
                        is LoadProblem.Server -> stringResource(R.string.server_error, problem.message)
                    }
                )
            }
            item("retry") {
                ListButton(
                    label = stringResource(if (state.loading) R.string.loading else R.string.retry),
                    icon = R.drawable.ic_refresh,
                    enabled = !state.loading,
                    onClick = vm::refresh,
                )
            }
        }
        if (state.loading && !state.playable && state.problem == null) item("spinner") { Spinner() }

        playbackError?.takeIf { it.itemId == vm.id }?.let { item("playback-error") { ErrorText(it.message) } }
        if (state.playable) {
            item("play") {
                ListButton(
                    label = stringResource(if (state.progress?.started == true) R.string.resume else R.string.play),
                    secondary = stringResource(if (state.downloaded) R.string.offline else R.string.stream),
                    icon = R.drawable.ic_play,
                    style = ButtonStyle.Primary,
                    onClick = {
                        player.play(vm.id, state.title)
                        open(Routes.PLAYER)
                    },
                )
            }
        }

        val dl = state.download
        when {
            state.downloaded -> item("delete") {
                ListButton(
                    label = stringResource(R.string.delete_download),
                    secondary = formatBytes(state.sizeBytes),
                    icon = R.drawable.ic_delete,
                    onClick = { confirmDelete = true },
                )
            }
            dl != null || state.incomplete -> {
                item("download-state") {
                    val percent = dl?.let { stringResource(R.string.percent, (it.progress * 100).toInt()) }
                    BodyText(
                        listOfNotNull(downloadText(dl), percent).joinToString(" · "),
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                if (dl.resumable) {
                    item("resume-download") {
                        ListButton(
                            label = stringResource(R.string.dl_resume),
                            icon = R.drawable.ic_download,
                            onClick = ::download,
                        )
                    }
                }
                item("cancel-download") {
                    ListButton(
                        label = stringResource(if (dl.resumable) R.string.delete_download else R.string.dl_cancel),
                        icon = R.drawable.ic_delete,
                        onClick = { confirmDelete = true },
                    )
                }
            }
            state.known -> item("download") {
                ListButton(
                    label = stringResource(R.string.download),
                    secondary = if (state.sizeBytes > 0) formatBytes(state.sizeBytes) else null,
                    icon = R.drawable.ic_download,
                    onClick = ::download,
                )
            }
        }
    }

    ConfirmDialog(
        visible = confirmDelete,
        title = stringResource(R.string.confirm_delete_download),
        text = state.title,
        onConfirm = {
            confirmDelete = false
            vm.deleteDownload()
        },
        onDismiss = { confirmDelete = false },
    )
}
