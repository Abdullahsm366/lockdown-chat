package chat.lockdown.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val node by lazy { Node.of(this) }
    private val actions by lazy { NodeActions(node, this) }
    private val lang by lazy { MutableStateFlow(Lang.current(this)) }
    private val chatRequest = MutableStateFlow<String?>(null)
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { node.start() }

    private var afterCallPermissions: ((Boolean) -> Unit)? = null
    private val askCall = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { afterCallPermissions?.also { afterCallPermissions = null }?.let(::proceed) }
    private fun has(p: String) = checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
    /** Without a microphone there is no call. Without a camera it goes on with voice. */
    private fun proceed(go: (Boolean) -> Unit) {
        if (has(Manifest.permission.RECORD_AUDIO)) go(wantVideo && has(Manifest.permission.CAMERA))
        else android.widget.Toast.makeText(this, Lang.wrap(this).getString(R.string.need_mic), android.widget.Toast.LENGTH_LONG).show()
    }
    private var wantVideo = false
    private var askedMicAt = 0L
    /** An answer that comes at once means Android no longer shows the question, so the phone's settings open instead. */
    private val askTalk = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok && android.os.SystemClock.elapsedRealtime() - askedMicAt < 400) actions.settings(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }
    fun askMic() { askedMicAt = android.os.SystemClock.elapsedRealtime(); askTalk.launch(Manifest.permission.RECORD_AUDIO) }
    private var afterCamera: (() -> Unit)? = null
    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> val go = afterCamera; afterCamera = null
        if (ok) go?.invoke() else android.widget.Toast.makeText(this, Lang.wrap(this).getString(R.string.need_camera), android.widget.Toast.LENGTH_LONG).show() }
    /** An app that can use the camera itself may not open the camera app without the same permission. */
    fun withCamera(go: () -> Unit) { if (has(Manifest.permission.CAMERA)) go() else { afterCamera = go; askCamera.launch(Manifest.permission.CAMERA) } }
    private var afterLink: (() -> Unit)? = null
    private val askLink = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { node.start(); afterLink?.also { afterLink = null }?.invoke() }
    fun withPermissions(needs: List<String>, go: () -> Unit) {
        // Android gives the exact location only together with the approximate one
        val missing = (if (Manifest.permission.ACCESS_FINE_LOCATION in needs) needs + Manifest.permission.ACCESS_COARSE_LOCATION else needs).filterNot(::has)
        if (missing.isEmpty()) go() else { afterLink = go; askLink.launch(missing.toTypedArray()) }
    }
    /** @param silent after the user answers, wait for another tap instead of going on */
    fun withCallPermissions(video: Boolean, silent: Boolean = false, go: (Boolean) -> Unit) {
        wantVideo = video
        val missing = listOfNotNull(Manifest.permission.RECORD_AUDIO, if (video) Manifest.permission.CAMERA else null, if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null).filterNot(::has)
        if (missing.isEmpty()) proceed(go) else { afterCallPermissions = if (silent) { _ -> } else go; askCall.launch(missing.toTypedArray()) }
    }

    /** An incoming call may light the locked screen, as any phone call does. Nothing else does. */
    fun overLock(on: Boolean) { if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(on); setTurnScreenOn(on) } }
    /** Over the phone's own lock only a call shows. */
    private var phoneLocked by mutableStateOf(false)
    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); phoneLocked = actions.phoneLocked() }
    private fun answerFrom(i: Intent) { if (i.getStringExtra(Notices.EXTRA_ACCEPT) == Notices.OWN) { i.removeExtra(Notices.EXTRA_ACCEPT); actions.accept(node.state.value.call?.video != true) } }

    private var afterOwner: ((OwnerAnswer) -> Unit)? = null
    private val askPhone = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> afterOwner?.also { afterOwner = null }?.invoke(if (r.resultCode == RESULT_OK) OwnerAnswer.YES else OwnerAnswer.NO) }
    fun askOwner(done: (OwnerAnswer) -> Unit) {
        val k = getSystemService(android.app.KeyguardManager::class.java)
        @Suppress("DEPRECATION") val i = if (k.isDeviceSecure) k.createConfirmDeviceCredentialIntent(null, null) else null
        if (i == null) done(OwnerAnswer.NO_LOCK) else { afterOwner = done; askPhone.launch(i) }
    }
    private var secret = false; private var covered = false
    fun secret(on: Boolean) { secret = on; cover(covered) }
    /** With the lock on, the list of recent apps shows nothing of this one. Before Android 13 that also stops screenshots. */
    private fun cover(on: Boolean) {
        covered = on
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!on)
        if (secret || on && Build.VERSION.SDK_INT < 33) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        if (b == null) { chatRequest.value = intent.getStringExtra(Notices.EXTRA_CHAT); answerFrom(intent) }
        setContent {
            val s by node.state.collectAsState()
            LaunchedEffect(s.myName != null, s.paused) { if (s.myName != null && !s.paused) NodeService.start(this@MainActivity) }
            LaunchedEffect(s.call != null) { if (s.call != null) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val l by lang.collectAsState()
            val lock = if (s.loaded) node.gate?.view ?: LockView() else LockView()
            LaunchedEffect(lock.on) { cover(lock.on) }
            // The phone's own lock may close while a call is shown
            LaunchedEffect(s.call != null) { while (s.call != null) { kotlinx.coroutines.delay(300); phoneLocked = actions.phoneLocked() } }
            Localized(l) { LockdownTheme { Root(s, l, actions, node.db, chatRequest, node, lock, phoneLocked) } }
        }
    }

    fun setLanguage(l: String) { Lang.set(this, l); lang.value = l; Notices.renew(this); node.start() }

    private fun nearby() = buildList {
        if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT); add(Manifest.permission.BLUETOOTH_ADVERTISE) }
        else add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
    private val location = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    fun askConnection() = ask.launch(nearby().toTypedArray())
    fun askWifiList() = ask.launch(location.toTypedArray())
    fun askAll() = ask.launch((nearby() + location + if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()).distinct().toTypedArray())

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.getStringExtra(Notices.EXTRA_CHAT)?.let { chatRequest.value = it }; answerFrom(i) }
    override fun onStart() { super.onStart(); node.foreground = true; phoneLocked = actions.phoneLocked(); node.gate?.back() }
    override fun onResume() { super.onResume(); phoneLocked = actions.phoneLocked(); node.gate?.let { it.refresh(); if (node.state.value.call == null) it.ask(this) } }
    override fun onStop() { super.onStop(); node.foreground = false; node.endVoice(false); node.talk { letGo(true) }; node.setRadar(false); node.link { it.hidden() }; if (!isChangingConfigurations) node.gate?.run { stopAsking(); away() } }
}
