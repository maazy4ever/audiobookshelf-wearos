package dev.shelfwatch.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.data.LocalProgress
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.playback.Chapter
import dev.shelfwatch.playback.LastPlayed
import dev.shelfwatch.playback.PlayableItem
import dev.shelfwatch.playback.PlaybackError
import dev.shelfwatch.playback.PlaybackState
import dev.shelfwatch.playback.PlayerConnection
import dev.shelfwatch.playback.PlayerControls
import dev.shelfwatch.playback.SleepMode
import dev.shelfwatch.ui.player.AmbientInfo
import dev.shelfwatch.ui.player.PlayerViewModel
import dev.shelfwatch.ui.player.indexAt
import dev.shelfwatch.ui.player.nextStart
import dev.shelfwatch.ui.player.playerUi
import dev.shelfwatch.ui.player.previousStart
import dev.shelfwatch.ui.player.remaining
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PlayerViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private class Spieler(val takt: Flow<Long>) : PlayerControls {
        val aktionen = mutableListOf<String>()
        override val state = MutableStateFlow(PlayerConnection.State())
        override val position = MutableStateFlow(0L)
        override fun connect() = Unit
        override fun refreshPosition() { aktionen += "position" }
        override fun playItem(itemId: String) { aktionen += "spiele $itemId" }
        override fun togglePlay() { aktionen += "umschalten" }
        override fun stop() { aktionen += "stopp" }
        override fun seekBy(seconds: Int) { aktionen += "springe $seconds" }
        override fun seekToSec(sec: Double) { aktionen += "zu $sec" }
        override fun setSpeed(speed: Float) { aktionen += "tempo $speed" }
        override fun setSleepTimer(mode: SleepMode) { aktionen += "schlaf $mode" }
        override fun cancelSleepTimer() { aktionen += "schlaf aus" }
        override fun release() = Unit
    }

    private val prefs = Prefs(ApplicationProvider.getApplicationContext<Context>())
    private val staende = MutableStateFlow<Map<String, LocalProgress>>(emptyMap())
    private lateinit var spieler: Spieler

    private fun vm(): PlayerViewModel =
        PlayerViewModel(PlaybackState(prefs), staende, prefs, { null }) { takt -> Spieler(takt).also { spieler = it } }

    private val kapitel = listOf(Chapter(0.0, 100.0, "Eins"), Chapter(100.0, 300.0, "Zwei"), Chapter(300.0, 1000.0, "Drei"))
    private fun geladen(id: String) = PlayableItem(id, "Titel $id", "Autorin", 1000.0, emptyList(), kapitel, null, true)
    private val zuletzt = LastPlayed("a", "Titel a", "Autorin", 1000.0)
    private val verbunden = PlayerConnection.State(connected = true)

    @Test
    fun `Fehler eines anderen Buchs steht nicht unter dem Titel des alten`() {
        val fehler = PlaybackError("b", "kaputt")
        val ui = playerUi(geladen("a"), zuletzt, null, fehler, null, verbunden) { "Titel $it" }!!
        assertEquals("b", ui.itemId)
        assertEquals("Titel b", ui.title)
        assertEquals("kaputt", ui.error)
        assertFalse(ui.loaded)

        val danach = playerUi(geladen("a"), zuletzt, null, fehler, dismissed = fehler, verbunden) { null }!!
        assertEquals("Titel a", danach.title)
        assertNull(danach.error)
        assertTrue(danach.loaded)
    }

    @Test
    fun `beim Wechsel zeigt der Player das neue Buch als ladend`() {
        val ui = playerUi(geladen("a"), zuletzt, "b", null, null, verbunden) { "Titel $it" }!!
        assertEquals("Titel b", ui.title)
        assertTrue(ui.busy)
        val abgleich = playerUi(geladen("a"), zuletzt, "a", null, null, verbunden) { null }!!
        assertTrue(abgleich.busy && abgleich.loaded)
        assertNull(playerUi(null, null, null, null, null, verbunden) { null })
    }

    @Test
    fun `ohne geladenes Buch das zuletzt gehoerte mit gespeicherter Position`() = runTest {
        prefs.lastPlayed = zuletzt
        staende.value = mapOf("a" to lokal(420.0))
        val vm = vm()
        runCurrent()
        assertEquals("Titel a", vm.state.value?.title)
        assertFalse(vm.state.value!!.loaded)
        assertEquals(420.0, vm.positionSec.first(), 0.0)
        vm.togglePlay()
        assertEquals("umschalten", spieler.aktionen.last())
    }

    @Test
    fun `Startabsicht spielt genau einmal`() = runTest {
        prefs.lastPlayed = zuletzt
        val vm = vm()
        vm.onLaunch(openPlayer = false, playLast = true)
        runCurrent()
        assertTrue(vm.openPlayer.value)
        vm.playerOpened()
        runCurrent()
        assertFalse(vm.openPlayer.value)
        assertEquals(1, spieler.aktionen.count { it == "spiele a" })

        vm.onLaunch(openPlayer = true, playLast = false)
        assertTrue(vm.openPlayer.value)
        assertEquals(1, spieler.aktionen.count { it.startsWith("spiele") })
    }

    @Test
    fun `im Always-on-Modus kein Takt, aber Position je Minute`() = runTest {
        val vm = vm()
        assertEquals(500L, spieler.takt.first())
        vm.setAmbient(AmbientInfo(burnInProtection = true, lowBit = false, minute = 0, time = 0))
        assertEquals(Long.MAX_VALUE, spieler.takt.first())
        vm.setAmbient(vm.ambient.value!!.copy(minute = 1, time = 60_000))
        assertEquals(2, spieler.aktionen.count { it == "position" })
        assertNotNull(vm.ambient.value)
    }

    @Test
    fun `Kapitel und Restzeit`() {
        assertEquals(1, kapitel.indexAt(150.0))
        assertEquals(150.0, kapitel.remaining(1, 150.0, 1000.0), 0.0)
        assertEquals(100.0, kapitel.remaining(2, 900.0, 1000.0), 0.0)
        assertEquals(100.0, kapitel.previousStart(150.0)!!, 0.0)
        assertEquals(0.0, kapitel.previousStart(102.0)!!, 0.0)
        assertEquals(300.0, kapitel.nextStart(150.0)!!, 0.0)
        assertNull(kapitel.nextStart(500.0))
        assertEquals(-1, emptyList<Chapter>().indexAt(5.0))
    }
}
