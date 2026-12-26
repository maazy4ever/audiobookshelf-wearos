package dev.shelfwatch.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class DownloadStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val wurzel = File(context.filesDir, "downloads")
    private val json = Json { ignoreUnknownKeys = true }
    private fun ablage() = DownloadStore(context, json)

    private fun buch(id: String, complete: Boolean = false) = DownloadedItem(
        itemId = id, title = id, duration = 1.0, complete = complete,
        tracks = listOf(LocalTrack(1, "i1", "a.mp3", "mp3", 1.0, 100), LocalTrack(2, "i2", "b.mp3", "mp3", 1.0, 100)),
    )

    @Test
    fun `speichert, ersetzt und loescht gezielt`() {
        val a = ablage()
        a.saveMeta(buch("b1"))
        a.saveMeta(buch("b2"))
        a.saveMeta(buch("b1", complete = true))
        assertEquals(listOf("meta.json"), a.dir("b1").list()!!.toList())
        assertEquals(a.items.value, ablage().items.value)
        assertTrue(a.isDownloaded("b1"))
        assertNull(a.get("b1")) // Dateien fehlen
        a.delete("b1")
        assertFalse(a.dir("b1").exists())
        assertEquals(setOf("b2"), a.items.value.keys)
    }

    @Test
    fun `beim Start verschwinden nur Ordner ohne lesbare Beschreibung`() {
        ablage().apply {
            saveMeta(buch("offen"))
            FileDownloader.partFile(trackFile("offen", buch("offen").tracks[0])).writeText("halb")
        }
        File(wurzel, "ohne").apply { mkdirs() }.resolve("001.mp3").writeText("x")
        File(wurzel, "kaputt").apply { mkdirs() }.resolve("meta.json").writeText("{")
        val a = ablage()
        a.removeLeftovers()
        assertEquals(listOf("offen"), wurzel.list()!!.toList())
        assertEquals(4L, a.loadedBytes(a.items.value.getValue("offen")))
    }

    @Test
    fun `beim Speichern unterbrochene Beschreibung aus Version 1 wird gerettet`() {
        ablage().saveMeta(buch("b1", complete = true))
        val meta = File(wurzel, "b1/meta.json")
        assertTrue(meta.renameTo(File(wurzel, "b1/meta.json.tmp")))
        val a = ablage()
        assertNotNull(a.items.value["b1"])
        a.removeLeftovers()
        assertTrue(meta.exists())
    }

    @Test
    fun `prune entfernt fremde Dateien und angefangene Reste`() {
        val a = ablage()
        val b = buch("b1")
        a.saveMeta(b)
        val datei = a.trackFile("b1", b.tracks[0]).apply { writeText("x") }
        FileDownloader.partFile(datei).writeText("x")
        a.dir("b1").resolve("009.mp3").writeText("x")
        a.prune(b)
        assertEquals(setOf("meta.json", "001.mp3"), a.dir("b1").list()!!.toSet())
    }
}
