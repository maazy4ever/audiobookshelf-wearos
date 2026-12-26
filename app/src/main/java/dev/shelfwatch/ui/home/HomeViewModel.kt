package dev.shelfwatch.ui.home

import android.net.ConnectivityManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.shelfwatch.Graph
import dev.shelfwatch.data.HomeSnapshot
import dev.shelfwatch.data.Library
import dev.shelfwatch.download.DownloadedItem
import dev.shelfwatch.playback.LocalAudio
import dev.shelfwatch.ui.common.BookRow
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.common.ProgressSource
import dev.shelfwatch.ui.common.defaultNetwork
import dev.shelfwatch.ui.common.loadProblem
import dev.shelfwatch.ui.common.onNewNetwork
import dev.shelfwatch.ui.common.toRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HomeState(
    val loading: Boolean = false,
    /** Letzter Ladeversuch gescheitert; der bisherige Inhalt bleibt stehen. */
    val problem: LoadProblem? = null,
    val libraries: List<Library> = emptyList(),
    val inProgress: List<BookRow> = emptyList(),
    val downloaded: Int = 0,
    val localFiles: Int = 0,
) {
    val empty: Boolean get() = libraries.isEmpty() && inProgress.isEmpty()
}

/**
 * Startseite: zeigt sofort den gespeicherten Stand und lädt dann neu.
 *
 * @param account Kontoschlüssel, null = abgemeldet
 * @param resolve ordnet einen vorläufigen Kontoschlüssel der inzwischen bekannten Konto-ID zu
 */
class HomeViewModel(
    private val account: () -> String?,
    private val resolve: (String) -> String,
    private val loadCache: suspend (String) -> HomeSnapshot?,
    private val saveCache: suspend (String, HomeSnapshot) -> Unit,
    private val fetch: suspend () -> HomeSnapshot,
    private val countLocalFiles: suspend () -> Int,
    private val progress: ProgressSource,
    downloads: Flow<Map<String, DownloadedItem>>,
    private val network: Flow<Any?>,
    private val onLoaded: () -> Unit,
) : ViewModel() {
    private data class Content(
        val snapshot: HomeSnapshot = HomeSnapshot(),
        val loading: Boolean = false,
        val problem: LoadProblem? = null,
        val localFiles: Int = 0,
    )

    private val content = MutableStateFlow(Content(loading = true))

    val state = combine(content, progress.all, downloads) { c, p, d ->
        HomeState(
            loading = c.loading,
            problem = c.problem,
            libraries = c.snapshot.libraries,
            inProgress = c.snapshot.inProgress.map { it.toRow(p, d) },
            downloaded = d.values.count { it.complete },
            localFiles = c.localFiles,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeState(loading = true))

    private val cacheJob = viewModelScope.launch {
        val cached = account()?.let { loadCache(it) } ?: return@launch
        progress.setServer(cached.progress)
        content.update { it.copy(snapshot = cached) }
    }
    private var loadJob: Job? = null

    /** Läuft, solange die Seite zu sehen ist: lädt neu, auch wenn nach einem Fehler ein Netz dazukommt. */
    suspend fun keepFresh() = coroutineScope {
        refresh()
        launch {
            val count = countLocalFiles()
            content.update { it.copy(localFiles = count) }
        }
        network.onNewNetwork {
            loadJob?.join()
            if (content.value.problem != null) refresh()
        }
    }

    fun refresh() {
        if (loadJob?.isActive == true) return
        content.update { it.copy(loading = true) }
        loadJob = viewModelScope.launch {
            cacheJob.join()
            val startedFor = account()
            try {
                val snapshot = fetch()
                val now = account()
                // Inzwischen abgemeldet oder ein anderes Konto: Die Antwort gehört nicht mehr hierher
                if (startedFor == null || now == null || resolve(startedFor) != now) {
                    content.update { it.copy(loading = false) }
                    return@launch
                }
                progress.setServer(snapshot.progress)
                content.update { it.copy(snapshot = snapshot, loading = false, problem = null) }
                onLoaded()
                saveCache(now, snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                content.update { it.copy(loading = false, problem = loadProblem(e)) }
            }
        }
    }

    companion object {
        fun create(progress: ProgressSource) = HomeViewModel(
            account = { Graph.progress.account.takeIf { Graph.loggedIn.value } },
            resolve = Graph.progress::resolve,
            loadCache = { withContext(Dispatchers.IO) { Graph.homeCache.load(it) } },
            saveCache = { account, home -> withContext(Dispatchers.IO) { Graph.homeCache.save(account, home) } },
            fetch = ::fetchHome,
            countLocalFiles = { withContext(Dispatchers.IO) { LocalAudio.list(Graph.app).size } },
            progress = progress,
            downloads = Graph.downloads.items,
            network = Graph.app.getSystemService(ConnectivityManager::class.java).defaultNetwork(),
            // Online: ausstehende Fortschritte hochladen
            onLoaded = { Graph.syncer.schedule() },
        )

        private suspend fun fetchHome(): HomeSnapshot = coroutineScope {
            val libraries = async { Graph.api.libraries() }
            val me = async { Graph.syncer.fetchMe() }
            val inProgress = async { Graph.api.itemsInProgress() }
            HomeSnapshot(
                libraries = libraries.await().filter { it.mediaType == "book" },
                inProgress = inProgress.await().filter { it.mediaType == "book" },
                progress = me.await().mediaProgress.filter { it.episodeId == null },
                savedAt = System.currentTimeMillis(),
            )
        }
    }
}
