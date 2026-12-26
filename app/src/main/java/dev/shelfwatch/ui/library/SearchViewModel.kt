package dev.shelfwatch.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.shelfwatch.Graph
import dev.shelfwatch.data.LibraryItem
import dev.shelfwatch.download.DownloadedItem
import dev.shelfwatch.ui.common.BookRow
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.common.ProgressSource
import dev.shelfwatch.ui.common.loadProblem
import dev.shelfwatch.ui.common.toRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SearchState(
    val query: String = "",
    val searching: Boolean = false,
    /** null = noch keine Antwort auf [query] */
    val hits: List<BookRow>? = null,
    val problem: LoadProblem? = null,
)

/** Suche in einer Bibliothek. Eine neue Eingabe bricht die vorherige Suche ab. */
class SearchViewModel(
    private val find: suspend (String) -> List<LibraryItem>,
    progress: ProgressSource,
    downloads: Flow<Map<String, DownloadedItem>>,
) : ViewModel() {
    private data class Content(
        val query: String = "",
        val searching: Boolean = false,
        val hits: List<LibraryItem>? = null,
        val problem: LoadProblem? = null,
    )

    private val content = MutableStateFlow(Content())
    private var job: Job? = null

    val state = combine(content, progress.all, downloads) { c, p, d ->
        SearchState(c.query, c.searching, c.hits?.map { it.toRow(p, d) }, c.problem)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SearchState())

    fun search(input: String) {
        val query = input.trim()
        job?.cancel()
        if (query.isEmpty()) {
            content.value = Content()
            return
        }
        content.value = Content(query, searching = true)
        job = viewModelScope.launch {
            delay(DEBOUNCE_MS)
            val result = try {
                Content(query, hits = find(query).filter { it.mediaType == "book" }.distinctBy { it.id })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Content(query, problem = loadProblem(e))
            }
            // Auch eine Antwort, die trotz Abbruch noch eintrifft, gehört nur zu ihrer eigenen Eingabe
            if (content.value.query == query) content.value = result
        }
    }

    fun retry() = search(content.value.query)

    companion object {
        const val DEBOUNCE_MS = 400L
        private const val MAX_HITS = 25

        fun create(libraryId: String, progress: ProgressSource) = SearchViewModel(
            find = { Graph.api.search(libraryId, it, MAX_HITS) },
            progress = progress,
            downloads = Graph.downloads.items,
        )
    }
}
