package dev.shelfwatch.ui

import dev.shelfwatch.data.ApiException
import dev.shelfwatch.data.HomeSnapshot
import dev.shelfwatch.data.Library
import dev.shelfwatch.ui.common.LoadProblem
import dev.shelfwatch.ui.common.ProgressSource
import dev.shelfwatch.ui.home.HomeViewModel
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
class HomeViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private var konto: String? = "anna"
    private var cache: HomeSnapshot? = null
    private val gespeichert = mutableListOf<Pair<String, HomeSnapshot>>()
    private val netz = MutableStateFlow<Any?>("wlan")
    private var abrufe = 0
    private var antwort: suspend () -> HomeSnapshot = { HomeSnapshot() }

    private fun vm(progress: ProgressSource = fortschritt()) = HomeViewModel(
        account = { konto },
        resolve = { if (it == "name:anna") "anna" else it },
        loadCache = { if (it == "anna") cache else null },
        saveCache = { k, s -> gespeichert += k to s },
        fetch = { abrufe++; antwort() },
        countLocalFiles = { 3 },
        progress = progress,
        downloads = flowOf(mapOf("a" to download("a"))),
        network = netz,
        onLoaded = {},
    )

    private fun stand(vararg ids: String) = HomeSnapshot(
        libraries = listOf(Library("l", "Bücher")),
        inProgress = ids.map { buch(it) },
        progress = ids.map { aufServer(it, 250.0, veraltet = 0.9) },
    )

    @Test
    fun `zeigt sofort den gespeicherten Stand und danach den neuen`() = runTest {
        cache = stand("a")
        val neu = CompletableDeferred<HomeSnapshot>()
        antwort = { neu.await() }
        val vm = vm()
        zuschauen(vm.state)
        backgroundScope.launch { vm.keepFresh() }
        runCurrent()
        assertEquals(listOf("a"), vm.state.value.inProgress.map { it.id })
        assertEquals(25, vm.state.value.inProgress.single().progress?.percent)
        assertTrue(vm.state.value.inProgress.single().downloaded)
        assertTrue(vm.state.value.loading)

        neu.complete(stand("b", "a"))
        runCurrent()
        assertEquals(listOf("b", "a"), vm.state.value.inProgress.map { it.id })
        assertFalse(vm.state.value.loading)
        assertEquals(3, vm.state.value.localFiles)
        assertEquals("anna", gespeichert.single().first)
    }

    @Test
    fun `Serverfehler laesst den gespeicherten Inhalt stehen und ist kein Offline`() = runTest {
        cache = stand("a")
        antwort = { throw ApiException(500, "kaputt") }
        val vm = vm()
        zuschauen(vm.state)
        backgroundScope.launch { vm.keepFresh() }
        runCurrent()
        assertEquals(LoadProblem.Server("HTTP 500: kaputt"), vm.state.value.problem)
        assertEquals(1, vm.state.value.inProgress.size)
        assertTrue(gespeichert.isEmpty())

        antwort = { stand("a") }
        vm.refresh()
        runCurrent()
        assertNull(vm.state.value.problem)
    }

    @Test
    fun `laedt neu, wenn das Netz zurueckkehrt`() = runTest {
        netz.value = null
        antwort = { throw IOException("kein Netz") }
        val vm = vm()
        zuschauen(vm.state)
        backgroundScope.launch { vm.keepFresh() }
        runCurrent()
        assertTrue(vm.state.value.problem is LoadProblem.Offline)
        assertEquals(1, abrufe)

        antwort = { stand("a") }
        netz.value = "wlan"
        runCurrent()
        assertNull(vm.state.value.problem)
        assertEquals(1, vm.state.value.inProgress.size)
        assertEquals(2, abrufe)

        // Ohne Fehler löst ein Netzwechsel nichts aus
        netz.value = "bluetooth"
        runCurrent()
        assertEquals(2, abrufe)
    }

    @Test
    fun `kommt das Netz waehrend eines scheiternden Abrufs, folgt ein zweiter`() = runTest {
        netz.value = null
        val erster = CompletableDeferred<HomeSnapshot>()
        antwort = { erster.await() }
        val vm = vm()
        zuschauen(vm.state)
        backgroundScope.launch { vm.keepFresh() }
        runCurrent()
        netz.value = "wlan"
        runCurrent()
        antwort = { stand("a") }
        erster.completeExceptionally(IOException("zu früh"))
        runCurrent()
        assertNull(vm.state.value.problem)
        assertEquals(2, abrufe)
    }

    @Test
    fun `Antwort nach dem Abmelden wird verworfen`() = runTest {
        val spaet = CompletableDeferred<HomeSnapshot>()
        antwort = { spaet.await() }
        val vm = vm()
        zuschauen(vm.state)
        vm.refresh()
        runCurrent()
        konto = null
        spaet.complete(stand("a"))
        runCurrent()
        assertTrue(vm.state.value.empty)
        assertTrue(gespeichert.isEmpty())
    }

    @Test
    fun `nachgetragene Konto-ID ist kein Kontowechsel`() = runTest {
        konto = "name:anna"
        antwort = { konto = "anna"; stand("a") }
        val vm = vm()
        zuschauen(vm.state)
        vm.refresh()
        runCurrent()
        assertEquals(1, vm.state.value.inProgress.size)
        assertEquals("anna", gespeichert.single().first)
    }
}
