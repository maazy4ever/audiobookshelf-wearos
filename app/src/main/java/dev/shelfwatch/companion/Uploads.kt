package dev.shelfwatch.companion

import android.content.Context
import dev.shelfwatch.playback.LocalAudio
import java.io.File

/**
 * Laufende Übertragungen eigener Audiodateien. Jede schreibt in ihre eigene `.part`-Datei, damit
 * sich zwei mit demselben Namen nicht mischen.
 */
class Uploads(private val context: Context) {
    inner class Upload internal constructor(val part: File, internal val length: Long) : AutoCloseable {
        /** Räumt auf; nach erfolgreicher Übernahme gibt es die `.part`-Datei nicht mehr. */
        override fun close() {
            synchronized(this@Uploads) {
                active -= this
                part.delete()
            }
        }
    }

    private val active = HashSet<Upload>()

    val count: Int @Synchronized get() = active.size

    /** Reserviert Platz für [length] Bytes; null = zu wenig Speicher frei. */
    @Synchronized
    fun begin(length: Long, freeBytes: Long): Upload? {
        val promised = active.sumOf { (it.length - it.part.length()).coerceAtLeast(0L) }
        if (length + promised + RESERVE_BYTES > freeBytes) return null
        val part = File.createTempFile("upload", PART, LocalAudio.dir(context))
        return Upload(part, length).also { active += it }
    }

    /** Beim App-Start: Reste abgebrochener Übertragungen löschen, laufende nicht. */
    @Synchronized
    fun removeLeftovers() {
        val busy = active.map { it.part.name }
        LocalAudio.dir(context).listFiles()?.forEach { if (it.name.endsWith(PART) && it.name !in busy) it.delete() }
    }

    private companion object {
        const val PART = ".part"
        /** Mindestens freier Speicher, der nach einem Upload übrig bleiben muss. */
        const val RESERVE_BYTES = 50L * 1024 * 1024
    }
}
