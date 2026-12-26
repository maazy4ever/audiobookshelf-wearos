package dev.shelfwatch.ui.player

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/** Pixel-Summe, ab der die Krone einen Lautstärkeschritt auslöst. */
private const val ROTARY_PX_PER_STEP = 20f
private const val SHOW_MS = 1_500L

/** Lautstärke mit eigener Anzeige statt System-Overlay. */
@Stable
class VolumeControl(private val audio: AudioManager) {
    private var collected = 0f
    private var changes by mutableIntStateOf(0)

    var percent by mutableIntStateOf(read())
        private set

    /** true, solange nach einer Änderung die Anzeige zu sehen ist */
    var visible by mutableStateOf(false)
        private set

    /**
     * Die Krone liefert ihre Drehung über den Scroll-Mechanismus von Wear Compose; die Pixel-Werte
     * summieren sich zu Lautstärkeschritten.
     */
    val rotary = ScrollableState { delta ->
        collected += delta
        val steps = (collected / ROTARY_PX_PER_STEP).toInt()
        if (steps != 0) {
            collected -= steps * ROTARY_PX_PER_STEP
            change(steps)
        }
        delta
    }

    private fun max() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    private fun read() = audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max()

    fun change(steps: Int) {
        val new = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) + steps).coerceIn(0, max())
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, new, 0)
        percent = read()
        visible = true
        changes++
    }

    @Composable
    internal fun HideLater() = LaunchedEffect(changes) {
        if (!visible) return@LaunchedEffect
        delay(SHOW_MS)
        visible = false
    }
}

@Composable
fun rememberVolumeControl(): VolumeControl {
    val context = LocalContext.current
    val volume = remember(context) { VolumeControl(context.getSystemService(Context.AUDIO_SERVICE) as AudioManager) }
    volume.HideLater()
    return volume
}
