package dev.shelfwatch.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.data.SyncStatus
import dev.shelfwatch.download.DlState
import dev.shelfwatch.download.IncompleteDownload
import dev.shelfwatch.ui.downloads.DownloadsViewModel
import dev.shelfwatch.ui.downloads.Storage
import dev.shelfwatch.ui.downloads.resumable
import dev.shelfwatch.ui.settings.ManualSync
import dev.shelfwatch.ui.settings.SettingsViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** Einstellungen und Downloads-Seite */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val prefs = Prefs(ApplicationProvider.getApplicationContext<Context>())

    @Test
    fun `Jetzt synchronisieren meldet Erfolg nur nach echtem Kontakt`() = runTest {
        var erreichbar = false
        val vm = SettingsViewModel(
            prefs, MutableStateFlow(SyncStatus()), MutableStateFlow(0), { false },
            contactServer = { if (!erreichbar) throw IOException("weg") }, push = { true },
        )
        vm.syncNow()
        runCurrent()
        assertEquals(ManualSync.Failed("weg"), vm.state.value.manualSync)
        erreichbar = true
        vm.syncNow()
        runCurrent()
        assertEquals(ManualSync.Done, vm.state.value.manualSync)
    }

    @Test
    fun `Akku-Ausnahme wird beim Zurueckkehren neu gelesen`() {
        var ausgenommen = false
        val vm = SettingsViewModel(prefs, MutableStateFlow(SyncStatus()), MutableStateFlow(0), { ausgenommen }, {}, { true })
        assertFalse(vm.state.value.batteryExempt)
        ausgenommen = true
        vm.onResume()
        assertTrue(vm.state.value.batteryExempt)
    }

    @Test
    fun `unvollstaendige Downloads mit Anteil und ohne Titel`() = runTest {
        val offen = MutableStateFlow(
            listOf(
                IncompleteDownload("a", "", "", 0, 0, DlState(DlState.Status.RUNNING, 0.5f)),
                IncompleteDownload("b", "Buch", "", 30, 120, null),
            )
        )
        val aktionen = mutableListOf<String>()
        val vm = DownloadsViewModel(
            offen, MutableStateFlow(mapOf("c" to download("c"))), fortschritt("c" to lokal(100.0)),
            { Storage(1, 2) }, { aktionen += "start $it" }, { aktionen += "weg $it" }, main.dispatcher,
        )
        zuschauen(vm.state)
        runCurrent()
        val (a, b) = vm.state.value.incomplete
        assertNull(a.title)
        assertEquals(50, a.percent)
        assertFalse(a.state.resumable)
        assertEquals(25, b.percent)
        assertTrue(b.state.resumable)
        assertEquals(10, vm.state.value.done.single().progress?.percent)
        vm.resume("b")
        vm.delete("a")
        runCurrent()
        assertEquals(listOf("start b", "weg a"), aktionen)
    }
}
