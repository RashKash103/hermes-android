package io.github.rashkash103.hermes.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialExpressiveTheme
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

// Fallback scheme (Material Theme Builder, source #00668B) for previews and when
// dynamic color is turned off. On devices the wallpaper scheme is used.
private val Light = lightColorScheme(
  primary = Color(0xFF00668A), onPrimary = Color(0xFFFFFFFF),
  primaryContainer = Color(0xFFC4E7FF), onPrimaryContainer = Color(0xFF004C69),
  secondary = Color(0xFF4E616D), onSecondary = Color(0xFFFFFFFF),
  secondaryContainer = Color(0xFFD1E5F4), onSecondaryContainer = Color(0xFF364954),
  tertiary = Color(0xFF615A7C), onTertiary = Color(0xFFFFFFFF),
  tertiaryContainer = Color(0xFFE7DEFF), onTertiaryContainer = Color(0xFF494263),
  error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF),
  errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF93000A),
  background = Color(0xFFF6FAFE), onBackground = Color(0xFF171C1F),
  surface = Color(0xFFF6FAFE), onSurface = Color(0xFF171C1F),
  surfaceVariant = Color(0xFFDCE3E9), onSurfaceVariant = Color(0xFF41484D),
  outline = Color(0xFF71787D), outlineVariant = Color(0xFFC0C7CD),
  inverseSurface = Color(0xFF2C3134), inverseOnSurface = Color(0xFFEDF1F5), inversePrimary = Color(0xFF7FD0FF),
  surfaceDim = Color(0xFFD6DADF), surfaceBright = Color(0xFFF6FAFE),
  surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF0F4F8),
  surfaceContainer = Color(0xFFEAEEF2), surfaceContainerHigh = Color(0xFFE4E9ED),
  surfaceContainerHighest = Color(0xFFDFE3E7),
)

private val Dark = darkColorScheme(
  primary = Color(0xFF7FD0FF), onPrimary = Color(0xFF00344A),
  primaryContainer = Color(0xFF004C69), onPrimaryContainer = Color(0xFFC4E7FF),
  secondary = Color(0xFFB5C9D7), onSecondary = Color(0xFF20333E),
  secondaryContainer = Color(0xFF364954), onSecondaryContainer = Color(0xFFD1E5F4),
  tertiary = Color(0xFFCBC1E9), onTertiary = Color(0xFF332C4C),
  tertiaryContainer = Color(0xFF494263), onTertiaryContainer = Color(0xFFE7DEFF),
  error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
  errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
  background = Color(0xFF0F1417), onBackground = Color(0xFFDFE3E7),
  surface = Color(0xFF0F1417), onSurface = Color(0xFFDFE3E7),
  surfaceVariant = Color(0xFF41484D), onSurfaceVariant = Color(0xFFC0C7CD),
  outline = Color(0xFF8A9297), outlineVariant = Color(0xFF41484D),
  inverseSurface = Color(0xFFDFE3E7), inverseOnSurface = Color(0xFF2C3134), inversePrimary = Color(0xFF00668A),
  surfaceDim = Color(0xFF0F1417), surfaceBright = Color(0xFF353A3D),
  surfaceContainerLowest = Color(0xFF0A0F12), surfaceContainerLow = Color(0xFF171C1F),
  surfaceContainer = Color(0xFF1B2023), surfaceContainerHigh = Color(0xFF262B2E),
  surfaceContainerHighest = Color(0xFF303538),
)

private val HermesShapes = Shapes(
  extraSmall = RoundedCornerShape(6.dp),
  small = RoundedCornerShape(10.dp),
  medium = RoundedCornerShape(16.dp),
  large = RoundedCornerShape(24.dp),
  extraLarge = RoundedCornerShape(32.dp),
)

/** Monospace for commands and tool output. */
val CodeStyle = TextStyle(fontFamily = FontFamily.Monospace)

@Composable
fun HermesTheme(
  darkTheme: Boolean = isSystemInDarkTheme(),
  dynamicColor: Boolean = true,
  /** Hermes' skin accent: when set, the scheme is built from it instead of the wallpaper. */
  seed: Color? = null,
  content: @Composable () -> Unit,
) {
  // Previews and screenshot tests use the fixed scheme so their output is stable.
  val useDynamic = dynamicColor && !LocalInspectionMode.current
  val colorScheme = when {
    seed != null -> dynamicColorScheme(seedColor = seed, isDark = darkTheme, style = PaletteStyle.Fidelity)
    useDynamic && darkTheme -> dynamicDarkColorScheme(LocalContext.current)
    useDynamic -> dynamicLightColorScheme(LocalContext.current)
    darkTheme -> Dark
    else -> Light
  }
  MaterialExpressiveTheme(
    colorScheme = colorScheme,
    motionScheme = MotionScheme.expressive(),
    shapes = HermesShapes,
    typography = Typography(),
    content = content,
  )
}
