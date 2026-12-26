package dev.shelfwatch.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text

private val hiddenHandle = TextSelectionColors(handleColor = Color.Transparent, backgroundColor = Color.DarkGray)

@Composable
fun InputField(label: String, state: TextFieldState, keyboardType: KeyboardType, password: Boolean = false) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 14.dp, bottom = 2.dp),
        )
        val modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(24.dp))
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .semantics { contentDescription = label }
        val textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface)
        val cursor = SolidColor(MaterialTheme.colorScheme.primary)
        // Adresse, Name und Passwort: genau so übernehmen, wie sie getippt werden
        val keyboard = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = keyboardType,
            imeAction = ImeAction.Done,
        )
        // Der Anfasser der Schreibmarke läge sonst über der bildschirmfüllenden Tastatur
        CompositionLocalProvider(LocalTextSelectionColors provides hiddenHandle) {
            if (password) {
                BasicSecureTextField(
                    state = state,
                    modifier = modifier,
                    textStyle = textStyle,
                    cursorBrush = cursor,
                    keyboardOptions = keyboard,
                )
            } else {
                BasicTextField(
                    state = state,
                    modifier = modifier,
                    textStyle = textStyle,
                    cursorBrush = cursor,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = keyboard,
                )
            }
        }
    }
}
