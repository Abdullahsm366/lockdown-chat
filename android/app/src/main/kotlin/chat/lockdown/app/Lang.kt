package chat.lockdown.app

import android.content.Context
import android.content.res.Configuration
import android.text.TextUtils
import android.view.View
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import java.util.Locale

/** English, plus any language the build includes. Follows the phone's language until the user picks one. */
object Lang {
    val all = BuildConfig.LANGUAGES.split(',')
    fun rtl(l: String) = TextUtils.getLayoutDirectionFromLocale(Locale.forLanguageTag(l)) == View.LAYOUT_DIRECTION_RTL
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("ui", Context.MODE_PRIVATE)
    fun current(c: Context): String = prefs(c).getString("lang", null)
?.takeIf { it in all }
        ?: c.applicationContext.resources.configuration.locales[0].language.takeIf { it in all } ?: "en"
    fun set(c: Context, l: String) = prefs(c).edit().putString("lang", l).apply()
    fun wrap(c: Context, l: String = current(c)): Context =
        // One digit shape (0-9) on every screen, so times match safety numbers and network addresses
        c.createConfigurationContext(Configuration(c.resources.configuration).apply { val t = Locale.forLanguageTag("$l-u-nu-latn"); setLocale(t); setLayoutDirection(t) })
}

/** Switches language and direction at once, without restarting the screen. */
@Composable
fun Localized(lang: String, content: @Composable () -> Unit) {
    val base = LocalContext.current
    val res = remember(lang, base) { Lang.wrap(base, lang) }
    CompositionLocalProvider(
        LocalConfiguration provides res.resources.configuration, LocalStrings provides res,
        LocalLayoutDirection provides if (Lang.rtl(lang)) LayoutDirection.Rtl else LayoutDirection.Ltr, content = content,
    )
}

/** Context for strings only. LocalContext stays the activity, for permission requests. */
val LocalStrings = staticCompositionLocalOf<Context?> { null }

@Composable
fun str(id: Int, vararg a: Any): String =
    // With nothing to fill in, the text comes as it is: formatting it would fail on a "%1$s" that is filled in later
    if (a.isEmpty()) LocalStrings.current?.getString(id) ?: stringResource(id) else LocalStrings.current?.getString(id, *a) ?: stringResource(id, *a)
