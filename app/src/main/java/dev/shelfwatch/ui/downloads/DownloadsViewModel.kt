package dev.shelfwatch.ui.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.shelfwatch.Graph
import dev.shelfwatch.download.DlState
import dev.shelfwatch.download.DownloadedItem
import dev.shelfwatch.download.IncompleteDownload
import dev.shelfwatch.ui.common.BookRow
import dev.shelfwatch.ui.common.ProgressSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class DownloadRow(
    val id: String,
    /** null, solange der Server den Titel noch nicht geliefert hat */
    val title: String?,
    val percent: Int,
    val loadedBytes: Long,
    val totalBytes: Long,
    val state: DlState?,
)

data class Storage(val used: Long, val free: Long)

data class DownloadsState(
    val loading: Boolean = false,
    val incomplete: List<DownloadRow> = emptyList(),
    val done: List<BookRow> = emptyList(),
    val storage: Storage? = null,
)

class DownloadsViewModel(
    incomplete: Flow<List<IncompleteDownload>>,
    downloads: Flow<Map<String, DownloadedItem>>,
    progress: ProgressSource,
    measureStorage: () -> Storage,
    private val startDownload: (String) -> Unit,
    private val removeDownload: (String) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    // Neu messen, sobald ein Buch dazukommt, fertig wird oder verschwindet
    private val storage = downloads.map { items -> items.mapValues { it.value.complete } }
        .distinctUntilChanged()
        .map { measureStorage() }
        .flowOn(io)

    val state = combine(incomplete, downloads, progress.all, storage) { open, items, p, s ->
        DownloadsState(
            incomplete = open.map { it.toRow() },
            done = items.values.filter { it.complete }
                .sortedByDescending { it.downloadedAt }
                .map { BookRow(it.itemId, it.title, it.author, p[it.itemId], downloaded = false) },
            storage = s,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloadsState(loading = true))

    private fun IncompleteDownload.toRow(): DownloadRow {
        val fraction = state?.progress ?: if (totalBytes > 0) loadedBytes.toFloat() / totalBytes else 0f
        return DownloadRow(
            id = itemId,
            title = title.ifBlank { null },
            percent = (fraction * 100).toInt().coerceIn(0, 100),
            loadedBytes = loadedBytes,
            totalBytes = totalBytes,
            state = state,
        )
    }

    fun resume(id: String) {
        viewModelScope.launch(io) { startDownload(id) }
    }

    fun delete(id: String) {
        viewModelScope.launch(io) { removeDownload(id) }
    }

    companion object {
        fun create(progress: ProgressSource) = DownloadsViewModel(
            incomplete = Graph.downloadEngine.incomplete,
            downloads = Graph.downloads.items,
            progress = progress,
            measureStorage = { Storage(Graph.downloads.usedBytes(), Graph.downloads.freeBytes()) },
            startDownload = { Graph.downloadEngine.enqueue(it) },
            removeDownload = { Graph.downloadEngine.remove(it) },
        )
    }
}
