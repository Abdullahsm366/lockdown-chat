package chat.lockdown.app

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The screens once more in a language that runs from right to left
class ArabicDevicesScreensTest : DevicesScreensTest() { override val language = "ar" }
class ArabicHelpScreensTest : HelpScreensTest() { override val language get() = "ar" }
class ArabicLockScreensTest : LockScreensTest() { override val language = "ar" }
class ArabicProblemsScreensTest : ProblemsScreensTest() { override val language = "ar" }
class ArabicPttScreensTest : PttScreensTest() { override val language get() = "ar" }
class ArabicScreensTest : ScreensTest() { override val language get() = "ar" }

/** Every language has every text, with the same places to fill in, and its own legal pages. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LanguagesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val holes = Regex("%(\\d\\$)?[sd]")
    private fun marks(s: String) = holes.findAll(s).map { it.value }.toSortedSet()
    private val same = setOf("author", "app_name")

    @Test fun texts() {
        val en = Lang.wrap(context, "en")
        for (l in Lang.all - "en") {
            val own = Lang.wrap(context, l)
            val wrong = R.string::class.java.fields.filter { it.declaringClass == R.string::class.java }.mapNotNull { f ->
                val id = f.getInt(null)
                val a = en.getString(id); val b = own.getString(id)
                f.name.takeIf { marks(a) != marks(b) || a == b && a.length > 24 && it !in same }
            }
            assertEquals("$l: missing or with other marks", emptyList<String>(), wrong)
        }
    }

    @Test fun counts() = Lang.all.forEach { l ->
        val r = Lang.wrap(context, l).resources
        for (f in R.plurals::class.java.fields) for (n in listOf(0, 1, 2, 3, 11, 100)) assertTrue("$l ${f.name}", r.getQuantityString(f.getInt(null), n, n).isNotBlank())
    }

    @Test fun legal() {
        fun doc(f: String) = JSONObject(context.assets.open(f).bufferedReader().readText())
        val en = doc("legal.json")
        for (l in Lang.all - "en") for (d in listOf("privacy", "terms")) {
            val a = en.getJSONObject(d).getJSONArray("sections"); val b = doc("legal-$l.json").getJSONObject(d).getJSONArray("sections")
            assertEquals("$l $d", a.length(), b.length())
            for (i in 0 until a.length()) assertEquals("$l $d $i", a.getJSONObject(i).getJSONArray("blocks").length(), b.getJSONObject(i).getJSONArray("blocks").length())
        }
    }
}
