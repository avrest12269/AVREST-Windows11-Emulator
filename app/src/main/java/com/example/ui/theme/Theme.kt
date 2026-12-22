package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.data.AccentPreset

private fun buildColorScheme(preset: AccentPreset) = when (preset) {
    AccentPreset.FLUENT_BLUE_PURPLE -> darkColorScheme(
        primary = FluentBlue,
        onPrimary = Color.White,
        primaryContainer = Color(0xFF172554),
        onPrimaryContainer = FluentBlueBright,
        secondary = FluentPurple,
        onSecondary = Color.White,
        secondaryContainer = Color(0xFF2E1065),
        onSecondaryContainer = FluentPurpleBright,
        tertiary = FluentCyan,
        onTertiary = ObsidianBg,
        background = ObsidianBg,
        onBackground = TextPrimary,
        surface = MidnightSurface,
        onSurface = TextPrimary,
        surfaceVariant = MicaSurface,
        onSurfaceVariant = TextSecondary,
        surfaceContainerLowest = ObsidianBg,
        surfaceContainerLow = MidnightSurface,
        surfaceContainer = MicaSurface,
        surfaceContainerHigh = MicaSurfaceHigh,
        surfaceContainerHighest = Color(0xFF222E4B),
        outline = MicaStrokeBright,
        outlineVariant = MicaStroke,
        error = StatusRose,
        onError = Color.White,
        errorContainer = Color(0xFF4C0519),
        onErrorContainer = Color(0xFFFDA4AF)
    )
    AccentPreset.ELECTRIC_CYAN -> darkColorScheme(
        primary = FluentCyan,
        onPrimary = ObsidianBg,
        primaryContainer = Color(0xFF083344),
        onPrimaryContainer = Color(0xFF67E8F9),
        secondary = FluentIndigo,
        onSecondary = Color.White,
        secondaryContainer = Color(0xFF1E1B4B),
        onSecondaryContainer = Color(0xFFA5B4FC),
        tertiary = FluentPurple,
        onTertiary = Color.White,
        background = ObsidianBg,
        onBackground = TextPrimary,
        surface = MidnightSurface,
        onSurface = TextPrimary,
        surfaceVariant = MicaSurface,
        onSurfaceVariant = TextSecondary,
        surfaceContainerLowest = ObsidianBg,
        surfaceContainerLow = MidnightSurface,
        surfaceContainer = MicaSurface,
        surfaceContainerHigh = MicaSurfaceHigh,
        surfaceContainerHighest = Color(0xFF222E4B),
        outline = MicaStrokeBright,
        outlineVariant = MicaStroke,
        error = StatusRose,
        onError = Color.White,
        errorContainer = Color(0xFF4C0519),
        onErrorContainer = Color(0xFFFDA4AF)
    )
    AccentPreset.DEEP_AMETHYST -> darkColorScheme(
        primary = FluentPurple,
        onPrimary = Color.White,
        primaryContainer = Color(0xFF2E1065),
        onPrimaryContainer = FluentPurpleBright,
        secondary = FluentBlue,
        onSecondary = Color.White,
        secondaryContainer = Color(0xFF172554),
        onSecondaryContainer = FluentBlueBright,
        tertiary = FluentCyan,
        onTertiary = ObsidianBg,
        background = ObsidianBg,
        onBackground = TextPrimary,
        surface = MidnightSurface,
        onSurface = TextPrimary,
        surfaceVariant = MicaSurface,
        onSurfaceVariant = TextSecondary,
        surfaceContainerLowest = ObsidianBg,
        surfaceContainerLow = MidnightSurface,
        surfaceContainer = MicaSurface,
        surfaceContainerHigh = MicaSurfaceHigh,
        surfaceContainerHighest = Color(0xFF222E4B),
        outline = MicaStrokeBright,
        outlineVariant = MicaStroke,
        error = StatusRose,
        onError = Color.White,
        errorContainer = Color(0xFF4C0519),
        onErrorContainer = Color(0xFFFDA4AF)
    )
}

val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun AvrestTheme(
    accentPreset: AccentPreset = AccentPreset.FLUENT_BLUE_PURPLE,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = buildColorScheme(accentPreset),
        typography = Typography,
        shapes = AppShapes,
        content = content
    )
}
