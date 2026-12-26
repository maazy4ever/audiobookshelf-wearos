package dev.shelfwatch.companion

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.Graph
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Schnelles Ein- und Ausschalten; Netz und Ports kommen hier nicht vor. */
@RunWith(RobolectricTestRunner::class)
class CompanionServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>().also { Graph.init(it) }
    private val controller = Robolectric.buildService(CompanionService::class.java)
    private val dienst get() = controller.get()
    private val info get() = CompanionService.info.value

    @After
    fun aufraeumen() {
        CompanionService.stop()
        controller.destroy()
    }

    @Test
    fun `Ausschalten vor dem Start stoppt erst nach startForeground`() {
        CompanionService.start(app)
        assertTrue(info.starting)
        CompanionService.stop()
        assertFalse(info.starting)
        assertNull(shadowOf(app).nextStoppedService) // sonst beendet Android die App
        controller.create()
        dienst.onStartCommand(null, 0, 1)
        assertTrue(shadowOf(dienst).isForegroundStopped)
        assertTrue(shadowOf(dienst).isStoppedBySelf)
        assertEquals(CompanionService.Info(), info)
    }

    @Test
    fun `der auslaufende Dienst veraendert den Zustand des neuen nicht`() {
        CompanionService.start(app)
        controller.create()
        dienst.onStartCommand(null, 0, 1)
        CompanionService.stop()
        CompanionService.start(app)
        controller.destroy() // alter Dienst endet erst jetzt
        assertTrue(info.starting)

        val neu = Robolectric.buildService(CompanionService::class.java).create()
        neu.get().onStartCommand(null, 0, 1)
        assertFalse(shadowOf(neu.get()).isStoppedBySelf)
        neu.destroy() // vom System beendet
        assertEquals(CompanionService.Info(), info)
    }
}
