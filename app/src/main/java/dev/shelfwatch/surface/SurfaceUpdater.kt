package dev.shelfwatch.surface

import android.content.ComponentName
import android.content.Context
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import dev.shelfwatch.data.LocalProgress
import dev.shelfwatch.playback.LastPlayed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Unterscheidet Anzeigen, für die sich ein neuer Aufruf lohnt. Während der Wiedergabe zählt der
 * Fortschritt nicht mit, sonst würde laufend aktualisiert.
 */
fun refreshKey(state: SurfaceState?): SurfaceState? =
    if (state?.playing == true) state.copy(percent = 0, finished = false, remainingSec = null)
    // Die Restzeit ändert sich auch innerhalb eines Prozents
    else state?.copy(remainingSec = null)

/** Ruft [refresh] bei Buchwechsel, Start, Pause, Ende und neuem Stand ohne Wiedergabe. */
@OptIn(FlowPreview::class)
fun CoroutineScope.observeSurface(
    lastPlayed: Flow<LastPlayed?>,
    playing: Flow<Boolean>,
    progress: Flow<Map<String, LocalProgress>>,
    refresh: () -> Unit,
    debounceMs: Long = 1_000,
) = launch {
    combine(lastPlayed, playing, progress) { last, isPlaying, entries ->
        refreshKey(surfaceState(last, last?.let { entries[it.itemId] }, isPlaying))
    }
        .distinctUntilChanged()
        .debounce(debounceMs)
        .distinctUntilChanged()
        .collect { refresh() }
}

/** Bittet das System, Kachel und Komplikation neu abzufragen. */
fun refreshSurfaces(context: Context) {
    // Fehlt der Dienst im System (z. B. im Test), darf das die App nicht stören
    runCatching { TileService.getUpdater(context).requestUpdate(BookTileService::class.java) }
    runCatching {
        ComplicationDataSourceUpdateRequester
            .create(context, ComponentName(context, BookComplicationService::class.java))
            .requestUpdateAll()
    }
}
