package dev.shelfwatch.download

import android.content.Context
import android.net.Uri
import android.os.StatFs
import dev.shelfwatch.playback.Chapter
import dev.shelfwatch.playback.PlayTrack
import dev.shelfwatch.playback.PlayableItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

@Serializable
data class LocalTrack(
    val index: Int,
    val ino: String,
    val fileName: String,
    val ext: String,
    val duration: Double,
    val size: Long = 0,
)

@Serializable
data class LocalChapter(val start: Double, val end: Double, val title: String)

@Serializable
data class DownloadedItem(
    val itemId: String,
    val libraryId: String? = null,
    val title: String,
    val author: String = "",
    val duration: Double,
    val tracks: List<LocalTrack>,
    val chapters: List<LocalChapter> = emptyList(),
    val hasCover: Boolean = false,
    val complete: Boolean = false,
    val downloadedAt: Long = 0,
) {
    val totalSize: Long get() = tracks.sumOf { it.size }
}

/** Lokale Ablage: filesDir/downloads/<itemId>/{meta.json, 000.m4b, …, cover.jpg} */
class DownloadStore(context: Context, private val json: Json) {
    private val root = File(context.filesDir, "downloads").apply { mkdirs() }
    private val _items = MutableStateFlow(readAll())

    /** Alle Einträge inkl. unvollständiger (complete=false). */
    val items = _items.asStateFlow()

    fun dir(itemId: String) = File(root, itemId.replace(Regex("[^A-Za-z0-9_-]"), "_"))
    fun trackFile(itemId: String, t: LocalTrack) = File(dir(itemId), "%03d.%s".format(t.index, t.ext))
    fun coverFile(itemId: String) = File(dir(itemId), "cover.jpg")

    /** Nur vollständig heruntergeladene Hörbücher, deren Dateien auch existieren. */
    fun get(itemId: String): DownloadedItem? =
        _items.value[itemId]?.takeIf { d -> d.complete && d.tracks.all { trackFile(itemId, it).exists() } }

    fun isDownloaded(itemId: String) = _items.value[itemId]?.complete == true

    /** Nicht im Haupt-Thread aufrufen. */
    @Synchronized
    fun saveMeta(item: DownloadedItem) {
        val dir = dir(item.itemId).apply { mkdirs() }
        val tmp = File(dir, META_TMP)
        tmp.writeText(json.encodeToString(item))
        tmp.replaceAtomically(File(dir, META))
        _items.update { it + (item.itemId to item) }
    }

    /** Nicht im Haupt-Thread aufrufen: Das Löschen großer Dateien dauert. */
    @Synchronized
    fun delete(itemId: String) {
        _items.update { it - itemId }
        deleteDir(dir(itemId))
    }

    /** Erst die Beschreibung: Bricht das Löschen ab, bleibt kein scheinbar vollständiges Buch zurück. */
    private fun deleteDir(dir: File) {
        File(dir, META_TMP).delete()
        File(dir, META).delete()
        dir.deleteRecursively()
    }

    /** Bytes, die von [item] schon auf der Uhr liegen, einschließlich angefangener Dateien. */
    fun loadedBytes(item: DownloadedItem): Long = item.tracks.sumOf { loadedBytes(item.itemId, it) }

    fun loadedBytes(itemId: String, t: LocalTrack): Long {
        val file = trackFile(itemId, t)
        return if (file.exists()) file.length() else FileDownloader.partFile(file).length()
    }

    /** Entfernt Audiodateien, die nicht (mehr) zu [item] gehören, und Reste angefangener Dateien. */
    fun prune(item: DownloadedItem) {
        val keep = item.tracks.map { trackFile(item.itemId, it).name } + META + META_TMP + coverFile(item.itemId).name
        dir(item.itemId).listFiles()?.forEach { if (it.name !in keep) it.delete() }
    }

    /**
     * Beim App-Start: Ordner ohne lesbare Beschreibung belegen nur Platz. Angefangene Downloads
     * haben eine und bleiben.
     */
    @Synchronized
    fun removeLeftovers() {
        root.listFiles()?.forEach { d ->
            val broken = try {
                readMeta(d) == null
            } catch (e: IOException) {
                false // Lesefehler können vorübergehen
            }
            if (broken) deleteDir(d)
        }
    }

    private fun readAll(): Map<String, DownloadedItem> =
        root.listFiles().orEmpty()
            .mapNotNull { d -> runCatching { readMeta(d) }.getOrNull() }
            .associateBy { it.itemId }

    /** null = keine brauchbare Beschreibung */
    private fun readMeta(dir: File): DownloadedItem? {
        parse(File(dir, META))?.let { return it }
        // Version 1.x konnte beim Speichern zwischen Löschen und Umbenennen unterbrochen werden
        val tmp = File(dir, META_TMP)
        return parse(tmp)?.also { tmp.replaceAtomically(File(dir, META)) }
    }

    private fun parse(file: File): DownloadedItem? {
        if (!file.isFile) return null
        val text = file.readText()
        return try {
            json.decodeFromString<DownloadedItem>(text)
        } catch (e: IllegalArgumentException) { // auch SerializationException
            null
        }
    }

    fun usedBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    fun freeBytes(): Long = runCatching { StatFs(root.path).availableBytes }.getOrDefault(0L)

    fun toPlayable(d: DownloadedItem) = PlayableItem(
        itemId = d.itemId,
        title = d.title,
        author = d.author,
        duration = d.duration.takeIf { it > 0 } ?: d.tracks.sumOf { it.duration },
        tracks = d.tracks.sortedBy { it.index }
            .map { PlayTrack(Uri.fromFile(trackFile(d.itemId, it)).toString(), it.duration) },
        chapters = d.chapters.map { Chapter(it.start, it.end, it.title) },
        coverUri = if (d.hasCover && coverFile(d.itemId).exists()) Uri.fromFile(coverFile(d.itemId)).toString() else null,
        isLocal = true,
    )

    private companion object {
        const val META = "meta.json"
        const val META_TMP = "meta.json.tmp"
    }
}
