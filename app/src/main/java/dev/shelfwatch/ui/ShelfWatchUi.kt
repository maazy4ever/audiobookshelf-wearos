package dev.shelfwatch.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import dev.shelfwatch.ui.common.LocalAmbient
import dev.shelfwatch.ui.common.ShelfWatchTheme
import dev.shelfwatch.ui.companion.CompanionScreen
import dev.shelfwatch.ui.companion.CompanionViewModel
import dev.shelfwatch.ui.downloads.DownloadsScreen
import dev.shelfwatch.ui.downloads.DownloadsViewModel
import dev.shelfwatch.ui.home.HomeScreen
import dev.shelfwatch.ui.home.HomeViewModel
import dev.shelfwatch.ui.item.ItemScreen
import dev.shelfwatch.ui.item.ItemViewModel
import dev.shelfwatch.ui.library.LibraryScreen
import dev.shelfwatch.ui.library.LibraryViewModel
import dev.shelfwatch.ui.library.SearchScreen
import dev.shelfwatch.ui.library.SearchViewModel
import dev.shelfwatch.ui.local.LocalFilesScreen
import dev.shelfwatch.ui.local.LocalFilesViewModel
import dev.shelfwatch.ui.login.LoginScreen
import dev.shelfwatch.ui.login.LoginViewModel
import dev.shelfwatch.ui.player.ChaptersScreen
import dev.shelfwatch.ui.player.PlayerOptionsScreen
import dev.shelfwatch.ui.player.PlayerScreen
import dev.shelfwatch.ui.player.PlayerViewModel
import dev.shelfwatch.ui.player.SleepTimerScreen
import dev.shelfwatch.ui.settings.SettingsScreen
import dev.shelfwatch.ui.settings.SettingsViewModel

@Composable
fun ShelfWatchUi(session: SessionViewModel, player: PlayerViewModel, onAlwaysOnChanged: () -> Unit) {
    val loggedIn by session.loggedIn.collectAsStateWithLifecycle()
    val ambient by player.ambient.collectAsStateWithLifecycle()

    ShelfWatchTheme {
        CompositionLocalProvider(LocalAmbient provides (ambient != null)) {
            Box(Modifier.fillMaxSize()) {
                AppScaffold {
                    if (loggedIn) Pages(session, player, onAlwaysOnChanged)
                    else LoginScreen(viewModel { LoginViewModel.create() })
                }
                ambient?.let { AmbientScreen(it, player) }
            }
        }
    }
}

/** Doppeltes Tippen soll dieselbe Seite nicht zweimal öffnen. */
private fun NavHostController.open(route: String) = navigate(route) { launchSingleTop = true }

@Composable
private fun Pages(session: SessionViewModel, player: PlayerViewModel, onAlwaysOnChanged: () -> Unit) {
    val nav = rememberSwipeDismissableNavController()
    val open: (String) -> Unit = nav::open
    val openPlayer by player.openPlayer.collectAsStateWithLifecycle()

    SwipeDismissableNavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(viewModel { HomeViewModel.create(session.progress) }, player, session, open)
        }
        composable(Routes.LIBRARY) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_ID).orEmpty()
            val name = entry.arguments?.getString(Routes.ARG_NAME).orEmpty()
            LibraryScreen(viewModel { LibraryViewModel.create(id, session.progress) }, id, name, open)
        }
        composable(Routes.SEARCH) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_ID).orEmpty()
            SearchScreen(viewModel { SearchViewModel.create(id, session.progress) }, open)
        }
        composable(Routes.ITEM) { entry ->
            val id = entry.arguments?.getString(Routes.ARG_ID).orEmpty()
            val title = entry.arguments?.getString(Routes.ARG_NAME)
            ItemScreen(viewModel(key = id) { ItemViewModel.create(id, title, session.progress) }, player, open)
        }
        composable(Routes.PLAYER) { PlayerScreen(player, open) }
        composable(Routes.PLAYER_CHAPTERS) { ChaptersScreen(player, close = { nav.popBackStack(Routes.PLAYER, false) }) }
        composable(Routes.PLAYER_SLEEP) { SleepTimerScreen(player, close = { nav.popBackStack(Routes.PLAYER, false) }) }
        composable(Routes.PLAYER_OPTIONS) {
            PlayerOptionsScreen(player, open, close = { nav.popBackStack(Routes.PLAYER, true) })
        }
        composable(Routes.DOWNLOADS) { DownloadsScreen(viewModel { DownloadsViewModel.create(session.progress) }, open) }
        composable(Routes.SETTINGS) {
            SettingsScreen(viewModel { SettingsViewModel.create() }, onAlwaysOnChanged, session::logout)
        }
        composable(Routes.COMPANION) { CompanionScreen(viewModel { CompanionViewModel.create() }) }
        composable(Routes.LOCAL) {
            LocalFilesScreen(viewModel { LocalFilesViewModel.create(session.progress) }, player, open)
        }
    }

    // Nach dem NavHost, damit der Navigationsgraph schon steht
    LaunchedEffect(openPlayer) {
        if (!openPlayer) return@LaunchedEffect
        player.playerOpened()
        // Liegt der Player schon im Stapel (z. B. unter der Kapitelliste), dorthin zurück
        if (!nav.popBackStack(Routes.PLAYER, inclusive = false)) nav.open(Routes.PLAYER)
    }
}
