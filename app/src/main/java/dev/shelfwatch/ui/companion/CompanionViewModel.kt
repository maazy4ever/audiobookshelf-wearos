package dev.shelfwatch.ui.companion

import androidx.lifecycle.ViewModel
import dev.shelfwatch.Graph
import dev.shelfwatch.companion.CompanionService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class CompanionViewModel(
    val info: StateFlow<CompanionService.Info>,
    currentPin: String,
    private val createPin: () -> String,
    private val start: () -> Unit,
    private val stop: () -> Unit,
) : ViewModel() {
    private val _pin = MutableStateFlow(currentPin)
    val pin = _pin.asStateFlow()

    fun setActive(on: Boolean) = if (on) start() else stop()

    fun newPin() {
        _pin.value = createPin()
    }

    companion object {
        fun create() = CompanionViewModel(
            info = CompanionService.info,
            currentPin = Graph.prefs.companionPin,
            createPin = Graph.prefs::newCompanionPin,
            start = { CompanionService.start(Graph.app) },
            stop = CompanionService::stop,
        )
    }
}
