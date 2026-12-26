package dev.shelfwatch.companion

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.Graph
import dev.shelfwatch.R
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.download.AbsServer
import dev.shelfwatch.download.DlState
import dev.shelfwatch.download.DownloadEngine
import dev.shelfwatch.download.DownloadHost
import dev.shelfwatch.download.DownloadLauncher
import dev.shelfwatch.download.DownloadNetwork
import dev.shelfwatch.download.DownloadStore
import dev.shelfwatch.download.DownloadedItem
import dev.shelfwatch.download.FileDownloader
import dev.shelfwatch.download.LocalTrack
import dev.shelfwatch.download.ServerDatei
import dev.shelfwatch.download.bytes
import dev.shelfwatch.playback.LocalAudio
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

/** Routen über echte Sockets, so wie die Windows-App sie anspricht. */
@RunWith(RobolectricTestRunner::class)
class CompanionRoutesTest {
    private val abs = AbsServer()
    private val app = ApplicationProvider.getApplicationContext<Application>().also {
        Prefs(it).saveLogin(abs.server.url("/").toString(), "t", null, "anna", "idA")
        Graph.init(it)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val frei = AtomicLong(10L * 1024 * 1024 * 1024)
    private var startErlaubt = true
    private val ablage = DownloadStore(app, Graph.json)
    private val uploads = Uploads(app)
    private val engine = DownloadEngine(
        app, Graph.api, Graph.prefs, ablage, FileDownloader(),
        network = object : DownloadNetwork {
            override suspend fun client() = Graph.http
            override fun succeeded() {}
            override fun failed() {}
            override suspend fun awaitOnline(timeoutMs: Long) {}
            override fun release() {}
        },
        launcher = object : DownloadLauncher {
            override fun launch() = startErlaubt
            override fun resumeLater() {}
        },
        scope = scope,
        freeBytes = frei::get,
    )
    private val routen = CompanionRoutes(
        app, Graph.json, Graph.prefs, Graph.auth, ablage, engine, Graph.progress, Graph.syncer, Graph.playback,
        uploads, freeBytes = frei::get,
    )
    private val zeiten = HttpServer.Timeouts(headMs = 1_000, bodyMs = 1_000, lingerIdleMs = 500)
    private val server = HttpServer(scope, zeiten, maxConnections = 4, handler = routen::handle)
    private val port = server.start(0)
    private val pin = Graph.prefs.companionPin
    private val dir = LocalAudio.dir(app)

    @After
    fun aufraeumen() {
        server.close()
        scope.cancel()
        abs.server.close()
    }

    private fun kopf(anfrage: String, laenge: Long? = null, expect: Boolean = false, code: String = pin) = buildString {
        append("$anfrage HTTP/1.1\r\nHost: uhr\r\nX-ShelfWatch-Pin: $code\r\n")
        laenge?.let { append("Content-Length: $it\r\n") }
        if (expect) append("Expect: 100-continue\r\n")
        append("\r\n")
    }.toByteArray()

    private fun verbinde() = Socket("127.0.0.1", port).apply { soTimeout = 10_000 }

    /** Sendet alles, liest dann bis zum Verbindungsende. Liefert Statuscode und Inhalt. */
    private fun frage(anfrage: String, inhalt: ByteArray? = null, code: String = pin): Pair<Int, String> = verbinde().use { s ->
        s.getOutputStream().write(kopf(anfrage, inhalt?.size?.toLong(), code = code) + (inhalt ?: ByteArray(0)))
        antwort(s)
    }

    private fun antwort(s: Socket): Pair<Int, String> {
        val alles = ByteArrayOutputStream().also { s.getInputStream().copyTo(it) }.toString("UTF-8")
        return alles.split(' ')[1].toInt() to alles.substringAfter("\r\n\r\n")
    }

    private fun zeile(s: Socket): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val c = s.getInputStream().read()
            if (c < 0 || c == '\n'.code) return out.toString("UTF-8").trim()
            out.write(c)
        }
    }

    private fun assertFehler(code: Int, text: Int, antwort: Pair<Int, String>) {
        assertEquals(code to """{"ok":false,"error":"${app.getString(text)}"}""", antwort)
    }

    private fun warteAuf(was: String, bedingung: () -> Boolean) {
        val ende = System.nanoTime() + 10_000_000_000L
        while (!bedingung()) {
            assertTrue("Zeit abgelaufen: $was", System.nanoTime() < ende)
            Thread.sleep(5)
        }
    }

    // --- Allgemein --------------------------------------------------------------

    @Test
    fun `hello geht ohne Code, alles andere nicht`() {
        assertEquals(200, frage("GET /api/hello", code = "").first)
        assertFehler(401, R.string.err_wrong_code, frage("GET /api/status", code = "falsch"))
        assertEquals(404, frage("GET /api/quatsch").first)
        assertEquals(200, frage("GET /api/status").first)
        repeat(5) { frage("GET /api/status", code = "falsch") }
        assertFehler(429, R.string.err_too_many_attempts, frage("GET /api/status"))
    }

    @Test
    fun `kaputte Anfragen bekommen eine Antwort`() {
        assertEquals(400, verbinde().use { it.getOutputStream().write("quatsch\r\n\r\n".toByteArray()); antwort(it) }.first)
        assertEquals(408, verbinde().use { it.getOutputStream().write("GET / HT".toByteArray()); antwort(it) }.first)
        assertEquals(400, frage("POST /api/downloads", "{".toByteArray()).first)
        assertEquals(413, frage("POST /api/downloads", ByteArray(70_000)).first)
    }

    @Test
    fun `ueberzaehlige Verbindungen werden abgewiesen`() {
        val offen = List(4) { verbinde() }
        assertEquals(503, frage("GET /api/hello").first)
        offen.forEach { it.close() }
        warteAuf("wieder frei") { frage("GET /api/hello").first == 200 }
    }

    // --- Downloads --------------------------------------------------------------

    @Test
    fun `Download vom PC laedt, sobald ein Host da ist`() {
        abs.buecher["b1"] = listOf(ServerDatei(bytes(10_000)))
        val auftrag = """{"itemId":"b1"}""".toByteArray()
        startErlaubt = false
        assertFehler(409, R.string.err_download_deferred, frage("POST /api/downloads", auftrag))
        startErlaubt = true
        assertEquals(200, frage("POST /api/downloads", auftrag).first)
        engine.addHost(object : DownloadHost {
            override fun onBookStarted() {}
            override fun onIdle() {}
        })
        warteAuf("fertig") { "\"status\":\"complete\"" in frage("GET /api/downloads").second }
        assertEquals(200, frage("POST /api/downloads", auftrag).first) // schon da
        assertFehler(400, R.string.err_invalid_id, frage("POST /api/downloads", """{"itemId":"../x"}""".toByteArray()))
    }

    @Test
    fun `Zustaende tragen die bekannten Werte`() {
        val spur = LocalTrack(1, "i", "a.mp3", "mp3", 1.0, 100)
        ablage.saveMeta(DownloadedItem("fertig", title = "F", duration = 1.0, tracks = emptyList(), complete = true))
        ablage.saveMeta(DownloadedItem("halb", title = "H", duration = 1.0, tracks = listOf(spur)))
        FileDownloader.partFile(ablage.trackFile("halb", spur)).writeBytes(ByteArray(50))
        engine.enqueue("neu")
        val liste = Graph.json.decodeFromString<List<CDownload>>(frage("GET /api/downloads").second).associateBy { it.itemId }
        assertEquals("complete" to 1.0, liste.getValue("fertig").run { status to progress })
        assertEquals("incomplete" to 0.5, liste.getValue("halb").run { status to progress })
        assertEquals("queued" to 0.0, liste.getValue("neu").run { status to progress })

        assertEquals(200 to """{"ok":true}""", frage("DELETE /api/downloads/halb"))
        assertFalse(ablage.dir("halb").exists())
        assertFehler(400, R.string.err_invalid_id, frage("DELETE /api/downloads/a..b"))
    }

    // --- Uploads ----------------------------------------------------------------

    private val upload = "POST /api/local?name=Lied%20%C3%A4.mp3"

    @Test
    fun `Upload ohne Expect wie von Windows-App 1_1_0`() {
        val daten = ByteArray(300_000) { it.toByte() }
        assertEquals(200 to """{"ok":true}""", frage(upload, daten))
        assertArrayEquals(daten, dir.resolve("Lied ä.mp3").readBytes())
        assertEquals("""[{"name":"Lied ä.mp3","sizeBytes":300000}]""", frage("GET /api/local").second)
        assertEquals(1, dir.list()!!.size)
        assertEquals(200, frage("DELETE /api/local/Lied%20%C3%A4.mp3").first)
        assertEquals(0, dir.list()!!.size)
    }

    @Test
    fun `Upload mit Expect wartet auf 100 Continue`() = verbinde().use { s ->
        s.getOutputStream().write(kopf(upload, 5, expect = true))
        assertEquals("HTTP/1.1 100 Continue", zeile(s))
        zeile(s)
        s.getOutputStream().write("hallo".toByteArray())
        assertEquals(200, antwort(s).first)
        assertEquals("hallo", dir.resolve("Lied ä.mp3").readText())
    }

    @Test
    fun `Ablehnung mit Expect kommt ohne 100 Continue`() {
        fun ablehnung(anfrage: String, laenge: Long?, code: String = pin) = verbinde().use { s ->
            s.getOutputStream().write(kopf(anfrage, laenge, expect = true, code = code))
            antwort(s)
        }
        assertFehler(401, R.string.err_wrong_code, ablehnung(upload, 5, code = "x"))
        assertFehler(400, R.string.err_local_type, ablehnung("POST /api/local?name=a.wav", 5))
        assertFehler(411, R.string.err_length_required, ablehnung(upload, null))
        assertFehler(413, R.string.err_local_too_large, ablehnung(upload, 3L * 1024 * 1024 * 1024))
        frei.set(1_000)
        assertFehler(507, R.string.err_local_no_space, ablehnung(upload, 5))
        assertEquals(0, dir.list()!!.size)
    }

    @Test
    fun `Ablehnung ohne Expect kommt trotz laufender Uebertragung an`() {
        frei.set(1_000)
        // Deutlich mehr, als die Puffer beider Seiten fassen
        assertFehler(507, R.string.err_local_no_space, frage(upload, ByteArray(20_000_000)))
    }

    @Test
    fun `abgebrochener Upload hinterlaesst nichts`() {
        verbinde().use { s ->
            s.getOutputStream().write(kopf(upload, 100_000) + ByteArray(50_000))
            warteAuf("laeuft") { uploads.count == 1 }
        }
        warteAuf("aufgeraeumt") { uploads.count == 0 }
        assertEquals(0, dir.list()!!.size)
    }

    @Test
    fun `beim Start verschwinden nur verwaiste Upload-Reste`() {
        dir.resolve("alt.mp3.part").writeText("x")
        dir.resolve("lied.mp3").writeText("x")
        val laufend = uploads.begin(10, frei.get())!!
        uploads.removeLeftovers()
        assertEquals(setOf("lied.mp3", laufend.part.name), dir.list()!!.toSet())
        laufend.close()
        assertEquals(setOf("lied.mp3"), dir.list()!!.toSet())
    }
}
