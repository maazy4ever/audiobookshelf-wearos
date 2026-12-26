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
}
