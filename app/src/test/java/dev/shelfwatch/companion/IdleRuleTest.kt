package dev.shelfwatch.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleRuleTest {
    private val spaet = IdleRule.TIMEOUT_MS + 1

    @Test
    fun `schaltet nur ohne Anfrage, Uebertragung und Download ab`() {
        assertTrue(IdleRule.shouldTurnOff(spaet, 0, uploads = 0, downloading = false))
        assertFalse(IdleRule.shouldTurnOff(spaet, 1, uploads = 0, downloading = false))
        assertFalse(IdleRule.shouldTurnOff(spaet, 0, uploads = 1, downloading = false))
        assertFalse(IdleRule.shouldTurnOff(spaet, 0, uploads = 0, downloading = true))
    }
}
