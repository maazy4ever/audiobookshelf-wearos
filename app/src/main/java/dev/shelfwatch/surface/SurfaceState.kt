package dev.shelfwatch.surface

import dev.shelfwatch.data.LocalProgress
import dev.shelfwatch.playback.LastPlayed
import dev.shelfwatch.ui.common.toBookProgress

/** Was Kachel und Komplikation vom zuletzt gehörten Buch zeigen. */
data class SurfaceState(
    val itemId: String,
    val title: String,
    val percent: Int,
    /** null = Dauer unbekannt */
    val remainingSec: Double?,
    val finished: Boolean,
    val playing: Boolean,
)

/** null = noch nichts gehört. Prozent wie in den Listen der App, beendet zählt als 100 %. */
fun surfaceState(last: LastPlayed?, progress: LocalProgress?, playing: Boolean): SurfaceState? {
    if (last == null) return null
    val book = progress?.toBookProgress()
    val finished = book?.finished == true
    val duration = progress?.duration?.takeIf { it > 0 } ?: last.duration
    return SurfaceState(
        itemId = last.itemId,
        title = last.title,
        percent = if (finished) 100 else book?.percent ?: 0,
        remainingSec = when {
            finished -> 0.0
            duration > 0 -> (duration - (progress?.currentTime ?: 0.0)).coerceIn(0.0, duration)
            else -> null
        },
        finished = finished,
        playing = playing,
    )
}
