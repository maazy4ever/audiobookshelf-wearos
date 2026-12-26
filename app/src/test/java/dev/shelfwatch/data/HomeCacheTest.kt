package dev.shelfwatch.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class HomeCacheTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = HomeCache(context, json)
    private val datei = File(context.filesDir, "home-cache.json")
    private val home = HomeSnapshot(
        libraries = listOf(Library("l1", "Hörbücher")),
        inProgress = listOf(LibraryItem("b")),
        progress = listOf(MediaProgress("b", currentTime = 5.0)),
        savedAt = 42,
    )

    @Test
    fun `speichert, ueberschreibt und laedt nach Neustart`() {
        assertNull(cache.load("idA"))
        assertTrue(cache.save("idA", HomeSnapshot()))
        assertTrue(cache.save("idA", home))
        assertEquals(home, HomeCache(context, json).load("idA"))
    }

    @Test
    fun `anderes Konto sieht nichts`() {
        cache.save("idA", home)
        assertNull(cache.load("idB"))
    }

    @Test
    fun `defekte Datei gilt als leer und laesst sich ueberschreiben`() {
        cache.save("idA", home)
        datei.writeText(datei.readText().dropLast(20))
        assertNull(cache.load("idA"))
        assertTrue(cache.save("idA", home))
        assertEquals(home, cache.load("idA"))
    }

    @Test
    fun `liegengebliebene Zwischendatei stoert nicht`() {
        cache.save("idA", home)
        File(context.filesDir, "home-cache.json.tmp").writeText("{abgebro")
        assertEquals(home, cache.load("idA"))
    }

    @Test
    fun `clear loescht`() {
        cache.save("idA", home)
        cache.clear()
        assertNull(cache.load("idA"))
    }
}
