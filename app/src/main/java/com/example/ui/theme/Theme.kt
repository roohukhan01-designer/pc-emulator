package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val WorkstationColorScheme = darkColorScheme(
    primary = PhosphorEmerald,
    onPrimary = ObsidianBg,
    primaryContainer = PhosphorEmeraldDark,
    onPrimaryContainer = PhosphorEmerald,
    secondary = CyberCyan,
    onSecondary = ObsidianBg,
    secondaryContainer = CyberCyanDark,
    onSecondaryContainer = CyberCyan,
    tertiary = AmberDiag,
    onTertiary = ObsidianBg,
    tertiaryContainer = AmberDiagDark,
    onTertiaryContainer = AmberDiag,
    error = CrimsonFault,
    onError = TextPrimary,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = GunmetalSurface,
    onSurface = TextPrimary,
    surfaceVariant = SlateCard,
    onSurfaceVariant = TextSecondary,
    outline = HairlineBorder,
    outlineVariant = SlateCardElevated
)

private val WorkstationShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp)
)

@Composable
fun PocketPcTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = WorkstationColorScheme,
        typography = PocketPcTypography,
        shapes = WorkstationShapes,
        content = content
    )
}
