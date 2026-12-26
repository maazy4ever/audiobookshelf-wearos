package dev.shelfwatch.download

import dev.shelfwatch.data.ApiException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class FileDownloaderTest {
    @get:Rule val ordner = TemporaryFolder()
    private val datei = ServerDatei(bytes(300_000))
    private val anfragen = CopyOnWriteArrayList<RecordedRequest>()
    private var antwort: (RecordedRequest) -> MockResponse = { datei.antwort(it) }
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                anfragen += request
                return antwort(request)
            }
        }
        start()
    }
    private val http = OkHttpClient()
    private val lader = FileDownloader()
    private val ziel by lazy { ordner.root.resolve("001.mp3") }
    private val teil get() = FileDownloader.partFile(ziel)
    private val merk get() = FileDownloader.infoFile(ziel)

    @After
    fun aufraeumen() = server.close()

    private fun lade(l: FileDownloader = lader, vararg pfade: String = arrayOf("/a"), onBytes: (Long) -> Unit = {}) =
        runBlocking { withTimeout(20_000) { l.download(http, pfade.map { server.url(it).toString() }, ziel, onBytes) } }

    private fun assertFertig() {
        assertArrayEquals(datei.inhalt, ziel.readBytes())
        assertEquals(listOf("001.mp3"), ordner.root.list()!!.toList())
    }

    private fun trenneNach(n: Int) {
        datei.abbruchNach = n
        assertThrows(IOException::class.java) { lade() }
        assertFalse(ziel.exists())
    }

    @Test
    fun `laedt frisch und raeumt auf`() {
        var zuletzt = 0L
        lade { zuletzt = it }
        assertFertig()
        assertEquals(300_000L, zuletzt)
        assertNull(anfragen.single().headers["Range"])
    }

    @Test
    fun `abgeschnittene Antwort bleibt als Teil liegen und wird fortgesetzt`() {
        trenneNach(100_000)
        val da = teil.length()
        assertTrue(da in 1..100_000)
        assertTrue(merk.exists())
        lade()
        assertEquals("bytes=$da-", anfragen[1].headers["Range"])
        assertEquals("\"v1\"", anfragen[1].headers["If-Range"])
        assertFertig()
    }

    @Test
    fun `Teil einer aelteren App-Version ohne Merkdatei wird fortgesetzt`() {
        teil.writeBytes(datei.inhalt.copyOf(50_000))
        lade()
        assertNull(anfragen.single().headers["If-Range"])
        assertFertig()
    }

    @Test
    fun `416 mit passender Groesse gilt als fertig`() {
        teil.writeBytes(datei.inhalt)
        lade()
        assertEquals(1, anfragen.size)
        assertFertig()
    }

    @Test
    fun `416 bei zu grossem Teil laedt einmal neu`() {
        teil.writeBytes(bytes(400_000, 7))
        lade()
        assertEquals(2, anfragen.size)
        assertNull(anfragen[1].headers["Range"])
        assertFertig()
    }

    @Test
    fun `widerspricht sich der Server dauerhaft, endet es mit einem Fehler`() {
        teil.writeBytes(ByteArray(10))
        antwort = { MockResponse.Builder().code(206).setHeader("Content-Range", "bytes 5-9/10").body("12345").build() }
        assertThrows(IOException::class.java) { lade() }
        assertEquals(2, anfragen.size)
    }

    @Test
    fun `geaenderte Datei wird per If-Range neu geladen`() {
        trenneNach(100_000)
        datei.inhalt = bytes(200_000, 99)
        datei.etag = "\"v2\""
        lade()
        assertEquals(2, anfragen.size)
        assertFertig()
    }

    @Test
    fun `geaenderte Datei wird auch mit schwachem ETag erkannt`() {
        datei.etag = "W/\"v1\""
        trenneNach(100_000)
        datei.inhalt = bytes(300_000, 99)
        datei.etag = "W/\"v2\""
        lade()
        assertNull(anfragen[1].headers["If-Range"]) // dort nicht erlaubt; die Antwort 206 verrät es
        assertEquals(3, anfragen.size)
        assertFertig()
    }

    @Test
    fun `404 und 403 weichen auf die naechste Adresse aus`() {
        antwort = { if (it.url.encodedPath == "/b") datei.antwort(it) else MockResponse(code = 404) }
        lade(pfade = arrayOf("/a", "/b"))
        assertFertig()
        ziel.delete()
        antwort = { MockResponse(code = 403) }
        assertEquals(403, assertThrows(ApiException::class.java) { lade(pfade = arrayOf("/a", "/b")) }.code)
    }

    @Test
    fun `Abbruch beendet auch blockierendes Lesen sofort`() = runBlocking {
        antwort = {
            MockResponse.Builder().body(Buffer().write(datei.inhalt)).throttleBody(50_000, 1, TimeUnit.HOURS).build()
        }
        var gelesen = 0L
        val job = launch(Dispatchers.IO) { lader.download(http, listOf(server.url("/a").toString()), ziel) { gelesen = it } }
        withTimeout(10_000) { while (gelesen < 50_000) kotlinx.coroutines.delay(5) }
        withTimeout(5_000) { job.cancelAndJoin() }
        val groesse = teil.length()
        Thread.sleep(50)
        assertEquals(groesse, teil.length())
        assertFalse(ziel.exists())
    }

    @Test
    fun `voller Speicher beim Schreiben ist ein eigener Fehler und behaelt den Teil`() {
        val voll = FileDownloader(open = { f, append ->
            val out = FileOutputStream(f, append)
            object : OutputStream() {
                var n = 0
                override fun write(b: Int) = throw UnsupportedOperationException()
                override fun write(b: ByteArray, off: Int, len: Int) {
                    n += len
                    if (n > 150_000) throw IOException("write failed: ENOSPC (No space left on device)")
                    out.write(b, off, len)
                }
                override fun close() = out.close()
            }
        })
        assertThrows(DiskFullException::class.java) { lade(voll) }
        assertTrue(teil.length() > 0)
        lade()
        assertFertig()
    }

    @Test
    fun `passt der Rest nicht mehr auf den Speicher, wird nichts geschrieben`() {
        assertThrows(DiskFullException::class.java) { lade(FileDownloader({ FileDownloader.WRITE_RESERVE + 1000 })) }
        assertEquals(0L, teil.length())
    }
}
