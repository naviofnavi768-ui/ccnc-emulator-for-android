package org.ccncemu.android.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat

private val Dark = darkColorScheme(
    primary = Color(0xFF7CC7EC), onPrimary = Color(0xFF00344A),
    primaryContainer = Color(0xFF134C66), onPrimaryContainer = Color(0xFFC5E8FA),
    secondary = Color(0xFFB4CAD6), onSecondary = Color(0xFF1F333D),
    secondaryContainer = Color(0xFF263B46), onSecondaryContainer = Color(0xFFD0E6F2),
    tertiary = Color(0xFFFFB95C), onTertiary = Color(0xFF462A00),
    tertiaryContainer = Color(0xFF5A3C0B), onTertiaryContainer = Color(0xFFFFDDB3),
    background = Color(0xFF0C1318), onBackground = Color(0xFFDFE4E8),
    surface = Color(0xFF0C1318), onSurface = Color(0xFFDFE4E8),
    surfaceVariant = Color(0xFF3D484E), onSurfaceVariant = Color(0xFFBCC8CF),
    surfaceContainerLowest = Color(0xFF070D11), surfaceContainerLow = Color(0xFF141C21),
    surfaceContainer = Color(0xFF182025), surfaceContainerHigh = Color(0xFF222B30),
    surfaceContainerHighest = Color(0xFF2D363B),
    outline = Color(0xFF879299), outlineVariant = Color(0xFF3D484E),
)

private val Light = lightColorScheme(
    primary = Color(0xFF14658A), onPrimary = Color.White,
    primaryContainer = Color(0xFFC5E7FA), onPrimaryContainer = Color(0xFF004C6A),
    secondary = Color(0xFF4E616C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD1E6F2), onSecondaryContainer = Color(0xFF364954),
    tertiary = Color(0xFF855400), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDDB7), onTertiaryContainer = Color(0xFF653E00),
    background = Color(0xFFF6FAFD), onBackground = Color(0xFF181C1F),
    surface = Color(0xFFF6FAFD), onSurface = Color(0xFF181C1F),
    surfaceVariant = Color(0xFFDCE4E9), onSurfaceVariant = Color(0xFF40484D),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F4F8),
    surfaceContainer = Color(0xFFEAEEF2), surfaceContainerHigh = Color(0xFFE5E9EC),
    surfaceContainerHighest = Color(0xFFDFE3E7),
    outline = Color(0xFF70787D), outlineVariant = Color(0xFFC0C8CD),
)

@Composable
fun CcncTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val window = LocalActivity.current?.window
    if (window != null) SideEffect {
        // The icons of the system bars, which are drawn on top of the app's background.
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.isAppearanceLightStatusBars = !dark
        bars.isAppearanceLightNavigationBars = !dark
    }
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
