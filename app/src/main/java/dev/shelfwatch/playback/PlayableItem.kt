package dev.shelfwatch.playback

data class PlayTrack(val uri: String, val duration: Double)

data class Chapter(val start: Double, val end: Double, val title: String)

/** Ein abspielbares Hörbuch – entweder gestreamt oder aus lokalen Dateien. */
data class PlayableItem(
    val itemId: String,
    val title: String,
    val author: String,
    val duration: Double,
    val tracks: List<PlayTrack>,
    val chapters: List<Chapter>,
    val coverUri: String?,
    val isLocal: Boolean,
) {
    fun chapterAt(sec: Double): Chapter? =
        chapters.lastOrNull { sec >= it.start - 0.5 }

    /**
     * Ende des Kapitels an der Position [sec]. Ohne Kapitel zählt das Ende der laufenden
     * Audiodatei, bei nur einer Datei also das Buchende. 0.0, wenn es unbekannt ist.
     */
    fun sectionEnd(sec: Double): Double {
        val next = if (chapters.isNotEmpty()) {
            chapters.firstOrNull { it.start > sec + 0.5 }?.start
        } else {
            tracks.runningFold(0.0) { end, t -> end + t.duration }.firstOrNull { it > sec + 0.5 }
        }
        return next ?: duration
    }
}
