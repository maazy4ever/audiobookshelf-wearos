package dev.shelfwatch.playback

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.data.AbsUser
import dev.shelfwatch.data.MediaProgress
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.data.ProgressApi
import dev.shelfwatch.data.ProgressStore
import dev.shelfwatch.data.ProgressSyncer
import dev.shelfwatch.data.ServerClock
import dev.shelfwatch.download.DownloadedItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.IOException

private const val START = 1_700_000_000_000L

/** Server für den Fortschritt; kann ausfallen und hängen. */
private class Server(private val zeit: () -> Long) : ProgressApi {
    val staende = HashMap<String, MediaProgress>()
    val meldungen = mutableListOf<Pair<Long, Double>>()
    val abfragen = mutableListOf<String>()
    var offline = false
    var sperre: CompletableDeferred<Unit>? = null
    private val sitzungen = HashMap<String, String>()

    fun setze(id: String, position: Double, beendet: Boolean = false) {
        staende[id] = MediaProgress(id, duration = 1000.0, currentTime = position, isFinished = beendet, lastUpdate = zeit())
    }

    private suspend fun aufruf() {
        sperre?.await()
        if (offline) throw IOException("offline")
    }

    override suspend fun me() = AbsUser(id = "idA", username = "anna").also { aufruf() }

    override suspend fun progress(itemId: String): MediaProgress? {
        abfragen += itemId
        aufruf()
        return staende[itemId]
    }

    override suspend fun updateProgress(itemId: String, currentTime: Double, duration: Double, isFinished: Boolean) {
        aufruf()
        meldungen += zeit() to currentTime
        setze(itemId, currentTime, isFinished)
    }

    override suspend fun startSession(itemId: String): String {
        aufruf()
        return "s-$itemId".also { sitzungen[it] = itemId }
    }

    override suspend fun syncSession(sessionId: String, currentTime: Double, timeListened: Double, duration: Double) {
        aufruf()
        meldungen += zeit() to currentTime
        setze(sitzungen.getValue(sessionId), currentTime)
    }

    override suspend fun closeSession(sessionId: String) = aufruf()
}

/** Bücher im Speicher; einzelne können hängen oder scheitern. */
private class Quelle : BookSource {
    val downloads = mutableSetOf<String>()
    val fehler = mutableSetOf<String>()
    val sperren = HashMap<String, CompletableDeferred<Unit>>()
    val dateien = listOf("local:a.mp3", "local:b.mp3", "local:c.mp3")
    var kapitel = listOf(Chapter(0.0, 300.0, "1"), Chapter(300.0, 600.0, "2"), Chapter(600.0, 1000.0, "3"))

    private fun buch(id: String, lokal: Boolean) = PlayableItem(
        id, "Titel $id", "Autor", 1000.0, listOf(PlayTrack("x", 1000.0)),
        if (LocalAudio.isLocalId(id)) emptyList() else kapitel, null, lokal,
    )

    override suspend fun resolve(itemId: String): PlayableItem {
        sperren[itemId]?.await()
        if (itemId in fehler) throw IOException("kaputt")
        return buch(itemId, itemId in downloads || LocalAudio.isLocalId(itemId))
    }

    override suspend fun stream(itemId: String): PlayableItem {
        sperren[itemId]?.await()
        if (itemId in fehler) throw IOException("kaputt")
        return buch(itemId, false)
    }

    override suspend fun neighbour(localId: String, step: Int) = dateien.getOrNull(dateien.indexOf(localId) + step)
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PlaybackControllerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = Prefs(context)

