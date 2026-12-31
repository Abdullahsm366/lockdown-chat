package chat.lockdown.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Brand values are in BrandColors.kt. This maps them to Material and adds the design tokens. */
val LocalBrand = staticCompositionLocalOf { LightBrandColors }
class Tints(val wifi: Color, val bluetooth: Color, val server: Color, val warnBg: Color, val warnText: Color, val badBg: Color)
val LightTints = Tints(Color(0xFFD3EFEB), Color(0xFFE4E3FA), LightBrandColors.bubbleMine, Color(0xFFFFEBC2), Color(0xFF6B4500), Color(0xFFFCE4E9))
val DarkTints = Tints(Color(0xFF0F3F4A), Color(0xFF2C2B5E), DarkBrandColors.bubbleMine, Color(0xFF463208), DarkBrandColors.warning, Color(0xFF451A2A))
val LocalTints = staticCompositionLocalOf { LightTints }

/** The night sky behind the radar and the welcome page. The same in both themes. */
/** Colour of the clock and the signs at the top of the phone. Set by each page with its own background; the page's going puts the theme's choice back. */
@Composable
fun TopSigns(light: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    if (view.isInEditMode) return
    val usual = androidx.compose.foundation.isSystemInDarkTheme()
    androidx.compose.runtime.DisposableEffect(light, usual) {
        var c = view.context; while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val bars = (c as? android.app.Activity)?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        bars?.isAppearanceLightStatusBars = !light
        onDispose { bars?.isAppearanceLightStatusBars = !usual }
    }
}

object Field { private val d = DarkBrandColors
    val bg = d.skyTop; val low = lerp(d.skyTop, d.skyBottom, .5f); val raised = d.surfaceRaised; val text = d.onSky; val soft = Color(0xFFD6E8F5); val glow = d.onSky
    val wifi = d.wifi; val bluetooth = d.bluetooth; val server = d.server; val ink = d.bg
    val sky = Brush.verticalGradient(listOf(bg, low)) }

val Heading = FontFamily(Font(R.font.alexandria_semibold, FontWeight.SemiBold), Font(R.font.alexandria_bold, FontWeight.Bold))
val Body = FontFamily(Font(R.font.vazirmatn_regular, FontWeight.Normal), Font(R.font.vazirmatn_medium, FontWeight.Medium), Font(R.font.vazirmatn_bold, FontWeight.Bold))

fun head(size: Int, line: Int, w: FontWeight = FontWeight.SemiBold) = TextStyle(fontFamily = Heading, fontWeight = w, fontSize = size.sp, lineHeight = line.sp)
private fun text(size: Int, line: Int, w: FontWeight = FontWeight.Normal) = TextStyle(fontFamily = Body, fontWeight = w, fontSize = size.sp, lineHeight = line.sp)

private val Type = Typography(
    displaySmall = head(34, 46, FontWeight.Bold), headlineMedium = head(25, 36, FontWeight.Bold), headlineSmall = head(23, 34, FontWeight.Bold),
    titleLarge = head(21, 32), titleMedium = head(17, 26), titleSmall = text(16, 24, FontWeight.Bold),
    bodyLarge = text(16, 26), bodyMedium = text(15, 24), bodySmall = text(14, 21),
    labelLarge = head(17, 26), labelMedium = text(14, 20, FontWeight.Medium), labelSmall = text(13, 18, FontWeight.Medium),
)

@Composable
fun LockdownTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val b = if (dark) DarkBrandColors else LightBrandColors
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = b.lamp, onPrimary = b.onLamp, primaryContainer = b.bubbleMine, onPrimaryContainer = b.ink, secondary = b.accent, onSecondary = b.bg,
        secondaryContainer = b.surfaceRaised, onSecondaryContainer = b.ink, background = b.bg, onBackground = b.ink, surface = b.bg, onSurface = b.ink,
        surfaceVariant = b.surfaceRaised, onSurfaceVariant = b.inkSoft, surfaceContainerLowest = b.surface, surfaceContainerLow = b.surface, surfaceContainer = b.surface,
        surfaceContainerHigh = b.surfaceRaised, surfaceContainerHighest = b.surfaceRaised, outline = b.outline, outlineVariant = b.divider,
        error = b.danger, onError = b.bg, surfaceTint = Color.Transparent,
    )
    CompositionLocalProvider(LocalBrand provides b, LocalTints provides if (dark) DarkTints else LightTints) {
        MaterialTheme(colorScheme = scheme, typography = Type) { CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides Type.bodyLarge, LocalContentColor provides b.ink, content = content) }
    }
}
