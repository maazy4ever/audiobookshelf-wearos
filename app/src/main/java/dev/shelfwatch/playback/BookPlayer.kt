package dev.shelfwatch.playback

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.shelfwatch.data.Prefs

/**
 * Der Player, den die MediaSession sieht. Alle Bedienwege (Oberfläche, Benachrichtigung,
 * Kopfhörer, Systemsteuerung) laufen hier durch und landen im [PlaybackController].
 *
 * - „Weiter/Zurück“ ist immer verfügbar, obwohl es nur ein MediaItem gibt.
 * - Die Sprungweiten kommen live aus [Prefs]; nach einer Änderung [refresh] aufrufen.
 * - Medien setzen darf nur der Controller. Dadurch leitet Media3 „Abspielen“ ohne geladenes Buch
 *   direkt an [Actions.play] weiter, siehe [PlaybackController.play].
 *
 * [ForwardingSimpleBasePlayer] statt `ForwardingPlayer`: Dort meldet der innere Player seine eigenen
 * Befehle und Sprungweiten an die Listener, und die Session nähme „Weiter/Zurück“ wieder weg.
 */
@OptIn(UnstableApi::class)
class BookPlayer(
    private val player: Player,
    private val prefs: Prefs,
    private val actions: Actions,
) : ForwardingSimpleBasePlayer(player) {

    interface Actions {
        fun play()
        fun pause()
        fun skipNext()
        fun skipPrevious()
    }

    fun refresh() = invalidateState()

    override fun getState(): State {
        val state = super.getState()
        val commands = state.availableCommands.buildUpon()
            .removeAll(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS)
            .apply {
                if (!player.currentTimeline.isEmpty) addAll(
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                )
            }
            .build()
        return state.buildUpon()
            .setAvailableCommands(commands)
            .setSeekBackIncrementMs(prefs.skipBackSec * 1000L)
            .setSeekForwardIncrementMs(prefs.skipForwardSec * 1000L)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> =
        done { if (playWhenReady) actions.play() else actions.pause() }

    // Ohne Medium ginge der Player durch prepare() in den Zustand „beendet“
    override fun handlePrepare(): ListenableFuture<*> =
        done { if (player.mediaItemCount > 0) player.prepare() }

    override fun handleStop(): ListenableFuture<*> = done {
        actions.pause()
        player.stop()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> =
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> done { actions.skipNext() }
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> done { actions.skipPrevious() }
            // positionMs ist schon mit den Sprungweiten aus getState() berechnet
            Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD -> done { player.seekTo(positionMs) }
            else -> super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        }

    private inline fun done(block: () -> Unit): ListenableFuture<*> {
        block()
        return Futures.immediateVoidFuture()
    }
}
