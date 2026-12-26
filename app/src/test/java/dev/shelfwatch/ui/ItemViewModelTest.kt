package dev.shelfwatch.ui

import dev.shelfwatch.data.ApiException
import dev.shelfwatch.data.LibraryItem
import dev.shelfwatch.data.MediaProgress
import dev.shelfwatch.download.DownloadedItem
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.item.ItemViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ItemViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val quelle = fortschritt()
    private val downloads = MutableStateFlow<Map<String, DownloadedItem>>(emptyMap())
    private val netz = MutableStateFlow<Any?>("wlan")
    private var laden: suspend (String) -> LibraryItem = { buch(it) }
    private var stand: suspend (String) -> MediaProgress? = { null }
    private val geloescht = mutableListOf<String>()

    private fun vm(id: String, ausListe: String? = null) = ItemViewModel(
        id, { laden(it) }, { stand(it) }, quelle, downloads, flowOf(emptyMap()), netz, {}, { geloescht += it }, main.dispatcher,
        ausListe,
    )

    @Test
    fun `spaete Antwort zu A aendert Buch B nicht`() = runTest {
        val a = CompletableDeferred<LibraryItem>()
        laden = { if (it == "a") a.await() else buch(it) }
        val seiteA = vm("a")
        zuschauen(seiteA.state)
        seiteA.refresh()
        runCurrent()
        val seiteB = vm("b")
        zuschauen(seiteB.state)
        seiteB.refresh()
        runCurrent()
        a.complete(buch("a"))
        runCurrent()
        assertEquals("Titel b", seiteB.state.value.title)
        assertEquals("Titel a", seiteA.state.value.title)
    }

    @Test
    fun `scheitert nur der Fortschritt, bleibt das Buch sichtbar`() = runTest {
        stand = { throw ApiException(500, "") }
        val vm = vm("a")
        zuschauen(vm.state)
        vm.refresh()
        runCurrent()
        assertEquals("Titel a", vm.state.value.title)
        assertNull(vm.state.value.problem)
        assertTrue(vm.state.value.playable)
        assertFalse(vm.state.value.loading)
    }

    @Test
    fun `Fortschritt vom Server erscheint`() = runTest {
        stand = { aufServer(it, 300.0, veraltet = 0.7) }
        val vm = vm("a")
        zuschauen(vm.state)
        vm.refresh()
        runCurrent()
        assertEquals(30, vm.state.value.progress?.percent)
    }

    @Test
    fun `geladenes Buch braucht den Server nicht`() = runTest {
        downloads.value = mapOf("a" to download("a"))
        laden = { throw IOException("offline") }
        val vm = vm("a")
        zuschauen(vm.state)
        vm.refresh()
        runCurrent()
        assertEquals("Lokal a", vm.state.value.title)
        assertTrue(vm.state.value.playable)
        assertNull(vm.state.value.problem)
        vm.deleteDownload()
        runCurrent()
        assertEquals(listOf("a"), geloescht)
    }

    @Test
    fun `ohne Netz steht der Titel aus der Liste da`() = runTest {
        laden = { throw IOException("offline") }
        val vm = vm("a", ausListe = "Aus der Liste")
        assertEquals("Aus der Liste", vm.state.value.title)
        zuschauen(vm.state)
        vm.refresh()
        runCurrent()
        assertEquals("Aus der Liste", vm.state.value.title)
        assertTrue(vm.state.value.problem is LoadProblem.Offline)
    }

    @Test
    fun `unbekanntes Buch wird mit neuem Netz nachgeladen`() = runTest {
        laden = { throw IOException("offline") }
        val vm = vm("a")
        zuschauen(vm.state)
        backgroundScope.launch { vm.keepFresh() }
        runCurrent()
        assertTrue(vm.state.value.problem is LoadProblem.Offline)
        assertFalse(vm.state.value.playable)
        laden = { buch(it) }
        netz.value = "neu"
        runCurrent()
        assertEquals("Titel a", vm.state.value.title)
    }
}
