package dev.shelfwatch.ui

import dev.shelfwatch.data.LibraryItem
import dev.shelfwatch.data.LibraryItemsResponse
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.library.LibraryViewModel
import dev.shelfwatch.ui.library.LibraryViewModel.Companion.PAGE_SIZE
import dev.shelfwatch.ui.library.SearchViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val seiten = mutableListOf<Int>()
    private val netz = MutableStateFlow<Any?>("wlan")
    private var laden: suspend (Int) -> LibraryItemsResponse = { seite(it, gesamt = 70) }

    private fun seite(nr: Int, gesamt: Int) = LibraryItemsResponse(
        (nr * PAGE_SIZE until minOf((nr + 1) * PAGE_SIZE, gesamt)).map { buch("b$it") }, gesamt,
    )

    private fun vm() = LibraryViewModel({ nr, _ -> seiten += nr; laden(nr) }, fortschritt(), flowOf(emptyMap()), netz)

    @Test
    fun `laedt jede Seite genau einmal bis zum Ende`() = runTest {
        val vm = vm()
        zuschauen(vm.state)
        repeat(3) { vm.loadMore() } // mehrfach ausgelöst, während die erste Seite lädt
        runCurrent()
        assertEquals(listOf(0), seiten)
        repeat(5) {
            vm.loadMore()
            runCurrent()
        }
        assertEquals(listOf(0, 1, 2), seiten)
        assertEquals(70, vm.state.value.books.size)
        assertTrue(vm.state.value.complete)
    }

    @Test
    fun `zwischen zwei Seiten verschobene Buecher erscheinen nur einmal`() = runTest {
        laden = { nr -> if (nr == 0) seite(0, 35) else LibraryItemsResponse(listOf(buch("b29"), buch("b30")), 35) }
        val vm = vm()
        zuschauen(vm.state)
        repeat(2) {
            vm.loadMore()
            runCurrent()
        }
        assertEquals(31, vm.state.value.books.size)
        assertEquals(31, vm.state.value.books.distinctBy { it.id }.size)
        assertTrue(vm.state.value.complete)
    }

    @Test
    fun `nach einem Fehler geht es nur per Wiederholen an derselben Stelle weiter`() = runTest {
        val vm = vm()
        zuschauen(vm.state)
        vm.loadMore()
        runCurrent()
        laden = { throw IOException("weg") }
        vm.loadMore()
        runCurrent()
        assertTrue(vm.state.value.problem is LoadProblem.Offline)
        assertEquals(30, vm.state.value.books.size)
        vm.loadMore()
        runCurrent()
        assertEquals(listOf(0, 1), seiten)

        laden = { seite(it, 70) }
        vm.retry()
        runCurrent()
        assertNull(vm.state.value.problem)
        assertEquals(listOf(0, 1, 1), seiten)
        assertEquals(60, vm.state.value.books.size)
    }

    @Test
    fun `neues Netz wiederholt einen gescheiterten Abruf`() = runTest {
        laden = { throw IOException("weg") }
        val vm = vm()
        zuschauen(vm.state)
        backgroundScope.launch { vm.retryOnNetwork() }
        vm.loadMore()
        runCurrent()
        laden = { seite(it, 10) }
        netz.value = "neu"
        runCurrent()
        assertEquals(10, vm.state.value.books.size)
    }

    // --- Suche -------------------------------------------------------------------

    private val anfragen = mutableListOf<String>()
    private fun suche(find: suspend (String) -> List<LibraryItem>) =
        SearchViewModel({ anfragen += it; find(it) }, fortschritt(), flowOf(emptyMap()))

    private fun TestScope.entprellt() {
        advanceTimeBy(SearchViewModel.DEBOUNCE_MS + 1)
        runCurrent()
    }

    @Test
    fun `Suche verwirft eine veraltete Antwort`() = runTest {
        val alt = CompletableDeferred<List<LibraryItem>>()
        // Lässt sich nicht abbrechen, wie eine Antwort, die gerade noch eintrifft
        val vm = suche { if (it == "alt") withContext(NonCancellable) { alt.await() } else listOf(buch("neu")) }
        zuschauen(vm.state)
        vm.search("alt")
        entprellt()
        vm.search("neu")
        entprellt()
        alt.complete(listOf(buch("alt")))
        runCurrent()
        assertEquals("neu", vm.state.value.query)
        assertEquals(listOf("neu"), vm.state.value.hits?.map { it.id })
        assertFalse(vm.state.value.searching)
    }

    @Test
    fun `schnelle Eingaben loesen nur eine Anfrage aus`() = runTest {
        val vm = suche { emptyList() }
        zuschauen(vm.state)
        vm.search("h")
        advanceTimeBy(100)
        vm.search(" harry ")
        entprellt()
        assertEquals(listOf("harry"), anfragen)
        assertEquals(0, vm.state.value.hits?.size)
        vm.search("  ")
        entprellt()
        assertEquals(1, anfragen.size)
        assertNull(vm.state.value.hits)
    }

    @Test
    fun `gescheiterte Suche laesst sich wiederholen`() = runTest {
        var geht = false
        val vm = suche { if (geht) listOf(buch("a")) else throw IOException("weg") }
        zuschauen(vm.state)
        vm.search("a")
        entprellt()
        assertTrue(vm.state.value.problem is LoadProblem.Offline)
        geht = true
        vm.retry()
        entprellt()
        assertEquals(1, vm.state.value.hits?.size)
    }
}
