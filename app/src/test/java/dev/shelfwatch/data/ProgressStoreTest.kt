package dev.shelfwatch.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProgressStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val json = Json { ignoreUnknownKeys = true }
    private val store = ProgressStore(context, json)

    @Test
    fun `put speichert dirty und ueberlebt Neustart`() {
        assertNull(store.get("a"))
        store.put("a", 12.5, 100.0, isFinished = false)

        val neu = ProgressStore(context, json)
        assertEquals(12.5, neu.get("a")!!.currentTime, 0.0)
        assertTrue(neu.get("a")!!.dirty)
        assertEquals(1, neu.pending.value)
    }

    @Test
    fun `markClean wirkt nur mit aktueller Versionsmarke`() {
        val alt = store.put("a", 1.0, 100.0, isFinished = false)
        val aktuell = store.put("a", 2.0, 100.0, isFinished = false)

        store.markClean("a", alt)
        assertTrue(store.get("a")!!.dirty)

        store.markClean("a", aktuell)
        assertFalse(store.get("a")!!.dirty)
        assertEquals(0, store.pending.value)
    }
}
