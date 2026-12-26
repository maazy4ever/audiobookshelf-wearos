package dev.shelfwatch.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.items
import dev.shelfwatch.Graph
import dev.shelfwatch.R
import dev.shelfwatch.companion.CompanionService
import dev.shelfwatch.ui.Routes
import dev.shelfwatch.ui.SessionViewModel
import dev.shelfwatch.ui.common.BodyText
import dev.shelfwatch.ui.common.BookButton
import dev.shelfwatch.ui.common.ButtonStyle
import dev.shelfwatch.ui.common.ErrorText
import dev.shelfwatch.ui.common.Header
import dev.shelfwatch.ui.common.ListButton
import dev.shelfwatch.ui.common.ListScreen
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.common.Spinner
import dev.shelfwatch.ui.common.SyncLine
import dev.shelfwatch.ui.player.PlayerViewModel

@Composable
fun HomeScreen(vm: HomeViewModel, player: PlayerViewModel, session: SessionViewModel, open: (String) -> Unit) {
    val home by vm.state.collectAsStateWithLifecycle()
    val current by player.current.collectAsStateWithLifecycle()
    val authExpired by session.authExpired.collectAsStateWithLifecycle()
    val companion by CompanionService.info.collectAsStateWithLifecycle()
    val sync by Graph.syncer.status.collectAsStateWithLifecycle()
    val pending by Graph.progress.pending.collectAsStateWithLifecycle()

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.keepFresh() }
    }

    ListScreen {
        item("title") { Header(stringResource(R.string.app_name)) }

        current?.let { book ->
            item("player") {
                ListButton(
                    label = book.title,
                    secondary = stringResource(
                        when {
                            book.playing -> R.string.state_playing
                            book.loaded -> R.string.state_paused
                            else -> R.string.last_played
                        }
                    ),
                    icon = if (book.playing) R.drawable.ic_pause else R.drawable.ic_play,
                    style = ButtonStyle.Primary,
                    onClick = {
                        player.showCurrent()
                        open(Routes.PLAYER)
                    },
                )
            }
        }

        if (authExpired) {
            item("expired") {
                ListButton(
                    label = stringResource(R.string.auth_expired),
                    secondary = stringResource(R.string.tap_to_sign_in),
                    style = ButtonStyle.Danger,
                    onClick = session::logout,
                )
            }
        } else {
            home.problem?.let { problem ->
                item("problem") {
                    when (problem) {
                        is LoadProblem.Offline -> BodyText(stringResource(R.string.offline_downloads))
                        is LoadProblem.Server -> ErrorText(stringResource(R.string.server_error, problem.message))
                    }
                }
                item("retry") {
                    ListButton(
                        label = stringResource(if (home.loading) R.string.loading else R.string.retry),
                        icon = R.drawable.ic_refresh,
                        enabled = !home.loading,
                        onClick = vm::refresh,
                    )
                }
            }
        }
        if (home.loading && home.empty && home.problem == null) item("spinner") { Spinner() }

        if (home.inProgress.isNotEmpty()) {
            item("h-continue") { Header(stringResource(R.string.continue_listening)) }
            items(home.inProgress, key = { "book-${it.id}" }) { row ->
                BookButton(row) { open(Routes.item(row.id, row.title)) }
            }
        }

        if (home.libraries.isNotEmpty()) {
            item("h-libraries") { Header(stringResource(R.string.libraries)) }
            items(home.libraries, key = { "lib-${it.id}" }) { lib ->
                ListButton(lib.name, icon = R.drawable.ic_library, onClick = { open(Routes.library(lib.id, lib.name)) })
            }
        }

        item("h-more") { Header(stringResource(R.string.more)) }
        item("downloads") {
            ListButton(
                label = stringResource(R.string.downloads),
                secondary = pluralStringResource(R.plurals.n_audiobooks, home.downloaded, home.downloaded),
                icon = R.drawable.ic_download,
                onClick = { open(Routes.DOWNLOADS) },
            )
        }
        item("local") {
            ListButton(
                label = stringResource(R.string.local_files),
                secondary = pluralStringResource(R.plurals.n_local_files, home.localFiles, home.localFiles),
                icon = R.drawable.ic_music,
                onClick = { open(Routes.LOCAL) },
            )
        }
        item("companion") {
            ListButton(
                label = stringResource(R.string.pc_connection),
                secondary = stringResource(if (companion.running) R.string.companion_on else R.string.companion_off),
                icon = R.drawable.ic_computer,
                onClick = { open(Routes.COMPANION) },
            )
        }
        item("settings") {
            ListButton(
                label = stringResource(R.string.settings),
                icon = R.drawable.ic_settings,
                onClick = { open(Routes.SETTINGS) },
            )
        }
        item("sync") { SyncLine(sync, pending) }
        if (home.problem == null) {
            item("refresh") {
                ListButton(
                    label = stringResource(if (home.loading) R.string.loading else R.string.refresh),
                    icon = R.drawable.ic_refresh,
                    style = ButtonStyle.Quiet,
                    enabled = !home.loading,
                    onClick = vm::refresh,
                )
            }
        }
    }
}
