package dev.shelfwatch.ui.common

import dev.shelfwatch.data.LibraryItem
import dev.shelfwatch.data.LocalProgress
import dev.shelfwatch.data.MediaProgress
import dev.shelfwatch.download.DownloadedItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update

/** Hörfortschritt für die Anzeige. [fraction] ist immer aus Position und Dauer berechnet. */
data class BookProgress(val fraction: Double, val finished: Boolean) {
    val percent: Int get() = (fraction * 100).toInt()
    val started: Boolean get() = !finished && fraction > 0
}

private fun bookProgress(currentTime: Double, duration: Double, finished: Boolean) =
    BookProgress(if (duration > 0) (currentTime / duration).coerceIn(0.0, 1.0) else 0.0, finished)

fun LocalProgress.toBookProgress() = bookProgress(currentTime, duration, isFinished)

/** Das Serverfeld `progress` bleibt außen vor: Es kann veraltet sein. */
fun MediaProgress.toBookProgress() = bookProgress(currentTime, duration, isFinished)

/**
 * Fortschritt aller Bücher für die Listen. Der Stand auf der Uhr hat Vorrang: Er ist beim Laden
 * schon mit dem Server abgeglichen. Die Serverliste zählt für hier nie gehörte Bücher.
 */
class ProgressSource(
    private val local: StateFlow<Map<String, LocalProgress>>,
    private val account: () -> String = { "" },
) {
    private data class Server(val account: String, val books: Map<String, MediaProgress>)

    private val server = MutableStateFlow(Server("", emptyMap()))

    val all: Flow<Map<String, BookProgress>> = combine(local, server, ::merge).distinctUntilChanged()

    fun current(): Map<String, BookProgress> = merge(local.value, server.value)

    private fun merge(local: Map<String, LocalProgress>, server: Server): Map<String, BookProgress> {
        val known = if (server.account == account()) server.books else emptyMap()
        return known.mapValues { it.value.toBookProgress() } + local.mapValues { it.value.toBookProgress() }
    }

    /** Ersetzt die Serverliste; sie gilt nur für das gerade aktive Konto. */
    fun setServer(progress: List<MediaProgress>) {
        server.value = Server(account(), progress.filter { it.episodeId == null }.associateBy { it.libraryItemId })
    }

    fun putServer(itemId: String, progress: MediaProgress) {
        val now = account()
        server.update { Server(now, (if (it.account == now) it.books else emptyMap()) + (itemId to progress)) }
    }
}

/** Zeile einer Bücherliste. [title] null = unbekannt */
data class BookRow(
    val id: String,
    val title: String?,
    val author: String,
    val progress: BookProgress?,
    val downloaded: Boolean,
)

fun LibraryItem.toRow(progress: Map<String, BookProgress>, downloads: Map<String, DownloadedItem>) = BookRow(
    id = id,
    title = media?.metadata?.title,
    author = media?.metadata?.authorName.orEmpty(),
    progress = progress[id],
    downloaded = downloads[id]?.complete == true,
)
