package org.freeosintmaper.localdpibypass.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LocalDpiColors = darkColorScheme(
    primary = Color(0xFF65E6C3),
    onPrimary = Color(0xFF06251D),
    secondary = Color(0xFF9BB9FF),
    background = Color(0xFF0B1220),
    surface = Color(0xFF121D2E),
    surfaceVariant = Color(0xFF1C2A3D),
    onBackground = Color(0xFFE7EEF8),
    onSurface = Color(0xFFE7EEF8),
    onSurfaceVariant = Color(0xFFB6C3D4),
    error = Color(0xFFFF8B8B)
)

@Composable
fun LocalDpiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LocalDpiColors,
        content = content
    )
}
