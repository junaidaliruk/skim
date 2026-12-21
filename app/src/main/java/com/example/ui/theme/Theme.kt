package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val ColorMixHighDark = androidx.compose.ui.graphics.Color(0xFF1D4456)

private val SkimDarkColorScheme = darkColorScheme(
    primary = SeafoamPrimary,
    onPrimary = SeafoamOnPrimary,
    primaryContainer = SeafoamContainer,
    onPrimaryContainer = SeafoamOnContainer,
    secondary = LagoonSecondary,
    onSecondary = LagoonOnSecondary,
    secondaryContainer = LagoonContainer,
    onSecondaryContainer = LagoonOnContainer,
    tertiary = AmberTertiary,
    onTertiary = AmberOnTertiary,
    tertiaryContainer = AmberContainer,
    onTertiaryContainer = AmberOnContainer,
    error = CoralError,
    onError = CoralOnError,
    errorContainer = CoralContainer,
    onErrorContainer = CoralOnContainer,
    background = AbyssBackground,
    onBackground = InkPrimaryDark,
    surface = AbyssSurface,
    onSurface = InkPrimaryDark,
    surfaceVariant = AbyssSurfaceElevated,
    onSurfaceVariant = InkSecondaryDark,
    surfaceContainerLowest = AbyssBackground,
    surfaceContainerLow = AbyssSurface,
    surfaceContainer = AbyssSurfaceElevated,
    surfaceContainerHigh = AbyssSurfaceHigh,
    surfaceContainerHighest = ColorMixHighDark,
    outline = AbyssOutline,
    outlineVariant = AbyssOutlineSubtle
)

private val SkimLightColorScheme = lightColorScheme(
    primary = TealPrimaryLight,
    onPrimary = TealOnPrimaryLight,
    primaryContainer = TealContainerLight,
    onPrimaryContainer = TealOnContainerLight,
    secondary = OceanSecondaryLight,
    onSecondary = OceanOnSecondaryLight,
    secondaryContainer = OceanContainerLight,
    onSecondaryContainer = OceanOnContainerLight,
    tertiary = AmberOnTertiary,
    onTertiary = FrostSurface,
    tertiaryContainer = AmberOnContainer,
    onTertiaryContainer = AmberOnTertiary,
    background = FrostBackground,
    onBackground = InkPrimaryLight,
    surface = FrostSurface,
    onSurface = InkPrimaryLight,
    surfaceVariant = FrostSurfaceElevated,
    onSurfaceVariant = InkSecondaryLight,
    surfaceContainerLowest = FrostSurface,
    surfaceContainerLow = FrostBackground,
    surfaceContainer = FrostSurfaceElevated,
    surfaceContainerHigh = FrostSurfaceHigh,
    outline = FrostOutline,
    outlineVariant = FrostSurfaceHigh
)

val SkimShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun SkimTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) SkimDarkColorScheme else SkimLightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = SkimShapes,
        content = content
    )
}
