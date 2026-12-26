package dev.shelfwatch.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import dev.shelfwatch.R
import dev.shelfwatch.ui.player.AmbientInfo
import dev.shelfwatch.ui.player.PlayerViewModel
import java.util.Date

/** Verschiebung je Minute gegen das Einbrennen, in dp */
private val SHIFTS = listOf(0 to 0, 4 to -4, -4 to -6, -6 to 4, 6 to 6, 0 to -8, 0 to 8)

/** Stromsparende Always-on-Ansicht: schwarz, nur Text, einmal pro Minute aktualisiert. */
@Composable
fun AmbientScreen(info: AmbientInfo, player: PlayerViewModel) {
    val ui by player.state.collectAsStateWithLifecycle()
    val position by player.positionSec.collectAsStateWithLifecycle(0.0)
    val context = LocalContext.current
    val (x, y) = if (info.burnInProtection) SHIFTS[info.minute % SHIFTS.size] else 0 to 0
    // Displays mit wenigen Farbstufen können Grau nicht darstellen
    val dimmed = if (info.lowBit) Color.White else Color.LightGray

    Column(
        Modifier.fillMaxSize().background(Color.Black).padding(28.dp).offset(x.dp, y.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            DateFormat.getTimeFormat(context).format(Date(info.time)),
            style = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Light),
            color = Color.White,
            maxLines = 1,
        )
        val book = ui?.takeIf { it.loaded } ?: return@Column
        Text(
            book.title.orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            color = dimmed,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val minutes = ((book.durationSec - position) / 60).toInt().coerceAtLeast(0)
        val left = stringResource(R.string.time_left, minutes / 60, minutes % 60)
        val status = stringResource(if (book.playing) R.string.state_playing else R.string.state_paused)
        Text(
            (if (book.playing) "▶ " else "❚❚ ") + left,
            modifier = Modifier.clearAndSetSemantics { contentDescription = "$status, $left" },
            style = MaterialTheme.typography.bodySmall,
            color = dimmed,
            textAlign = TextAlign.Center,
        )
    }
}
