package dev.shelfwatch.ui

import dev.shelfwatch.data.LocalProgress
import dev.shelfwatch.ui.common.ProgressSource
import dev.shelfwatch.ui.common.formatBytes
import dev.shelfwatch.ui.common.formatSpeed
import dev.shelfwatch.ui.common.toBookProgress
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class BookProgressTest {
    @Test
    fun `Prozent kommen aus Position und Dauer, nicht aus dem Serverfeld`() {
        assertEquals(42, aufServer("a", 420.0, veraltet = 0.9).toBookProgress().percent)
        assertEquals(100, aufServer("a", 1200.0).toBookProgress().percent)
        assertEquals(0, aufServer("a", 50.0).copy(duration = 0.0).toBookProgress().percent)
        assertFalse(lokal(0.0).toBookProgress().started)
        assertFalse(lokal(1000.0, fertig = true).toBookProgress().started)
    }

    @Test
    fun `lokaler Stand hat Vorrang vor der Serverliste`() {
        val quelle = fortschritt("a" to lokal(100.0))
        quelle.setServer(listOf(aufServer("a", 900.0), aufServer("b", 500.0)))
        assertEquals(10, quelle.current()["a"]?.percent)
        assertEquals(50, quelle.current()["b"]?.percent)
    }

    @Test
    fun `Serverliste gilt nur fuer ihr Konto`() {
        var konto = "anna"
        val quelle = ProgressSource(MutableStateFlow(emptyMap<String, LocalProgress>())) { konto }
        quelle.setServer(listOf(aufServer("b", 500.0)))
        konto = "bernd"
        assertNull(quelle.current()["b"])
        quelle.putServer("c", aufServer("c", 100.0))
        assertEquals(setOf("c"), quelle.current().keys)
    }

    @Test
    fun `Zahlen in der Systemsprache`() {
        assertEquals("1,5 GB", formatBytes(3L shl 29, Locale.GERMANY))
        assertEquals("1.5 GB", formatBytes(3L shl 29, Locale.US))
        assertEquals("1,25×", formatSpeed(1.25f, Locale.GERMANY))
        assertEquals("1.1×", formatSpeed(1.1f, Locale.US))
        assertTrue(formatSpeed(1f, Locale.US).startsWith("1×"))
    }
}
