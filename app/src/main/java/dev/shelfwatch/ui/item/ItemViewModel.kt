package dev.shelfwatch.ui.item

import android.net.ConnectivityManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.shelfwatch.Graph
import dev.shelfwatch.data.LibraryItem
import dev.shelfwatch.data.MediaProgress
import dev.shelfwatch.download.DlState
import dev.shelfwatch.download.DownloadedItem
import dev.shelfwatch.net.defaultNetwork
import dev.shelfwatch.net.onNewNetwork
import dev.shelfwatch.ui.common.BookProgress
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.common.ProgressSource
import dev.shelfwatch.ui.common.loadProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ItemState(
    val id: String,
    val title: String? = null,
    val author: String = "",
    val durationSec: Double = 0.0,
    val sizeBytes: Long = 0,
    val progress: BookProgress? = null,
    val downloaded: Boolean = false,
    /** Laufender, wartender oder unterbrochener Download */
    val download: DlState? = null,
    /** Teilweise geladen, aber in dieser Sitzung noch nicht wieder aufgenommen */
    val incomplete: Boolean = false,
    val loading: Boolean = false,
    /** Nur gesetzt, wenn die Beschreibung fehlt; ein geladenes Buch braucht den Server nicht. */
    val problem: LoadProblem? = null,
    val known: Boolean = false,
) {
    val playable: Boolean get() = known || downloaded
}

/** Seite eines einzelnen Buchs. Jede geöffnete Seite hat ihr eigenes ViewModel. */
class ItemViewModel(
    val id: String,
    private val fetchItem: suspend (String) -> LibraryItem,
    private val fetchProgress: suspend (String) -> MediaProgress?,
    private val progress: ProgressSource,
    downloads: Flow<Map<String, DownloadedItem>>,
    downloadStates: Flow<Map<String, DlState>>,
    private val network: Flow<Any?>,
    private val startDownload: (String) -> Unit,
    private val removeDownload: (String) -> Unit,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Titel aus der Liste, von der aus die Seite geöffnet wurde */
    private val listTitle: String? = null,
) : ViewModel() {
    private data class Content(val item: LibraryItem? = null, val loading: Boolean = false, val problem: LoadProblem? = null)

    private val content = MutableStateFlow(Content(loading = true))
    private var loadJob: Job? = null

    val state = combine(content, progress.all, downloads, downloadStates) { c, p, d, s ->
        val media = c.item?.media
        val local = d[id]
        val downloaded = local?.complete == true
        ItemState(
            id = id,
            title = media?.metadata?.title ?: local?.title ?: listTitle,
            author = media?.metadata?.authorName ?: local?.author.orEmpty(),
            durationSec = media?.duration?.takeIf { it > 0 } ?: local?.duration ?: 0.0,
            sizeBytes = media?.audioFiles?.filter { !it.exclude }?.sumOf { it.metadata.size }?.takeIf { it > 0 }
                ?: local?.totalSize ?: 0L,
            progress = p[id],
            downloaded = downloaded,
            download = s[id],
            incomplete = local != null && !downloaded,
            loading = c.loading,
            problem = c.problem.takeIf { c.item == null && !downloaded },
            known = c.item != null,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ItemState(id, title = listTitle, loading = true))

    /** Läuft, solange die Seite zu sehen ist. */
    suspend fun keepFresh() {
        refresh()
        network.onNewNetwork {
            loadJob?.join()
            if (content.value.item == null) refresh()
        }
    }

    fun refresh() {
        if (loadJob?.isActive == true) return
        content.update { it.copy(loading = true) }
        loadJob = viewModelScope.launch {
            launch {
                // Eigener Weg: Scheitert nur der Fortschritt, bleibt das Buch sichtbar
                try {
                    fetchProgress(id)?.let { progress.putServer(id, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Es gilt der zuletzt bekannte Stand
                }
            }
            try {
                val item = fetchItem(id)
                content.value = Content(item)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                content.update { it.copy(loading = false, problem = loadProblem(e)) }
            }
        }
    }

    fun download() {
        viewModelScope.launch(io) { startDownload(id) }
    }

    /** Bricht einen Download ab oder löscht den fertigen. */
    fun deleteDownload() {
        viewModelScope.launch(io) { removeDownload(id) }
    }

    companion object {
        fun create(id: String, title: String?, progress: ProgressSource) = ItemViewModel(
            id = id,
            fetchItem = Graph.api::item,
            fetchProgress = Graph.syncer::fetchProgress,
            progress = progress,
            downloads = Graph.downloads.items,
            downloadStates = Graph.downloadEngine.state,
            network = Graph.app.getSystemService(ConnectivityManager::class.java).defaultNetwork(),
            startDownload = { Graph.downloadEngine.enqueue(it) },
            removeDownload = { Graph.downloadEngine.remove(it) },
            listTitle = title?.ifBlank { null },
        )
    }
}
