package dev.shelfwatch.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** Server im Speicher. Protokolliert Aufrufe, kann ausfallen ([fehler]) und hängen ([sperre]). */
private class FakeServer(private val zeit: () -> Long) : ProgressApi {
    val aufrufe = mutableListOf<String>()
    val staende = HashMap<String, MediaProgress>()
    var konto = AbsUser(id = "idA", username = "anna")
    var gehoert = 0.0
    var fehler: (String) -> Exception? = { null }
    var sperre: CompletableDeferred<Unit>? = null
    private val sitzungen = HashMap<String, String>()
    private var nr = 0

    private suspend fun aufruf(name: String) {
        aufrufe += name
        sperre?.await()
        fehler(name)?.let { throw it }
    }

    fun setze(id: String, position: Double, um: Long = zeit(), beendet: Boolean = false) {
        staende[id] = MediaProgress(id, duration = 1000.0, currentTime = position, isFinished = beendet, lastUpdate = um)
    }

    fun vergissSitzungen() = sitzungen.clear()

    override suspend fun me(): AbsUser {
        aufruf("me")
        return konto.copy(mediaProgress = staende.values.toList())
    }

    override suspend fun progress(itemId: String): MediaProgress? {
        aufruf("get $itemId")
        return staende[itemId]
    }

    override suspend fun updateProgress(itemId: String, currentTime: Double, duration: Double, isFinished: Boolean) {
        aufruf("patch $itemId ${currentTime.toInt()}" + if (isFinished) " beendet" else "")
        // Wie ABS: „nicht mehr beendet“ setzt die Position zurück
        val zurueckgesetzt = staende[itemId]?.isFinished == true && !isFinished
        setze(itemId, if (zurueckgesetzt) 0.0 else currentTime, beendet = isFinished)
    }

    override suspend fun startSession(itemId: String): String {
        aufruf("open $itemId")
        return "s${++nr}".also { sitzungen[it] = itemId }
    }

    override suspend fun syncSession(sessionId: String, currentTime: Double, timeListened: Double, duration: Double) {
        aufruf("sync $sessionId ${currentTime.toInt()} +${timeListened.toInt()}")
        val item = sitzungen[sessionId] ?: throw ApiException(404, "")
        setze(item, currentTime)
        gehoert += timeListened
    }

