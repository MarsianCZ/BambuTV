package cz.marsian.bambutv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

internal enum class CinemaTheme(
    val storageKey: String,
    val label: String,
    val background: Color,
    val surface: Color,
    val accent: Color,
) {
    COPPER("copper", "Copper", Color(0xFF181513), Color(0xFF29231F), Color(0xFFE5AC76)),
    IRIS("iris", "Iris", Color(0xFF15121E), Color(0xFF252032), Color(0xFFB7A0ED)),
    CORAL("coral", "Coral", Color(0xFF191719), Color(0xFF2B2528), Color(0xFFF58C83)),
    GLACIER("glacier", "Glacier", Color(0xFF111B26), Color(0xFF1D2C3B), Color(0xFF8AC9EF)),
    MINT("mint", "Mint", Color(0xFF0B1118), Color(0xFF17222D), Color(0xFF6AD6A2));

    companion object {
        val default = COPPER

        fun fromStorage(key: String?) = entries.firstOrNull { it.storageKey == key } ?: default
    }
}

private val CinemaText = Color(0xFFF2F5F7)
private val CinemaMuted = Color(0xFFAAB7C2)
internal val AppConnected = Color(0xFF6AD6A2)
internal val AppWarning = Color(0xFFF0C36A)
internal val AppError = Color(0xFFFF827A)
internal val CameraMatte = Color.Black

@Composable
internal fun Cinema(theme: CinemaTheme, content: @Composable () -> Unit) {
    val colors = remember(theme) {
        darkColorScheme(
            primary = theme.accent,
            onPrimary = theme.background,
            primaryContainer = theme.surface,
            onPrimaryContainer = CinemaText,
            background = theme.background,
            onBackground = CinemaText,
            surface = theme.surface,
            surfaceVariant = theme.surface,
            onSurface = CinemaText,
            onSurfaceVariant = CinemaMuted,
            inverseSurface = theme.accent,
            inverseOnSurface = theme.background,
            error = AppError,
            onError = theme.background,
        )
    }
    MaterialTheme(colorScheme = colors, content = content)
}

internal val AppBackground: Color @Composable get() = MaterialTheme.colorScheme.background
internal val AppSurface: Color @Composable get() = MaterialTheme.colorScheme.surface
internal val AppText: Color @Composable get() = MaterialTheme.colorScheme.onSurface
internal val AppMuted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val AppAccent: Color @Composable get() = MaterialTheme.colorScheme.primary
