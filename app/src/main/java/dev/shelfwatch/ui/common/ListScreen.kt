package dev.shelfwatch.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnState
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonColors
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListHeaderDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import dev.shelfwatch.R

/** Standard-Listenseite. Uhrzeit und Hintergrund kommen vom AppScaffold. */
@Composable
fun ListScreen(
    state: TransformingLazyColumnState = rememberTransformingLazyColumnState(),
    content: TransformingLazyColumnScope.() -> Unit,
) {
    ScreenScaffold(scrollState = state) { padding ->
        TransformingLazyColumn(state = state, contentPadding = padding, content = content)
    }
}

@Composable
fun TransformingLazyColumnItemScope.Header(text: String) {
    val spec = rememberTransformationSpec()
    ListHeader(
        modifier = Modifier
            .fillMaxWidth()
            .transformedHeight(this, spec)
            .minimumVerticalContentPadding(ListHeaderDefaults.minimumTopListContentPadding, 0.dp)
            .semantics { heading() },
        transformation = SurfaceTransformation(spec),
    ) { Text(text, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis) }
}

enum class ButtonStyle { Primary, Normal, Quiet, Danger }

@Composable
private fun ButtonStyle.colors(): ButtonColors = when (this) {
    ButtonStyle.Primary -> ButtonDefaults.buttonColors()
    ButtonStyle.Normal -> ButtonDefaults.filledTonalButtonColors()
    ButtonStyle.Quiet -> ButtonDefaults.childButtonColors()
    ButtonStyle.Danger -> ButtonDefaults.filledTonalButtonColors(
        contentColor = MaterialTheme.colorScheme.error,
        iconColor = MaterialTheme.colorScheme.error,
    )
}

/** Breite Schaltfläche; wächst bei großer Schrift mit. */
@Composable
fun TransformingLazyColumnItemScope.ListButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    secondary: String? = null,
    @DrawableRes icon: Int? = null,
    coverOf: String? = null,
    style: ButtonStyle = ButtonStyle.Normal,
    enabled: Boolean = true,
) {
    val spec = rememberTransformationSpec()
    Button(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .transformedHeight(this, spec)
            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding),
        transformation = SurfaceTransformation(spec),
        enabled = enabled,
        colors = style.colors(),
        icon = when {
            coverOf != null -> {
                { Cover(coverOf, Modifier.size(ButtonDefaults.LargeIconSize).clip(RoundedCornerShape(6.dp))) }
            }
            icon != null -> {
                { Icon(painterResource(icon), contentDescription = null, Modifier.size(ButtonDefaults.IconSize)) }
            }
            else -> null
        },
        secondaryLabel = secondary?.takeIf { it.isNotBlank() }?.let { text ->
            { Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        },
        label = { Text(label, maxLines = 3, overflow = TextOverflow.Ellipsis) },
    )
}

@Composable
fun TransformingLazyColumnItemScope.ListSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    secondary: String? = null,
) {
    val spec = rememberTransformationSpec()
    SwitchButton(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
        transformation = SurfaceTransformation(spec),
        secondaryLabel = secondary?.let { text -> { Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis) } },
        label = { Text(label, maxLines = 4, overflow = TextOverflow.Ellipsis) },
    )
}

@Composable
fun BodyText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    style: TextStyle = MaterialTheme.typography.bodySmall,
) = Text(
    text,
    modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp),
    color = color,
    style = style,
    textAlign = TextAlign.Center,
)

@Composable
fun ErrorText(text: String, modifier: Modifier = Modifier) =
    BodyText(text, modifier, color = MaterialTheme.colorScheme.error)

/** Unbestimmte Ladeanzeige; ruht im Always-on-Modus. */
@Composable
fun Spinner(size: Dp = 28.dp) {
    if (!LocalAmbient.current) CircularProgressIndicator(Modifier.size(size))
}

@Composable
fun TransformingLazyColumnItemScope.BookButton(row: BookRow, onClick: () -> Unit) {
    val details = listOfNotNull(
        row.author.takeIf { it.isNotBlank() },
        progressText(row.progress),
        if (row.downloaded) stringResource(R.string.on_watch) else null,
    )
    ListButton(
        label = row.title ?: stringResource(R.string.unknown),
        secondary = details.joinToString(" · "),
        coverOf = row.id,
        onClick = onClick,
    )
}

/** null, solange noch nichts gehört wurde */
@Composable
fun progressText(p: BookProgress?): String? = when {
    p == null -> null
    p.finished -> stringResource(R.string.finished)
    p.started -> stringResource(R.string.percent, p.percent)
    else -> null
}

/** Rückfrage vor dem Löschen und Abmelden. */
@Composable
fun ConfirmDialog(visible: Boolean, title: String, text: String?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        confirmButton = {
            AlertDialogDefaults.ConfirmButton(
                onClick = onConfirm,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            )
        },
        title = { Text(title, textAlign = TextAlign.Center) },
        text = text?.let { { Text(it, textAlign = TextAlign.Center) } },
    )
}

/** Zwei gleich breite Bedienelemente nebeneinander. */
@Composable
fun ButtonRow(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    verticalAlignment = Alignment.CenterVertically,
    content = content,
)
