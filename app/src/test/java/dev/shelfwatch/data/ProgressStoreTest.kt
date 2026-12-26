package dev.shelfwatch.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProgressStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = Prefs(context)
    private val sp = context.getSharedPreferences("progress", Context.MODE_PRIVATE)
    private var zeit = 1_000_000L

    private fun store() = ProgressStore(context, json, prefs) { zeit }

    /** Anmeldung unter Version 1.x: ohne Konto-ID. */
    private fun altAngemeldet(name: String) {
        prefs.serverUrl = "http://abs"
        prefs.accessToken = "t"
        prefs.username = name
    }

    /** Eintrag im Format von Version 1.x, ohne spätere Felder. */
    private fun altEintrag(id: String, position: Double, dirty: Boolean = true) {
        sp.edit().putString(id, """{"currentTime":$position,"duration":100.0,"isFinished":false,"lastUpdate":5,"dirty":$dirty}""").commit()
    }

    private fun anmelden(name: String, id: String?) = prefs.saveLogin("http://abs", "t", "r", name, id)

    @Test
    fun `put speichert offen und ueberlebt Neustart`() {
        val store = store()
        assertNull(store.get("a"))
        store.put("a", 12.5, 100.0, isFinished = false, listenedSec = 3.0)

        val neu = store()
        assertEquals(12.5, neu.get("a")!!.currentTime, 0.0)
        assertEquals(3.0, neu.get("a")!!.unsentListened, 0.0)
        assertTrue(neu.get("a")!!.dirty)
        assertEquals(1, neu.pending.value)
    }

    @Test
    fun `markClean wirkt nur mit aktueller Versionsmarke`() {
        val store = store()
        val marken = List(3) { store.put("a", it.toDouble(), 100.0, isFinished = false) }
        assertEquals("gleiche Millisekunde, trotzdem verschieden", 3, marken.toSet().size)

        store.markClean("a", marken[1])
        assertTrue(store.get("a")!!.dirty)
        store.markClean("a", marken[2])
        assertFalse(store.get("a")!!.dirty)
        assertEquals(0, store.pending.value)
    }

    @Test
    fun `nach dem Zurueckstellen der Uhr gilt die neue Zeit`() {
        val store = store()
        store.put("a", 1.0, 100.0, false)
        zeit -= 3_600_000
        assertEquals(zeit, store.put("a", 2.0, 100.0, false))
    }

    @Test
    fun `adoptServer verwirft Antworten, die von einer Aenderung ueberholt wurden`() {
        val store = store()
        val stamp = store.put("a", 50.0, 100.0, false)
        val vorher = store.get("a")
        store.markClean("a", stamp)

        // Antwort von vor der Übertragung: alter Server-Stand
        assertFalse(store.adoptServer(MediaProgress("a", currentTime = 10.0), vorher))
        assertEquals(50.0, store.get("a")!!.currentTime, 0.0)
        assertTrue(store.adoptServer(MediaProgress("a", currentTime = 70.0), store.get("a")))
        assertEquals(70.0, store.get("a")!!.currentTime, 0.0)
    }

    @Test
    fun `entries meldet Aenderungen`() {
        val store = store()
        store.put("a", 1.0, 100.0, false)
        assertEquals(setOf("a"), store.entries.value.keys)
    }

    // --- Migration von Version 1.x --------------------------------------------

    @Test
    fun `Altdaten gehoeren dem angemeldeten Konto, auch solange dessen ID fehlt`() {
        altAngemeldet("Anna")
        altEintrag("a", 11.0)

        val store = store()
        assertEquals(11.0, store.get("a")!!.currentTime, 0.0)
        assertEquals(1, store.pending.value)
        store.put("b", 22.0, 100.0, false)

        prefs.userId = "idA"
        store.useCurrentAccount()
        assertEquals(11.0, store.get("a")!!.currentTime, 0.0)
        assertEquals(22.0, store.get("b")!!.currentTime, 0.0)
        assertEquals(setOf("@idA/a", "@idA/b"), sp.all.keys)
        assertEquals(2, store().pending.value)
    }

    @Test
    fun `Abbruch vor der Migration laesst Altdaten unveraendert, Wiederholung holt sie nach`() {
        altAngemeldet("anna")
        altEintrag("a", 11.0)
        val vorher = sp.all.toMap()

        // Abbruch, nachdem die ID gespeichert ist, aber bevor der Fortschritt verschoben wurde
        prefs.userId = "idA"
        assertEquals(vorher, sp.all)

        assertEquals(11.0, store().get("a")!!.currentTime, 0.0)
        assertEquals(setOf("@idA/a"), sp.all.keys)
        assertEquals("zweiter Start ändert nichts", 11.0, store().get("a")!!.currentTime, 0.0)
    }

    @Test
    fun `Abbruch zwischen Namensschluessel und ID`() {
        altAngemeldet("anna")
        altEintrag("a", 11.0)
        store()
        assertEquals(setOf("@name:anna/a"), sp.all.keys)

        prefs.userId = "idA" // danach Absturz, kein useCurrentAccount
        assertEquals(11.0, store().get("a")!!.currentTime, 0.0)
    }

    @Test
    fun `beim Zusammenfuehren gewinnt der offene Stand, Hoerzeit wird addiert`() {
        fun eintrag(pos: Double, zeit: Long, dirty: Boolean) =
            json.encodeToString(LocalProgress(pos, 100.0, lastUpdate = zeit, dirty = dirty, unsentListened = 4.0))
        sp.edit().putString("@name:anna/a", eintrag(30.0, 5, true)).putString("@idA/a", eintrag(40.0, 9, false)).commit()
        anmelden("anna", "idA")

        val p = store().get("a")!!
        assertEquals(30.0, p.currentTime, 0.0)
        assertEquals(8.0, p.unsentListened, 0.0)
    }

    @Test
    fun `unlesbarer Eintrag stoert nicht und bleibt liegen`() {
        altAngemeldet("anna")
        altEintrag("a", 11.0)
        sp.edit().putString("kaputt", "{").commit()
        assertEquals(setOf("a"), store().entries.value.keys)
        assertEquals("{", sp.getString("kaputt", null))
    }

    // --- Kontowechsel ---------------------------------------------------------

    @Test
    fun `anderes Konto sieht fremden Fortschritt nicht, dasselbe findet ihn wieder`() {
        anmelden("anna", "idA")
        val store = store()
        store.put("a", 11.0, 100.0, false)
        store.put("local:lied.mp3", 5.0, 60.0, false)

        anmelden("bernd", "idB")
        store.useCurrentAccount()
        assertNull(store.get("a"))
        assertEquals(0, store.pending.value)
        assertEquals("eigene Dateien sind kontofrei", 5.0, store.get("local:lied.mp3")!!.currentTime, 0.0)
        store.put("a", 77.0, 100.0, false)

        prefs.clearTokens()
        prefs.saveLogin("https://neue-adresse", "t2", null, "anna", "idA")
        store.useCurrentAccount()
        assertEquals(11.0, store.get("a")!!.currentTime, 0.0)
        assertTrue(store.get("a")!!.dirty)
    }

    @Test
    fun `Altdaten ohne ID gehen beim Anmelden als anderer Nutzer nicht an diesen`() {
        altAngemeldet("Anna")
        altEintrag("a", 11.0)
        val store = store()

        prefs.clearTokens()
        anmelden("bernd", "idB")
        store.useCurrentAccount()
        assertNull(store.get("a"))
        assertEquals(0, store.pending.value)
        assertNull("auch nicht nach Neustart", store().get("a"))

        anmelden("anna", "idA")
        val wieder = store()
        assertEquals(11.0, wieder.get("a")!!.currentTime, 0.0)
        assertTrue(wieder.get("a")!!.dirty)
    }

    @Test
    fun `Meldung unter vorlaeufigem Kontoschluessel landet beim richtigen Konto`() {
        altAngemeldet("anna")
        val store = store()
        val alt = store.account
        prefs.userId = "idA"
        store.useCurrentAccount()
        assertNotEquals(alt, store.account)

        store.put("a", 9.0, 100.0, false, account = alt)
        assertEquals(9.0, store.get("a")!!.currentTime, 0.0)
    }

    @Test
    fun `eigene Dateien sind nie offen`() {
        val store = store()
        store.put("local:x.mp3", 5.0, 60.0, false, listenedSec = 9.0)
        assertFalse(store.get("local:x.mp3")!!.dirty)
        assertEquals(0.0, store.get("local:x.mp3")!!.unsentListened, 0.0)
        assertEquals(setOf("local:x.mp3"), sp.all.keys)
    }
}
