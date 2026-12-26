package dev.shelfwatch.playback

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.Graph
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/** Der echte Dienst, gestartet wie vom [PlaybackButtonReceiver]. */
@RunWith(RobolectricTestRunner::class)
class PlaybackServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>().also { Graph.init(it) }
    private val dienst = Robolectric.buildService(PlaybackService::class.java)

    @After
    fun aufraeumen() {
        dienst.destroy()
        assertNull(Graph.stopPlayback)
        assertNull(Graph.playback.nowPlaying.value)
    }

    private fun warteAuf(was: String, bedingung: () -> Boolean) {
        val ende = System.nanoTime() + 15_000_000_000L
        while (!bedingung()) {
            assertTrue("Zeit abgelaufen: $was", System.nanoTime() < ende)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }
    }

    private fun drueckeAbspielen() {
        val taste = Intent(Intent.ACTION_MEDIA_BUTTON)
            .setClass(app, PlaybackService::class.java)
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        dienst.create()
        dienst.get().onStartCommand(taste, 0, 1)
    }

    @Test
    fun `Kopfhoerertaste startet die zuletzt gehoerte Datei`() {
        File(LocalAudio.dir(app), "lied.mp3").writeBytes(ByteArray(100))
        Graph.prefs.lastPlayed = LastPlayed("local:lied.mp3", "lied")
        assertEquals("local:lied.mp3", Graph.playback.lastPlayed.value?.itemId)

        drueckeAbspielen()
        // Sofort im Vordergrund, noch bevor etwas geladen ist
        assertNotNull(shadowOf(dienst.get()).lastForegroundNotification)
        warteAuf("geladen") { Graph.playback.nowPlaying.value?.itemId == "local:lied.mp3" }
        assertFalse(shadowOf(dienst.get()).isStoppedBySelf)
    }

    @Test
    fun `scheitert der Start per Taste, beendet sich der Dienst`() {
        Graph.prefs.lastPlayed = LastPlayed("local:weg.mp3", "weg")
        drueckeAbspielen()
        warteAuf("beendet") { shadowOf(dienst.get()).isStoppedBySelf }
        assertEquals("local:weg.mp3", Graph.playback.error.value?.itemId)
        assertTrue(shadowOf(dienst.get()).isForegroundStopped)
    }
}
