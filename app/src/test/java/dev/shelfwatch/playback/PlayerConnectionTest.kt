package dev.shelfwatch.playback

import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dev.shelfwatch.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** Echte MediaSession und echter MediaController, nur Player und Dienst sind ersetzt. */
@RunWith(RobolectricTestRunner::class)
class PlayerConnectionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = Prefs(context)
    private val zustand = PlaybackState(prefs)
    private val aktionen = mutableListOf<String>()
    private val scope = CoroutineScope(Dispatchers.Main)

    private val player = FakePlayer { SystemClock.elapsedRealtime() }
    private val bookPlayer = BookPlayer(player, prefs, object : BookPlayer.Actions {
        override fun play() {
            aktionen += "play"
            player.play()
        }

        override fun pause() = player.pause()
        override fun skipNext() {
            aktionen += "weiter"
        }

        override fun skipPrevious() {
            aktionen += "zurück"
        }
    })

    private val sitzungen = mutableListOf<MediaSession>()

    private fun session() = MediaSession.Builder(context, bookPlayer).setId("s" + aufbauten.size).setCallback(object : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo) =
            MediaSession.ConnectionResult.accept(
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    .add(SessionCommand(PlaybackService.CMD_PLAY_ITEM, Bundle.EMPTY))
                    .add(SessionCommand(PlaybackService.CMD_SET_SLEEP_TIMER, Bundle.EMPTY))
                    .build(),
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
            )

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> {
            aktionen += args.getString(PlaybackService.ARG_ITEM_ID) ?: args.getString(PlaybackService.ARG_SLEEP_MODE).orEmpty()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }).build().also { sitzungen += it }

    /** Offene Verbindungsaufbauten; der Test entscheidet, wann sie fertig sind. */
    private val aufbauten = mutableListOf<Pair<MediaController.Listener, SettableFuture<MediaController>>>()
    private val v = PlayerConnection(zustand, MutableStateFlow(500L)) { listener ->
        SettableFuture.create<MediaController>().also { aufbauten += listener to it }
    }

    private fun verbinde(session: MediaSession): MediaSession {
        val (listener, offen) = aufbauten.last()
        offen.setFuture(MediaController.Builder(context, session.token).setListener(listener).buildAsync())
        leerlauf()
        return session
    }

    private fun leerlauf(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun lade() {
        player.naechsteDauerMs = 1_000_000
        player.setMediaItem(PlayerFactory.mediaItem("a", "A", "", null))
        player.prepare()
        player.play()
        leerlauf()
    }

    @After
    fun aufraeumen() {
        v.release()
        sitzungen.forEach { it.release() }
        scope.cancel()
    }

    @Test
    fun `fruehe Aktionen teilen sich einen Verbindungsaufbau`() {
        v.connect()
        v.playItem("a")
        leerlauf()
        v.setSleepTimer(SleepMode.MIN_30)
        leerlauf()
        assertEquals(1, aufbauten.size)
        assertFalse(v.state.value.connected)

        verbinde(session())
        assertEquals(1, aufbauten.size)
        assertEquals(listOf("a", "MIN_30"), aktionen)
        assertTrue(v.state.value.connected)

        // Früher lief die Position nach einer frühen Aktion nie wieder
        lade()
        val gesehen = mutableListOf<Long>()
        scope.launch { v.position.collect { gesehen += it } }
        leerlauf(2_100)
        assertTrue("Positionen: $gesehen", gesehen.size >= 4)
    }

    @Test
    fun `Position laeuft nur mit Beobachter`() {
        v.connect()
        leerlauf()
        verbinde(session())
        lade()
        val vorher = v.position.value
        leerlauf(5_000)
        assertEquals(vorher, v.position.value)

        val beobachter = scope.launch { v.position.collect {} }
        leerlauf()
        assertTrue(v.position.value >= vorher + 5_000)
        beobachter.cancel()
        leerlauf()
        val danach = v.position.value
        leerlauf(5_000)
        assertEquals(danach, v.position.value)
    }

    @Test
    fun `Trennung setzt den Zustand zurueck, die naechste Aktion verbindet neu`() {
        v.connect()
        leerlauf()
        val alte = verbinde(session())
        lade()
        assertEquals("a", v.state.value.mediaId)
        alte.release()
        leerlauf()
        assertEquals(PlayerConnection.State(), v.state.value)
        assertEquals(0L, v.position.value)

        v.playItem("b")
        leerlauf()
        assertEquals(2, aufbauten.size)
        verbinde(session())
        assertEquals("b", aktionen.last())
    }

    @Test
    fun `gescheiterter Aufbau blockiert spaetere Aktionen nicht`() {
        v.playItem("a")
        leerlauf()
        aufbauten.last().second.setException(SecurityException("nein"))
        leerlauf()
        v.playItem("b")
        leerlauf()
        verbinde(session())
        assertEquals(listOf("b"), aktionen)
    }

    @Test
    fun `Media3 laesst Weiter, Zurueck und Abspielen ohne Medium durch`() {
        v.togglePlay()
        leerlauf()
        val session = verbinde(session())
        assertEquals(listOf("play"), aktionen)

        lade()
        val controller = MediaController.Builder(context, session.token).buildAsync()
        leerlauf()
        val c = controller.get()
        assertTrue(c.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(c.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM))
        aktionen.clear()
        c.seekToNext()
        c.seekToPreviousMediaItem()
        c.seekToPrevious()
        c.seekToNextMediaItem()
        leerlauf()
        assertEquals(listOf("weiter", "zurück", "zurück", "weiter"), aktionen)
        c.release()
    }
}
