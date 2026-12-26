package dev.shelfwatch.surface

import dev.shelfwatch.ui.MainActivity

/** Extra für den Start der App: ohne Buch keins, beim Spielen nur den Player, sonst abspielen. */
fun launchExtra(state: SurfaceState?): String? = when {
    state == null -> null
    state.playing -> MainActivity.EXTRA_OPEN_PLAYER
    else -> MainActivity.EXTRA_PLAY_LAST
}
