package dev.shelfwatch.surface

import dev.shelfwatch.data.LocalProgress
import dev.shelfwatch.playback.LastPlayed
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SurfaceUpdaterTest {
    private val last = MutableStateFlow<LastPlayed?>(null)
    private val playing = MutableStateFlow(false)
    private val progress = MutableStateFlow(emptyMap<String, LocalProgress>())
    private var calls = 0

    private fun stand(id: String, time: Double, finished: Boolean = false) {
        progress.value = progress.value + (id to LocalProgress(time, 1000.0, finished, 1, false))
    }

    @Test
    fun `aktualisiert bei Wechsel, Start, Pause und Ende, nicht waehrend der Wiedergabe`() = runTest {
        backgroundScope.observeSurface(last, playing, progress, refresh = { calls++ })
        fun erwartet(n: Int) {
            testScheduler.advanceTimeBy(2_000)
            testScheduler.runCurrent()
            assertEquals(n, calls)
        }
        erwartet(1) // Start der App
        last.value = LastPlayed("b1", "Titel")
        erwartet(2)
        stand("b1", 100.0)
        erwartet(3) // Stand vom Handy
        stand("b1", 103.0)
        erwartet(3) // gleiches Prozent
        stand("anderes", 500.0)
        erwartet(3)
        playing.value = true
        erwartet(4)
        stand("b1", 400.0)
        erwartet(4)
        playing.value = false
        erwartet(5)
        stand("b1", 400.0, finished = true)
        erwartet(6)
        last.value = LastPlayed("b2", "Zwei")
        erwartet(7)
    }

    @Test
    fun `kurzes Flackern loest nichts aus`() = runTest {
        last.value = LastPlayed("b1", "Titel")
        backgroundScope.observeSurface(last, playing, progress, refresh = { calls++ })
        advanceTimeBy(2_000)
        playing.value = true
        advanceTimeBy(100)
        playing.value = false
        advanceTimeBy(2_000)
        assertEquals(1, calls)
    }
}
