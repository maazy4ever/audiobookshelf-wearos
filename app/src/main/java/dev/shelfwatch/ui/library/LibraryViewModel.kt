package dev.shelfwatch.ui.library

import android.net.ConnectivityManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.shelfwatch.Graph
import dev.shelfwatch.data.LibraryItem
import dev.shelfwatch.data.LibraryItemsResponse
import dev.shelfwatch.download.DownloadedItem
import dev.shelfwatch.ui.common.BookRow
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.common.ProgressSource
import dev.shelfwatch.ui.common.defaultNetwork
import dev.shelfwatch.ui.common.loadProblem
import dev.shelfwatch.ui.common.onNewNetwork
import dev.shelfwatch.ui.common.toRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LibraryState(
    val books: List<BookRow> = emptyList(),
    /** Nächste zu ladende Seite; ändert sich mit jeder geladenen Seite. */
    val nextPage: Int = 0,
    val complete: Boolean = false,
    val loading: Boolean = false,
    val problem: LoadProblem? = null,
)

/** Alle Bücher einer Bibliothek, seitenweise nachgeladen. */
class LibraryViewModel(
    private val loadPage: suspend (page: Int, limit: Int) -> LibraryItemsResponse,
    progress: ProgressSource,
    downloads: Flow<Map<String, DownloadedItem>>,
    private val network: Flow<Any?>,
) : ViewModel() {
    private data class Content(
        val items: List<LibraryItem> = emptyList(),
        val nextPage: Int = 0,
        val complete: Boolean = false,
        val loading: Boolean = false,
        val problem: LoadProblem? = null,
    )

    private val content = MutableStateFlow(Content())
    private var job: Job? = null

    val state = combine(content, progress.all, downloads) { c, p, d ->
        LibraryState(c.items.map { it.toRow(p, d) }, c.nextPage, c.complete, c.loading, c.problem)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryState(loading = true))

    /** Beim Scrollen ans Ende. Nach einem Fehler geht es nur mit [retry] weiter, nicht in Endlosschleife. */
    fun loadMore() {
        if (content.value.problem == null) load()
    }

    fun retry() = load()

    /** Solange die Seite zu sehen ist: nach einem Fehler weiterladen, wenn ein Netz dazukommt. */
    suspend fun retryOnNetwork() = network.onNewNetwork {
        job?.join()
        if (content.value.problem != null) load()
    }

    private fun load() {
        val before = content.value
        if (before.loading || before.complete) return
        content.value = before.copy(loading = true, problem = null)
        job = viewModelScope.launch {
            try {
                val r = loadPage(before.nextPage, PAGE_SIZE)
                content.update { c ->
                    c.copy(
                        // Verschieben sich Bücher zwischen zwei Abrufen, kommt eines auf zwei Seiten vor
                        items = (c.items + r.results.filter { it.mediaType == "book" }).distinctBy { it.id },
                        nextPage = before.nextPage + 1,
                        complete = r.results.isEmpty() || (before.nextPage + 1) * PAGE_SIZE >= r.total,
                        loading = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                content.update { it.copy(loading = false, problem = loadProblem(e)) }
            }
        }
    }

    companion object {
        const val PAGE_SIZE = 30

        fun create(libraryId: String, progress: ProgressSource) = LibraryViewModel(
            loadPage = { page, limit -> Graph.api.libraryItems(libraryId, page, limit) },
            progress = progress,
            downloads = Graph.downloads.items,
            network = Graph.app.getSystemService(ConnectivityManager::class.java).defaultNetwork(),
        )
    }
}
