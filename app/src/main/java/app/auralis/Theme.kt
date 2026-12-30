package app.auralis

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val Dark = darkColorScheme(
    primary = Color(Palette.PRIMARY), onPrimary = Color(Palette.ON_PRIMARY),
    primaryContainer = Color(Palette.SELECTED), onPrimaryContainer = Color(Palette.ON_SELECTED),
    secondary = Color(Palette.SECONDARY), secondaryContainer = Color(Palette.SECONDARY_BG), onSecondaryContainer = Color(Palette.TEXT),
    tertiary = Color(Palette.WARNING), error = Color(Palette.ERROR),
    background = Color(Palette.BG), onBackground = Color(Palette.TEXT), surface = Color(Palette.SURFACE), onSurface = Color(Palette.TEXT),
    surfaceVariant = Color(Palette.HIGH), onSurfaceVariant = Color(Palette.SUBTEXT),
    surfaceContainerLowest = Color(Palette.LOWEST), surfaceContainerLow = Color(Palette.LOW), surfaceContainer = Color(Palette.CONTAINER),
    surfaceContainerHigh = Color(Palette.HIGH), surfaceContainerHighest = Color(Palette.HIGHEST),
    outline = Color(Palette.OUTLINE), outlineVariant = Color(Palette.DIVIDER))

private val LocalDark = staticCompositionLocalOf { true }
object StatusColors {
    val success @Composable get() = if (LocalDark.current) Color(Palette.SUCCESS) else Color(0xFF146C2E)
    val warning @Composable get() = if (LocalDark.current) Color(Palette.WARNING) else Color(0xFF8A5100)
    val info @Composable get() = MaterialTheme.colorScheme.primary
    val error @Composable get() = MaterialTheme.colorScheme.error
}

@Composable
private fun Color.slow() = animateColorAsState(this, tween(1200), label = "theme").value

@Composable
fun AuralisTheme(light: Boolean, content: @Composable () -> Unit) {
    val t = if (light) lightColorScheme() else Dark
    val scheme = t.copy(primary = t.primary.slow(), onPrimary = t.onPrimary.slow(), primaryContainer = t.primaryContainer.slow(),
        onPrimaryContainer = t.onPrimaryContainer.slow(), secondary = t.secondary.slow(), secondaryContainer = t.secondaryContainer.slow(),
        onSecondaryContainer = t.onSecondaryContainer.slow(), background = t.background.slow(), onBackground = t.onBackground.slow(),
        surface = t.surface.slow(), onSurface = t.onSurface.slow(), surfaceVariant = t.surfaceVariant.slow(), onSurfaceVariant = t.onSurfaceVariant.slow(),
        surfaceContainerLowest = t.surfaceContainerLowest.slow(), surfaceContainerLow = t.surfaceContainerLow.slow(),
        surfaceContainer = t.surfaceContainer.slow(), surfaceContainerHigh = t.surfaceContainerHigh.slow(),
        surfaceContainerHighest = t.surfaceContainerHighest.slow(), outline = t.outline.slow(), outlineVariant = t.outlineVariant.slow())
    CompositionLocalProvider(LocalDark provides !light) { MaterialTheme(colorScheme = scheme, content = content) }
}

@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer) { Column(Modifier.padding(8.dp), content = content) }
}
