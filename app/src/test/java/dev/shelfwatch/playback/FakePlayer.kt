package dev.shelfwatch.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Player ohne Ton, dessen Position mit der Testzeit [jetzt] läuft. */
class FakePlayer(private val jetzt: () -> Long) : SimpleBasePlayer(Looper.getMainLooper()) {
    /** Dauer des nächsten gesetzten Mediums */
    var naechsteDauerMs = 0L
    val gesetzt = mutableListOf<String>()
    var vorbereitet = 0

    private var medium: MediaItem? = null
    private var kennung = 0
    private var dauerMs = 0L
    private var zustand = STATE_IDLE
    private var spielen = false
    private var fehler: PlaybackException? = null
    private var tempo = 1f
    private var lautstaerke = 1f
    private var ankerPosition = 0L
    private var ankerZeit = 0L

    private fun laeuft() = spielen && zustand == STATE_READY
    private fun position() =
        if (laeuft()) ankerPosition + ((jetzt() - ankerZeit) * tempo).toLong() else ankerPosition

    private inline fun aendere(block: () -> Unit): ListenableFuture<*> {
        ankerPosition = position()
        ankerZeit = jetzt()
        block()
        return Futures.immediateVoidFuture()
    }

    fun scheitere(e: PlaybackException) {
        aendere { zustand = STATE_IDLE; fehler = e }
        invalidateState()
    }

    fun beende() {
        aendere { ankerPosition = dauerMs }
        zustand = STATE_ENDED
        invalidateState()
    }

    override fun getState(): State {
        val start = ankerPosition
        val seit = ankerZeit
        val faktor = tempo
        val live = laeuft()
        val b = State.Builder()
            .setAvailableCommands(
                // Wie ExoPlayer mit einem einzigen Medium: kein „nächstes“ oder „voriges“
                Player.Commands.Builder().addAllCommands()
                    .removeAll(COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .build()
            )
            .setPlaybackState(zustand)
            .setPlayWhenReady(spielen, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlayerError(fehler)
            .setPlaybackParameters(PlaybackParameters(tempo))
            .setVolume(lautstaerke)
            .setContentPositionMs { if (live) start + ((jetzt() - seit) * faktor).toLong() else start }
        medium?.let {
            b.setPlaylist(
                listOf(
                    MediaItemData.Builder(kennung).setMediaItem(it).setIsSeekable(true)
                        .setDurationUs(dauerMs * 1000).build()
                )
            )
        }
        return b.build()
    }

    override fun handleSetMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) = aendere {
        medium = mediaItems.firstOrNull()
        medium?.let { gesetzt += it.mediaId }
        kennung++
        dauerMs = naechsteDauerMs
        ankerPosition = startPositionMs.takeIf { it != C.TIME_UNSET } ?: 0L
        if (zustand != STATE_IDLE) zustand = STATE_READY
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int) = aendere {
        medium = null
        ankerPosition = 0
        if (zustand != STATE_IDLE) zustand = STATE_ENDED
    }

    override fun handlePrepare() = aendere {
        vorbereitet++
        fehler = null
        zustand = if (medium == null) STATE_ENDED else STATE_READY
    }

    override fun handleStop() = aendere { zustand = STATE_IDLE }
    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
    override fun handleSetPlayWhenReady(playWhenReady: Boolean) = aendere { spielen = playWhenReady }
    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters) =
        aendere { tempo = playbackParameters.speed }

    override fun handleSetVolume(volume: Float, volumeOperationType: Int) = aendere { lautstaerke = volume }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = aendere {
        ankerPosition = positionMs.takeIf { it != C.TIME_UNSET } ?: 0L
        if (zustand == STATE_ENDED) zustand = STATE_READY
    }
}
