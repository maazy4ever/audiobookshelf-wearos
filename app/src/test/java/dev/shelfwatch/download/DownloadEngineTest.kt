package dev.shelfwatch.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.R
import dev.shelfwatch.data.AbsApi
import dev.shelfwatch.data.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
class DownloadEngineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val abs = AbsServer()
    private val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
    private val prefs = Prefs(context).apply { saveLogin(abs.server.url("/").toString(), "t", "r", "anna", "idA") }
    private val json = Json { ignoreUnknownKeys = true }
    private val api = AbsApi(prefs, http, json)
    private val uhr = AtomicLong(1_000_000)
    private val frei = AtomicLong(Long.MAX_VALUE / 2)
    private val schnell = DownloadEngine.Limits(retryStepMs = 1, retryMaxMs = 1)

    private inner class Netz : DownloadNetwork {
        @Volatile var online = true
        val wartend = AtomicInteger()
        val freigaben = AtomicInteger()
        override suspend fun client() = http
        override fun succeeded() {}
        override fun failed() {}
        override suspend fun awaitOnline(timeoutMs: Long) {
            wartend.incrementAndGet()
            while (!online) delay(5)
        }
        override fun release() { freigaben.incrementAndGet() }
    }

    private class Start(var erlaubt: Boolean = true) : DownloadLauncher {
        val starts = AtomicInteger()
        val spaeter = AtomicInteger()
        override fun launch(): Boolean { starts.incrementAndGet(); return erlaubt }
        override fun resumeLater() { spaeter.incrementAndGet() }
    }

    private class Dienst : DownloadHost {
        val leerlauf = AtomicInteger()
        override fun onBookStarted() {}
        override fun onIdle() { leerlauf.incrementAndGet() }
    }

    /** Ein App-Prozess: neue Engine und Ablage über denselben Dateien und Einstellungen. */
    private inner class Prozess {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val ablage = DownloadStore(context, json)
        val netz = Netz()
        val start = Start()
        val dienst = Dienst()
        val fertig = CopyOnWriteArrayList<String>()
        val engine = DownloadEngine(
            context, api, prefs, ablage, FileDownloader(frei::get), netz, start, scope,
            onFinished = { fertig += it.itemId }, freeBytes = frei::get, limits = schnell, elapsed = uhr::get,
        )

        fun zustand(id: String) = engine.state.value[id]
        fun beenden() = runBlocking {
            scope.cancel()
            scope.coroutineContext.job.join()
        }
    }

    private val p = Prozess()

    @After
    fun aufraeumen() {
        p.beenden()
        abs.server.close()
    }

    private fun warteAuf(was: String, bedingung: () -> Boolean) = runBlocking {
        val ende = System.nanoTime() + 15_000_000_000L
        while (!bedingung()) {
            assertTrue("Zeit abgelaufen: $was", System.nanoTime() < ende)
            delay(5)
        }
    }

    private fun warteAuf(job: Job) = runBlocking { withTimeout(5_000) { job.join() } }

    private fun buch(id: String, vararg groessen: Int = intArrayOf(200_000)) {
        abs.buecher[id] = groessen.mapIndexed { i, n -> ServerDatei(bytes(n, i * 10)) }
    }

    private fun assertVollstaendig(id: String, prozess: Prozess = p) {
        val d = prozess.ablage.get(id)!!
        abs.buecher.getValue(id).forEachIndexed { i, datei ->
            assertArrayEquals(datei.inhalt, prozess.ablage.trackFile(id, d.tracks[i]).readBytes())
        }
    }

    /** Liefert die Dateien nur tröpfchenweise. */
    private fun langsam() {
        abs.sonderfall = { r ->
            if ("/file/" !in r.url.encodedPath) null
            else MockResponse.Builder().body(Buffer().write(ByteArray(200_000))).throttleBody(20_000, 1, TimeUnit.HOURS).build()
        }
    }

    @Test
    fun `laedt mehrere Buecher der Reihe nach`() {
        buch("b1", 100_000, 50_000)
        buch("b2")
        assertTrue(p.engine.enqueue("b1"))
        assertTrue(p.engine.enqueue("b2"))
        assertEquals(DlState.Status.QUEUED, p.zustand("b1")?.status)
        p.engine.addHost(p.dienst)
        warteAuf("fertig") { p.fertig.size == 2 && p.dienst.leerlauf.get() > 0 }
        assertEquals(listOf("b1", "b2"), p.fertig)
        assertVollstaendig("b1")
        assertVollstaendig("b2")
        assertEquals(emptyMap<String, DlState>(), p.engine.state.value)
        assertFalse(p.engine.hasUnfinished)
        assertTrue(p.netz.freigaben.get() > 0)
        assertTrue(p.engine.releaseIfIdle(p.dienst))
    }

    @Test
    fun `Abbrechen wirkt auch beim Warten auf Netz sofort`() {
        buch("b1")
        buch("b2")
        abs.sonderfall = { r -> if ("b1" in r.url.encodedPath) MockResponse(code = 503) else null }
        p.netz.online = false
        p.engine.addHost(p.dienst)
        p.engine.enqueue("b1")
        p.engine.enqueue("b2")
        warteAuf("wartet") { p.zustand("b1")?.waitingForNetwork == true && p.netz.wartend.get() > 0 }
        warteAuf(p.engine.remove("b1"))
        assertNull(p.zustand("b1"))
        assertFalse(p.ablage.dir("b1").exists())
        warteAuf("b2 fertig") { p.fertig == listOf("b2") }
    }

    @Test
    fun `Abbrechen und sofort neu starten liefert eine saubere Datei`() {
        buch("b1")
        langsam()
        p.engine.addHost(p.dienst)
        p.engine.enqueue("b1")
        warteAuf("laeuft") { (p.ablage.dir("b1").listFiles()?.sumOf { it.length() } ?: 0) > 20_000 }
        repeat(5) {
            p.engine.remove("b1")
            if (it == 4) abs.sonderfall = { null }
            p.engine.enqueue("b1")
        }
        warteAuf("fertig") { p.fertig == listOf("b1") }
        assertVollstaendig("b1")
        assertEquals(setOf("meta.json", "001.mp3"), p.ablage.dir("b1").list()!!.toSet())
    }

    @Test
    fun `voller Speicher ist endgueltig, danach laesst sich fortsetzen`() {
        buch("b1")
        frei.set(1_000_000)
        p.engine.addHost(p.dienst)
        p.engine.enqueue("b1")
        warteAuf("gescheitert") { p.zustand("b1")?.status == DlState.Status.FAILED }
        assertEquals(context.getString(R.string.err_dl_no_space), p.zustand("b1")?.error)
        assertFalse(p.engine.hasUnfinished)
        assertTrue(abs.anfragen.none { "/file/" in it })
        frei.set(Long.MAX_VALUE / 2)
        p.engine.enqueue("b1")
        warteAuf("fertig") { p.fertig == listOf("b1") }
    }

    @Test
    fun `endgueltiger Fehler behaelt Teilbytes und setzt fort`() {
        buch("b1", 100_000, 100_000)
        val zweite = abs.buecher.getValue("b1")[1]
        zweite.abbruchNach = 40_000
        var gesperrt = false
        abs.sonderfall = { r ->
            if (r.headers["Range"] == null) null
            else MockResponse(code = 404).takeIf { gesperrt }
        }
        gesperrt = true
        p.engine.addHost(p.dienst)
        p.engine.enqueue("b1")
        warteAuf("gescheitert") { p.zustand("b1")?.status == DlState.Status.FAILED }
        assertEquals(context.getString(R.string.err_file_access), p.zustand("b1")?.error)
        val eintrag = runBlocking { p.engine.incomplete.first() }.single()
        assertEquals("Buch b1", eintrag.title)
        assertEquals(200_000L, eintrag.totalBytes)
        assertTrue(eintrag.loadedBytes in 100_001..140_000)
        assertTrue(p.zustand("b1")!!.progress > 0.5f)
        // App-Start und WLAN wiederholen das nicht von selbst
        p.engine.resumePending()
        assertEquals(DlState.Status.FAILED, p.zustand("b1")?.status)

        gesperrt = false
        p.engine.enqueue("b1")
        warteAuf("fertig") { p.fertig == listOf("b1") }
        assertVollstaendig("b1")
        assertEquals(emptyList<IncompleteDownload>(), runBlocking { p.engine.incomplete.first() })
    }

    @Test
    fun `veraltete Groesse in den Metadaten fuehrt nicht zu erneutem Laden`() {
        buch("b1")
        abs.metaGroesse = { it.inhalt.size - 5_000 }
        p.engine.addHost(p.dienst)
        p.engine.enqueue("b1")
        warteAuf("fertig") { p.fertig == listOf("b1") }
        assertVollstaendig("b1")
        assertEquals(1, abs.anfragen.count { "/file/" in it })
    }

    @Test
    fun `Stillstand pausiert und bleibt in der Warteschlange`() {
        buch("b1")
        abs.sonderfall = { MockResponse(code = 503) }
        p.engine.addHost(p.dienst)
        p.engine.enqueue("b1")
        warteAuf("wartet") { p.zustand("b1")?.waitingForNetwork == true }
        assertTrue(p.engine.isWorking())
        uhr.addAndGet(31 * 60_000L)
        warteAuf("pausiert") { p.zustand("b1")?.status == DlState.Status.PAUSED && p.dienst.leerlauf.get() > 0 }
        assertFalse(p.engine.isWorking())
        assertEquals(1, p.start.spaeter.get())
        assertEquals(listOf("b1"), prefs.downloadQueue)

        abs.sonderfall = { null }
        assertTrue(p.engine.resumePending())
        warteAuf("fertig") { p.fertig == listOf("b1") }
    }

    @Test
    fun `endet der Dienst, setzt der naechste Prozess fort`() {
        buch("b1")
        buch("b2")
        abs.buecher.getValue("b1")[0].abbruchNach = 80_000
        p.netz.online = false
        p.engine.addHost(p.dienst)
        p.engine.enqueue("b1")
        p.engine.enqueue("b2")
        warteAuf("wartet") { p.zustand("b1")?.waitingForNetwork == true }
        p.engine.removeHost(p.dienst, "Zeitlimit")
        assertEquals(DlState.Status.PAUSED, p.zustand("b1")?.status)
        assertEquals("Zeitlimit", p.zustand("b2")?.error)
        assertEquals(1, p.start.spaeter.get())
        p.beenden()

        val neu = Prozess()
        try {
            assertEquals(DlState.Status.PAUSED, neu.zustand("b1")?.status)
            assertTrue(neu.zustand("b1")!!.progress > 0.1f)
            assertTrue(neu.engine.resumePending())
            assertEquals(1, neu.start.starts.get())
            neu.engine.addHost(neu.dienst)
            warteAuf("fertig") { neu.fertig == listOf("b1", "b2") }
            assertVollstaendig("b1", neu)
            assertEquals(2, abs.anfragen.count { "/items/b1/file/" in it }) // begonnen und fortgesetzt
        } finally {
            neu.beenden()
        }
    }

    @Test
    fun `ohne erlaubten Start bleibt der Auftrag vorgemerkt`() {
        buch("b1")
        p.start.erlaubt = false
        assertFalse(p.engine.enqueue("b1"))
        assertEquals(DlState.Status.QUEUED, p.zustand("b1")?.status)
        assertEquals(1, p.start.spaeter.get())
        assertFalse(p.engine.isWorking())
        p.engine.addHost(p.dienst)
        warteAuf("fertig") { p.fertig == listOf("b1") }
    }

    @Test
    fun `Host wird nur ohne offene Auftraege freigegeben`() {
        buch("b1")
        langsam()
        p.engine.addHost(p.dienst)
        assertEquals(1, p.dienst.leerlauf.get())
        p.engine.enqueue("b1")
        assertFalse(p.engine.releaseIfIdle(p.dienst))
        warteAuf(p.engine.remove("b1"))
        warteAuf("leer") { p.dienst.leerlauf.get() == 2 }
        assertTrue(p.engine.releaseIfIdle(p.dienst))
        p.engine.enqueue("b1")
        assertEquals(1, p.start.starts.get())
    }
}
