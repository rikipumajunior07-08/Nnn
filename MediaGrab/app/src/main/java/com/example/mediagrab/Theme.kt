package com.example.mediagrab

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Dua tema gelap: 0 = Emas (asli), 1 = Biru malam
val GoldBlack = Color(0xFF0E0E10)
val GoldSurface = Color(0xFF17171B)
val GoldSurfaceHigh = Color(0xFF212126)
val GoldBorder = Color(0xFF2C2C33)
val Gold = Color(0xFFFFC107)
val GoldLight = Color(0xFFFFD54F)
val GoldText = Color(0xFFF2F2F4)
val GoldTextDim = Color(0xFFA0A0AA)

private fun darkScheme(
    bg: Long, surface: Long, high: Long, border: Long,
    accent: Long, accent2: Long, text: Long, dim: Long, onAccent: Long, container: Long, onContainer: Long
): ColorScheme = darkColorScheme(
    primary = Color(accent),
    onPrimary = Color(onAccent),
    primaryContainer = Color(container),
    onPrimaryContainer = Color(onContainer),
    secondary = Color(accent2),
    onSecondary = Color(onAccent),
    background = Color(bg),
    onBackground = Color(text),
    surface = Color(surface),
    onSurface = Color(text),
    surfaceVariant = Color(high),
    onSurfaceVariant = Color(dim),
    outline = Color(border),
    surfaceTint = Color(accent),
    surfaceContainerLowest = Color(bg),
    surfaceContainerLow = Color(surface),
    surfaceContainer = Color(surface),
    surfaceContainerHigh = Color(high),
    surfaceContainerHighest = Color(high)
)

private val BlackGoldColorScheme = darkScheme(
    0xFF0E0E10, 0xFF17171B, 0xFF212126, 0xFF2C2C33,
    0xFFFFC107, 0xFFFFD54F, 0xFFF2F2F4, 0xFFA0A0AA, 0xFF0E0E10, 0xFF3A2F0B, 0xFFF5DE8E
)

private val NightBlueColorScheme = darkScheme(
    0xFF090B10, 0xFF10141C, 0xFF171D29, 0xFF232C3F,
    0xFF5AA9FF, 0xFF8CC4FF, 0xFFE8EEF8, 0xFF8E9BB3, 0xFF0A1020, 0xFF16304F, 0xFFCFE4FF
)

private val CreamGoldColorScheme = lightColorScheme(
    primary = Color(0xFF9A7B0A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF5E6A8),
    onPrimaryContainer = Color(0xFF3A2F0B),
    secondary = Color(0xFFB8860B),
    onSecondary = Color.White,
    background = Color(0xFFFAF6EA),
    onBackground = Color(0xFF1A1710),
    surface = Color(0xFFFFFDF6),
    onSurface = Color(0xFF1A1710),
    surfaceVariant = Color(0xFFF1EAD3),
    onSurfaceVariant = Color(0xFF6B634C),
    outline = Color(0xFFE0D6B5),
    surfaceTint = Color(0xFF9A7B0A)
)

private val SkyLightColorScheme = lightColorScheme(
    primary = Color(0xFF1F6FD1),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E7FF),
    onPrimaryContainer = Color(0xFF0A2A52),
    secondary = Color(0xFF3B8CEB),
    onSecondary = Color.White,
    background = Color(0xFFF4F7FC),
    onBackground = Color(0xFF0E1522),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0E1522),
    surfaceVariant = Color(0xFFE6ECF6),
    onSurfaceVariant = Color(0xFF55627A),
    outline = Color(0xFFCBD5E6),
    surfaceTint = Color(0xFF1F6FD1)
)

@Composable
fun MediaGrabTheme(
    darkTheme: Boolean = true,
    accent: Int = 0,
    content: @Composable () -> Unit
) {
    val blue = accent == 1
    val colors = when {
        darkTheme && blue -> NightBlueColorScheme
        darkTheme -> BlackGoldColorScheme
        blue -> SkyLightColorScheme
        else -> CreamGoldColorScheme
    }
    MaterialTheme(
        colorScheme = colors,
        shapes = Shapes(
            extraSmall = RoundedCornerShape(4.dp),
            small = RoundedCornerShape(6.dp),
            medium = RoundedCornerShape(10.dp),
            large = RoundedCornerShape(14.dp),
            extraLarge = RoundedCornerShape(20.dp)
        ),
        content = content
    )
}
