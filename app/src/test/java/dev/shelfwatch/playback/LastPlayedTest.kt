package dev.shelfwatch.playback

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.data.Prefs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LastPlayedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = Prefs(context)
    private val zustand = PlaybackState(prefs)

    private fun spiele(id: String) =
        zustand.setNowPlaying(PlayableItem(id, "Titel", "Autor", 60.0, emptyList(), emptyList(), "bild", false))

    private fun anmelden(name: String, id: String) = prefs.saveLogin("http://abs", "t", "r", name, id)

    private fun gemerkt(): String? {
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(prefs.lastPlayed, zustand.lastPlayed.value)
        return zustand.lastPlayed.value?.itemId
    }

    @Test
    fun `ueberlebt den Neustart und das Entladen`() {
        spiele("b1")
        zustand.setNowPlaying(null)
        assertEquals(LastPlayed("b1", "Titel", "Autor", 60.0, "bild"), PlaybackState(Prefs(context)).lastPlayed.value)
    }

    @Test
    fun `Abmelden vergisst Buecher vom Server, eigene Dateien nicht`() {
        anmelden("anna", "idA")
        spiele("b1")
        prefs.clearTokens()
        assertNull(gemerkt())
        spiele("local:x.mp3")
        prefs.clearTokens()
        anmelden("bert", "idB")
        assertEquals("local:x.mp3", gemerkt())
    }

    @Test
    fun `erneute Anmeldung desselben Kontos behaelt, anderes Konto vergisst`() {
        anmelden("anna", "idA")
        spiele("b1")
        anmelden("Anna", "idA")
        assertEquals("b1", gemerkt())
        anmelden("bert", "idB")
        assertNull(gemerkt())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `Loeschen und Ueberschreiben eigener Dateien wird gemeldet`() = runTest {
        val meldungen = mutableListOf<LocalAudio.Removal>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { LocalAudio.removals.toList(meldungen) }
        val dir = LocalAudio.dir(context)
        fun hochladen() = LocalAudio.replace(context, File(dir, "x.mp3.part").apply { writeText("neu") }, "x.mp3")

        assertTrue(hochladen())
        assertEquals(emptyList<LocalAudio.Removal>(), meldungen)
        assertTrue(hochladen())
        assertTrue(LocalAudio.delete(context, "x.mp3"))
        assertTrue(LocalAudio.delete(context, "x.mp3"))
        assertFalse(LocalAudio.delete(context, "x.txt"))
        assertEquals(
            listOf(LocalAudio.Removal("local:x.mp3", true), LocalAudio.Removal("local:x.mp3", false)), meldungen,
        )
    }

    @Test
    fun `Abschnittsende folgt Kapiteln, sonst Dateien, sonst dem Buchende`() {
        val item = PlayableItem(
            "b", "", "", 100.0, listOf(PlayTrack("1", 40.0), PlayTrack("2", 60.0)),
            listOf(Chapter(0.0, 30.0, ""), Chapter(30.0, 100.0, "")), null, false,
        )
        assertEquals(30.0, item.sectionEnd(10.0), 0.0)
        assertEquals(100.0, item.sectionEnd(30.0), 0.0)
        val ohneKapitel = item.copy(chapters = emptyList())
        assertEquals(40.0, ohneKapitel.sectionEnd(10.0), 0.0)
        assertEquals(100.0, ohneKapitel.sectionEnd(40.0), 0.0)
        assertEquals(100.0, ohneKapitel.copy(tracks = emptyList()).sectionEnd(5.0), 0.0)
    }
}
