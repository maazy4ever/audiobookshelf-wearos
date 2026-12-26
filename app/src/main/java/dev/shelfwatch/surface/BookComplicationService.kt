package dev.shelfwatch.surface

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.MonochromaticImage
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import dev.shelfwatch.Graph
import dev.shelfwatch.R
import dev.shelfwatch.ui.MainActivity

/** Komplikation mit dem Fortschritt des zuletzt gehörten Buchs. */
class BookComplicationService : SuspendingComplicationDataSourceService() {

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val last = Graph.playback.lastPlayed.value
        val state = surfaceState(last, last?.let { Graph.progress.get(it.itemId) }, Graph.playback.isPlaying.value)
        return data(request.complicationType, state, tapIntent(launchExtra(state)))
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? = data(
        type,
        SurfaceState("preview", getString(R.string.audiobook), 42, null, finished = false, playing = false),
        tap = null,
    )

    private fun data(type: ComplicationType, state: SurfaceState?, tap: PendingIntent?): ComplicationData? {
        val short = state?.let { getString(R.string.percent, it.percent) }
        val text = plain(short ?: "–")
        val description = plain(
            if (state == null) getString(R.string.nothing_selected) else "${state.title}, $short"
        )
        val image = MonochromaticImage.Builder(Icon.createWithResource(this, R.drawable.ic_surface_book)).build()
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(text, description)
                .setMonochromaticImage(image)
                .setTapAction(tap)
                .build()
            ComplicationType.RANGED_VALUE ->
                RangedValueComplicationData.Builder((state?.percent ?: 0).toFloat(), 0f, 100f, description)
                    .setText(text)
                    .setMonochromaticImage(image)
                    .setTapAction(tap)
                    .build()
            else -> null
        }
    }

    private fun plain(value: String) = PlainComplicationText.Builder(value).build()
}

/** Öffnet die App; [extra] ist eines der Extras von [MainActivity] oder null. */
internal fun Context.tapIntent(extra: String?): PendingIntent {
    val intent = Intent(this, MainActivity::class.java)
        // Extras unterscheiden PendingIntents nicht. Ohne eigene Aktion je Ziel überschrieben sich
        // die Extras hier und in den Benachrichtigungen gegenseitig
        .setAction("dev.shelfwatch.complication.${extra ?: "open"}")
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
    if (extra != null) intent.putExtra(extra, true)
    return PendingIntent.getActivity(
        this, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}
