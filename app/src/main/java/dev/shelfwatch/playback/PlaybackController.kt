package dev.shelfwatch.playback

import android.content.Context
import androidx.annotation.StringRes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import dev.shelfwatch.R
import dev.shelfwatch.data.Prefs
import dev.shelfwatch.data.ProgressStore
import dev.shelfwatch.data.ProgressSyncer
import dev.shelfwatch.download.DownloadedItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Hält die CPU wach, bis das Ergebnis geschlossen wird, höchstens [acquire] `timeoutMs` lang. */
fun interface WakeLocks {
    fun acquire(timeoutMs: Long): AutoCloseable
}

/**
 * Steuert die Wiedergabe: Laden, Buchwechsel, Wiederholung bei Fehlern, Meldungen an den
 * [ProgressSyncer]. Kennt weder Dienst noch MediaSession. Alle Aufrufe im Haupt-Thread.
 *
 * Es gibt höchstens ein laufendes Buch ([active]) und höchstens ein ladendes ([loading]). Das
 * laufende bleibt bis zum erfolgreichen Laden des neuen erhalten, nur pausiert.
 *
 * Wiederaufnahme: Ist nichts geladen, startet [play] das zuletzt gehörte Buch. Das ersetzt den
 * Media3-Weg über `onPlaybackResumption(isForPlayback = true)`. Dort müsste ein MediaItem allein
 * das Buch beschreiben, die durchgehende Zeitleiste (ConcatenatingMediaSource2) entsteht aber erst
 * aus der aufgelösten Dateiliste. So gibt es für alle Startwege genau einen Ablauf.
 *
 * @param setBook setzt das Buch als Quelle des Players, Startposition in ms
 * @param hangover Scope, der den Dienst überlebt, für die letzte Meldung
 */
