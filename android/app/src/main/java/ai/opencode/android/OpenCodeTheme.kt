package ai.opencode.android

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun OpenCodeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFFC2A8FF),
            onPrimary = Color(0xFF24134B),
            primaryContainer = Color(0xFF352650),
            onPrimaryContainer = Color(0xFFE9DDFF),
            secondary = Color(0xFFBEC5D8),
            background = Color(0xFF0C0B0F),
            onBackground = Color(0xFFF2F0F5),
            surface = Color(0xFF141318),
            onSurface = Color(0xFFF2F0F5),
            surfaceVariant = Color(0xFF211F27),
            onSurfaceVariant = Color(0xFFC9C4D0),
            outline = Color(0xFF494550),
            error = Color(0xFFFFB4AB),
        ),
        shapes = Shapes(
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(18.dp),
            large = RoundedCornerShape(24.dp),
        ),
        content = content,
    )
}
