package chat.lockdown.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import chat.lockdown.core.Journal
import chat.lockdown.core.Maker
import chat.lockdown.core.ProblemReport
import java.io.File

/** Errors of the app go into the journal on this phone, from any thread. The journal takes only the code, the class, the number and the place in the source. */
object Faults {
    @Volatile var journal: Journal? = null; private set

    val maker by lazy {
        val model = ProblemReport.clean(Build.MODEL.orEmpty(), 60); val by = ProblemReport.clean(Build.MANUFACTURER.orEmpty(), 30).replaceFirstChar { it.uppercase() }
        Maker("android", BuildConfig.VERSION_NAME, "${BuildConfig.VERSION_CODE}", ProblemReport.clean("Android ${Build.VERSION.RELEASE}", 40), ProblemReport.clean(if (model.startsWith(by, true)) model else "$by $model", 60),
            when (Build.SUPPORTED_ABIS.firstOrNull()) { "arm64-v8a" -> "arm64"; "armeabi-v7a", "armeabi" -> "arm"; "x86_64" -> "x64"; "x86" -> "x86"; else -> null })
    }

    /** First thing when the app starts. The handler that was there before still ends the app. */
    fun begin(ctx: Context) {
        if (journal != null) return
        val j = Journal(File(ctx.noBackupFilesDir, "problems.json"), maker, System::currentTimeMillis); journal = j
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> try { j.crash(e, number(e)) } catch (_: Throwable) {}; before?.uncaughtException(t, e) }
        if (Build.VERSION.SDK_INT >= 30) Thread({ try { exits(ctx, j) } catch (_: Exception) {} }, "exits").start()
    }

    /** What only the system saw. Its description and trace are not read, because they hold more than the reason. */
    @androidx.annotation.RequiresApi(30)
    private fun exits(ctx: Context, j: Journal) {
        // An end from before the update belongs to another version
        val from = maxOf(j.lastExit, ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime)
        val l = ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 16).filter { it.timestamp > from }
        l.sortedBy { it.timestamp }.forEach { x -> when (x.reason) {
            ApplicationExitInfo.REASON_ANR -> j.note("hang", "app", at = x.timestamp)
            ApplicationExitInfo.REASON_CRASH_NATIVE -> j.note("crash", "app.native", num = x.status.toLong(), at = x.timestamp)
            ApplicationExitInfo.REASON_LOW_MEMORY -> j.note("killed", "app.memory", at = x.timestamp)
        } }
        l.maxOfOrNull { it.timestamp }?.let(j::exitsSeen)
    }

    /** [code] is fixed in the source. [text] is for the phone's own technical log only. */
    fun note(code: String, text: String, e: Throwable? = null) { Log.w("lockdown", text, e); journal?.note("error", code, e, number(e)) }

    private fun number(e: Throwable?): Long = generateSequence(e) { it.cause }.take(10).firstNotNullOfOrNull { when (it) {
        is android.system.ErrnoException -> it.errno; is android.media.MediaCodec.CodecException -> it.errorCode; is androidx.media3.transformer.ExportException -> it.errorCode; else -> null
    } }?.toLong() ?: 0
}
