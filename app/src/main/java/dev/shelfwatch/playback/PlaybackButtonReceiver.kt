package dev.shelfwatch.playback

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import dev.shelfwatch.Graph

/** Startet den Wiedergabedienst per Kopfhörertaste, wenn er nicht mehr läuft. */
@OptIn(UnstableApi::class)
class PlaybackButtonReceiver : MediaButtonReceiver() {
    // Ein so gestarteter Dienst muss in den Vordergrund. Ohne Buch gibt es dafür keinen Grund.
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean =
        Graph.playback.lastPlayed.value != null
}
