package dev.shelfwatch.ui

import androidx.lifecycle.ViewModel
import dev.shelfwatch.Graph
import dev.shelfwatch.ui.common.ProgressSource
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Was alle Seiten teilen: Anmeldung und Hörfortschritt. Lebt so lange wie die Activity. */
class SessionViewModel(
    val loggedIn: StateFlow<Boolean>,
    val authExpired: StateFlow<Boolean>,
    val progress: ProgressSource,
    private val signOut: () -> Unit,
) : ViewModel() {

    fun logout() = signOut()

    companion object {
        fun create() = SessionViewModel(
            loggedIn = Graph.loggedIn,
            authExpired = Graph.authExpired,
            progress = ProgressSource(Graph.progress.entries) { Graph.progress.account },
            // Stoppt auch die Wiedergabe; muss die Oberfläche überleben
            signOut = {
                Graph.appScope.launch {
                    Graph.auth.logout()
                    Graph.homeCache.clear()
                }
            },
        )
    }
}
