package dev.shelfwatch.surface

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.weight
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconEdgeButton
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.textEdgeButton
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.background
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.modifiers.toProtoLayoutModifiers
import androidx.wear.protolayout.types.LayoutColor
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.Material3TileService
import androidx.wear.tiles.RequestBuilders.TileRequest
import androidx.wear.tiles.TileBuilders.Tile
import dev.shelfwatch.Graph
import dev.shelfwatch.R
import dev.shelfwatch.ui.MainActivity

/** Kachel mit dem zuletzt gehörten Buch. */
class BookTileService : Material3TileService() {

    override suspend fun MaterialScope.tileResponse(requestParams: TileRequest): Tile {
        val last = Graph.playback.lastPlayed.value
        val state = surfaceState(last, last?.let { Graph.progress.get(it.itemId) }, Graph.playback.isPlaying.value)
        return Tile.Builder()
            // Darf nicht leer sein: Ältere Systeme fragen Symbole getrennt ab, und tiles 1.6.2 findet
            // die gespeicherten dann nicht wieder (Knopf ohne Symbol)
            .setResourcesVersion("1")
            .setTileTimeline(Timeline.fromLayoutElement(layout(state)))
            // Nur beim Spielen läuft der Stand weiter; alle anderen Änderungen meldet observeSurface
            .setFreshnessIntervalMillis(if (state?.playing == true) PLAYING_REFRESH_MS else 0)
            .build()
    }

    private fun MaterialScope.layout(state: SurfaceState?): LayoutElement {
        val click = launch(launchExtra(state))
        if (state == null) {
            return primaryLayout(
                mainSlot = { text(getString(R.string.nothing_selected).layoutString, maxLines = 3) },
                bottomSlot = {
                    textEdgeButton(onClick = click, labelContent = { text(getString(R.string.open_app).layoutString) })
                },
            )
        }
        val status = when {
            state.playing -> R.string.state_playing
            state.finished -> R.string.surface_finished
            else -> R.string.state_paused
        }
        return primaryLayout(
            titleSlot = { text(getString(status).layoutString) },
            mainSlot = { book(state) },
            bottomSlot = {
                if (state.playing) {
                    textEdgeButton(onClick = click, labelContent = { text(getString(R.string.player).layoutString) })
                } else {
                    iconEdgeButton(
                        onClick = click,
                        modifier = LayoutModifier.contentDescription(getString(R.string.play)),
                        iconContent = { icon(image(R.drawable.ic_surface_play)) },
                    )
                }
            },
        )
    }

    private fun MaterialScope.book(state: SurfaceState): LayoutElement {
        val percent = getString(R.string.percent, state.percent)
        val minutes = state.remainingSec?.takeIf { !state.finished }?.let { (it / 60).toInt() }
        val detail = if (minutes == null) percent
        else "$percent · ${getString(R.string.time_left, minutes / 60, minutes % 60)}"
        return Column.Builder()
            .setWidth(expand())
            .addContent(text(state.title.layoutString, typography = Typography.TITLE_SMALL, maxLines = 2))
            .addContent(Spacer.Builder().setHeight(dp(4f)).build())
            .addContent(progressBar(state.percent))
            .addContent(Spacer.Builder().setHeight(dp(4f)).build())
            .addContent(text(detail.layoutString, typography = Typography.BODY_SMALL, maxLines = 1))
            .build()
    }

    private fun MaterialScope.progressBar(percent: Int): LayoutElement {
        fun part(share: Int, color: LayoutColor) = Box.Builder()
            .setWidth(weight(share.toFloat()))
            .setHeight(dp(BAR_HEIGHT))
            .setModifiers(LayoutModifier.background(color).toProtoLayoutModifiers())
            .build()
        val bar = Row.Builder().setWidth(expand())
        if (percent > 0) bar.addContent(part(percent, colorScheme.primary))
        if (percent < 100) bar.addContent(part(100 - percent, colorScheme.surfaceContainerHigh))
        return bar.build()
    }

    private fun image(id: Int) = ResourceBuilders.ImageResource.Builder()
        .setAndroidResourceByResId(ResourceBuilders.AndroidImageResourceByResId.Builder().setResourceId(id).build())
        .build()

    private fun launch(extra: String?): Clickable {
        val activity = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName)
            .setClassName(MainActivity::class.java.name)
        if (extra != null) {
            activity.addKeyToExtraMapping(extra, ActionBuilders.AndroidBooleanExtra.Builder().setValue(true).build())
        }
        return Clickable.Builder()
            .setId(extra ?: "open")
            .setOnClick(ActionBuilders.LaunchAction.Builder().setAndroidActivity(activity.build()).build())
            .build()
    }

    private companion object {
        const val PLAYING_REFRESH_MS = 5 * 60_000L
        const val BAR_HEIGHT = 6f
    }
}
