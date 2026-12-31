package chat.lockdown.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import chat.lockdown.core.AppRelease
import chat.lockdown.core.BlobHttp
import chat.lockdown.core.Bytes
import chat.lockdown.core.Crypto
import chat.lockdown.core.ReleaseHttp
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

enum class UpdatePhase { FOUND, WAITING, MOVING, READY, INSTALLING }

/** A newer version that the user can take. */
data class UpdateView(val version: String, val notes: String, val size: Long, val phase: UpdatePhase, val done: Long = 0, val problem: Int? = null)

/**
 * Finds newer versions on the server, fetches one when the user asks, and hands it to Android, which asks once more
 * before it installs. It also gives this phone's version to servers that have an older one, so an update spreads
 * between houses that are not linked. All the work runs on its own thread.
 */
class Updater(private val ctx: Context, private val busy: () -> Boolean, private val changed: () -> Unit) {
    private val exec = Executors.newSingleThreadScheduledExecutor { r -> Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "updates") }
    private val dir = File(ctx.filesDir, "updates")
    /** The signed text of the version that is installed now, if this phone ever saw it. */
    private val mineText = File(dir, "installed.json")
    private val nextText = File(dir, "next.json")
    @Volatile var view: UpdateView? = null; private set
    @Volatile private var server: ReleaseHttp? = null
    private var next: AppRelease? = null
    private var wanted = false
    private var checked = false

    private fun <T> run(block: () -> T) = exec.execute { try { block() } catch (_: IOException) { } }
    private fun show(v: UpdateView?) { if (v != view) { view = v; changed() } }
    private fun show(phase: UpdatePhase, done: Long = 0, problem: Int? = null) = show(next?.run { UpdateView(version, notes, size, phase, done, problem) })
    private fun apk(a: AppRelease) = File(dir, "${a.sha256}.apk")
    private fun part(a: AppRelease) = File(dir, "${a.sha256}.part")

    /** Call when a session is ready, and with null when it ends. */
    fun server(s: ReleaseHttp?) { server = s; if (s != null) check() }

    fun check() = run {
        start()
        val s = server ?: return@run
        val found = s.latest()?.let { AppRelease.open(it) }?.takeIf { it.edition == BuildConfig.EDITION }
        if (found != null && found.code == BuildConfig.VERSION_CODE.toLong() && !mineText.exists() && found.matches(installed)) mineText.writeText(found.json)
        if (found != null && found.code > (next?.code ?: BuildConfig.VERSION_CODE.toLong())) {
            next?.let { apk(it).delete(); part(it).delete() }
            next = found; nextText.writeText(found.json)
            show(UpdatePhase.FOUND)
        }
        if (wanted) fetch()
        give(s, found)
    }

    private val installed get() = File(ctx.applicationInfo.sourceDir)

    /** Reads what an earlier run left. The version that was waiting may be the one that runs now. */
    private fun start() {
        if (checked) return
        checked = true
        dir.mkdirs()
        val left = nextText.takeIf { it.exists() }?.let { AppRelease.open(it.readText()) }
        if (left != null && left.code > BuildConfig.VERSION_CODE) { next = left; show(if (apk(left).exists()) UpdatePhase.READY else UpdatePhase.FOUND) }
        else {
            if (left != null && left.code == BuildConfig.VERSION_CODE.toLong() && left.matches(installed)) nextText.renameTo(mineText)
            dir.listFiles()?.filter { it != mineText }?.forEach { it.delete() }
        }
        // The text of a version before this one is of no use
        if (mineText.exists() && AppRelease.open(mineText.readText())?.code != BuildConfig.VERSION_CODE.toLong()) mineText.delete()
    }

    /** The user wants the newer version. The same button continues from wherever it stopped. */
    fun take() = run { start(); wanted = true; fetch() }

    private fun fetch() {
        val a = next ?: return
        if (!apk(a).exists()) {
            val s = server
            if (s == null || busy()) return show(UpdatePhase.WAITING, part(a).length())
            var shown = -1L
            show(UpdatePhase.MOVING, part(a).length())
            try {
                s.files.get(a.sha256, part(a), a.size) { at -> val p = at * 100 / a.size; if (p != shown) { shown = p; show(UpdatePhase.MOVING, at) }; !busy() }
            } catch (e: IOException) {
                exec.schedule({ if (wanted) take() }, 15, java.util.concurrent.TimeUnit.SECONDS)
                return show(UpdatePhase.WAITING, part(a).length())
            }
            if (!a.matches(part(a)) || !isOurs(part(a), a)) { part(a).delete(); wanted = false; return show(UpdatePhase.FOUND, problem = R.string.up_bad) }
            part(a).renameTo(apk(a))
        }
        wanted = false
        install(a)
    }

    /** The package must have the same maker's certificate as this app. Android checks this too, but later and with a vague message. */
    private fun isOurs(f: File, a: AppRelease): Boolean {
        val p = ctx.packageManager.getPackageArchiveInfo(f.path, FLAGS) ?: return false
        val me = ctx.packageManager.getPackageInfo(ctx.packageName, FLAGS)
        return p.packageName == ctx.packageName && code(p) == a.code && signers(p).isNotEmpty() && signers(p) == signers(me)
    }

    private fun install(a: AppRelease) {
        if (!ctx.packageManager.canRequestPackageInstalls()) return show(UpdatePhase.READY, problem = R.string.up_allow)
        show(UpdatePhase.INSTALLING)
        val pi = ctx.packageManager.packageInstaller
        pi.mySessions.forEach { try { pi.abandonSession(it.sessionId) } catch (_: SecurityException) { } }
        try {
            val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(ctx.packageName); setSize(a.size) })
            pi.openSession(id).use { s ->
                // Checked on the very bytes that Android gets
                val sum = java.security.MessageDigest.getInstance("SHA-256")
                s.openWrite("app", 0, a.size).use { out -> java.security.DigestInputStream(apk(a).inputStream(), sum).use { it.copyTo(out) }; s.fsync(out) }
                if (Bytes.hex(sum.digest()) != a.sha256) {
                    s.abandon(); apk(a).delete()
                    return show(UpdatePhase.FOUND, problem = R.string.up_bad)
                }
                val answer = Intent(ctx, InstallAnswer::class.java)
                // Android fills in the answer, so this one has to be mutable. It names our own receiver.
                s.commit(PendingIntent.getBroadcast(ctx, id, answer, PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender)
            }
        } catch (e: IOException) { show(UpdatePhase.READY, problem = R.string.e_space) }
    }

    /** Android's answer. It asks the user first, and closes the app when it installs. */
    fun answered(i: Intent) = run {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                show(UpdatePhase.READY)
                if (ask != null) try { ctx.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: android.content.ActivityNotFoundException) { show(UpdatePhase.READY, problem = R.string.up_failed) }
            }
            PackageInstaller.STATUS_SUCCESS -> { }
            PackageInstaller.STATUS_FAILURE_ABORTED -> show(UpdatePhase.READY)
            PackageInstaller.STATUS_FAILURE_STORAGE -> show(UpdatePhase.READY, problem = R.string.e_space)
            else -> show(UpdatePhase.READY, problem = R.string.up_failed)
        }
    }

    private fun give(s: ReleaseHttp, theirs: AppRelease?) {
        if (busy()) return
        // The newest that is complete here: one that waits to be installed, or the installed one itself
        val waiting = next?.takeIf { apk(it).exists() }
        val a = waiting ?: mineText.takeIf { it.exists() }?.let { AppRelease.open(it.readText()) } ?: return
        if (theirs != null && theirs.code >= a.code) return
        val f = if (waiting != null) apk(a) else installed
        val from = s.offer(a) ?: return
        if (a.matches(f)) s.files.put(a.sha256, f, from) { !busy() }
    }

    /** This app as a file, for another phone nearby. */
    fun copyToShare(then: (File) -> Unit) = run {
        val to = File(File(ctx.cacheDir, "new").apply { mkdirs() }, "lockdown-chat-${BuildConfig.VERSION_NAME}.apk")
        installed.copyTo(to, overwrite = true)
        then(to)
    }

    companion object {
        @Suppress("DEPRECATION") private val FLAGS = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        @Suppress("DEPRECATION") private fun code(p: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
        @Suppress("DEPRECATION") private fun signers(p: PackageInfo): Set<String> =
            (if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures).orEmpty().map { Bytes.hex(Crypto.sha256(it.toByteArray())) }.toSet()
        fun allow(c: Context) = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.fromParts("package", c.packageName, null))
    }
}

/** Receives Android's answer about an installation. */
class InstallAnswer : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { Node.of(c).updater.answered(i) } }

/** Starts the connection again after an update, so the person does not go silent until the app is opened. */
class AfterUpdate : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val wait = goAsync()
        // The first use after an update may encrypt the old database, which takes a while
        kotlin.concurrent.thread { try { if (Node.of(c).db["name"] != null && Node.of(c).db["paused"] != "1") NodeService.start(c) } catch (_: IllegalStateException) { /* Android refused; it starts with the app */ } finally { wait.finish() } }
    }
}
