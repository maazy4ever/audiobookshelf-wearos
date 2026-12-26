package dev.shelfwatch.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.shelfwatch.Graph
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.data.SyncStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SettingsState(
    val alwaysOn: Boolean,
    val pauseOnDisconnect: Boolean,
    val preferWifi: Boolean,
    val skipBackSec: Int,
    val skipForwardSec: Int,
    val batteryExempt: Boolean,
    val manualSync: ManualSync = ManualSync.Idle,
)

/** Ergebnis von „Jetzt synchronisieren“ */
sealed interface ManualSync {
    data object Idle : ManualSync
    data object Running : ManualSync
    data object Done : ManualSync
    data class Failed(val message: String) : ManualSync
}

class SettingsViewModel(
    private val prefs: Prefs,
    val sync: StateFlow<SyncStatus>,
    val pending: StateFlow<Int>,
    private val batteryExempt: () -> Boolean,
    /** Fragt den Server ab; wirft, wenn er nicht erreichbar ist. */
    private val contactServer: suspend () -> Unit,
    /** false = nicht alles übertragen */
    private val push: suspend () -> Boolean,
) : ViewModel() {
    val account: String = "${prefs.username.orEmpty()} @ ${prefs.serverUrl}"

    private val _state = MutableStateFlow(
        SettingsState(
            alwaysOn = prefs.alwaysOn,
            pauseOnDisconnect = prefs.pauseOnDisconnect,
            preferWifi = prefs.preferWifiDownloads,
            skipBackSec = prefs.skipBackSec,
            skipForwardSec = prefs.skipForwardSec,
            batteryExempt = batteryExempt(),
        )
    )
    val state = _state.asStateFlow()

    /** Beim Zurückkehren aus den Systemeinstellungen */
    fun onResume() = _state.update { it.copy(batteryExempt = batteryExempt()) }

    fun setAlwaysOn(on: Boolean) {
        prefs.alwaysOn = on
        _state.update { it.copy(alwaysOn = on) }
    }

    fun setPauseOnDisconnect(on: Boolean) {
        prefs.pauseOnDisconnect = on
        _state.update { it.copy(pauseOnDisconnect = on) }
    }

    fun setPreferWifi(on: Boolean) {
        prefs.preferWifiDownloads = on
        _state.update { it.copy(preferWifi = on) }
    }

    fun nextSkipBack() {
        prefs.skipBackSec = SKIP_BACK.after(prefs.skipBackSec)
        _state.update { it.copy(skipBackSec = prefs.skipBackSec) }
    }

    fun nextSkipForward() {
        prefs.skipForwardSec = SKIP_FORWARD.after(prefs.skipForwardSec)
        _state.update { it.copy(skipForwardSec = prefs.skipForwardSec) }
    }

    private fun List<Int>.after(value: Int) = this[(indexOf(value) + 1) % size]

    /** Fragt den Server auch dann ab, wenn nichts offen ist; sonst hieße „erledigt“ gar nichts. */
    fun syncNow() {
        if (_state.value.manualSync == ManualSync.Running) return
        _state.update { it.copy(manualSync = ManualSync.Running) }
        viewModelScope.launch {
            val result = try {
                contactServer()
                if (push()) ManualSync.Done else ManualSync.Failed(sync.value.lastError.orEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ManualSync.Failed(e.message ?: e.javaClass.simpleName)
            }
            _state.update { it.copy(manualSync = result) }
        }
    }

    companion object {
        private val SKIP_BACK = listOf(5, 10, 15, 30, 60)
        private val SKIP_FORWARD = listOf(10, 15, 30, 60, 120)

        fun create() = SettingsViewModel(
            prefs = Graph.prefs,
            sync = Graph.syncer.status,
            pending = Graph.progress.pending,
            batteryExempt = { isBatteryExempt(Graph.app) },
            contactServer = { Graph.syncer.fetchMe() },
            push = { Graph.syncer.pushPending() },
        )
    }
}
