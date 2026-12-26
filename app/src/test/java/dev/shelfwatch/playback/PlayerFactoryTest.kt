package dev.shelfwatch.playback

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.data.Prefs
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration

/** Echter ExoPlayer mit den echten Quellen; vorbereitet wird, gespielt nicht. */
@RunWith(RobolectricTestRunner::class)
class PlayerFactoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = Prefs(context)
    private val factory = PlayerFactory(context, OkHttpClient(), prefs)
    private val player: ExoPlayer = factory.create()

    @After
    fun aufraeumen() = player.release()

    private fun warteAuf(was: String, bedingung: () -> Boolean) {
        val ende = System.nanoTime() + 15_000_000_000L
        while (!bedingung()) {
            assertTrue("Zeit abgelaufen: $was", System.nanoTime() < ende)
            // Verzögerte Nachrichten des Wiedergabe-Threads brauchen die fortlaufende Testuhr
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            Thread.sleep(2)
        }
    }

    private fun wav(name: String, sek: Int): String {
        val rate = 8_000
        val daten = rate * 2 * sek
        val b = ByteBuffer.allocate(44 + daten).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + daten).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(daten)
        return Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(b.array()) }).toString()
    }

    private fun buch(vararg tracks: PlayTrack) =
        PlayableItem("a", "A", "", tracks.sumOf { it.duration }, tracks.toList(), emptyList(), null, true)

    @Test
    fun `mehrere Dateien bilden eine Zeitleiste, BookPlayer spiegelt sie`() {
        val book = BookPlayer(player, prefs, object : BookPlayer.Actions {
            override fun play() = player.play()
            override fun pause() = player.pause()
            override fun skipNext() = Unit
            override fun skipPrevious() = Unit
        })
        factory.setBook(player, buch(PlayTrack(wav("1.wav", 4), 4.0), PlayTrack(wav("2.wav", 6), 6.0)), 5_000)
        assertEquals(5_000, player.currentPosition)
        player.prepare()
        warteAuf("bereit") { player.playbackState == Player.STATE_READY }

        assertEquals(1, book.mediaItemCount)
        assertEquals("a", book.currentMediaItem!!.mediaId)
        assertEquals(5_000L, book.currentPosition)
        assertEquals(10_000.0, book.duration.toDouble(), 50.0)
        book.seekTo(1_000)
        assertEquals(1_000L, player.currentPosition)
        assertTrue(book.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
    }

    @Test
    fun `404 wird sofort gemeldet und ist endgueltig`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse(code = 404))
            factory.setBook(player, buch(PlayTrack(server.url("/x").toString(), 10.0)), 0)
            player.prepare()
            warteAuf("Fehler") { player.playerError != null }
            assertEquals(1, server.requestCount)
            assertEquals(404, PlaybackErrors.httpCode(player.playerError!!))
            assertEquals(0, PlaybackErrors.maxRetries(player.playerError!!))
        }
    }

    @Test
    fun `fehlende und nicht abspielbare Datei sind endgueltig`() {
        val fehlt = Uri.fromFile(File(context.cacheDir, "fehlt.mp3")).toString()
        val text = File(context.cacheDir, "text.mp3").apply { writeText("kein Ton ".repeat(500)) }
        for (uri in listOf(fehlt, Uri.fromFile(text).toString())) {
            factory.setBook(player, buch(PlayTrack(uri, 10.0)), 0)
            player.prepare()
            warteAuf("Fehler bei $uri") { player.playerError != null }
            assertNotNull(player.playerError)
            assertEquals(player.playerError!!.errorCodeName, 0, PlaybackErrors.maxRetries(player.playerError!!))
        }
    }

    @Test
    fun `voruebergehende Fehler werden wiederholt`() {
        fun retries(code: Int) = PlaybackErrors.maxRetries(PlaybackException(null, null, code))
        assertEquals(40, retries(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(40, retries(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertEquals(40, retries(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
        assertEquals(3, retries(PlaybackException.ERROR_CODE_DECODING_FAILED))
    }
}
