package dev.shelfwatch.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Zuletzt geladener Startbildschirm. */
@Serializable
data class HomeSnapshot(
    val libraries: List<Library> = emptyList(),
    val inProgress: List<LibraryItem> = emptyList(),
    val progress: List<MediaProgress> = emptyList(),
    /** Zeitpunkt des Ladens (ms) */
    val savedAt: Long = 0L,
)

/**
 * Startbildschirm für den Offline-Start, als Datei `home-cache.json` in `filesDir`.
 * Es gibt nur einen Eintrag; er gilt nur für das Konto, für das er gespeichert wurde.
 * Zugriffe lesen und schreiben Dateien, also nicht im Haupt-Thread aufrufen.
 */
class HomeCache(context: Context, private val json: Json) {
    @Serializable
    private data class Entry(val account: String, val home: HomeSnapshot)

    private val file = File(context.filesDir, "home-cache.json")
    private val tmp = File(context.filesDir, "home-cache.json.tmp")

    /** null, wenn nichts, nichts Lesbares oder nur etwas für ein anderes Konto gespeichert ist. */
    @Synchronized
    fun load(account: String): HomeSnapshot? = runCatching {
        json.decodeFromString<Entry>(file.readText()).takeIf { it.account == account }?.home
    }.getOrNull()

    /** false, wenn nicht gespeichert werden konnte; der alte Inhalt bleibt dann erhalten. */
    @Synchronized
    fun save(account: String, home: HomeSnapshot): Boolean = runCatching {
        FileOutputStream(tmp).use {
            it.write(json.encodeToString(Entry(account, home)).toByteArray())
            it.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }.isSuccess

    @Synchronized
    fun clear() {
        file.delete()
        tmp.delete()
    }
}
