package dev.shelfwatch.net

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultNetworkTest {
    @Test
    fun `nach Netzwechsel keine alte Verbindung mehr`() = runBlocking {
        val server = MockWebServer().apply { start() }
        val http = OkHttpClient()
        fun anfrage(): Int {
            server.enqueue(MockResponse(body = "ok"))
            http.newCall(Request.Builder().url(server.url("/")).build()).execute().use { it.body.string() }
            return server.takeRequest().connectionIndex
        }
        val netz = MutableStateFlow<Any?>("wlan")
        val job = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { http.dropIdleConnectionsOn(netz) }

        assertEquals(0, anfrage())
        assertEquals("ohne Wechsel wiederverwendet", 0, anfrage())
        netz.value = null
        assertEquals("neue Verbindung", 1, anfrage())

        job.cancel()
        server.close()
    }
}
