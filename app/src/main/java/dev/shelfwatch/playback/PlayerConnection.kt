package dev.shelfwatch.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

/** Bedienung der Wiedergabe durch die Oberfläche (in Tests ersetzbar). */
interface PlayerControls {
    val state: StateFlow<PlayerConnection.State>
    val position: StateFlow<Long>

    fun connect()

    /** Liest [position] einmal neu ein, z. B. im Minutentakt des Always-on-Displays. */
    fun refreshPosition()
    fun playItem(itemId: String)
    fun togglePlay()
    fun stop()
    fun seekBy(seconds: Int)
    fun seekToSec(sec: Double)
    fun setSpeed(speed: Float)
    fun setSleepTimer(mode: SleepMode)
    fun cancelSleepTimer()
    fun release()
}

/**
 * Verbindung zum PlaybackService über einen Media3-MediaController, für Oberfläche und Kachel.
 * Alle Aufrufe im Haupt-Thread.
 *
 * Es gibt höchstens einen Verbindungsaufbau; Aufrufe währenddessen warten darauf. Beendet das
 * System den Dienst, stellt der nächste Aufruf die Verbindung wieder her.
 *
 * @param tickMs Abstand, in dem [position] beim Abspielen aktualisiert wird
 */
class PlayerConnection(
    private val playback: PlaybackState,
    private val tickMs: Flow<Long>,
    private val connector: (MediaController.Listener) -> ListenableFuture<MediaController>,
) : PlayerControls {
    constructor(context: Context, playback: PlaybackState, tickMs: Flow<Long>) : this(playback, tickMs, { listener ->
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        MediaController.Builder(context, token).setListener(listener).buildAsync()
    })

    data class State(
        val connected: Boolean = false,
        val isPlaying: Boolean = false,
        val playWhenReady: Boolean = false,
        val buffering: Boolean = false,
        val durationMs: Long = 0,
        val speed: Float = 1f,
        val mediaId: String? = null,
    )

    private val scope = MainScope()
    private var connecting: Deferred<MediaController?>? = null
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private val _state = MutableStateFlow(State())
    override val state = _state.asStateFlow()

    /**
     * Wiedergabeposition – separat, damit sich nur die Player-Anzeige ständig neu zeichnet.
     * Läuft nur mit, solange jemand zusieht und gespielt wird, sonst nur bei Ereignissen.
     */
    private val _position = MutableStateFlow(0L)
    override val position = _position.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = update()
    }

    private val controllerListener = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) {
            if (controller === this@PlayerConnection.controller) reset()
        }
    }

    init {
        scope.launch {
            val watched = _position.subscriptionCount.map { it > 0 }.distinctUntilChanged()
            val playing = _state.map { it.isPlaying }.distinctUntilChanged()
            combine(watched, playing, tickMs.distinctUntilChanged()) { w, p, tick -> if (w) p to tick else null }
                .collectLatest { active ->
                    val (isPlaying, tick) = active ?: return@collectLatest
                    updatePosition()
                    while (isPlaying) {
                        delay(tick)
                        updatePosition()
                    }
                }
        }
        // Dienst wurde ohne uns neu gestartet, z. B. per Kopfhörertaste
        scope.launch { playback.isPlaying.filter { it }.collect { connected() } }
    }

    override fun connect() {
        scope.launch { connected() }
    }

    private suspend fun connected(): MediaController? {
        controller?.let { return it }
        // LAZY: [connecting] muss gesetzt sein, bevor der Aufbau beginnt
        val attempt = connecting ?: scope.async(start = CoroutineStart.LAZY) { open() }.also { connecting = it }
        return attempt.await()
    }

    private suspend fun open(): MediaController? = try {
        val f = connector(controllerListener)
        future = f
        f.await().takeIf { it.isConnected }?.also {
            controller = it
            it.addListener(playerListener)
            update()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null // der nächste Aufruf versucht es erneut
    } finally {
        connecting = null
    }

    private fun reset() {
        controller?.removeListener(playerListener)
        controller = null
        future = null
        _state.value = State()
        _position.value = 0L
    }

    override fun refreshPosition() = updatePosition()

    private fun updatePosition() {
        controller?.let { _position.value = it.currentPosition }
    }

    private fun update() {
        val c = controller ?: return
        updatePosition()
        _state.value = State(
            connected = true,
            isPlaying = c.isPlaying,
            playWhenReady = c.playWhenReady,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            durationMs = c.duration.takeIf { it != C.TIME_UNSET } ?: 0L,
            speed = c.playbackParameters.speed,
            mediaId = c.currentMediaItem?.mediaId,
        )
    }

    private fun run(block: (MediaController) -> Unit) {
        scope.launch {
            connected()?.let {
                block(it)
                update()
            }
        }
    }

    private fun send(command: String, args: Bundle = Bundle.EMPTY) =
        run { it.sendCustomCommand(SessionCommand(command, Bundle.EMPTY), args) }

    override fun playItem(itemId: String) =
        send(PlaybackService.CMD_PLAY_ITEM, Bundle().apply { putString(PlaybackService.ARG_ITEM_ID, itemId) })

    override fun stop() = send(PlaybackService.CMD_STOP)

    /** Ist kein Buch geladen, startet der Dienst das zuletzt gehörte ([PlaybackState.lastPlayed]). */
    override fun togglePlay() = run { c ->
        if (c.playWhenReady && c.playbackState != Player.STATE_ENDED) {
            c.pause()
        } else {
            if (c.currentMediaItem != null) {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                if (c.playbackState == Player.STATE_ENDED) c.seekTo(0)
            }
            c.play()
        }
    }

    override fun seekBy(seconds: Int) = run { c ->
        val dur = c.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        c.seekTo((c.currentPosition + seconds * 1000L).coerceIn(0L, dur))
    }

    override fun seekToSec(sec: Double) = run { it.seekTo((sec * 1000).toLong().coerceAtLeast(0L)) }

    override fun setSpeed(speed: Float) = run { it.setPlaybackSpeed(speed) }

    /** Startet den Sleep-Timer neu; Zustand in [PlaybackState.sleepTimer]. */
    override fun setSleepTimer(mode: SleepMode) =
        send(PlaybackService.CMD_SET_SLEEP_TIMER, Bundle().apply { putString(PlaybackService.ARG_SLEEP_MODE, mode.name) })

    override fun cancelSleepTimer() = send(PlaybackService.CMD_CANCEL_SLEEP_TIMER)

    override fun release() {
        scope.cancel()
        controller?.removeListener(playerListener)
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
    }
}
