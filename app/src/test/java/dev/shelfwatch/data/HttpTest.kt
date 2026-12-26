package dev.shelfwatch.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class HttpTest {
    private val server = MockWebServer()
    private val prefs = Prefs(ApplicationProvider.getApplicationContext<Context>())
    private val clock = ServerClock()
    private val refreshes = AtomicInteger()
    private val abgelaufen = AtomicInteger()
    private var refreshAntwort = { MockResponse(code = 200, body = """{"user":{"accessToken":"neu","refreshToken":"r2"}}""") }
    private var antwort: (RecordedRequest) -> MockResponse = { nurMitNeuemToken(it) }

    private lateinit var api: AbsApi
    private val http = buildHttpClient(prefs, clock, { api }, { abgelaufen.incrementAndGet() })

    private fun nurMitNeuemToken(r: RecordedRequest) =
        MockResponse(code = if (r.headers["Authorization"] == "Bearer neu") 200 else 401)

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.url.encodedPath == "/auth/refresh") {
                    refreshes.incrementAndGet()
                    refreshAntwort()
                } else antwort(request)
        }
        server.start()
        prefs.saveLogin(server.url("/").toString(), "alt", "r1", "anna", "idA")
        api = AbsApi(prefs, http, Json { ignoreUnknownKeys = true })
    }

    @After
    fun tearDown() = server.close()

    private fun get(pfad: String): Int =
        http.newCall(Request.Builder().url(server.url(pfad)).build()).execute().use { it.code }

    @Test
    fun `abgelaufener Token wird erneuert und gespeichert`() {
        assertEquals(200, get("/x"))
        assertEquals("neu", prefs.accessToken)
        assertEquals("r2", prefs.refreshToken)
    }

    @Test
    fun `parallele Anfragen loesen nur eine Erneuerung aus`() {
        val n = 8
        val alleDa = CountDownLatch(n)
        antwort = { r ->
            if (r.headers["Authorization"] == "Bearer alt") {
                alleDa.countDown()
                alleDa.await(5, TimeUnit.SECONDS) // alle bekommen ihr 401 mit dem alten Token
            }
            nurMitNeuemToken(r)
        }
        val pool = Executors.newFixedThreadPool(n)
        val codes = pool.invokeAll(List(n) { Callable { get("/x$it") } }).map { it.get() }
        pool.shutdown()
        assertEquals(List(n) { 200 }, codes)
        assertEquals(1, refreshes.get())
    }

    @Test
    fun `Netzfehler beim Erneuern ist ein Netzfehler, kein 401`() {
        refreshAntwort = { MockResponse(code = 503) }
        try {
            get("/x")
            fail("IOException erwartet")
        } catch (e: IOException) {
            assertFalse(e is ApiException)
        }
        assertEquals("alt", prefs.accessToken)
        assertEquals(0, abgelaufen.get())
    }

    @Test
    fun `abgelehnter Refresh-Token meldet Anmeldung als abgelaufen`() {
        refreshAntwort = { MockResponse(code = 401) }
        assertEquals(401, get("/x"))
        assertEquals(1, abgelaufen.get())
    }

    @Test
    fun `alter Server ohne Refresh-Token`() {
        prefs.refreshToken = null
        assertEquals(401, get("/x"))
        assertEquals(1, abgelaufen.get())
        assertEquals(0, refreshes.get())
    }

    @Test
    fun `Weiterleitung vor dem 401 verhindert die Erneuerung nicht`() {
        antwort = { r ->
            if (r.url.encodedPath == "/a") MockResponse.Builder().code(302).addHeader("Location", "/b").build()
            else nurMitNeuemToken(r)
        }
        assertEquals(200, get("/a"))
    }

    @Test
    fun `nach erneutem 401 kein weiterer Versuch`() {
        antwort = { MockResponse(code = 401) }
        assertEquals(401, get("/x"))
        assertEquals(1, refreshes.get())
    }

    @Test
    fun `Erneuerung fuer ein inzwischen abgemeldetes Konto wird verworfen`() {
        refreshAntwort = {
            prefs.saveLogin(server.url("/").toString(), "tb", "rb", "bernd", "idB")
            MockResponse(code = 200, body = """{"user":{"accessToken":"neu","refreshToken":"r2"}}""")
        }
        try {
            get("/x")
            fail("IOException erwartet")
        } catch (e: IOException) {
            assertEquals("tb", prefs.accessToken)
            assertEquals("rb", prefs.refreshToken)
        }
    }

    @Test
    fun `Token geht nicht an anderen Port`() {
        MockWebServer().use { fremd ->
            fremd.start()
            fremd.enqueue(MockResponse(code = 200))
            http.newCall(Request.Builder().url(fremd.url("/x")).build()).execute().close()
            assertNull(fremd.takeRequest().headers["Authorization"])
        }
    }

    @Test
    fun `gleiche Origin vergleicht Schema, Host und Port`() {
        val url = "https://abs.lan/api/me".toHttpUrl()
        assertTrue(url.isSameOrigin("https://abs.lan"))
        assertTrue(url.isSameOrigin("https://ABS.lan:443/"))
        assertFalse(url.isSameOrigin("http://abs.lan"))
        assertFalse(url.isSameOrigin("https://abs.lan:8443"))
        assertFalse(url.isSameOrigin("https://abs.lan.boese.example"))
        assertFalse(url.isSameOrigin(""))
    }

    @Test
    fun `Uhrenversatz kommt aus der Antwort`() {
        val vorEinerStunde = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC).minusHours(1))
        antwort = { MockResponse.Builder().code(200).addHeader("Date", vorEinerStunde).build() }
        get("/x")
        assertEquals(-3_600_000.0, clock.offsetMs.toDouble(), 5_000.0)
    }
}
