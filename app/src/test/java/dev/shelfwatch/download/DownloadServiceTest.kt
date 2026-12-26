package dev.shelfwatch.download

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.Graph
import dev.shelfwatch.data.Prefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowStatFs
import java.time.Duration

/** Der echte Dienst zusammen mit der Engine aus [Graph]. */
@RunWith(RobolectricTestRunner::class)
class DownloadServiceTest {
    private val abs = AbsServer()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val controller = Robolectric.buildService(DownloadService::class.java)
    private val dienst get() = controller.get()

    @Before
    fun vorbereiten() {
        ShadowStatFs.registerStats(app.filesDir.resolve("downloads"), 1_000_000, 1_000_000, 1_000_000)
        Prefs(app).apply {
            saveLogin(abs.server.url("/").toString(), "t", null, "anna", "idA")
            preferWifiDownloads = false
        }
        Graph.init(app)
    }

    @After
    fun aufraeumen() {
        controller.destroy()
        abs.server.close()
    }

    private fun warteAuf(was: String, bedingung: () -> Boolean) {
        val ende = System.nanoTime() + 15_000_000_000L
        while (!bedingung()) {
            assertTrue("Zeit abgelaufen: $was", System.nanoTime() < ende)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }
    }

    @Test
    fun `laedt im Vordergrund und beendet sich danach`() {
        abs.buecher["b1"] = listOf(ServerDatei(bytes(50_000)))
        assertTrue(Graph.downloadEngine.enqueue("b1"))
        assertEquals(DownloadService::class.java.name, shadowOf(app).nextStartedService.component?.className)
        controller.create()
        dienst.onStartCommand(null, 0, 1)
        assertNotNull(shadowOf(dienst).lastForegroundNotification)
        warteAuf("beendet") { shadowOf(dienst).isStoppedBySelf }
        assertNotNull(Graph.downloads.get("b1"))
        assertTrue(shadowOf(dienst).isForegroundStopped)
        assertFalse(Graph.downloadEngine.isWorking())
    }

    @Test
    fun `ohne Arbeit beendet er sich gleich wieder`() {
        controller.create()
        dienst.onStartCommand(null, 0, 1)
        warteAuf("beendet") { shadowOf(dienst).isStoppedBySelf }
    }

    @Test
    fun `verbietet Android den Start, springt die PC-Verbindung ein`() {
        val hintergrund = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent?): ComponentName = throw IllegalStateException("Hintergrund")
        }
        val starter = ServiceDownloadLauncher(hintergrund)
        assertFalse(starter.launch())
        var eingesprungen = 0
        starter.companion = { eingesprungen++ }
        assertTrue(starter.launch())
        assertEquals(1, eingesprungen)
    }
}
