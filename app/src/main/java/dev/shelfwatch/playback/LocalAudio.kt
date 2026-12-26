package dev.shelfwatch.playback

import android.content.Context
import android.media.MediaMetadataRetriever
import dev.shelfwatch.download.replaceAtomically
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.io.File
import java.io.IOException

/** Eigene Audiodateien (MP3/Opus), die von der Windows-App auf die Uhr kopiert wurden. */
object LocalAudio {
    const val PREFIX = "local:"
    private val EXTENSIONS = setOf("mp3", "opus")

    /** Die bisherige Datei zu [itemId] gibt es nicht mehr; [replaced] = es liegt schon eine neue dort. */
    data class Removal(val itemId: String, val replaced: Boolean)

    private val _removals = MutableSharedFlow<Removal>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Gelöschte und überschriebene Dateien. Wer Dateien ändert, benutzt [delete] und [replace]. */
    val removals = _removals.asSharedFlow()

    fun isLocalId(itemId: String) = itemId.startsWith(PREFIX)

    fun idFor(fileName: String) = PREFIX + fileName

    fun dir(context: Context): File = File(context.filesDir, "local-audio").apply { mkdirs() }

    /**
     * Liefert einen sicheren Dateinamen oder null. Nur Dateiname (keine Pfade),
     * nur .mp3 und .opus, Sonderzeichen werden ersetzt.
     */
    fun sanitize(raw: String): String? {
        val name = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return null
        val ext = name.substring(dot + 1).lowercase()
        if (ext !in EXTENSIONS) return null
        val base = name.substring(0, dot)
            .map { if (it.isLetterOrDigit() || it in " ._()-&,'") it else '_' }
            .joinToString("")
            .trim()
            .trimStart('.')
            .take(120)
        if (base.isBlank()) return null
        return "$base.$ext"
    }

    fun fileFor(context: Context, name: String): File? =
        sanitize(name)?.let { File(dir(context), it) }

    /** Löscht eine Datei; läuft sie gerade, stoppt die Wiedergabe. false = ungültiger Name. */
    fun delete(context: Context, name: String): Boolean {
        val file = fileFor(context, name) ?: return false
        if (file.exists() && file.delete()) _removals.tryEmit(Removal(idFor(file.name), replaced = false))
        return true
    }

    /** Übernimmt die fertig geschriebene Datei [part] unter [name] und ersetzt dabei eine vorhandene. */
    fun replace(context: Context, part: File, name: String): Boolean {
        val target = fileFor(context, name) ?: return false
        val existed = target.exists()
        try {
            part.replaceAtomically(target)
        } catch (e: IOException) {
            return false // die bisherige Datei ist noch da
        }
        if (existed) _removals.tryEmit(Removal(idFor(target.name), replaced = true))
        return true
    }

    /** Dateiname und Größe aller vorhandenen Dateien, alphabetisch. Nicht im Haupt-Thread aufrufen. */
    fun list(context: Context): List<Pair<String, Long>> =
        dir(context).listFiles { f -> f.isFile }
            .orEmpty()
            .filter { sanitize(it.name) == it.name }
            .sortedBy { it.name.lowercase() }
            .map { it.name to it.length() }

    /** Dauer in Sekunden, 0.0 wenn die Datei nicht gelesen werden kann. Nicht im Haupt-Thread aufrufen. */
    fun durationSec(file: File): Double {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.path)
            (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
        } catch (e: Exception) {
            0.0
        } finally {
            r.release()
        }
    }
}
