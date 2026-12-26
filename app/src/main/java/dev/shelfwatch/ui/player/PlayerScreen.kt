package dev.shelfwatch.ui.player

import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.requestFocusOnHierarchyActive
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.LevelIndicator
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.shelfwatch.R
import dev.shelfwatch.ui.Routes
import dev.shelfwatch.ui.common.Spinner
import dev.shelfwatch.ui.common.formatClock

@Composable
fun PlayerScreen(vm: PlayerViewModel, open: (String) -> Unit) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val volume = rememberVolumeControl()
    val focus = remember { FocusRequester() }

    ScreenScaffold {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .requestFocusOnHierarchyActive()
                .rotaryScrollable(RotaryScrollableDefaults.behavior(volume.rotary), focus),
            contentAlignment = Alignment.Center,
        ) {
            // Entworfen für 192 dp; größere Uhren bekommen größere Knöpfe
            val scale = (minOf(maxWidth, maxHeight) / 192.dp).coerceIn(0.9f, 1.25f)
            val center = 54.dp * scale

            PositionRing(vm, ui)
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(
                    Modifier.weight(0.47f).fillMaxWidth().padding(horizontal = 30.dp * scale).padding(top = 22.dp * scale, bottom = 4.dp),
                    verticalArrangement = Arrangement.Bottom,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) { TitleLines(vm, ui) }

                MainButtons(vm, ui, center, scale)

                Column(
                    Modifier.weight(0.53f).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (volume.visible) {
                        CenterLine(stringResource(R.string.volume_percent, volume.percent), color = MaterialTheme.colorScheme.primary)
                    } else {
                        PositionLine(vm, ui)
                    }
                    Row(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) { BottomButtons(vm, ui, 36.dp * scale, open) }
                }
            }
            if (volume.visible) {
                LevelIndicator(
                    value = { volume.percent / 100f },
                    modifier = Modifier.align(Alignment.CenterStart),
                )
            }
        }
    }
}

/** Zeichnet sich im Takt neu, ohne die übrige Seite neu zusammenzusetzen. */
@Composable
private fun PositionRing(vm: PlayerViewModel, ui: PlayerUi?) {
    val position by vm.positionSec.collectAsStateWithLifecycle(0.0)
    val duration = ui?.durationSec ?: 0.0
    CircularProgressIndicator(
        progress = { if (duration > 0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f },
        modifier = Modifier.fillMaxSize().padding(2.dp).clearAndSetSemantics { },
        startAngle = 300f,
        endAngle = 240f,
        strokeWidth = 4.dp,
    )
}

@Composable
private fun rememberChapterIndex(ui: PlayerUi?, position: State<Double>): State<Int> =
    remember(ui?.chapters, position) { derivedStateOf { ui?.chapters?.indexAt(position.value) ?: -1 } }

@Composable
private fun TitleLines(vm: PlayerViewModel, ui: PlayerUi?) {
    CenterLine(
        text = when {
            ui == null -> stringResource(R.string.nothing_selected)
            else -> ui.title ?: stringResource(R.string.audiobook)
        },
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.titleSmall,
        marquee = true,
    )
    if (ui == null) return
    if (ui.error != null) {
        CenterLine(ui.error, color = MaterialTheme.colorScheme.error, marquee = true)
        return
    }
    val position = vm.positionSec.collectAsStateWithLifecycle(0.0)
    val chapter by rememberChapterIndex(ui, position)
    if (chapter >= 0) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            CenterLine(chapterTitle(ui, chapter), Modifier.weight(1f, fill = false), marquee = true)
            ChapterLeft(ui, chapter, position)
        }
        return
    }
    CenterLine(
        text = when {
            ui.busy && !ui.loaded -> stringResource(R.string.loading)
            !ui.loaded && ui.author.isBlank() -> stringResource(R.string.last_played)
            else -> ui.author
        },
        marquee = true,
    )
}

/** Restzeit des Kapitels; eigener Baustein, weil sie im Takt neu gezeichnet wird. */
@Composable
private fun ChapterLeft(ui: PlayerUi, chapter: Int, position: State<Double>) {
    val left = formatClock(ui.chapters.remaining(chapter, position.value, ui.durationSec))
    val description = stringResource(R.string.chapter_left, left)
    CenterLine("−$left", Modifier.clearAndSetSemantics { contentDescription = description })
}

