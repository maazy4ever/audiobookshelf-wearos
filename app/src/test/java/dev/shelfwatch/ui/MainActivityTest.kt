package dev.shelfwatch.ui

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.Graph
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.playback.Chapter
import dev.shelfwatch.playback.LastPlayed
import dev.shelfwatch.playback.LocalAudio
import dev.shelfwatch.playback.PlayableItem
import dev.shelfwatch.playback.PlaybackService
import dev.shelfwatch.ui.player.AmbientInfo
import dev.shelfwatch.ui.player.PlayerViewModel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** Die echte Activity gegen einen nachgebildeten Server: jede Seite einmal öffnen, Startabsicht. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w192dp-h192dp-round-watch-xhdpi")
class MainActivityTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val server = MockWebServer()
    private var szene: ActivityScenario<MainActivity>? = null

    @Before
    fun vorbereiten() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val buch = """{"id":"b1","media":{"metadata":{"title":"Momo","authorName":"Ende"},"duration":1000}}"""
                val text = when (request.url.encodedPath) {
                    "/api/libraries" -> """{"libraries":[{"id":"l1","name":"Romane"}]}"""
                    "/api/me" -> """{"id":"idA","username":"anna","mediaProgress":[{"libraryItemId":"b1","duration":1000,"currentTime":250,"progress":0.9}]}"""
                    "/api/me/items-in-progress" -> """{"libraryItems":[$buch]}"""
                    "/api/libraries/l1/items" -> """{"results":[$buch],"total":1}"""
                    "/api/items/b1" -> buch
                    else -> return MockResponse(code = 404)
                }
                return MockResponse(code = 200, body = text)
            }
        }
        server.start()
        // Der Wiedergabedienst ist hier nicht Thema; ohne ihn bleibt der Player getrennt
        shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
    }

    @After
    fun aufraeumen() {
        szene?.close()
        server.close()
    }

    private fun starte(angemeldet: Boolean = true, absicht: Intent.() -> Unit = {}): ActivityScenario<MainActivity> {
        Prefs(app).apply {
            if (angemeldet) saveLogin(server.url("/").toString(), "t", null, "anna", "idA")
            alwaysOn = false
        }
        File(LocalAudio.dir(app), "lied.mp3").writeBytes(ByteArray(2048))
        Graph.init(app)
        return ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java).apply(absicht)).also { szene = it }
    }

    private fun gibtEs(was: SemanticsMatcher) = compose.onAllNodes(was).fetchSemanticsNodes().isNotEmpty()

    /** Auch außerhalb des sichtbaren Teils der Liste */
    private fun warteAuf(text: String) = compose.waitUntil(10_000) {
        gibtEs(hasText(text, substring = true)) ||
            gibtEs(hasScrollToNodeAction()) && runCatching { scrolleZu(text) }.isSuccess
    }

    private fun scrolleZu(text: String) =
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text, substring = true))

    private fun tippe(text: String) {
        scrolleZu(text)
        compose.onAllNodes(hasText(text, substring = true)).onFirst().performClick()
    }

    private fun zurueck() {
        szene!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    private fun spieler(): PlayerViewModel {
        lateinit var vm: PlayerViewModel
        szene!!.onActivity { vm = ViewModelProvider(it)[PlayerViewModel::class.java] }
        return vm
    }

    @Test
    fun `alle Listenseiten lassen sich oeffnen`() {
        starte()
        warteAuf("Momo")
        warteAuf("25 %")

        tippe("Momo")
        warteAuf("Resume")
        zurueck()

        tippe("Romane")
        warteAuf("Search")
        warteAuf("Momo")
        zurueck()

        for ((ziel, inhalt) in listOf(
            "Downloads" to "Nothing downloaded yet",
            "Local audio files" to "lied",
            "PC connection" to "Code:",
            "Settings" to "Headphones",
        )) {
            tippe(ziel)
            warteAuf(inhalt)
            zurueck()
            warteAuf("ShelfWatch")
        }
    }

    @Test
    @Config(qualifiers = "w192dp-h192dp-round-watch-xhdpi", fontScale = 1.3f)
    fun `Player mit Kapiteln, Sleep-Timer, Optionen und Always-on`() {
        starte { putExtra(MainActivity.EXTRA_OPEN_PLAYER, true) }
        warteAuf("Nothing played yet")
        val kapitel = (0 until 20).map { Chapter(it * 50.0, it * 50.0 + 50, "Kapitel $it") }
        compose.runOnUiThread {
            Graph.playback.setNowPlaying(PlayableItem("b1", "Momo", "Ende", 1000.0, emptyList(), kapitel, null, false))
        }
        warteAuf("Momo")

        compose.onNode(hasContentDescription("Chapters")).assertIsDisplayed().performClick()
        warteAuf("Kapitel 1")
        zurueck()
        compose.onNode(hasContentDescription("Sleep timer")).assertIsDisplayed().performClick()
        warteAuf("15 min")
        zurueck()
        compose.onNode(hasContentDescription("More options")).assertIsDisplayed().performClick()
        warteAuf("Kapitel 0")
        zurueck()

        val vm = spieler()
        compose.runOnUiThread { vm.setAmbient(AmbientInfo(true, true, 3, 0)) }
        compose.waitForIdle()
        assertTrue(gibtEs(hasContentDescription("Paused, 0 h 16 min left")))
        compose.runOnUiThread { vm.setAmbient(null) }
        compose.waitForIdle()
        assertFalse(gibtEs(hasContentDescription("Paused, 0 h 16 min left")))
    }

    @Test
    fun `ohne Anmeldung erscheint nur die Anmeldung`() {
        starte(angemeldet = false) { putExtra(MainActivity.EXTRA_PLAY_LAST, true) }
        compose.onNodeWithText("Audiobookshelf").assertIsDisplayed()
        assertFalse(spieler().openPlayer.value)
    }

    @Test
    fun `Startabsicht wirkt nach einem Neuaufbau nicht erneut`() {
        val szene = starte { putExtra(MainActivity.EXTRA_OPEN_PLAYER, true) }
        warteAuf("Nothing played yet")
        zurueck()
        warteAuf("ShelfWatch")
        szene.recreate()
        shadowOf(Looper.getMainLooper()).idle()
        warteAuf("ShelfWatch")
        assertEquals(Lifecycle.State.RESUMED, szene.state)
        assertFalse(spieler().openPlayer.value)
        assertFalse(gibtEs(hasText("Nothing played yet")))
    }

    @Test
    fun `zuletzt gehoertes Buch steht auf der Startseite`() {
        Prefs(app).lastPlayed = LastPlayed("local:lied.mp3", "lied")
        starte()
        warteAuf("Last played")
        tippe("Last played")
        compose.onNode(hasContentDescription("Play")).assertIsDisplayed()
    }
}
