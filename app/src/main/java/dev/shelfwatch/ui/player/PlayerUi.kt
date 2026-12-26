package dev.shelfwatch.ui.player

import dev.shelfwatch.playback.Chapter
import dev.shelfwatch.playback.LastPlayed
import dev.shelfwatch.playback.PlayableItem
import dev.shelfwatch.playback.PlaybackError
import dev.shelfwatch.playback.PlayerConnection

/** Was der Player zeigt. Genau ein Buch, siehe [playerUi]. */
data class PlayerUi(
    val itemId: String,
    /** null = unbekannt */
    val title: String?,
    val author: String,
    val durationSec: Double,
    val chapters: List<Chapter>,
    /** Dieses Buch liegt im Player; sonst wird es gerade geladen, scheiterte oder lief zuletzt. */
    val loaded: Boolean,
    val playing: Boolean,
    val busy: Boolean,
    val error: String?,
)

/**
 * Wählt das Buch, um das es gerade geht. Beim Wechsel bleibt das alte geladen, bis das neue bereit
 * ist; angezeigt wird trotzdem schon das neue, und ein Fehler nur bei dem Buch, das er betrifft.
 *
 * @param dismissed Fehler, den der Nutzer schon verlassen hat
 */
fun playerUi(
    now: PlayableItem?,
    last: LastPlayed?,
    loading: String?,
    error: PlaybackError?,
    dismissed: PlaybackError?,
    player: PlayerConnection.State,
    titleOf: (String) -> String?,
): PlayerUi? {
    val shownError = error?.takeIf { it !== dismissed }
    val id = loading ?: shownError?.itemId ?: now?.itemId ?: last?.itemId ?: return null
    val message = shownError?.takeIf { it.itemId == id }?.message
    if (id == now?.itemId) {
        return PlayerUi(
            itemId = id,
            title = now.title,
            author = now.author,
            durationSec = now.duration.takeIf { it > 0 } ?: (player.durationMs / 1000.0),
            chapters = now.chapters,
            loaded = true,
            playing = player.playWhenReady,
            busy = loading != null || player.buffering && player.playWhenReady,
            error = message,
        )
    }
    val known = last?.takeIf { it.itemId == id }
    return PlayerUi(
        itemId = id,
        title = known?.title ?: titleOf(id),
        author = known?.author.orEmpty(),
        durationSec = known?.duration ?: 0.0,
        chapters = emptyList(),
        loaded = false,
        playing = false,
        busy = loading != null,
        error = message,
    )
}

/** Index des Kapitels an der Position [sec], -1 ohne Kapitel. */
fun List<Chapter>.indexAt(sec: Double): Int = indexOfLast { sec >= it.start - 0.5 }

/** Verbleibende Sekunden des Kapitels [index]; [end] ist das Ende des Buchs. */
fun List<Chapter>.remaining(index: Int, sec: Double, end: Double): Double {
    val until = getOrNull(index + 1)?.start ?: get(index).end.takeIf { it > 0 } ?: end
    return (until - sec).coerceAtLeast(0.0)
}

/** Ziel von „Kapitel zurück“: erst der Anfang des laufenden, kurz danach das vorige. */
fun List<Chapter>.previousStart(sec: Double): Double? {
    val current = indexAt(sec)
    if (current < 0) return null
    return if (sec - this[current].start > 5 || current == 0) this[current].start else this[current - 1].start
}

fun List<Chapter>.nextStart(sec: Double): Double? = firstOrNull { it.start > sec + 0.5 }?.start
