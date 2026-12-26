package dev.shelfwatch.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

/** An- und Abmelden mit echtem HTTP-Client gegen einen nachgebildeten Server. */
@RunWith(RobolectricTestRunner::class)
class AuthTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val server = MockWebServer()
    private val anfragen = CopyOnWriteArrayList<RecordedRequest>()
    private var patchCode = 200
    private var logoutCode = 200

    private val scope = CoroutineScope(Job() + Dispatchers.IO)
    private val prefs = Prefs(context)
    private val clock = ServerClock()
    private val store = ProgressStore(context, json, prefs)
    private val http = buildHttpClient(prefs, clock, { api }, { auth.onExpired() })
    private val api: AbsApi = AbsApi(prefs, http, json)
    private val syncer = ProgressSyncer(api, prefs, store, clock, {}, scope)
    private var beimStoppen: () -> Unit = {}
    private val auth: Auth = Auth(context, api, prefs, syncer) { beimStoppen() }

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                anfragen += request
                val pfad = request.url.encodedPath
                return when {
                    pfad == "/login" -> {
                        val name = Regex("\"username\":\"(\\w+)\"").find(request.body!!.utf8())!!.groupValues[1]
                        MockResponse(code = 200, body = """{"user":{"id":"id-$name","username":"$name","accessToken":"t-$name","refreshToken":"r-$name"}}""")
                    }
                    pfad == "/logout" -> MockResponse(code = logoutCode)
                    request.method == "PATCH" -> MockResponse(code = patchCode)
                    else -> MockResponse(code = 404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.close()
    }

    private val url get() = server.url("/").toString()
    private fun pfade() = anfragen.map { "${it.method} ${it.url.encodedPath}" }

    @Test
    fun `Abmelden stoppt, uebertraegt, meldet ab und loescht dann die Tokens`() = runBlocking {
        auth.login(url, "anna", "x")
        assertTrue(auth.loggedIn.value)
        anfragen.clear()
        beimStoppen = { store.put("b", 100.0, 1000.0, false) }

        auth.logout()
        assertEquals(listOf("GET /api/me/progress/b", "PATCH /api/me/progress/b", "POST /logout"), pfade())
        assertEquals("r-anna", anfragen.last().headers["x-refresh-token"])
        assertEquals("Bearer t-anna", anfragen[1].headers["Authorization"])
        assertNull(prefs.accessToken)
        assertNull(prefs.refreshToken)
        assertFalse(auth.loggedIn.value)
        assertEquals(0, store.pending.value)
    }

    @Test
    fun `scheitert der letzte Sync, bleibt der Stand dem Konto erhalten`() = runBlocking {
        auth.login(url, "anna", "x")
        store.put("b", 100.0, 1000.0, false)
        patchCode = 500
        logoutCode = 500
        auth.logout()
        assertNull(prefs.accessToken)

        patchCode = 200
        anfragen.clear()
        auth.login(url, "bernd", "x")
        assertEquals(0, store.pending.value)
        assertTrue(syncer.pushPending())
        assertEquals(listOf("POST /login"), pfade())

        auth.login(url, "anna", "x")
        assertEquals(1, store.pending.value)
        assertTrue(syncer.pushPending())
        assertEquals("PATCH /api/me/progress/b", pfade().last())
        assertEquals("Bearer t-anna", anfragen.last().headers["Authorization"])
    }

    @Test
    fun `abgelaufene Anmeldung mit demselben Konto erneuert`() = runBlocking {
        auth.login(url, "anna", "x")
        store.put("b", 100.0, 1000.0, false)
        auth.onExpired()
        auth.login(url, "anna", "x")
        assertFalse(auth.authExpired.value)
        assertEquals(1, store.pending.value)
    }

    /** Vom PC aus geht das, ohne sich vorher abzumelden. */
    @Test
    fun `Anmeldung mit anderem Konto stoppt vorher die Wiedergabe und uebertraegt ihren Stand`() = runBlocking {
        auth.login(url, "anna", "x")
        anfragen.clear()
        var gestoppt = 0
        beimStoppen = {
            gestoppt++
            assertEquals("id-anna", store.account)
            store.put("b", 100.0, 1000.0, false)
        }
        auth.login(url, "anna", "x")
        assertEquals("dasselbe Konto spielt weiter", 0, gestoppt)

        auth.login(url, "bernd", "x")
        assertEquals(1, gestoppt)
        assertEquals("PATCH /api/me/progress/b", pfade().last())
        assertEquals("Bearer t-anna", anfragen.last().headers["Authorization"])
        assertEquals("id-bernd", store.account)
        assertEquals(0, store.pending.value)
    }

    @Test
    fun `fehlgeschlagene Anmeldung aendert nichts`() = runBlocking {
        auth.login(url, "anna", "x")
        try {
            auth.login("http://127.0.0.1:1", "bernd", "x")
            fail("LoginException erwartet")
        } catch (e: LoginException) {
            assertEquals("t-anna", prefs.accessToken)
            assertEquals(url.trimEnd('/'), prefs.serverUrl)
            assertEquals("id-anna", store.account)
        }
    }

    /** H5: KEEP lässt den wartenden Auftrag stehen, REPLACE ersetzt ihn. */
    @Test
    fun `Einplaner ersetzt nur auf Wunsch`() {
        WorkManager.initialize(context, Configuration.Builder().build())
        val scheduler = WorkSyncScheduler(context)
        fun id() = WorkManager.getInstance(context).getWorkInfosForUniqueWork(WorkSyncScheduler.WORK_NAME).get().single().id
        scheduler.schedule(restart = false)
        val erster = id()
        scheduler.schedule(restart = false)
        assertEquals(erster, id())
        scheduler.schedule(restart = true)
        assertNotEquals(erster, id())
    }
}
