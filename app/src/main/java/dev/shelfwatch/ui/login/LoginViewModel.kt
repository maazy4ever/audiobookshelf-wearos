package dev.shelfwatch.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.shelfwatch.Graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LoginState(val busy: Boolean = false, val error: String? = null)

class LoginViewModel(
    private val savedLogin: () -> Pair<String, String>,
    private val signIn: suspend (server: String, user: String, password: String) -> Unit,
) : ViewModel() {
    private val _state = MutableStateFlow(LoginState())
    val state = _state.asStateFlow()

    /** Zuletzt benutzter Server und Benutzer; nach dem Abmelden andere als beim App-Start. */
    fun suggestion(): Pair<String, String> = savedLogin()

    fun login(server: String, user: String, password: String) {
        if (_state.value.busy) return
        _state.value = LoginState(busy = true)
        viewModelScope.launch {
            try {
                signIn(server, user, password)
                _state.value = LoginState()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = LoginState(error = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    companion object {
        fun create() = LoginViewModel({ Graph.prefs.serverUrl to Graph.prefs.username.orEmpty() }, Graph.auth::login)
    }
}
