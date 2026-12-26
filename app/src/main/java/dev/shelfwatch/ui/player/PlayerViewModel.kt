package dev.shelfwatch.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.shelfwatch.Graph
import dev.shelfwatch.data.LocalProgress
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.playback.LocalAudio
import dev.shelfwatch.playback.PlaybackError
import dev.shelfwatch.playback.PlaybackState
import dev.shelfwatch.playback.PlayerConnection
import dev.shelfwatch.playback.PlayerControls
import dev.shelfwatch.playback.SleepMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlin.math.abs

/** Always-on-Modus. [minute] zählt die Aktualisierungen und verschiebt den Inhalt gegen das Einbrennen. */
data class AmbientInfo(val burnInProtection: Boolean, val lowBit: Boolean, val minute: Int, val time: Long)

/** Kurzfassung für die Startseite: geladenes oder zuletzt gehörtes Buch. */
data class CurrentBook(val title: String, val loaded: Boolean, val playing: Boolean)

/** Verbindung zur Wiedergabe für alle Seiten; lebt so lange wie die Activity. */
class PlayerViewModel(
    private val playback: PlaybackState,
    private val saved: StateFlow<Map<String, LocalProgress>>,
    private val prefs: Prefs,
    private val knownTitle: (String) -> String?,
    connect: (tickMs: Flow<Long>) -> PlayerControls,
) : ViewModel() {
    private val _ambient = MutableStateFlow<AmbientInfo?>(null)
    /** null = Display normal an */
    val ambient = _ambient.asStateFlow()

    // Im Always-on-Modus kein Takt: Dort liest [setAmbient] die Position einmal pro Minute
    private val player = connect(_ambient.map { if (it != null) Long.MAX_VALUE else TICK_MS })

    private val requested = MutableStateFlow<Pair<String, String?>?>(null)
    private val dismissed = MutableStateFlow<PlaybackError?>(null)

    private val _openPlayer = MutableStateFlow(false)
    /** Der Player soll geöffnet werden; danach [playerOpened] aufrufen. */
    val openPlayer = _openPlayer.asStateFlow()

    val error = playback.error

    private val loadedOrLast = combine(playback.nowPlaying, playback.lastPlayed, ::Pair)
    private val trouble = combine(playback.loading, playback.error, dismissed, ::Triple)

    /** null = noch nie etwas gehört */
    val state: StateFlow<PlayerUi?> = combine(loadedOrLast, trouble, player.state, requested) { (now, last), (loading, error, gone), p, _ ->
        playerUi(now, last, loading, error, gone, p, ::titleOf)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val current: StateFlow<CurrentBook?> = combine(loadedOrLast, player.state) { (now, last), p ->
        now?.let { CurrentBook(it.title, loaded = true, playing = p.playWhenReady) }
            ?: last?.let { CurrentBook(it.title, loaded = false, playing = false) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Position in Sekunden. Nur hier tickt es, und nur solange jemand zusieht. */
    val positionSec: Flow<Double> = combine(
        state.map { it?.itemId to it?.loaded }.distinctUntilChanged(),
        player.state.map { it.connected }.distinctUntilChanged(),
        player.position,
        saved,
    ) { (id, loaded), connected, position, stored ->
        if (loaded == true && connected) position / 1000.0 else storedPosition(id, stored)
    }.distinctUntilChanged()

    val speed: Flow<Float> = player.state.map { if (it.connected && it.mediaId != null) it.speed else prefs.speed }
        .distinctUntilChanged()

    /** Die Restzeit ändert sich jede Sekunde; im Always-on-Modus bleibt sie stehen. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val sleepTimer = _ambient.map { it != null }.distinctUntilChanged()
        .flatMapLatest { if (it) emptyFlow() else playback.sleepTimer }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), playback.sleepTimer.value)

    val skipBackSec: Int get() = prefs.skipBackSec
    val skipForwardSec: Int get() = prefs.skipForwardSec

    init {
        player.connect()
    }

    override fun onCleared() = player.release()

    private fun storedPosition(id: String?, stored: Map<String, LocalProgress>): Double =
        stored[id]?.takeIf { !it.isFinished }?.currentTime ?: 0.0

    private fun titleOf(id: String): String? = requested.value?.takeIf { it.first == id }?.second ?: knownTitle(id)

    /** Position für Sprünge; [positionSec] muss dafür gerade angezeigt werden. */
    private fun currentSec() = player.position.value / 1000.0

    // --- Startabsicht der Activity ---------------------------------------------

    /**
     * Nur für neue Absichten aufrufen, nicht nach einem Neuaufbau der Activity. Abgespielt wird
     * sofort und damit genau einmal.
     */
    fun onLaunch(openPlayer: Boolean, playLast: Boolean) {
        if (openPlayer || playLast) _openPlayer.value = true
        if (!playLast || playback.loading.value != null) return
        playback.lastPlayed.value?.let { play(it.itemId, it.title) }
    }

    fun playerOpened() {
        _openPlayer.value = false
    }

    // --- Always-on ---------------------------------------------------------------

    fun setAmbient(info: AmbientInfo?) {
        _ambient.value = info
        player.refreshPosition()
    }

    // --- Bedienung ---------------------------------------------------------------

    fun play(itemId: String, title: String?) {
        requested.value = itemId to title
        dismissed.value = null
        player.playItem(itemId)
    }

    /** Zeigt wieder das Buch aus [current], falls zuletzt ein anderes nicht geladen werden konnte. */
    fun showCurrent() {
        val shown = playback.nowPlaying.value?.itemId ?: playback.lastPlayed.value?.itemId ?: return
        dismissed.value = playback.error.value?.takeIf { it.itemId != shown }
    }

    fun togglePlay() {
        val shown = state.value ?: return
        val failedOther = shown.error != null && !shown.loaded
        if (failedOther) play(shown.itemId, shown.title) else player.togglePlay()
    }

    fun seekBack() = player.seekBy(-prefs.skipBackSec)
    fun seekForward() = player.seekBy(prefs.skipForwardSec)
    fun seekTo(sec: Double) = player.seekToSec(sec)

    fun previousChapter() {
        state.value?.chapters?.previousStart(currentSec())?.let(player::seekToSec)
    }

    fun nextChapter() {
        state.value?.chapters?.nextStart(currentSec())?.let(player::seekToSec)
    }

    fun nextSpeed() {
        val s = player.state.value
        val current = if (s.connected && s.mediaId != null) s.speed else prefs.speed
        val i = SPEEDS.indexOfFirst { abs(it - current) < 0.01f }
        player.setSpeed(SPEEDS[(i + 1) % SPEEDS.size])
    }

    fun setSleepTimer(mode: SleepMode?) = if (mode != null) player.setSleepTimer(mode) else player.cancelSleepTimer()

    fun stop() = player.stop()

    companion object {
        private const val TICK_MS = 500L
        private val SPEEDS = listOf(0.75f, 1f, 1.1f, 1.25f, 1.5f, 1.75f, 2f)

        fun create() = PlayerViewModel(
            playback = Graph.playback,
            saved = Graph.progress.entries,
            prefs = Graph.prefs,
            knownTitle = ::knownTitle,
            connect = { tick -> PlayerConnection(Graph.app, Graph.playback, tick) },
        )

        private fun knownTitle(id: String): String? =
            if (LocalAudio.isLocalId(id)) id.removePrefix(LocalAudio.PREFIX).substringBeforeLast('.')
            else Graph.downloads.items.value[id]?.title
    }
}
