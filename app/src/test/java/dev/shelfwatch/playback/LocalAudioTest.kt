package dev.shelfwatch.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalAudioTest {
    @Test
    fun `sanitize entfernt Pfade`() {
        assertEquals("Lied.mp3", LocalAudio.sanitize("../../etc/Lied.mp3"))
        assertEquals("Lied.opus", LocalAudio.sanitize("C:\\Musik\\Lied.OPUS"))
    }

    @Test
    fun `sanitize ersetzt Sonderzeichen und behaelt Umlaute`() {
        assertEquals("Käse_ Teil_1.mp3", LocalAudio.sanitize("Käse: Teil?1.mp3"))
    }

    @Test
    fun `sanitize lehnt ungueltige Namen ab`() {
        assertNull(LocalAudio.sanitize("Lied.wav"))
        assertNull(LocalAudio.sanitize("ohne-endung"))
        assertNull(LocalAudio.sanitize(".mp3"))
        assertNull(LocalAudio.sanitize("...mp3"))
    }

    @Test
    fun `sanitize kuerzt lange Namen`() {
        assertEquals("a".repeat(120) + ".mp3", LocalAudio.sanitize("a".repeat(300) + ".mp3"))
    }
}
