package dev.shelfwatch.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** [minutes] = null: bis zum Ende des laufenden Kapitels. */
enum class SleepMode(val minutes: Int?) {
    MIN_15(15), MIN_30(30), MIN_45(45), MIN_60(60), END_OF_CHAPTER(null)
}

/** [remainingMs] ist die verbleibende Hörzeit, auf ganze Sekunden aufgerundet. */
data class SleepTimerState(val mode: SleepMode, val remainingMs: Long)

/**
 * Pausiert die Wiedergabe nach Ablauf der Zeit bzw. am Kapitelende und blendet vorher aus.
 *
 * Es zählt nur Zeit, in der gespielt wird. Geregelt wird die Lautstärke des Players, nicht die
 * des Systems. Hört nicht selbst auf den Player, sondern wird vom [PlaybackController]
 * benachrichtigt, der Pausen des Nutzers von denen beim Buchwechsel unterscheiden kann.
 */
class SleepTimer(
    private val player: Player,
    private val scope: CoroutineScope,
    private val currentItem: () -> PlayableItem?,
    private val publish: (SleepTimerState?) -> Unit,
    private val elapsed: () -> Long,
) {
    private var mode: SleepMode? = null
    private var leftMs = 0L
    private var targetMs = 0L

    /** Bis hierhin ist die Spielzeit schon abgezogen; null, solange nicht gespielt wird */
    private var countedUntil: Long? = null
    private var fading = false
    private var job: Job? = null

    fun start(newMode: SleepMode) {
        if (newMode == SleepMode.END_OF_CHAPTER && currentItem() == null) return
        cancel()
        mode = newMode
        leftMs = (newMode.minutes ?: 0) * 60_000L
        countedUntil = if (player.isPlaying) elapsed() else null
        aim()
        restart()
    }

    fun cancel() {
        job?.cancel()
        job = null
        mode = null
        resetVolume()
        publish(null)
    }

    // --- Meldungen des Controllers --------------------------------------------

    fun onPlayingChanged(playing: Boolean) {
        if (mode == null) return
        count()
        countedUntil = if (playing) elapsed() else null
        restart()
    }

    /** Pause durch den Nutzer oder das System. Beim Ausblenden ist der Zweck damit erreicht. */
    fun onPaused() {
        if (fading) cancel()
    }

    /** Wer beim Ausblenden auf „Abspielen“ drückt, ist noch wach. */
    fun onPlayPressed() {
        if (fading) cancel()
    }

    fun onSeek() {
        aim()
        restart()
    }

    fun onSpeedChanged() = restart()

    /** Anderes Buch: Die Zeit läuft weiter, das gemerkte Kapitel gibt es nicht mehr. */
    fun onBookChanged() {
        if (mode == SleepMode.END_OF_CHAPTER) cancel()
    }

    /** Ende des Buchs bzw. der Datei. true, wenn der Timer hier endet und nichts folgen soll. */
    fun onEnded(): Boolean {
        if (mode != SleepMode.END_OF_CHAPTER) return false
        finish()
        return true
    }

    // --- Ablauf ---------------------------------------------------------------

    /** Merkt sich das Ende des Kapitels an der aktuellen Position. */
    private fun aim() {
        val item = currentItem() ?: return
        val position = player.currentPosition
        val end = (item.sectionEnd(position / 1000.0) * 1000).toLong()
        // Unbekannte Dauer: Dann beendet onEnded den Timer
        targetMs = if (end > position) end else player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
    }

    private fun count() {
        val since = countedUntil ?: return
        val now = elapsed()
        leftMs -= now - since
        countedUntil = now
    }

    private fun remaining(): Long = if (mode == SleepMode.END_OF_CHAPTER) {
        ((targetMs - player.currentPosition) / player.playbackParameters.speed.coerceAtLeast(0.1f).toDouble()).toLong()
    } else {
        count()
        leftMs
    }

    private fun restart() {
        job?.cancel()
        job = null
        val m = mode ?: return
        show(m, remaining())
        if (!player.isPlaying) return
        job = scope.launch {
            while (true) {
                val left = remaining()
                if (left <= 0) {
                    finish()
                    return@launch
                }
                show(m, left)
                if (left < FADE_MS) {
                    fading = true
                    player.volume = left / FADE_MS.toFloat()
                    delay(left.coerceAtMost(FADE_STEP_MS))
                } else {
                    resetVolume() // z. B. nach einem Sprung aus dem Ausblenden heraus
                    delay((left - FADE_MS).coerceIn(FADE_STEP_MS, TICK_MS))
                }
            }
        }
    }

    private fun show(mode: SleepMode, left: Long) =
        publish(SleepTimerState(mode, (left.coerceAtLeast(0) + 999) / 1000 * 1000))

    private fun finish() {
        mode = null
        publish(null)
        player.pause()
        resetVolume()
    }

    private fun resetVolume() {
        if (!fading) return
        fading = false
        player.volume = 1f
    }

    private companion object {
        const val FADE_MS = 10_000L
        const val FADE_STEP_MS = 200L
        const val TICK_MS = 1_000L
    }
}