@Composable
internal fun chapterTitle(ui: PlayerUi, index: Int): String =
    ui.chapters[index].title.ifBlank { stringResource(R.string.chapter_n, index + 1) }

@Composable
private fun PositionLine(vm: PlayerViewModel, ui: PlayerUi?) {
    if (ui == null) return
    val sec by vm.positionSec.collectAsStateWithLifecycle(0.0)
    CenterLine(
        if (ui.durationSec > 0) "${formatClock(sec)} / ${formatClock(ui.durationSec)}" else formatClock(sec),
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/** Zu lange Texte laufen zweimal durch und stehen dann still. */
@Composable
private fun CenterLine(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    style: TextStyle = MaterialTheme.typography.bodyExtraSmall,
    marquee: Boolean = false,
) = Text(
    text,
    modifier = if (marquee) modifier.basicMarquee(iterations = 2) else modifier,
    color = color,
    style = style,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis,
    textAlign = TextAlign.Center,
)

@Composable
private fun MainButtons(vm: PlayerViewModel, ui: PlayerUi?, center: Dp, scale: Float) {
    val loaded = ui?.loaded == true
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        RoundButton(
            R.drawable.ic_replay, stringResource(R.string.skip_back, vm.skipBackSec),
            size = 48.dp * scale.coerceAtLeast(1f), enabled = loaded, onClick = vm::seekBack,
        )
        val playText = stringResource(if (ui?.playing == true) R.string.pause else R.string.play)
        val loadingText = stringResource(R.string.loading)
        FilledIconButton(
            onClick = vm::togglePlay,
            modifier = Modifier.size(center).semantics { if (ui?.busy == true) contentDescription = loadingText },
            enabled = ui != null,
        ) {
            if (ui?.busy == true) {
                Spinner(center * 0.6f)
            } else {
                Icon(
                    painterResource(if (ui?.playing == true) R.drawable.ic_pause else R.drawable.ic_play),
                    contentDescription = playText,
                    modifier = Modifier.size(center * 0.5f),
                )
            }
        }
        RoundButton(
            R.drawable.ic_forward, stringResource(R.string.skip_forward, vm.skipForwardSec),
            size = 48.dp * scale.coerceAtLeast(1f), enabled = loaded, onClick = vm::seekForward,
        )
    }
}

@Composable
private fun BottomButtons(vm: PlayerViewModel, ui: PlayerUi?, size: Dp, open: (String) -> Unit) {
    // Die äußeren Knöpfe sitzen höher, damit der runde Rand sie nicht anschneidet
    val raised = Modifier.offset(y = -size * 0.22f)
    RoundButton(
        R.drawable.ic_chapters, stringResource(R.string.chapters), size,
        enabled = ui?.chapters?.isNotEmpty() == true, modifier = raised,
    ) { open(Routes.PLAYER_CHAPTERS) }
    SleepButton(vm, size, enabled = ui?.loaded == true) { open(Routes.PLAYER_SLEEP) }
    RoundButton(
        R.drawable.ic_more, stringResource(R.string.more_options), size, modifier = raised,
    ) { open(Routes.PLAYER_OPTIONS) }
}

@Composable
private fun SleepButton(vm: PlayerViewModel, size: Dp, enabled: Boolean, onClick: () -> Unit) {
    val timer by vm.sleepTimer.collectAsStateWithLifecycle()
    val left = timer?.let { formatClock(it.remainingMs / 1000.0) }
    if (left == null) {
        RoundButton(R.drawable.ic_sleep, stringResource(R.string.sleep_timer), size, enabled = enabled, onClick = onClick)
        return
    }
    val description = stringResource(R.string.sleep_timer_left, left)
    FilledTonalIconButton(
        onClick = onClick,
        modifier = Modifier.size(width = size * 1.35f, height = size).semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                left,
                Modifier.clearAndSetSemantics { },
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyExtraSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun RoundButton(
    icon: Int,
    description: String,
    size: Dp,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = FilledTonalIconButton(onClick = onClick, modifier = modifier.size(size), enabled = enabled) {
    Icon(painterResource(icon), contentDescription = description, modifier = Modifier.size(size * 0.55f))
}
