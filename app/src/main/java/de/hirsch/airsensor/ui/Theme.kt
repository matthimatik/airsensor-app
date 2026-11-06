package de.hirsch.airsensor.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Teal = Color(0xFF4ADE80)
val TealDim = Color(0xFF16A34A)
val Amber = Color(0xFFFBBF24)
val SkyBlue = Color(0xFF7DD3FC)
val Danger = Color(0xFFF87171)
val PanelBg = Color(0xFF151E1A)
val ScreenBg = Color(0xFF0E1512)

private val DarkColors = darkColorScheme(
    primary = Teal,
    secondary = Amber,
    tertiary = SkyBlue,
    background = ScreenBg,
    surface = PanelBg,
    onBackground = Color(0xFFE7EFEA),
    onSurface = Color(0xFFE7EFEA),
)

@Composable
fun AirsensorTheme(content: @Composable () -> Unit) {
    // Der Van hat ein dunkles Display – auch bei hellem System dunkel.
    @Suppress("UNUSED_EXPRESSION")
    isSystemInDarkTheme()
    MaterialTheme(colorScheme = DarkColors, content = content)
}
