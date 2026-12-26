package dev.shelfwatch.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AbsApiTest {
    private val server = MockWebServer()
    private lateinit var api: AbsApi

    @Before
    fun setUp() {
        server.start()
        val prefs = Prefs(ApplicationProvider.getApplicationContext<Context>())
        prefs.serverUrl = server.url("/").toString()
        api = AbsApi(prefs, OkHttpClient(), Json { ignoreUnknownKeys = true })
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun `progress liefert null bei 404`() = runTest {
        server.enqueue(MockResponse(code = 404))

        assertNull(api.progress("buch1"))
        assertEquals("/api/me/progress/buch1", server.takeRequest().url.encodedPath)
    }

    @Test
    fun `progress reicht andere Fehler weiter`() = runTest {
        server.enqueue(MockResponse(code = 500))

        try {
            api.progress("buch1")
            fail("ApiException erwartet")
        } catch (e: ApiException) {
            assertEquals(500, e.code)
        }
    }

    @Test
    fun `Fehlermeldung enthaelt kurzen Klartext, aber kein HTML oder JSON`() = runTest {
        suspend fun meldung(body: String): String? {
            server.enqueue(MockResponse(code = 502, body = body))
            return try {
                api.progress("b")
                null
            } catch (e: ApiException) {
                e.message
            }
        }
        assertEquals("HTTP 502: Bad Gateway", meldung("Bad Gateway"))
        assertEquals("HTTP 502", meldung("<html><body>Bad Gateway</body></html>"))
        assertEquals("HTTP 502", meldung("""{"error":"x"}"""))
        assertEquals("HTTP 502", meldung("x".repeat(500)))
        assertEquals("HTTP 502", meldung(""))
    }

    @Test
    fun `Suche kodiert den Text und liefert nur Buecher`() = runTest {
        server.enqueue(
            MockResponse(
                code = 200,
                body = """{"book":[{"libraryItem":{"id":"b1","media":{"metadata":{"title":"Käse"}}}}],"tags":[],"authors":[{"id":"x"}]}""",
            )
        )
        val treffer = api.search("lib1", "Käse & Brot? 100%+#", limit = 5)

        assertEquals(listOf("b1"), treffer.map { it.id })
        val url = server.takeRequest().url
        assertEquals("/api/libraries/lib1/search", url.encodedPath)
        assertEquals("Käse & Brot? 100%+#", url.queryParameter("q"))
        assertEquals("5", url.queryParameter("limit"))
    }

    @Test
    fun `Suche ohne Treffer`() = runTest {
        server.enqueue(MockResponse(code = 200, body = """{"book":[]}"""))
        assertEquals(emptyList<LibraryItem>(), api.search("lib1", "x"))
    }

    @Test
    fun `Sitzung schliessen sendet keine Position`() = runTest {
        server.enqueue(MockResponse(code = 200))
        api.closeSession("s1")
        assertEquals("{}", server.takeRequest().body!!.utf8())
    }
}
