package dev.shelfwatch.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressConflictTest {
    private fun lokal(zeit: Long, dirty: Boolean) = LocalProgress(100.0, 1000.0, lastUpdate = zeit, dirty = dirty)
    private fun server(zeit: Long) = MediaProgress(libraryItemId = "b", currentTime = 500.0, lastUpdate = zeit)

    @Test
    fun `uebertragener lokaler Stand verliert immer gegen den Server`() {
        // H2: Uhr geht vor, der lokale Zeitstempel sieht neuer aus
        assertTrue(serverWins(lokal(9_000_000, dirty = false), server(1_000), 0))
    }

    @Test
    fun `bei offenem Stand gewinnt der neuere`() {
        assertFalse(serverWins(lokal(2_000, dirty = true), server(1_000), 0))
        assertTrue(serverWins(lokal(1_000, dirty = true), server(2_000), 0))
        assertFalse("Gleichstand: lokal", serverWins(lokal(1_000, dirty = true), server(1_000), 0))
    }

    @Test
    fun `Uhrenversatz wird herausgerechnet`() {
        val stunde = 3_600_000L
        // Uhr geht 1 h vor: 10:30 auf der Uhr war 9:30, das Handy hörte um 9:40
        assertTrue(serverWins(lokal(stunde * 21 / 2, true), server(stunde * 29 / 3), -stunde))
        // Uhr geht 1 h nach: 10:30 auf der Uhr war 11:30, das Handy hörte um 11:00
        assertFalse(serverWins(lokal(stunde * 21 / 2, true), server(stunde * 11), stunde))
    }

    @Test
    fun `fehlende Seite verliert`() {
        assertFalse(serverWins(lokal(1, false), null, 0))
        assertFalse(serverWins(null, null, 0))
        assertTrue(serverWins(null, server(1), 0))
    }

    @Test
    fun `Uhrenversatz aus dem Date-Header`() {
        val clock = ServerClock()
        clock.update(serverDateMs = 100_000, sentAt = 10_000, receivedAt = 11_000)
        assertEquals(90_000, clock.offsetMs)
        // Sehr langsame Antworten sind zu ungenau
        clock.update(serverDateMs = 200_000, sentAt = 20_000, receivedAt = 50_000)
        assertEquals(90_000, clock.offsetMs)
    }
}
