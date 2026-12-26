package dev.shelfwatch.playback

import android.content.SharedPreferences
import dev.shelfwatch.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** Zuletzt gehörtes Buch bzw. eigene Datei. Überlebt Neustarts, siehe [Prefs.lastPlayed]. */
@Serializable
data class LastPlayed(
    val itemId: String,
    val title: String,
    val author: String = "",
    val duration: Double = 0.0,
    val coverUri: String? = null,
)

/** Fehler beim Laden oder Abspielen des Buchs [itemId]. */
data class PlaybackError(val itemId: String, val message: String)

/**
 * Zustand der Wiedergabe für Oberfläche, Kachel, Komplikation und Companion.
 * Geschrieben wird er nur vom Wiedergabedienst (Haupt-Thread).
 */
class PlaybackState(private val prefs: Prefs) {
    private val _nowPlaying = MutableStateFlow<PlayableItem?>(null)
    /** Geladenes Buch, auch pausiert. Bleibt beim Wechsel das alte, bis das neue geladen ist. */
    val nowPlaying = _nowPlaying.asStateFlow()

    private val _error = MutableStateFlow<PlaybackError?>(null)
    val error = _error.asStateFlow()

    private val _loading = MutableStateFlow<String?>(null)
    /** itemId des Buchs, das gerade geladen oder vor dem Weiterspielen abgeglichen wird, sonst null. */
    val loading = _loading.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying = _isPlaying.asStateFlow()

    private val _sleepTimer = MutableStateFlow<SleepTimerState?>(null)
    /** null = kein Sleep-Timer aktiv */
    val sleepTimer = _sleepTimer.asStateFlow()

    private val _lastPlayed = MutableStateFlow(prefs.lastPlayed)
    /** Zuletzt gehört; auch ohne laufenden Dienst gefüllt. */
    val lastPlayed = _lastPlayed.asStateFlow()

    // Beim An- und Abmelden entfernt Prefs den Eintrag selbst. Feld nötig: Prefs hält nur schwache Referenzen.
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.K_LAST_PLAYED) _lastPlayed.value = prefs.lastPlayed
    }

    init {
        prefs.register(prefListener)
    }

    internal fun setNowPlaying(item: PlayableItem?) {
        _nowPlaying.value = item
        if (item == null) return
        val last = LastPlayed(item.itemId, item.title, item.author, item.duration, item.coverUri)
        prefs.lastPlayed = last
        _lastPlayed.value = last
    }

    internal fun setError(error: PlaybackError?) {
        _error.value = error
    }

    internal fun setLoading(itemId: String?) {
        _loading.value = itemId
    }

    internal fun setPlaying(playing: Boolean) {
        _isPlaying.value = playing
    }

    internal fun setSleepTimer(timer: SleepTimerState?) {
        _sleepTimer.value = timer
    }

    /** Eine gelöschte eigene Datei nicht weiter zum Fortsetzen anbieten. */
    fun forget(itemId: String) {
        if (prefs.lastPlayed?.itemId != itemId) return
        prefs.lastPlayed = null
        _lastPlayed.value = null
    }
}
