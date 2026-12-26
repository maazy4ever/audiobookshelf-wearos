package dev.shelfwatch.ui.local

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.shelfwatch.Graph
import dev.shelfwatch.playback.LocalAudio
import dev.shelfwatch.ui.common.BookProgress
import dev.shelfwatch.ui.common.ProgressSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LocalFileRow(val fileName: String, val size: Long, val progress: BookProgress?) {
    val id: String get() = LocalAudio.idFor(fileName)
    val title: String get() = fileName.substringBeforeLast('.')
    val type: String get() = fileName.substringAfterLast('.').uppercase()
}

/** Eigene MP3/Opus-Dateien. [LocalFilesState.files] null = noch nicht gelesen */
data class LocalFilesState(val files: List<LocalFileRow>? = null)

class LocalFilesViewModel(
    private val list: () -> List<Pair<String, Long>>,
    private val remove: (String) -> Unit,
    /** Meldet Änderungen von außen, z. B. durch die Windows-App. */
    private val changes: Flow<Any>,
    progress: ProgressSource,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val files = MutableStateFlow<List<Pair<String, Long>>?>(null)

    val state = combine(files, progress.all) { f, p ->
        LocalFilesState(f?.map { (name, size) -> LocalFileRow(name, size, p[LocalAudio.idFor(name)]) })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LocalFilesState())

    /** Läuft, solange die Seite zu sehen ist. */
    suspend fun keepFresh() {
        reload()
        changes.collect { reload() }
    }

    private suspend fun reload() {
        files.value = withContext(io) { list() }
    }

    fun delete(fileName: String) {
        viewModelScope.launch {
            withContext(io) { remove(fileName) }
            reload()
        }
    }

    companion object {
        fun create(progress: ProgressSource) = LocalFilesViewModel(
            list = { LocalAudio.list(Graph.app) },
            remove = { LocalAudio.delete(Graph.app, it) },
            changes = LocalAudio.removals,
            progress = progress,
        )
    }
}
