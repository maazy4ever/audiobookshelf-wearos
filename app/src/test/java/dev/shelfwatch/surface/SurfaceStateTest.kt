package dev.shelfwatch.surface

import dev.shelfwatch.data.LocalProgress
import dev.shelfwatch.playback.LastPlayed
import dev.shelfwatch.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SurfaceStateTest {
    private val book = LastPlayed("b1", "Titel", duration = 1000.0)

    private fun stand(time: Double, duration: Double = 1000.0, finished: Boolean = false) =
        LocalProgress(time, duration, finished, lastUpdate = 1, dirty = false)

    @Test
    fun `ohne Buch nichts, Tippen oeffnet nur die App`() {
        assertNull(surfaceState(null, stand(5.0), true))
        assertNull(launchExtra(null))
    }

    @Test
    fun `pausiert zeigt Prozent und Restzeit und spielt beim Tippen`() {
        val state = surfaceState(book, stand(429.0), false)!!
        assertEquals(SurfaceState("b1", "Titel", 42, 571.0, finished = false, playing = false), state)
        assertEquals(MainActivity.EXTRA_PLAY_LAST, launchExtra(state))
    }

    @Test
    fun `beim Spielen oeffnet Tippen nur den Player`() {
        assertEquals(MainActivity.EXTRA_OPEN_PLAYER, launchExtra(surfaceState(book, stand(1.0), true)))
    }

    @Test
    fun `beendet zaehlt als 100 Prozent`() {
        val state = surfaceState(book, stand(10.0, finished = true), false)!!
        assertEquals(100, state.percent)
        assertEquals(0.0, state.remainingSec!!, 0.0)
    }

    @Test
    fun `Dauer 0 ergibt 0 Prozent ohne Restzeit`() {
        val state = surfaceState(book.copy(duration = 0.0), stand(10.0, duration = 0.0), false)!!
        assertEquals(0, state.percent)
        assertNull(state.remainingSec)
    }

    @Test
    fun `eigene Datei ohne gespeicherten Stand`() {
        val state = surfaceState(LastPlayed("local:x.mp3", "x", duration = 60.0), null, false)!!
        assertEquals(0, state.percent)
        assertEquals(60.0, state.remainingSec!!, 0.0)
    }
}
