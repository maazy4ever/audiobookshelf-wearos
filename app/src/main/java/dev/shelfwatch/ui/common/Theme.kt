package dev.shelfwatch.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme

private val ShelfColors = ColorScheme(
    primary = Color(0xFFFFB74D),
    primaryDim = Color(0xFFF59A23),
    primaryContainer = Color(0xFF5A3A00),
    onPrimary = Color(0xFF2B1700),
    onPrimaryContainer = Color(0xFFFFDDB3),
    secondary = Color(0xFF80CBC4),
    secondaryDim = Color(0xFF5FB3AB),
    secondaryContainer = Color(0xFF1F4E4A),
    onSecondary = Color(0xFF00201D),
    onSecondaryContainer = Color(0xFFC4F1EC),
    tertiary = Color(0xFFD9C7A8),
    tertiaryDim = Color(0xFFBFAC8C),
    tertiaryContainer = Color(0xFF4D4229),
    onTertiary = Color(0xFF241A05),
    onTertiaryContainer = Color(0xFFF7E6C6),
    surfaceContainerLow = Color(0xFF1A1B1E),
    surfaceContainer = Color(0xFF26272B),
    surfaceContainerHigh = Color(0xFF36373C),
    onSurface = Color.White,
    onSurfaceVariant = Color(0xFFDADCE0),
    background = Color.Black,
    onBackground = Color.White,
)

/** true im Always-on-Modus: Darunter liegende Bausteine bewegen sich dann nicht. */
val LocalAmbient = staticCompositionLocalOf { false }

@Composable
fun ShelfWatchTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = ShelfColors, content = content)
