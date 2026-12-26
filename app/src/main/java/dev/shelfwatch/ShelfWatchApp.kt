package dev.shelfwatch

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import dev.shelfwatch.surface.observeSurface
import dev.shelfwatch.surface.refreshSurfaces

class ShelfWatchApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Graph.init(this)
        // Ausstehende Fortschritte nachsynchronisieren. Läuft auch, wenn WorkManager den Prozess
        // startet: Einen wartenden Versuch deshalb nicht ersetzen.
        Graph.syncer.ensureScheduled()
        Graph.removeLeftovers()
        // Kachel und Komplikation aktuell halten
        Graph.appScope.observeSurface(
            Graph.playback.lastPlayed, Graph.playback.isPlaying, Graph.progress.entries,
            refresh = { refreshSurfaces(this) },
        )
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient { Graph.http }
            .crossfade(true)
            .build()
}
