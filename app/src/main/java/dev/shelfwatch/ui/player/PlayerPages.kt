package dev.shelfwatch.ui.player

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import dev.shelfwatch.Graph
import dev.shelfwatch.R
import dev.shelfwatch.playback.LocalAudio
import dev.shelfwatch.playback.SleepMode
import dev.shelfwatch.ui.Routes
import dev.shelfwatch.ui.common.BodyText
import dev.shelfwatch.ui.common.ButtonRow
import dev.shelfwatch.ui.common.ButtonStyle
import dev.shelfwatch.ui.common.Header
import dev.shelfwatch.ui.common.ListButton
import dev.shelfwatch.ui.common.ListScreen
import dev.shelfwatch.ui.common.SyncLine
import dev.shelfwatch.ui.common.formatClock
import dev.shelfwatch.ui.common.formatSpeed
import dev.shelfwatch.ui.settings.openBluetooth

/** Kapitelliste, beim Öffnen zum laufenden Kapitel gescrollt. Tippen springt dorthin. */
@Composable
fun ChaptersScreen(vm: PlayerViewModel, close: () -> Unit) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val position = vm.positionSec.collectAsStateWithLifecycle(null)
    val chapters = ui?.chapters.orEmpty()
    // Nur beim Kapitelwechsel neu zeichnen, nicht im Takt der Position
    val current by remember(chapters, position) { derivedStateOf { position.value?.let(chapters::indexAt) ?: -1 } }
    val list = rememberTransformingLazyColumnState()
    var scrolled by remember { mutableStateOf(false) }
    LaunchedEffect(current >= 0) {
        if (current >= 0 && !scrolled) {
            scrolled = true
            list.scrollToItem(current + 1) // vor den Kapiteln steht die Überschrift
        }
    }

    ListScreen(list) {
        item("title") { Header(stringResource(R.string.chapters)) }
        if (chapters.isEmpty()) item("empty") { BodyText(stringResource(R.string.no_chapters)) }
        itemsIndexed(chapters, key = { index, _ -> index }) { index, chapter ->
            ListButton(
                label = chapter.title.ifBlank { stringResource(R.string.chapter_n, index + 1) },
                secondary = formatClock(chapter.start),
                style = if (index == current) ButtonStyle.Primary else ButtonStyle.Normal,
                onClick = {
                    vm.seekTo(chapter.start)
                    close()
                },
            )
        }
    }
}

@Composable
fun SleepTimerScreen(vm: PlayerViewModel, close: () -> Unit) {
    val timer by vm.sleepTimer.collectAsStateWithLifecycle()
    fun choose(mode: SleepMode?) {
        vm.setSleepTimer(mode)
        close()
    }

    ListScreen {
        item("title") { Header(stringResource(R.string.sleep_timer)) }
        timer?.let { active ->
            item("left") {
                BodyText(
                    stringResource(R.string.sleep_timer_left, formatClock(active.remainingMs / 1000.0)),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            item("off") {
                ListButton(
                    stringResource(R.string.sleep_timer_off),
                    style = ButtonStyle.Danger,
                    onClick = { choose(null) },
                )
            }
        }
        SleepMode.entries.forEach { mode ->
            item(mode.name) {
                ListButton(
                    label = mode.minutes?.let { stringResource(R.string.n_minutes, it) }
                        ?: stringResource(R.string.sleep_end_of_chapter),
                    style = if (timer?.mode == mode) ButtonStyle.Primary else ButtonStyle.Normal,
                    onClick = { choose(mode) },
                )
            }
        }
    }
}

/** Alles, was auf der kleinen Player-Seite keinen Platz hat. */
@Composable
fun PlayerOptionsScreen(vm: PlayerViewModel, open: (String) -> Unit, close: () -> Unit) {
    val ui by vm.state.collectAsStateWithLifecycle()
    val position by vm.positionSec.collectAsStateWithLifecycle(0.0)
    val speed by vm.speed.collectAsStateWithLifecycle(1f)
    val sync by Graph.syncer.status.collectAsStateWithLifecycle()
    val pending by Graph.progress.pending.collectAsStateWithLifecycle()
    val volume = rememberVolumeControl()
    val context = LocalContext.current

    ListScreen {
        item("title") { Header(stringResource(R.string.player)) }
        val shown = ui
        if (shown != null && shown.chapters.isNotEmpty()) {
            item("chapter") {
                val index = shown.chapters.indexAt(position).coerceAtLeast(0)
                BodyText(chapterTitle(shown, index))
            }
            item("chapter-buttons") {
                ButtonRow {
                    SquareButton(R.drawable.ic_skip_previous, stringResource(R.string.prev_chapter), vm::previousChapter)
                    SquareButton(R.drawable.ic_skip_next, stringResource(R.string.next_chapter), vm::nextChapter)
                }
            }
        }
        item("volume") {
            ButtonRow {
                SquareButton(R.drawable.ic_volume_down, stringResource(R.string.volume_lower)) { volume.change(-1) }
                Text(stringResource(R.string.percent, volume.percent), style = MaterialTheme.typography.labelMedium)
                SquareButton(R.drawable.ic_volume_up, stringResource(R.string.volume_raise)) { volume.change(1) }
            }
        }
        item("speed") {
            ListButton(
                label = stringResource(R.string.speed, formatSpeed(speed)),
                enabled = shown?.loaded == true,
                onClick = vm::nextSpeed,
            )
        }
        item("bluetooth") {
            ListButton(
                label = stringResource(R.string.pair_headphones),
                icon = R.drawable.ic_bluetooth,
                onClick = { openBluetooth(context) },
            )
        }
        if (shown != null && !LocalAudio.isLocalId(shown.itemId)) {
            item("book") {
                ListButton(
                    label = stringResource(R.string.show_book),
                    icon = R.drawable.ic_book,
                    onClick = { open(Routes.item(shown.itemId, shown.title)) },
                )
            }
        }
        if (shown?.loaded == true) {
            item("stop") {
                ListButton(
                    label = stringResource(R.string.stop_playback),
                    style = ButtonStyle.Danger,
                    onClick = {
                        vm.stop()
                        close()
                    },
                )
            }
        }
        item("sync") { SyncLine(sync, pending) }
    }
}

@Composable
private fun SquareButton(icon: Int, description: String, onClick: () -> Unit) =
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(IconButtonDefaults.DefaultButtonSize)) {
        Icon(painterResource(icon), contentDescription = description, modifier = Modifier.size(IconButtonDefaults.DefaultIconSize))
    }