    override suspend fun closeSession(sessionId: String) {
        aufruf("close $sessionId")
        sitzungen.remove(sessionId)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ProgressSyncerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = Prefs(context)
    private val clock = ServerClock()
    private val offline: (String) -> Exception? = { IOException("offline") }

    private inner class Umgebung(test: TestScope) {
        /** Uhrzeit der Uhr und des Servers; laufen gleich, solange [vorsprung] 0 ist */
        var vorsprung = 0L
        val serverZeit = { START + test.currentTime + vergangen }
        var vergangen = 0L
        val server = FakeServer(serverZeit)
        val store = ProgressStore(context, Json { ignoreUnknownKeys = true }, prefs) { serverZeit() + vorsprung }
        val geplant = mutableListOf<Boolean>()
        var heruntergeladen = emptySet<String>()
        val syncer = ProgressSyncer(
            server, prefs, store, clock, { geplant += it }, test.backgroundScope,
            downloaded = { heruntergeladen },
            now = { serverZeit() + vorsprung }, elapsed = { test.currentTime + vergangen },
        )
    }

    private fun test(block: suspend TestScope.(Umgebung) -> Unit) = runTest {
        prefs.saveLogin("http://abs", "t", "r", "anna", "idA")
        block(Umgebung(this))
    }

    private fun TestScope.warte(u: Umgebung, sek: Long) {
        u.vergangen += sek * 1000
        runCurrent()
    }

    // --- Normale Wiedergabe ---------------------------------------------------

    @Test
    fun `Buch gestartet, gehoert, geschlossen`() = test { u ->
        val b = u.syncer.open("b", 1000.0, 100.0)
        runCurrent()
        warte(u, 15)
        b.report(115.0, 15.0)
        runCurrent()
        warte(u, 5)
        b.close(120.0, 5.0)
        runCurrent()

        assertEquals(listOf("open b", "sync s1 115 +15", "sync s1 120 +5", "close s1"), u.server.aufrufe)
        assertEquals(0, u.store.pending.value)
        assertEquals(20.0, u.server.gehoert, 0.0)
    }

    @Test
    fun `Meldung ist sofort lokal gespeichert, auch wenn der Server haengt`() = test { u ->
        u.server.sperre = CompletableDeferred()
        val b = u.syncer.open("b", 1000.0, 0.0)
        runCurrent()
        b.report(50.0, 50.0)
        assertEquals(50.0, u.store.get("b")!!.currentTime, 0.0)
    }

    @Test
    fun `Buchwechsel schliesst erst das alte, dann oeffnet das neue`() = test { u ->
        val a = u.syncer.open("a", 1000.0, 0.0)
        runCurrent()
        val sperre = CompletableDeferred<Unit>().also { u.server.sperre = it }
        a.report(15.0, 15.0)
        runCurrent() // diese Übertragung hängt
        a.close(20.0, 5.0)
        val b = u.syncer.open("b", 1000.0, 300.0)
        b.report(315.0, 15.0)
        sperre.complete(Unit)
        runCurrent()

        assertEquals(
            listOf("open a", "sync s1 15 +15", "sync s1 20 +5", "close s1", "get b", "open b", "sync s2 315 +15"),
            u.server.aufrufe,
        )
    }

    @Test
    fun `Ende des Buchs meldet restliche Hoerzeit und beendet`() = test { u ->
        val b = u.syncer.open("b", 1000.0, 990.0)
        runCurrent()
        b.report(1000.0, 10.0, finished = true)
        runCurrent()
        assertEquals(listOf("open b", "sync s1 1000 +10", "patch b 1000 beendet", "close s1"), u.server.aufrufe)

        // Derselbe Titel von vorn: neue Sitzung
        warte(u, 61)
        b.report(15.0, 15.0)
        runCurrent()
        assertEquals(15.0, u.server.staende["b"]!!.currentTime, 0.0)
        assertEquals("sync s2 15 +15", u.server.aufrufe.last())
    }

    @Test
    fun `Schliessen nach langer Pause ueberschreibt neueren Handy-Stand nicht`() = test { u ->
        val b = u.syncer.open("b", 1000.0, 0.0)
        runCurrent()
        b.report(100.0, 100.0)
        runCurrent()
        warte(u, 7200)
        u.server.setze("b", 900.0)
        b.close(100.2, 0.1)
        runCurrent()

        assertEquals(900.0, u.server.staende["b"]!!.currentTime, 0.0)
        assertFalse(u.store.get("b")!!.dirty)
    }

    @Test
    fun `eigene Dateien erreichen den Server nie`() = test { u ->
        val b = u.syncer.open("local:x.mp3", 60.0, 0.0)
        b.report(20.0, 20.0)
        b.close(30.0, 10.0)
        runCurrent()
        assertEquals(emptyList<String>(), u.server.aufrufe)
        assertEquals(30.0, u.syncer.startPosition("local:x.mp3", 60.0), 0.0)
    }

    // --- H2: Konfliktregel ----------------------------------------------------

    @Test
    fun `Startposition kommt vom Handy, obwohl die Uhr vorgeht`() = test { u ->
        u.vorsprung = 3_600_000
        val b = u.syncer.open("b", 1000.0, 0.0)
        runCurrent()
        b.close(100.0, 100.0)
        runCurrent()
        warte(u, 60)
        u.server.setze("b", 500.0)

        assertEquals(500.0, u.syncer.startPosition("b", 1000.0), 0.0)
    }

    @Test
    fun `offener Stand einer vorgehenden Uhr verliert gegen neueren Handy-Stand`() = test { u ->
        u.vorsprung = 3_600_000
        clock.update(u.serverZeit() - 500, u.serverZeit() + u.vorsprung, u.serverZeit() + u.vorsprung)
        u.store.put("b", 100.0, 1000.0, false)
        warte(u, 60)
        u.server.setze("b", 500.0)

        assertTrue(u.syncer.pushPending())
        assertEquals(500.0, u.server.staende["b"]!!.currentTime, 0.0)
        assertEquals(500.0, u.store.get("b")!!.currentTime, 0.0)
        assertEquals(0, u.store.pending.value)
    }

    @Test
    fun `offline gehoerter neuerer Stand gewinnt`() = test { u ->
        u.server.setze("b", 500.0)
        warte(u, 60)
        u.store.put("b", 700.0, 1000.0, false)
        assertEquals(700.0, u.syncer.startPosition("b", 1000.0), 0.0)
        assertTrue(u.syncer.pushPending())
        assertEquals(700.0, u.server.staende["b"]!!.currentTime, 0.0)
    }

    @Test
    fun `eigene Meldung mit verlorener Antwort zaehlt nicht als neuerer Server-Stand`() = test { u ->
        val b = u.syncer.open("b", 1000.0, 0.0)
        runCurrent()
        b.report(100.0, 100.0)
        u.server.fehler = { if (it.startsWith("sync")) IOException("Antwort verloren") else null }
        runCurrent()
        b.report(400.0, 0.0, send = false) // Kapitelsprung
        warte(u, 10)
        u.server.setze("b", 100.0) // Anfrage kam verspätet doch noch an
        u.server.fehler = { null }
        warte(u, 60)

        assertTrue(u.syncer.pushPending())
        assertEquals(400.0, u.server.staende["b"]!!.currentTime, 0.0)
    }

    @Test
    fun `Startposition offline und bei haengendem Server aus lokalem Stand`() = test { u ->
        u.store.put("b", 700.0, 1000.0, false)
        u.server.fehler = offline
        assertEquals(700.0, u.syncer.startPosition("b", 1000.0), 0.0)
        u.server.sperre = CompletableDeferred()
        assertEquals(700.0, u.syncer.startPosition("b", 1000.0), 0.0)
        assertEquals(3_000, currentTime)
    }

    @Test
    fun `beendetes Buch erneut gehoert behaelt die Position`() = test { u ->
        u.server.setze("b", 1000.0, beendet = true)
        warte(u, 60)
        u.store.put("b", 200.0, 1000.0, false)
        assertTrue(u.syncer.pushPending())
        assertEquals(200.0, u.server.staende["b"]!!.currentTime, 0.0)
    }

    @Test
    fun `fetchMe gleicht bekannte Buecher ab`() = test { u ->
        u.store.markClean("b", u.store.put("b", 100.0, 1000.0, false))
        u.server.setze("b", 300.0)
        u.server.setze("nie-hier-gehoert", 5.0)
        u.syncer.fetchMe()
        assertEquals(300.0, u.store.get("b")!!.currentTime, 0.0)
        assertNull(u.store.get("nie-hier-gehoert"))
    }

    @Test
    fun `nie geoeffneter Download kennt den Server-Stand und ueberschreibt ihn offline nicht`() = test { u ->
        u.heruntergeladen = setOf("vom-pc")
        u.server.setze("vom-pc", 700.0)
        u.syncer.fetchMe()
        assertEquals(700.0, u.syncer.startPosition("vom-pc", 1000.0, serverWaitMs = 0), 0.0)
        assertFalse(u.store.get("vom-pc")!!.dirty)
    }

    // --- H3: Konten -----------------------------------------------------------

    @Test
    fun `offener Stand geht nicht an ein anderes Konto, dasselbe Konto holt ihn nach`() = test { u ->
        u.server.fehler = offline
        val b = u.syncer.open("b", 1000.0, 0.0)
        b.close(100.0, 100.0)
        runCurrent()
        u.syncer.changeAccount { prefs.clearTokens() }
        u.server.fehler = { null }
        u.server.aufrufe.clear()

        u.syncer.changeAccount { prefs.saveLogin("http://abs", "tb", "rb", "bernd", "idB") }
        assertEquals(0, u.store.pending.value)
        assertTrue(u.syncer.pushPending())
        assertEquals(emptyList<String>(), u.server.aufrufe)

        u.syncer.changeAccount { prefs.saveLogin("https://neu", "t2", "r2", "anna", "idA") }
        assertEquals(1, u.store.pending.value)
        assertTrue(u.syncer.pushPending())
        assertEquals(100.0, u.server.staende["b"]!!.currentTime, 0.0)
        assertEquals(100.0, u.server.gehoert, 0.0)
    }

    @Test
    fun `Kontowechsel bricht laufende Uebertragung ab und wartet nicht`() = test { u ->
        u.server.sperre = CompletableDeferred()
        val b = u.syncer.open("b", 1000.0, 0.0)
        b.report(100.0, 100.0)
        runCurrent()
        u.syncer.changeAccount { prefs.saveLogin("http://abs", "tb", "rb", "bernd", "idB") }
        u.server.sperre = null
        u.server.aufrufe.clear()

        // Späte Meldung des alten Buchs: gespeichert für anna, nicht gesendet als bernd
        b.close(130.0, 30.0)
        runCurrent()
        assertEquals(emptyList<String>(), u.server.aufrufe)
        assertNull(u.store.get("b"))
        assertEquals(130.0, u.store.get("b", account = "idA")!!.currentTime, 0.0)
    }

    @Test
    fun `Antwort aus frueherem Konto wird nicht uebernommen`() = test { u ->
        u.server.setze("b", 900.0)
        val sperre = CompletableDeferred<Unit>().also { u.server.sperre = it }
        val anfrage = async { u.syncer.fetchProgress("b") }
        runCurrent()
        u.syncer.changeAccount { prefs.saveLogin("http://abs", "tb", "rb", "bernd", "idB") }
        sperre.complete(Unit)
        anfrage.await()
        assertNull(u.store.get("b"))
        assertNull(u.store.get("b", account = "idA"))
    }

    @Test
    fun `fehlende Konto-ID wird nachgetragen, offline geht es ohne weiter`() = runTest {
        prefs.serverUrl = "http://abs"
        prefs.accessToken = "t"
        prefs.username = "Anna"
        val u = Umgebung(this)
        u.server.fehler = offline
        val b = u.syncer.open("b", 1000.0, 0.0)
        b.report(100.0, 100.0)
        runCurrent()
        assertFalse(u.syncer.pushPending())
        assertNull(prefs.userId)
        assertEquals(100.0, u.syncer.startPosition("b", 1000.0), 0.0)

        u.server.fehler = { null }
        assertTrue(u.syncer.pushPending())
        assertEquals("idA", prefs.userId)
        assertEquals(100.0, u.server.staende["b"]!!.currentTime, 0.0)

        // Das noch laufende Buch gehört weiter zum selben Konto
        b.report(120.0, 20.0)
        runCurrent()
        assertEquals(120.0, u.server.staende["b"]!!.currentTime, 0.0)
        assertEquals(0, u.store.pending.value)
    }

    // --- H4: Reihenfolge ------------------------------------------------------

    @Test
    fun `pushPending und laufende Meldung ueberholen sich nicht`() = test { u ->
        u.store.put("b", 100.0, 1000.0, false)
        val sperre = CompletableDeferred<Unit>().also { u.server.sperre = it }
        val push = launch { u.syncer.pushPending() }
        runCurrent() // hängt mit Stand 100
        val b = u.syncer.open("b", 1000.0, 100.0)
        b.report(200.0, 100.0)
        b.report(300.0, 100.0)
        runCurrent()
        assertEquals("nur eine Anfrage gleichzeitig", listOf("get b"), u.server.aufrufe)
        sperre.complete(Unit)
        push.join()
        runCurrent()

        assertEquals(300.0, u.server.staende["b"]!!.currentTime, 0.0)
        val gesendet = u.server.aufrufe.mapNotNull { Regex("^(?:patch b|sync s\\d+) (\\d+)").find(it)?.groupValues?.get(1)?.toInt() }
        assertEquals("nie rückwärts", gesendet.sorted(), gesendet)
        assertFalse("veralteter Zwischenstand", 200 in gesendet)
        assertEquals(0, u.store.pending.value)
    }

    // --- H5: Einplanen --------------------------------------------------------

    @Test
    fun `dauernde Fehlschlaege starten den Hintergrund-Sync nicht immer neu`() = test { u ->
        u.server.fehler = offline
        val b = u.syncer.open("b", 1000.0, 0.0)
        repeat(10) {
            warte(u, 15)
            b.report(15.0 * (it + 1), 15.0)
            runCurrent()
        }
        assertTrue(u.geplant.isNotEmpty())
        assertTrue("nur KEEP", u.geplant.none { it })
    }

    @Test
    fun `erreichbarer Server startet wartenden Sync neu, aber nicht alle 15 s`() = test { u ->
        u.store.put("alt", 50.0, 1000.0, false)
        val b = u.syncer.open("b", 1000.0, 0.0)
        repeat(4) {
            warte(u, 15)
            b.report(15.0 * (it + 1), 15.0)
            runCurrent()
        }
        assertEquals(listOf(true), u.geplant)
    }

    @Test
    fun `schedule bricht laufenden Durchgang nicht ab, der nimmt neue Staende mit`() = test { u ->
        u.store.put("a", 50.0, 1000.0, false)
        val sperre = CompletableDeferred<Unit>().also { u.server.sperre = it }
        val push = async { u.syncer.pushPending() }
        runCurrent()
        u.store.put("b", 60.0, 1000.0, false)
        u.syncer.schedule()
        assertEquals(emptyList<Boolean>(), u.geplant)
        sperre.complete(Unit)
        assertTrue(push.await())
        assertEquals(60.0, u.server.staende["b"]!!.currentTime, 0.0)

        u.store.put("c", 70.0, 1000.0, false)
        u.syncer.schedule()
        assertEquals(listOf(true), u.geplant)
    }

    // --- H6: geloeschtes Buch -------------------------------------------------

    @Test
    fun `geloeschtes Buch ist nicht mehr offen, lokaler Stand bleibt`() = test { u ->
        u.store.put("weg", 50.0, 1000.0, false, listenedSec = 50.0)
        u.server.fehler = { if ("weg" in it && !it.startsWith("get")) ApiException(404, "") else null }
        assertTrue(u.syncer.pushPending())
        assertEquals(0, u.store.pending.value)
        assertEquals(50.0, u.store.get("weg")!!.currentTime, 0.0)
        u.server.aufrufe.clear()
        assertTrue(u.syncer.pushPending())
        assertEquals("auch die Hörzeit ist erledigt", emptyList<String>(), u.server.aufrufe)
    }

    @Test
    fun `404 von einem Proxy bei gestopptem Server laesst den Stand offen`() = test { u ->
        u.store.put("b", 50.0, 1000.0, false)
        u.server.fehler = { ApiException(404, "") }
        assertFalse(u.syncer.pushPending())
        assertEquals(1, u.store.pending.value)
        assertEquals(0L, u.syncer.status.value.lastSuccessAt)
    }

    @Test
    fun `ein abgelehntes Buch haelt andere nicht auf`() = test { u ->
        u.store.put("a", 50.0, 1000.0, false)
        u.store.put("b", 60.0, 1000.0, false)
        u.server.fehler = { if (it.startsWith("patch a")) ApiException(500, "") else null }
        assertFalse(u.syncer.pushPending())
        assertEquals(setOf("a"), u.store.dirtyItems().keys)
    }

    // --- M8: Hoerzeit und Sitzungen -------------------------------------------

    @Test
    fun `Hoerzeit nach Fehlschlag wird beim naechsten Mal mitgesendet`() = test { u ->
        val b = u.syncer.open("b", 1000.0, 0.0)
        runCurrent()
        u.server.fehler = offline
        b.report(15.0, 15.0)
        runCurrent()
        u.server.fehler = { null }
        warte(u, 15)
        b.report(30.0, 15.0)
        runCurrent()
        assertEquals("sync s1 30 +30", u.server.aufrufe.last())
        assertEquals(30.0, u.server.gehoert, 0.0)
    }

    @Test
    fun `offline gestartetes Buch bekommt spaeter eine Sitzung, hoechstens ein Versuch pro Minute`() = test { u ->
        u.server.fehler = { if (it.startsWith("open")) IOException("offline") else null }
        val b = u.syncer.open("b", 1000.0, 0.0)
        runCurrent()
        repeat(4) {
            warte(u, 15)
            b.report(15.0 * (it + 1), 15.0)
            runCurrent()
        }
        assertEquals(2, u.server.aufrufe.count { it == "open b" })
        u.server.fehler = { null }
        repeat(4) {
            warte(u, 15)
            b.report(60.0 + 15 * (it + 1), 15.0)
            runCurrent()
        }
        assertEquals(3, u.server.aufrufe.count { it == "open b" })
        assertEquals(120.0, u.server.gehoert, 0.0)
    }

    @Test
    fun `nach 404 der Sitzung wird eine neue geoeffnet`() = test { u ->
        val b = u.syncer.open("b", 1000.0, 0.0)
        runCurrent()
        u.server.vergissSitzungen()
        warte(u, 15)
        b.report(15.0, 15.0)
        runCurrent()
        assertEquals("Position kommt trotzdem an", 15.0, u.server.staende["b"]!!.currentTime, 0.0)
        assertEquals("nicht sofort erneut", 1, u.server.aufrufe.count { it == "open b" })
        warte(u, 60)
        b.report(75.0, 60.0)
        runCurrent()
        assertEquals("sync s2 75 +75", u.server.aufrufe.last())
    }

    @Test
    fun `offline zu Ende gehoerte Hoerzeit wird ueber eine kurze Sitzung nachgetragen`() = test { u ->
        u.server.fehler = offline
        val b = u.syncer.open("b", 1000.0, 940.0)
        runCurrent()
        b.report(1000.0, 60.0, finished = true)
        b.close(1000.0, 0.0, finished = true)
        runCurrent()
        u.server.fehler = { null }
        u.server.aufrufe.clear()

        assertTrue(u.syncer.pushPending())
        assertEquals(listOf("get b", "open b", "sync s1 1000 +60", "patch b 1000 beendet", "close s1"), u.server.aufrufe)
        assertTrue(u.server.staende["b"]!!.isFinished)
        assertEquals(60.0, u.server.gehoert, 0.0)
    }

    @Test
    fun `nachgetragene Hoerzeit veraendert neueren Server-Stand nicht`() = test { u ->
        u.store.put("a", 100.0, 1000.0, false, listenedSec = 60.0)
        u.store.put("b", 100.0, 1000.0, false, listenedSec = 60.0)
        warte(u, 60)
        u.server.setze("a", 500.0)
        u.server.setze("b", 300.0, beendet = true)
        assertTrue(u.syncer.pushPending())
        assertEquals(500.0, u.server.staende["a"]!!.currentTime, 0.0)
        assertTrue(u.server.staende["b"]!!.isFinished)
        assertEquals("beendetes Buch würde durch eine Sitzung wieder geöffnet", 60.0, u.server.gehoert, 0.0)
    }

    @Test
    fun `Hoerzeit eines schon uebertragenen Stands setzt neueren Handy-Stand nicht zurueck`() = test { u ->
        u.store.put("alt", 100.0, 1000.0, false, listenedSec = 60.0)
        val b = u.syncer.open("b", 1000.0, 0.0)
        runCurrent()
        assertTrue(u.syncer.pushPending())
        assertFalse(u.store.get("alt")!!.dirty)

        warte(u, 60)
        u.server.setze("alt", 500.0)
        b.close(0.0, 0.0)
        runCurrent()
        assertTrue(u.syncer.pushPending())
        assertEquals(500.0, u.server.staende["alt"]!!.currentTime, 0.0)
        assertEquals(500.0, u.store.get("alt")!!.currentTime, 0.0)
        assertEquals(60.0, u.server.gehoert, 0.0)
    }

    @Test
    fun `Nachtragen verdraengt nicht die Sitzung des laufenden Buchs`() = test { u ->
        u.store.put("alt", 100.0, 1000.0, false, listenedSec = 60.0)
        val b = u.syncer.open("b", 1000.0, 0.0)
        runCurrent()
        assertTrue(u.syncer.pushPending())
        assertFalse("open alt" in u.server.aufrufe)
        assertEquals(100.0, u.server.staende["alt"]!!.currentTime, 0.0)

        b.close(0.0, 0.0)
        runCurrent()
        assertTrue(u.syncer.pushPending())
        assertEquals(60.0, u.server.gehoert, 0.0)
    }

    // --- Status ---------------------------------------------------------------

    @Test
    fun `ohne offene Eintraege kein Erfolg gemeldet`() = test { u ->
        assertTrue(u.syncer.pushPending())
        assertEquals(0L, u.syncer.status.value.lastSuccessAt)
    }

    @Test
    fun `letzter Erfolg ueberlebt Neustart, Fehlschlag aendert ihn nicht`() = test { u ->
        u.store.put("b", 1.0, 1000.0, false)
        u.syncer.pushPending()
        val zeit = u.syncer.status.value.lastSuccessAt
        assertEquals(u.serverZeit(), zeit)

        u.server.fehler = offline
        warte(u, 60)
        u.store.put("b", 5.0, 1000.0, false)
        u.syncer.pushPending()
        assertEquals(zeit, u.syncer.status.value.lastSuccessAt)
        assertEquals("offline", u.syncer.status.value.lastError)
        assertEquals(zeit, Umgebung(this).syncer.status.value.lastSuccessAt)
    }

    @Test
    fun `flush wartet hoechstens die angegebene Zeit`() = test { u ->
        u.server.sperre = CompletableDeferred()
        val b = u.syncer.open("b", 1000.0, 0.0)
        b.close(10.0, 10.0)
        assertFalse(u.syncer.flush(5_000))
        assertEquals(5_000, currentTime)
        assertEquals(1, u.store.pending.value)
    }

    private companion object {
        const val START = 1_700_000_000_000L
    }
}
