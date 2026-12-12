package app.cuadrosvivos.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

// Paleta de galería: fondo carbón cálido, acento dorado para la acción y verde salvia para lo pendiente.
private val Dark = darkColorScheme(
    primary = Color(0xFFE3B565),
    onPrimary = Color(0xFF241A05),
    primaryContainer = Color(0xFF4A3A16),
    onPrimaryContainer = Color(0xFFF6E3BC),
    secondary = Color(0xFFCDBFA8),
    onSecondary = Color(0xFF2B2418),
    secondaryContainer = Color(0xFF3A342A),
    onSecondaryContainer = Color(0xFFE9DFCC),
    tertiary = Color(0xFF8CC7B5),
    onTertiary = Color(0xFF0C2A22),
    background = Color(0xFF12110F),
    onBackground = Color(0xFFEFE9DF),
    surface = Color(0xFF12110F),
    onSurface = Color(0xFFEFE9DF),
    surfaceVariant = Color(0xFF2B2824),
    onSurfaceVariant = Color(0xFFB9B1A4),
    surfaceContainerLowest = Color(0xFF0D0C0B),
    surfaceContainerLow = Color(0xFF181614),
    surfaceContainer = Color(0xFF1C1A17),
    surfaceContainerHigh = Color(0xFF25221E),
    surfaceContainerHighest = Color(0xFF2E2A25),
    outline = Color(0xFF6B645A),
    outlineVariant = Color(0xFF3A3631),
    error = Color(0xFFFF9A8F),
    onError = Color(0xFF3B0A05),
)

private val Light = lightColorScheme(
    primary = Color(0xFF7A5210),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF6DFB0),
    onPrimaryContainer = Color(0xFF2A1B00),
    secondary = Color(0xFF6A5D49),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEFE3CF),
    onSecondaryContainer = Color(0xFF231A0C),
    tertiary = Color(0xFF2F6B5A),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F2EA),
    onBackground = Color(0xFF1E1B16),
    surface = Color(0xFFF6F2EA),
    onSurface = Color(0xFF1E1B16),
    surfaceVariant = Color(0xFFE6DFD2),
    onSurfaceVariant = Color(0xFF5A5347),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1ECE3),
    surfaceContainer = Color(0xFFECE6DB),
    surfaceContainerHigh = Color(0xFFE6DFD3),
    surfaceContainerHighest = Color(0xFFE0D8CB),
    outline = Color(0xFF857C6E),
    outlineVariant = Color(0xFFCFC6B6),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
)

private val Base = Typography()
private val AppType = Base.copy(
    titleLarge = Base.titleLarge.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
    titleMedium = Base.titleMedium.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
    titleSmall = Base.titleSmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        typography = AppType,
        shapes = AppShapes,
        content = content,
    )
}
