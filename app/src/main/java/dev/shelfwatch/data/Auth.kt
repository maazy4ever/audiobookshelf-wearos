package dev.shelfwatch.data

import android.content.Context
import dev.shelfwatch.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class LoginException(message: String) : Exception(message)

/** Login/Logout – gemeinsam genutzt von der Uhr-UI und der PC-Companion-Schnittstelle. */
class Auth(
    private val context: Context,
    private val api: AbsApi,
    private val prefs: Prefs,
    private val syncer: ProgressSyncer,
    /** Beendet die Wiedergabe; danach muss ihr letzter Stand beim [syncer] gemeldet sein. */
    private val stopPlayback: suspend () -> Unit,
) {
    private val _loggedIn = MutableStateFlow(prefs.isLoggedIn)
    val loggedIn = _loggedIn.asStateFlow()

    private val _authExpired = MutableStateFlow(false)
    val authExpired = _authExpired.asStateFlow()

    /** An- und Abmelden laufen nacheinander, auch wenn die Oberfläche schon weiter ist. */
    private val mutex = Mutex()

    /** Vom HTTP-Client gemeldet: Tokens abgelaufen und nicht erneuerbar. */
    fun onExpired() {
        _authExpired.value = true
    }

    /**
     * Wirft [LoginException] mit verständlicher Meldung. Offene Stände bleiben an ihr Konto
     * gebunden: Dasselbe Konto findet sie wieder vor, ein anderes sieht sie nicht.
     */
    suspend fun login(serverInput: String, username: String, password: String) = mutex.withLock {
        if (serverInput.isBlank() || username.isBlank()) throw LoginException(str(R.string.err_server_user_required))
        val server: String
        val user = try {
            server = resolveServer(serverInput.trim())
            api.login(server, username.trim(), password)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            throw LoginException(if (e.code == 401) str(R.string.err_bad_credentials) else e.message ?: str(R.string.err_login_failed))
        } catch (e: Exception) {
            throw LoginException(str(R.string.err_server_unreachable, e.message.orEmpty()))
        }
        val token = user.accessToken ?: user.token ?: throw LoginException(str(R.string.err_no_token))
        val name = user.username.ifBlank { username.trim() }
        withContext(NonCancellable) {
            // Vom PC aus geht das ohne Abmelden. Ein noch geladenes Buch bliebe am alten Konto hängen
            // und würde nicht mehr übertragen
            if (prefs.isLoggedIn && (server != prefs.serverUrl || !prefs.isSameAccount(name, user.id))) finishPlayback()
            syncer.changeAccount { prefs.saveLogin(server, token, user.refreshToken, name, user.id) }
        }
        _authExpired.value = false
        _loggedIn.value = true
        syncer.schedule()
    }

    /**
     * Stoppt die Wiedergabe, überträgt offene Stände (höchstens 5 s) und meldet das Gerät ab.
     * Was nicht mehr übertragen werden konnte, bleibt offen und an das Konto gebunden.
     */
    suspend fun logout() = withContext(NonCancellable) {
        _loggedIn.value = false
        mutex.withLock {
            finishPlayback()
            prefs.refreshToken?.takeIf { it.isNotEmpty() }?.let { token ->
                withTimeoutOrNull(LOGOUT_TIMEOUT_MS) { runCatching { api.logout(token) } }
            }
            syncer.changeAccount { prefs.clearTokens() }
            _authExpired.value = false
            _loggedIn.value = false
        }
    }

    /** Stoppt die Wiedergabe und überträgt offene Stände des bisherigen Kontos, höchstens 5 s lang. */
    private suspend fun finishPlayback() {
        runCatching { stopPlayback() }
        runCatching { syncer.flush(SYNC_TIMEOUT_MS) }
    }

    /** Ohne Schema wird zuerst https, dann http probiert. */
    private suspend fun resolveServer(input: String): String {
        val s = input.trimEnd('/')
        if (s.startsWith("http://") || s.startsWith("https://")) return s
        val candidates = listOf("https://$s", "http://$s")
        return candidates.firstOrNull { api.ping(it) } ?: candidates.first()
    }

    private fun str(id: Int, vararg args: Any): String = context.getString(id, *args)

    private companion object {
        const val SYNC_TIMEOUT_MS = 5_000L
        const val LOGOUT_TIMEOUT_MS = 3_000L
    }
}