class PlaybackController(
    private val context: Context,
    private val player: Player,
    private val setBook: (PlayableItem, Long) -> Unit,
    private val source: BookSource,
    private val syncer: ProgressSyncer,
    private val progress: ProgressStore,
    private val prefs: Prefs,
    private val state: PlaybackState,
    private val isOnline: () -> Boolean,
    private val wakeLocks: WakeLocks,
    private val scope: CoroutineScope,
    private val hangover: CoroutineScope,
    private val elapsed: () -> Long,
) : BookPlayer.Actions {

    /** Laufendes Hörbuch inkl. gemessener Hörzeit; [log] nimmt die Fortschrittsmeldungen entgegen. */
    private inner class ActiveBook(var item: PlayableItem, val log: ProgressSyncer.OpenBook) {
        val id get() = item.itemId
        val isOwnFile = LocalAudio.isLocalId(item.itemId)
        val isDownload get() = item.isLocal && !isOwnFile
        private var listenedMs = 0L
        private var playingSince: Long? = null

        fun startClock() {
            if (playingSince == null) playingSince = elapsed()
        }

        fun stopClock() {
            playingSince?.let { listenedMs += elapsed() - it }
            playingSince = null
        }

        fun takeListenedSec(): Double {
            val running = playingSince != null
            stopClock()
            if (running) startClock()
            return (listenedMs / 1000.0).also { listenedMs = 0L }
        }
    }

    /** Buch, das geladen wird. [play] = soll danach spielen; Pause/Abspielen ändert das noch. */
    private class Loading(val itemId: String, var play: Boolean)

    private var active: ActiveBook? = null
    private var loading: Loading? = null

    private var loadJob: Job? = null
    private var neighbourJob: Job? = null
    private var resumeJob: Job? = null
    private var retryJob: Job? = null
    private var replaceJob: Job? = null
    private var syncJob: Job? = null
    private var transmitJob: Job? = null

    private var pausedAt = 0L
    private var lastSentAt = 0L
    private var retries = 0

    /** Vom ersten neuen Versuch, bis es wieder spielt oder endgültig scheitert */
    private var retrying = false
    private var lastErrorMs = -1L

    val sleepTimer = SleepTimer(player, scope, { active?.item }, state::setSleepTimer, elapsed)

    /** Beobachtet Löschungen und meldet sich beim Player an. */
    fun start(downloads: Flow<Map<String, DownloadedItem>>, ownFileRemovals: Flow<LocalAudio.Removal>) {
        player.addListener(playerListener)
        scope.launch {
            downloads.collect { items ->
                val a = active ?: return@collect
                if (a.isDownload && items[a.id]?.complete != true) replaceDeletedDownload(a)
            }
        }
        scope.launch {
            ownFileRemovals.collect { removal ->
                active?.takeIf { it.id == removal.itemId }?.let { giveUp(it, str(R.string.err_file_removed)) }
            }
        }
    }

    // --- Laden und wechseln ---------------------------------------------------

    fun playItem(itemId: String) = load(itemId, play = true)

    private fun load(itemId: String, play: Boolean) {
        loading?.takeIf { it.itemId == itemId }?.let {
            it.play = play
            return
        }
        cancelLoading()
        cancelResume()
        val current = active
        if (current?.id == itemId && player.playbackState != Player.STATE_IDLE) {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            if (play) play()
            return
        }
        cancelRetry()
        state.setError(null)
        val target = Loading(itemId, play)
        loading = target
        state.setLoading(itemId)
        // Das alte Buch bleibt geladen, bis das neue bereit ist. Der Listener meldet seinen Stand.
        player.pause()
        loadJob = scope.launch {
            wakeLocks.acquire(LOAD_WAKE_MS).use {
                try {
                    val item = source.resolve(itemId)
                    // Ohne Netz nicht warten: Heruntergeladenes startet sofort
                    val startSec = syncer.startPosition(itemId, item.duration, if (isOnline()) SERVER_WAIT_MS else 0L)
                    activate(item, startSec, target.play)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    state.setError(PlaybackError(itemId, e.message ?: str(R.string.err_loading)))
                } finally {
                    if (loading === target) {
                        loading = null
                        state.setLoading(null)
                    }
                }
            }
        }
    }

    private fun activate(item: PlayableItem, startSec: Double, play: Boolean) {
        val old = active
        old?.let { close(it) }
        replaceJob?.cancel()
        cancelRetry()
        retries = 0
        active = ActiveBook(item, syncer.open(item.itemId, item.duration, startSec))
        if (old != null && old.id != item.itemId) sleepTimer.onBookChanged()
        state.setNowPlaying(item)
        state.setError(null)
        pausedAt = elapsed()
        lastSentAt = elapsed()
        setBook(item, (startSec * 1000).toLong())
        player.prepare()
        // Nicht über play(): Die Position ist gerade erst abgeglichen
        player.playWhenReady = play
    }

    private fun cancelLoading() {
        loadJob?.cancel()
        neighbourJob?.cancel()
        if (loading != null) {
            loading = null
            state.setLoading(null)
        }
    }

    // --- Bedienung ------------------------------------------------------------

    /** Auch von Kopfhörern und Benachrichtigung; ohne Buch startet das zuletzt gehörte. */
    override fun play() {
        loading?.let {
            it.play = true
            return
        }
        val a = active
        if (a == null) {
            state.lastPlayed.value?.let { load(it.itemId, play = true) }
            return
        }
        if (resumeJob?.isActive == true) return
        sleepTimer.onPlayPressed()
        retries = 0
        val pausedLong = !player.playWhenReady && elapsed() - pausedAt > CHECK_AFTER_PAUSE_MS
        if (!pausedLong || a.isOwnFile || !isOnline()) {
            jumpToNewerPosition(a)
            startPlayer()
            return
        }
        state.setLoading(a.id)
        resumeJob = scope.launch {
            wakeLocks.acquire(2 * SERVER_WAIT_MS).use {
                askServer(a)
                jumpToNewerPosition(a)
                resumeJob = null
                state.setLoading(null)
                startPlayer()
            }
        }
    }

    /** Nach einem Fehler ist der Player im Leerlauf und muss neu vorbereitet werden. */
    private fun startPlayer() {
        if (player.playbackState == Player.STATE_IDLE) {
            cancelRetry()
            player.prepare()
        }
        player.play()
    }

    private suspend fun askServer(a: ActiveBook) {
        try {
            withTimeoutOrNull(SERVER_WAIT_MS) { syncer.fetchProgress(a.id) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // nicht erreichbar: Es zählt der zuletzt bekannte Stand
        }
    }

    /**
     * Während der Pause kann am Handy weitergehört worden sein. Gewann der Server nach der
     * Konfliktregel, geht es an seiner Position weiter; sonst würde die Uhr sie überschreiben.
     * Den Stand kann auch die Oberfläche schon übernommen haben, deshalb zählt er auch offline.
     * Ein anderswo beendetes Buch bleibt an seiner Stelle: Wer „Abspielen“ drückt, will es hören.
     */
    private fun jumpToNewerPosition(a: ActiveBook) {
        // Nur nach einer Pause ist der eigene Stand vollständig gespeichert
        if (a.isOwnFile || player.playWhenReady) return
        val p = progress.get(a.id) ?: return
        val atEnd = p.isFinished || a.item.duration > 0 && p.currentTime >= a.item.duration - 5
        if (!p.dirty && !atEnd && abs(p.currentTime - positionSec(a)) >= MIN_JUMP_SEC) {
            player.seekTo((p.currentTime * 1000).toLong())
        }
    }

    private fun cancelResume() {
        if (resumeJob == null) return
        resumeJob?.cancel()
        resumeJob = null
        state.setLoading(loading?.itemId)
    }

    override fun pause() {
        loading?.play = false
        cancelResume()
        player.pause()
    }

    override fun skipNext() = skip(1)

    override fun skipPrevious() = skip(-1)

    /** Hörbuch: vor-/zurückspringen. Eigene Datei: nächste Datei bzw. Anfang oder vorherige Datei. */
    private fun skip(direction: Int) {
        val id = loading?.itemId ?: active?.id ?: return
        if (LocalAudio.isLocalId(id)) {
            if (direction < 0 && loading == null && player.currentPosition > RESTART_FILE_AFTER_MS) player.seekTo(0)
            else startNeighbour(id, direction, loading?.play ?: player.playWhenReady)
        } else if (loading == null) {
            val step = if (direction > 0) prefs.skipForwardSec else -prefs.skipBackSec
            val end = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
            player.seekTo((player.currentPosition + step * 1000L).coerceIn(0L, end))
        }
    }

    private fun startNeighbour(fromId: String, direction: Int, play: Boolean) {
        neighbourJob?.cancel()
        neighbourJob = scope.launch {
            val next = source.neighbour(fromId, direction)
            neighbourJob = null // load() bricht sonst diese Coroutine ab
            if (next != null) load(next, play)
            else if (direction < 0 && loading == null) player.seekTo(0)
        }
    }

    fun setSleepTimer(mode: SleepMode) = sleepTimer.start(mode)

    fun cancelSleepTimer() = sleepTimer.cancel()

    /** Meldet den letzten Stand und entlädt das Buch. */
    fun stop() {
        cancelLoading()
        unload()
        state.setError(null)
    }

    /** Dienst wird beendet. Danach nicht mehr verwenden; den Player gibt der Aufrufer frei. */
    fun release() {
        stop()
        player.removeListener(playerListener)
        state.setPlaying(false)
    }

    /** Entlädt nur das laufende Buch; ein ladendes ist nicht betroffen. */
    private fun unload() {
        cancelResume()
        cancelRetry()
        replaceJob?.cancel()
        syncJob?.cancel()
        active?.let { close(it) }
        active = null
        sleepTimer.cancel()
        state.setNowPlaying(null)
        player.pause()
        player.stop()
        player.clearMediaItems()
    }

    // --- Gelöschte Dateien ----------------------------------------------------

    /** Der Download des laufenden Buchs wurde gelöscht: an derselben Stelle weiter als Stream. */
    private fun replaceDeletedDownload(a: ActiveBook) {
        if (replaceJob?.isActive == true) return
        if (player.playbackState == Player.STATE_ENDED) {
            unload() // zu Ende gehört und aufgeräumt
            return
        }
        cancelRetry()
        if (!isOnline()) {
            giveUp(a, str(R.string.err_download_deleted))
            return
        }
        // Solange spielt der Player aus Puffer und noch offener Datei weiter
        replaceJob = scope.launch {
            wakeLocks.acquire(LOAD_WAKE_MS).use {
                val stream = try {
                    source.stream(a.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    replaceJob = null // unload() bricht sonst diese Coroutine ab
                    giveUp(a, e.message ?: str(R.string.err_download_deleted))
                    return@launch
                }
                a.item = stream
                state.setNowPlaying(stream)
                setBook(stream, player.currentPosition)
                // Pausiert erst beim Weiterspielen puffern, siehe startPlayer()
                if (player.playWhenReady) player.prepare() else player.stop()
            }
        }
    }

    private fun giveUp(a: ActiveBook, message: String) {
        unload()
        if (loading == null) state.setError(PlaybackError(a.id, message))
    }

    // --- Player-Events --------------------------------------------------------

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            state.setPlaying(isPlaying)
            val a = active ?: return
            if (isPlaying) {
                a.startClock()
                retrying = false
                state.setError(null)
                startSyncLoop()
            } else {
                a.stopClock()
                syncJob?.cancel()
            }
            sleepTimer.onPlayingChanged(isPlaying)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) return
            pausedAt = elapsed()
            if (active == null) return
            report()
            if (retrying) {
                // Pausiert nicht weiter versuchen; Abspielen bereitet neu vor
                cancelRetry()
                state.setError(null)
            }
            // Beim Buchwechsel läuft der Sleep-Timer weiter
            if (loading == null) sleepTimer.onPaused()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState != Player.STATE_ENDED) return
            val a = active ?: return
            report()
            val timerDone = sleepTimer.onEnded()
            if (a.isOwnFile && !timerDone) startNeighbour(a.id, 1, play = true)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason != Player.DISCONTINUITY_REASON_SEEK || active == null) return
            report(send = !player.playWhenReady)
            sleepTimer.onSeek()
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            prefs.speed = playbackParameters.speed
            sleepTimer.onSpeedChanged()
        }

        override fun onPlayerError(error: PlaybackException) = handleError(error)
    }

    // --- Fehler und Wiederholung ----------------------------------------------

    /** Position sichern; vorübergehende Fehler mit wachsendem Abstand erneut versuchen. */
    private fun handleError(error: PlaybackException) {
        val a = active ?: return
        report(send = false)
        if (replaceJob?.isActive == true) return // Ersatz für den gelöschten Download lädt schon
        if (a.isDownload && PlaybackErrors.isFileMissing(error)) {
            replaceDeletedDownload(a)
            return
        }
        val limit = PlaybackErrors.maxRetries(error)
        // Beim Puffern in der Pause genügt ein neuer Versuch beim Weiterspielen
        if (!player.playWhenReady && limit > 0) return

        val position = player.currentPosition
        // Seit dem letzten Fehler ging es voran: von vorn zählen
        if (abs(position - lastErrorMs) > PROGRESS_MS) retries = 0
        lastErrorMs = position
        if (retries >= limit) {
            cancelRetry()
            player.pause()
            if (loading == null) state.setError(PlaybackError(a.id, describe(error)))
            return
        }
        retries++
        retrying = true
        state.setError(PlaybackError(a.id, str(R.string.err_retrying, retries)))
        retryJob?.cancel()
        retryJob = scope.launch {
            wakeLocks.acquire(RETRY_WAKE_MS).use {
                delay((retries * 3_000L).coerceAtMost(30_000L))
                retryJob = null
                player.prepare() // behält Position und playWhenReady
            }
        }
    }

    private fun cancelRetry() {
        retryJob?.cancel()
        retryJob = null
        retrying = false
    }

    private fun describe(error: PlaybackException): String = when {
        PlaybackErrors.httpCode(error) == 403 -> str(R.string.err_no_permission)
        PlaybackErrors.httpCode(error).let { it == 404 || it == 410 } -> str(R.string.err_book_gone)
        PlaybackErrors.isFileMissing(error) -> str(R.string.err_file_access)
        PlaybackErrors.isUnplayable(error) -> str(R.string.err_unplayable)
        else -> str(R.string.err_playback_failed, error.errorCodeName)
    }

    // --- Synchronisation ------------------------------------------------------

    /**
     * Speichert alle 15 s. Streams senden dabei jedes Mal; bei Downloads genügt einmal pro
     * Minute, damit das Funkmodul schlafen kann.
     */
    private fun startSyncLoop() {
        syncJob?.cancel()
        syncJob = scope.launch {
            while (true) {
                delay(SAVE_INTERVAL_MS)
                val a = active ?: return@launch
                val interval = if (a.item.isLocal) DOWNLOAD_SEND_INTERVAL_MS else SAVE_INTERVAL_MS
                report(send = elapsed() - lastSentAt >= interval, keepAwake = false)
            }
        }
    }

    private fun positionSec(a: ActiveBook): Double =
        (player.currentPosition / 1000.0).coerceIn(0.0, a.item.duration.takeIf { it > 0 } ?: Double.MAX_VALUE)

    /**
     * Meldet den aktuellen Stand. Speichern, Übertragen und Nachholen übernimmt der ProgressSyncer.
     * Mit [keepAwake] schläft die Uhr erst ein, wenn die Meldung übertragen oder gescheitert ist.
     */
    private fun report(send: Boolean = true, keepAwake: Boolean = send) {
        val a = active ?: return
        val finished = player.playbackState == Player.STATE_ENDED
        val position = if (finished) a.item.duration else positionSec(a)
        a.log.report(position, a.takeListenedSec(), finished, send)
        if (send) lastSentAt = elapsed()
        if (keepAwake && !a.isOwnFile) stayAwakeUntilSent()
    }

    private fun close(a: ActiveBook) {
        val finished = player.playbackState == Player.STATE_ENDED
        a.log.close(if (finished) a.item.duration else positionSec(a), a.takeListenedSec(), finished)
        if (!a.isOwnFile) stayAwakeUntilSent()
    }

    private fun stayAwakeUntilSent() {
        val lock = wakeLocks.acquire(TRANSMIT_WAKE_MS)
        transmitJob?.cancel()
        transmitJob = hangover.launch {
            withTimeoutOrNull(TRANSMIT_WAKE_MS) { syncer.awaitReported() }
        }.also { job -> job.invokeOnCompletion { lock.close() } }
    }

    private fun str(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    private companion object {
        /** So lange darf der Server den Start bzw. das Weiterspielen höchstens aufhalten. */
        const val SERVER_WAIT_MS = 3_000L
        const val CHECK_AFTER_PAUSE_MS = 60_000L
        const val MIN_JUMP_SEC = 5.0

        const val SAVE_INTERVAL_MS = 15_000L
        const val DOWNLOAD_SEND_INTERVAL_MS = 60_000L

        /** Weiter als das seit dem letzten Fehler: Die Wiedergabe kommt voran */
        const val PROGRESS_MS = 5_000L
        const val RESTART_FILE_AFTER_MS = 3_000L

        const val LOAD_WAKE_MS = 90_000L
        const val RETRY_WAKE_MS = 90_000L
        const val TRANSMIT_WAKE_MS = 15_000L
    }
}
