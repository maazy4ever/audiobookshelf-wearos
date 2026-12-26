package dev.shelfwatch.ui.local

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.touchTargetAwareSize
import dev.shelfwatch.R
import dev.shelfwatch.ui.Routes
import dev.shelfwatch.ui.common.BodyText
import dev.shelfwatch.ui.common.ButtonRow
import dev.shelfwatch.ui.common.ConfirmDialog
import dev.shelfwatch.ui.common.Header
import dev.shelfwatch.ui.common.ListScreen
import dev.shelfwatch.ui.common.Spinner
import dev.shelfwatch.ui.common.formatBytes
import dev.shelfwatch.ui.common.progressText
import dev.shelfwatch.ui.player.PlayerViewModel

/** Die Wiedergabe läuft über denselben Player wie bei Hörbüchern. */
@Composable
fun LocalFilesScreen(vm: LocalFilesViewModel, player: PlayerViewModel, open: (String) -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    var askedName by rememberSaveable { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.keepFresh() }
    }

    ListScreen {
        item("title") { Header(stringResource(R.string.local_files)) }
        val files = state.files
        when {
            files == null -> item("spinner") { Spinner() }
            files.isEmpty() -> item("empty") { BodyText(stringResource(R.string.local_files_empty)) }
            else -> items(files, key = { it.id }) { file ->
                ButtonRow {
                    FilledTonalButton(
                        onClick = {
                            player.play(file.id, file.title)
                            open(Routes.PLAYER)
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text(file.title, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = {
                            Text(listOfNotNull(file.type, formatBytes(file.size), progressText(file.progress)).joinToString(" · "))
                        },
                    )
                    FilledTonalIconButton(
                        onClick = { askedName = file.fileName },
                        modifier = Modifier.touchTargetAwareSize(IconButtonDefaults.SmallButtonSize),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_delete),
                            contentDescription = stringResource(R.string.delete_named, file.title),
                            modifier = Modifier.size(IconButtonDefaults.SmallIconSize),
                        )
                    }
                }
            }
        }
    }

    ConfirmDialog(
        visible = askedName != null,
        title = stringResource(R.string.confirm_delete_file),
        text = askedName,
        onConfirm = {
            askedName?.let(vm::delete)
            askedName = null
        },
        onDismiss = { askedName = null },
    )
}
