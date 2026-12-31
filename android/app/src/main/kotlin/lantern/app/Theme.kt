package lantern.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Dracula, with the same colours as Hermit's
private val dracula = darkColorScheme(
    primary = Color(0xFFBD93F9),
    onPrimary = Color(0xFF21222C),
    secondary = Color(0xFFFF79C6),
    tertiary = Color(0xFFFFB86C),
    background = Color(0xFF282A36),
    onBackground = Color(0xFFF8F8F2),
    surface = Color(0xFF282A36),
    onSurface = Color(0xFFF8F8F2),
    onSurfaceVariant = Color(0xFF9AA2C6),
    surfaceContainer = Color(0xFF343746),
    surfaceContainerHigh = Color(0xFF343746),
    outline = Color(0xFF44475A),
    error = Color(0xFFFF5555),
)

@Composable
fun LanternTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = dracula, content = content)
