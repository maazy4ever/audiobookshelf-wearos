package dev.shelfwatch.ui

import dev.shelfwatch.data.BookMedia
import dev.shelfwatch.data.BookMetadata
import dev.shelfwatch.data.LibraryItem
import dev.shelfwatch.data.LocalProgress
import dev.shelfwatch.data.MediaProgress
import dev.shelfwatch.download.DownloadedItem
import dev.shelfwatch.download.LocalTrack
import dev.shelfwatch.ui.common.ProgressSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/** Ersetzt den Haupt-Thread, auf dem die ViewModels arbeiten; `runTest` übernimmt dessen Uhr. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule : TestWatcher() {
    val dispatcher = StandardTestDispatcher()
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)
    override fun finished(description: Description) = Dispatchers.resetMain()
}

/** Hält einen Zustand wie eine sichtbare Seite am Leben. */
fun TestScope.zuschauen(flow: StateFlow<*>) = backgroundScope.launch { flow.collect { } }

fun buch(id: String, titel: String = "Titel $id") =
    LibraryItem(id, media = BookMedia(BookMetadata(title = titel, authorName = "Autorin"), duration = 1000.0))

fun lokal(sec: Double, dauer: Double = 1000.0, fertig: Boolean = false) =
    LocalProgress(sec, dauer, fertig, lastUpdate = 1, dirty = false)

fun aufServer(id: String, sec: Double, veraltet: Double = 0.0) =
    MediaProgress(libraryItemId = id, duration = 1000.0, progress = veraltet, currentTime = sec)

fun download(id: String, fertig: Boolean = true) = DownloadedItem(
    itemId = id, title = "Lokal $id", author = "Autor", duration = 1000.0,
    tracks = listOf(LocalTrack(0, "1", "a.mp3", "mp3", 1000.0, size = 500)), complete = fertig,
)

fun fortschritt(vararg lokal: Pair<String, LocalProgress>) = ProgressSource(MutableStateFlow(mapOf(*lokal)))