    private inner class Umgebung(val test: TestScope) {
        val server = Server { START + test.currentTime }
        val store = ProgressStore(context, Json, prefs) { START + test.currentTime }
        val syncer = ProgressSyncer(
            server, prefs, store, ServerClock(), {}, test.backgroundScope,
            now = { START + test.currentTime }, elapsed = { test.currentTime },
        )
        val zustand = PlaybackState(prefs)
        val quelle = Quelle()
        val player = FakePlayer { test.currentTime }
        val downloads = MutableStateFlow<Map<String, DownloadedItem>>(emptyMap())
        val entfernt = MutableSharedFlow<LocalAudio.Removal>(extraBufferCapacity = 4)
        var online = true
        var wachhalter = 0
        // Wie Dispatchers.Main.immediate: startet sofort
        val scope = CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler))
        val c = PlaybackController(
            context, player,
            setBook = { item, ms ->
                player.naechsteDauerMs = (item.duration * 1000).toLong()
                player.setMediaItem(PlayerFactory.mediaItem(item.itemId, item.title, item.author, null), ms)
            },
            quelle, syncer, store, prefs, zustand, { online },
            wakeLocks = { wachhalter++; AutoCloseable { wachhalter-- } },
            scope, test.backgroundScope, { test.currentTime },
        ).apply { start(downloads, entfernt) }

        fun warte(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
        }

        fun spiele(id: String) {
            c.playItem(id)
            warte(1)
        }

        fun ladeHerunter(id: String) {
            quelle.downloads += id
            downloads.value += id to DownloadedItem(id, title = id, duration = 1000.0, tracks = emptyList(), complete = true)
        }

        fun loesche(id: String) {
            quelle.downloads -= id
            downloads.value -= id
        }

        val sek get() = player.currentPosition / 1000.0
    }

    private fun test(block: suspend TestScope.(Umgebung) -> Unit) = runTest {
        prefs.saveLogin("http://abs", "t", "r", "anna", "idA")
        val u = Umgebung(this)
        block(u)
        // Kein Wakelock darf liegen bleiben
        u.server.sperre?.complete(Unit)
        u.c.release()
        u.warte(120_000)
        assertEquals(0, u.wachhalter)
    }

    private fun httpFehler(code: Int) = PlaybackException(
        null,
        HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), DataSpec(Uri.EMPTY), ByteArray(0)),
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    )

    private fun fehler(code: Int) = PlaybackException(null, null, code)

    // --- H1: Buchwechsel ------------------------------------------------------

    @Test
    fun `Wechsel pausiert und meldet das alte Buch sofort`() = test { u ->
        u.spiele("a")
        u.warte(20_000)
        u.quelle.sperren["b"] = CompletableDeferred()
        u.c.playItem("b")

        assertFalse(u.player.playWhenReady)
        assertEquals(20.0, u.store.get("a")!!.currentTime, 0.1)
        assertEquals("a", u.zustand.nowPlaying.value!!.itemId)
        assertEquals("b", u.zustand.loading.value)

        u.quelle.sperren["b"]!!.complete(Unit)
        u.warte(1)
        assertEquals("b", u.zustand.nowPlaying.value!!.itemId)
        assertNull(u.zustand.loading.value)
        assertTrue(u.player.isPlaying)
        assertEquals(20.0, u.server.staende["a"]!!.currentTime, 0.1)
    }

    @Test
    fun `scheitert das Laden, bleibt das alte Buch bedienbar und wird weiter gespeichert`() = test { u ->
        u.spiele("a")
        u.warte(20_000)
        u.quelle.fehler += "b"
        u.spiele("b")

        assertEquals("b", u.zustand.error.value!!.itemId)
        assertEquals("a", u.zustand.nowPlaying.value!!.itemId)
        assertNull(u.zustand.loading.value)
        assertFalse(u.player.playWhenReady)

        u.c.play()
        u.warte(16_000)
        assertNull(u.zustand.error.value)
        assertEquals(35.0, u.store.get("a")!!.currentTime, 0.2)
        assertEquals(listOf("a"), u.player.gesetzt)
    }

    @Test
    fun `schnelles Antippen mehrerer Buecher, das letzte gewinnt`() = test { u ->
        listOf("a", "b", "c").forEach { u.quelle.sperren[it] = CompletableDeferred() }
        u.c.playItem("a")
        u.c.playItem("b")
        u.c.playItem("c")
        // Antworten in umgekehrter Reihenfolge
        listOf("c", "b", "a").forEach { u.quelle.sperren[it]!!.complete(Unit) }
        u.warte(1)

        assertEquals(listOf("c"), u.player.gesetzt)
        assertEquals("c", u.zustand.nowPlaying.value!!.itemId)
        assertNull(u.zustand.loading.value)
    }

    @Test
    fun `altes Buch waehrend des Ladens wieder antippen bricht den Wechsel ab`() = test { u ->
        u.spiele("a")
        u.quelle.sperren["b"] = CompletableDeferred()
        u.c.playItem("b")
        u.c.playItem("a")
        u.quelle.sperren["b"]!!.complete(Unit)
        u.warte(1)
        assertTrue(u.player.isPlaying)
        assertEquals(listOf("a"), u.player.gesetzt)
    }

    @Test
    fun `Pause waehrend des Ladens, das neue Buch startet pausiert`() = test { u ->
        u.quelle.sperren["b"] = CompletableDeferred()
        u.c.playItem("b")
        u.c.pause()
        u.quelle.sperren["b"]!!.complete(Unit)
        u.warte(1)
        assertEquals("b", u.zustand.nowPlaying.value!!.itemId)
        assertFalse(u.player.playWhenReady)
    }

    // --- M9: Start ohne Netz --------------------------------------------------

    @Test
    fun `Start ohne Netz wartet nicht, mit haengendem Server hoechstens 3 s`() = test { u ->
        u.server.sperre = CompletableDeferred()
        u.online = false
        u.ladeHerunter("a")
        u.c.playItem("a")
        assertTrue(u.player.isPlaying)
        assertEquals(0, u.server.abfragen.size)

        u.online = true
        u.c.playItem("b")
        u.warte(2_900)
        assertEquals("a", u.zustand.nowPlaying.value!!.itemId)
        u.warte(200)
        assertEquals("b", u.zustand.nowPlaying.value!!.itemId)
    }

    // --- Fortsetzen nach Pause ------------------------------------------------

    @Test
    fun `nach langer Pause geht es am neueren Handy-Stand weiter`() = test { u ->
        u.spiele("a")
        u.warte(20_000)
        u.c.pause()
        u.warte(120_000)
        u.server.setze("a", 700.0)
        u.c.play()
        u.warte(1)
        assertEquals(700.0, u.sek, 0.1)
        assertTrue(u.player.isPlaying)
    }

    @Test
    fun `schon uebernommener Handy-Stand gilt auch offline, bei Fehler und nach kurzer Pause`() = test { u ->
        u.spiele("a")
        u.warte(20_000)
        var ziel = 300.0
        suspend fun pausiertUebernommen(pause: Long) {
            u.c.pause()
            u.warte(1_000)
            u.server.setze("a", ziel)
            u.syncer.fetchProgress("a") // z. B. durch die Startseite
            u.warte(pause)
        }
        fun geprueft() {
            u.c.play()
            u.warte(1)
            assertEquals(ziel, u.sek, 0.1)
            assertTrue(u.player.isPlaying)
            u.warte(20_000)
            ziel += 200
        }

        pausiertUebernommen(1_000)
        geprueft()

        pausiertUebernommen(120_000)
        u.online = false
        geprueft()
        u.online = true

        pausiertUebernommen(120_000)
        u.server.offline = true
        geprueft()
    }

    @Test
    fun `von vorn begonnenes Buch springt nicht ans alte Ende`() = test { u ->
        u.server.setze("a", 997.0)
        u.quelle.sperren["a"] = CompletableDeferred()
        u.c.playItem("a")
        u.c.pause()
        u.quelle.sperren["a"]!!.complete(Unit)
        u.warte(1)
        u.c.play()
        u.warte(1)
        assertTrue(u.player.isPlaying)
        assertEquals(0.0, u.sek, 0.1)
    }

    @Test
    fun `antwortet der Server nicht, geht es nach 3 s an alter Stelle weiter`() = test { u ->
        u.spiele("a")
        u.warte(20_000)
        u.c.pause()
        u.warte(120_000)
        u.server.setze("a", 700.0)
        u.server.sperre = CompletableDeferred()
        u.c.play()
        u.warte(2_900)
        assertFalse(u.player.playWhenReady)
        assertEquals("a", u.zustand.loading.value)
        u.warte(200)
        assertTrue(u.player.isPlaying)
        assertEquals(20.0, u.sek, 0.3)
        assertNull(u.zustand.loading.value)
    }

    @Test
    fun `offline oder nach kurzer Pause wird nicht gefragt`() = test { u ->
        u.spiele("a")
        u.c.pause()
        u.warte(30_000)
        val vorher = u.server.abfragen.size
        u.c.play()
        assertTrue(u.player.isPlaying)

        u.c.pause()
        u.warte(120_000)
        u.online = false
        u.c.play()
        assertTrue(u.player.isPlaying)
        assertEquals(vorher, u.server.abfragen.size)
    }

    @Test
    fun `Pause waehrend der Abfrage verhindert das Weiterspielen`() = test { u ->
        u.spiele("a")
        u.c.pause()
        u.warte(120_000)
        u.server.sperre = CompletableDeferred()
        u.c.play()
        u.c.pause()
        u.warte(10_000)
        assertFalse(u.player.playWhenReady)
        assertNull(u.zustand.loading.value)
    }

    // --- M3: Gelöschte Dateien ------------------------------------------------

    @Test
    fun `geloeschter Download spielt an gleicher Stelle als Stream weiter`() = test { u ->
        u.ladeHerunter("a")
        u.spiele("a")
        u.warte(20_000)
        u.loesche("a")
        u.warte(1)
        assertEquals(listOf("a", "a"), u.player.gesetzt)
        assertEquals(20.0, u.sek, 0.1)
        assertTrue(u.player.isPlaying)
        assertFalse(u.zustand.nowPlaying.value!!.isLocal)
        assertNull(u.zustand.error.value)
    }

    @Test
    fun `pausiert geloeschter Download bleibt pausiert und laesst sich fortsetzen`() = test { u ->
        u.ladeHerunter("a")
        u.spiele("a")
        u.warte(20_000)
        u.c.pause()
        u.loesche("a")
        u.warte(1)
        assertFalse(u.player.playWhenReady)
        assertEquals(20.0, u.sek, 0.1)
        u.c.play()
        assertTrue(u.player.isPlaying)
    }

    @Test
    fun `offline geloescht stoppt mit Meldung und sichert den Stand`() = test { u ->
        u.ladeHerunter("a")
        u.spiele("a")
        u.warte(20_000)
        u.online = false
        u.loesche("a")
        u.warte(1)
        assertNull(u.zustand.nowPlaying.value)
        assertEquals("a", u.zustand.error.value!!.itemId)
        assertEquals(0, u.player.mediaItemCount)
        assertEquals(20.0, u.store.get("a")!!.currentTime, 0.1)
    }

    @Test
    fun `fertiger Download schaltet den laufenden Stream nicht um`() = test { u ->
        u.spiele("a")
        u.ladeHerunter("a")
        u.warte(1_000)
        assertEquals(listOf("a"), u.player.gesetzt)
        assertFalse(u.zustand.nowPlaying.value!!.isLocal)
    }

    @Test
    fun `geloeschte eigene Datei stoppt`() = test { u ->
        u.spiele("local:a.mp3")
        u.entfernt.tryEmit(LocalAudio.Removal("local:b.mp3", replaced = false))
        u.warte(1)
        assertTrue(u.player.isPlaying)
        u.entfernt.tryEmit(LocalAudio.Removal("local:a.mp3", replaced = true))
        u.warte(1)
        assertNull(u.zustand.nowPlaying.value)
        assertEquals("local:a.mp3", u.zustand.error.value!!.itemId)
    }

    // --- Fehler und Wiederholung ----------------------------------------------

    @Test
    fun `endgueltiger Fehler wird nicht wiederholt`() = test { u ->
        u.spiele("a")
        u.player.scheitere(httpFehler(404))
        val vorbereitet = u.player.vorbereitet
        u.warte(60_000)
        assertEquals(vorbereitet, u.player.vorbereitet)
        assertFalse(u.player.playWhenReady)
        assertNotNull(u.zustand.error.value)

        u.c.play() // von Hand geht es weiter
        assertTrue(u.player.isPlaying)
        assertNull(u.zustand.error.value)
    }

    @Test
    fun `Netzfehler wird nach 3 s wiederholt und behaelt die Position`() = test { u ->
        u.spiele("a")
        u.warte(20_000)
        u.player.scheitere(fehler(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertNotNull(u.zustand.error.value)
        u.warte(2_900)
        assertFalse(u.player.isPlaying)
        u.warte(200)
        assertTrue(u.player.isPlaying)
        assertEquals(20.0, u.sek, 0.2)
        assertNull(u.zustand.error.value)
    }

    @Test
    fun `an derselben Stelle wird hoechstens 40 Mal wiederholt`() = test { u ->
        u.spiele("a")
        val vorher = u.player.vorbereitet
        repeat(45) {
            u.player.scheitere(httpFehler(503))
            u.warte(30_000 - 1L)
            u.player.seekTo(0)
            u.warte(1)
        }
        assertEquals(PlaybackErrors.MAX_RETRIES, u.player.vorbereitet - vorher)
        assertFalse(u.player.playWhenReady)
    }

    @Test
    fun `Stoppen und Wechseln brechen die Wiederholung ab`() = test { u ->
        u.spiele("a")
        u.player.scheitere(httpFehler(503))
        u.c.stop()
        val vorbereitet = u.player.vorbereitet
        u.warte(60_000)
        assertEquals(vorbereitet, u.player.vorbereitet)
        assertNull(u.zustand.error.value)

        u.spiele("a")
        u.player.scheitere(httpFehler(503))
        u.spiele("b")
        val danach = u.player.vorbereitet
        u.warte(60_000)
        assertEquals(danach, u.player.vorbereitet)
        assertNull(u.zustand.error.value)
    }

    // --- Synchronisierung -----------------------------------------------------

    @Test
    fun `Stream meldet alle 15 s, Download jede Minute, gespeichert wird immer`() = test { u ->
        u.spiele("a")
        u.server.meldungen.clear()
        u.warte(60_000)
        assertEquals(4, u.server.meldungen.size)

        u.ladeHerunter("b")
        u.spiele("b")
        u.server.meldungen.clear()
        u.warte(46_000)
        assertEquals(0, u.server.meldungen.size)
        assertEquals(45.0, u.store.get("b")!!.currentTime, 0.1)
        u.warte(15_000)
        assertEquals(1, u.server.meldungen.size)

        u.c.pause()
        u.warte(1)
        assertEquals(2, u.server.meldungen.size)
    }

    @Test
    fun `nach Pause bleibt die Uhr wach, bis die Meldung durch ist, hoechstens 15 s`() = test { u ->
        u.spiele("a")
        u.warte(20_000)
        u.server.sperre = CompletableDeferred()
        u.c.pause()
        u.warte(1_000)
        assertEquals(1, u.wachhalter)
        u.server.sperre!!.complete(Unit)
        u.warte(1)
        assertEquals(0, u.wachhalter)

        u.c.play()
        u.warte(5_000)
        u.server.sperre = CompletableDeferred()
        u.c.pause()
        u.warte(14_900)
        assertEquals(1, u.wachhalter)
        u.warte(200)
        assertEquals(0, u.wachhalter)
    }

    @Test
    fun `Stoppen meldet den letzten Stand`() = test { u ->
        u.spiele("a")
        u.warte(7_000)
        u.c.stop()
        assertEquals(7.0, u.store.get("a")!!.currentTime, 0.1)
        assertNull(u.zustand.nowPlaying.value)
        assertFalse(u.player.playWhenReady)
    }

    // --- Bedienung ------------------------------------------------------------

    @Test
    fun `Abspielen ohne Buch startet das zuletzt gehoerte`() = test { u ->
        u.spiele("a")
        u.warte(20_000)
        u.c.stop()
        u.warte(1)
        assertEquals("Titel a", u.zustand.lastPlayed.value!!.title)
        u.c.play()
        u.warte(1)
        assertEquals("a", u.zustand.nowPlaying.value!!.itemId)
        assertEquals(20.0, u.sek, 0.1)
    }

    @Test
    fun `Weiter und Zurueck springen im Hoerbuch und wechseln eigene Dateien`() = test { u ->
        prefs.skipForwardSec = 30
        prefs.skipBackSec = 10
        u.spiele("a")
        u.c.skipNext()
        assertEquals(30.0, u.sek, 0.1)
        u.c.skipPrevious()
        assertEquals(20.0, u.sek, 0.1)

        u.spiele("local:b.mp3")
        u.warte(5_000)
        u.c.skipPrevious()
        u.warte(1)
        assertEquals("local:b.mp3", u.zustand.nowPlaying.value!!.itemId)
        assertEquals(0.0, u.sek, 0.1)
        u.c.skipPrevious()
        u.warte(1)
        assertEquals("local:a.mp3", u.zustand.nowPlaying.value!!.itemId)
        u.c.skipNext()
        u.warte(1)
        assertEquals("local:b.mp3", u.zustand.nowPlaying.value!!.itemId)
    }

    @Test
    fun `nach dem Ende einer eigenen Datei folgt die naechste`() = test { u ->
        u.spiele("local:b.mp3")
        u.player.beende()
        u.warte(1)
        assertEquals("local:c.mp3", u.zustand.nowPlaying.value!!.itemId)
        assertTrue(u.player.isPlaying)
        u.player.beende()
        u.warte(1)
        assertEquals("local:c.mp3", u.zustand.nowPlaying.value!!.itemId)
    }

    // --- Sleep-Timer ----------------------------------------------------------

    @Test
    fun `Zeitmodus zaehlt nur beim Abspielen, blendet aus und stellt die Lautstaerke zurueck`() = test { u ->
        u.spiele("a")
        u.c.setSleepTimer(SleepMode.MIN_15)
        u.warte(5 * 60_000)
        u.c.pause()
        u.warte(60 * 60_000)
        assertEquals(10 * 60_000L, u.zustand.sleepTimer.value!!.remainingMs)
        u.online = false
        u.c.play()
        u.warte(9 * 60_000 + 49_000)
        assertEquals(1f, u.player.volume, 0f)
        u.warte(6_000)
        assertEquals(0.5f, u.player.volume, 0.05f)
        assertTrue(u.player.isPlaying)
        u.warte(5_000)
        assertFalse(u.player.playWhenReady)
        assertEquals(1f, u.player.volume, 0f)
        assertNull(u.zustand.sleepTimer.value)
    }

    @Test
    fun `Kapitelende beruecksichtigt Tempo und Spruenge`() = test { u ->
        u.spiele("a")
        u.player.playbackParameters = PlaybackParameters(2f)
        u.player.seekTo(100_000)
        u.c.setSleepTimer(SleepMode.END_OF_CHAPTER)
        assertEquals(100_000L, u.zustand.sleepTimer.value!!.remainingMs) // 200 s Inhalt bei 2×

        u.player.seekTo(400_000) // jetzt gilt Kapitel 2
        u.warte(90_000)
        assertTrue(u.player.isPlaying)
        u.warte(10_500)
        assertFalse(u.player.playWhenReady)
        assertEquals(600.0, u.sek, 1.0)
        assertEquals(1f, u.player.volume, 0f)
    }

    @Test
    fun `Kapitelende ohne Kapitel ist das Dateiende, danach folgt keine weitere Datei`() = test { u ->
        u.spiele("local:a.mp3")
        u.c.setSleepTimer(SleepMode.END_OF_CHAPTER)
        u.player.beende()
        u.warte(1_000)
        assertEquals("local:a.mp3", u.zustand.nowPlaying.value!!.itemId)
        assertFalse(u.player.playWhenReady)
        assertNull(u.zustand.sleepTimer.value)
    }

    @Test
    fun `Abbrechen, Pausieren und Sprung waehrend des Ausblendens stellen die Lautstaerke zurueck`() = test { u ->
        u.spiele("a")
        fun blendeAus() {
            u.player.seekTo(295_000)
            u.c.setSleepTimer(SleepMode.END_OF_CHAPTER)
            assertTrue(u.player.volume < 1f)
        }
        blendeAus()
        u.c.cancelSleepTimer()
        assertEquals(1f, u.player.volume, 0f)
        assertTrue(u.player.isPlaying)

        blendeAus()
        u.c.pause()
        assertEquals(1f, u.player.volume, 0f)
        assertNull(u.zustand.sleepTimer.value)

        u.c.play()
        blendeAus()
        u.player.seekTo(100_000)
        assertEquals(1f, u.player.volume, 0f)
        assertEquals(200_000L, u.zustand.sleepTimer.value!!.remainingMs)
    }

    @Test
    fun `Buchwechsel beendet nur den Kapitel-Timer`() = test { u ->
        u.spiele("a")
        u.c.setSleepTimer(SleepMode.MIN_30)
        u.spiele("b")
        assertEquals(SleepMode.MIN_30, u.zustand.sleepTimer.value!!.mode)
        u.c.setSleepTimer(SleepMode.END_OF_CHAPTER)
        u.spiele("a")
        assertNull(u.zustand.sleepTimer.value)
    }

    // --- BookPlayer -----------------------------------------------------------

    @Test
    fun `BookPlayer bietet Weiter und Zurueck auch bei einem einzigen Medium an`() = test { u ->
        val b = BookPlayer(u.player, prefs, u.c)
        assertFalse(b.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        u.spiele("a")
        listOf(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        ).forEach { assertTrue("Befehl $it", b.isCommandAvailable(it)) }
        assertFalse(b.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM))

        prefs.skipForwardSec = 30
        prefs.skipBackSec = 10
        b.refresh()
        b.seekToNext()
        assertEquals(30.0, u.sek, 0.1)
        b.seekToNextMediaItem()
        assertEquals(60.0, u.sek, 0.1)
        b.seekToPrevious()
        assertEquals(50.0, u.sek, 0.1)
        b.seekToPreviousMediaItem()
        assertEquals(40.0, u.sek, 0.1)
        b.seekBack()
        assertEquals(30.0, u.sek, 0.1)
        prefs.skipForwardSec = 60
        b.refresh()
        b.seekForward()
        assertEquals(90.0, u.sek, 0.1)
    }

    @Test
    fun `BookPlayer startet ohne Medium das zuletzt gehoerte und gleicht nach Pause ab`() = test { u ->
        u.spiele("a")
        u.c.stop()
        u.warte(1)
        val b = BookPlayer(u.player, prefs, u.c)
        b.prepare() // so ruft Media3 „Abspielen“ auf
        b.play()
        u.warte(1)
        assertTrue(b.isPlaying)

        b.pause()
        u.warte(120_000)
        u.server.setze("a", 500.0)
        b.play()
        u.warte(1)
        assertEquals(500.0, u.sek, 0.1)
        assertTrue(b.isPlaying)
    }
}
