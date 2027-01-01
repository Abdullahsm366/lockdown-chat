package chat.lockdown.app

import android.content.Intent
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.provider.Settings
import chat.lockdown.core.HelpKind
import chat.lockdown.core.HelpState
import chat.lockdown.core.Level
import chat.lockdown.core.OpenTo
import chat.lockdown.core.Recipient
import chat.lockdown.core.Reporting
import chat.lockdown.core.ServerInfo
import chat.lockdown.core.WifiShare

/** [NO_LOCK]: this phone has no screen lock to ask for. */
enum class OwnerAnswer { YES, NO, NO_LOCK }

/** What the UI can ask for. Separate from the implementation so tests can show screens without a device. */
interface Actions {
    fun setName(n: String) {}
    fun askConnection() {}
    fun askWifiList() {}
    fun askAll() {}
    fun radar(on: Boolean) {}
    fun visible(on: Boolean) {}
    /** Stops or starts all sending and receiving. */
    fun pause(on: Boolean) {}
    fun serverWay(on: Boolean) {}
    /** The app's lock, see [Gate]. A null number turns it off. */
    fun unlock(pin: String, done: (chat.lockdown.core.AppLock.Tried) -> Unit) {}
    fun lockWait(): Long = 0
    /** Whether the phone itself is locked. A call shows over that, and nothing else may. */
    fun phoneLocked() = false
    /** Whether a lock, the app's or the phone's, hides the pages. */
    fun covered() = false
    fun overPhoneLock(on: Boolean) {}
    /** Asks for the phone's own lock first, if it is locked. */
    fun pastPhoneLock(go: () -> Unit) = go()
    fun askTouch() {}
    fun setLock(pin: String?, done: () -> Unit) {}
    fun lockAfter(ms: Long) {}
    fun lockUsed(u: Used?) {}
    fun lockTalk(on: Boolean) {}
    fun answerLan(yes: Boolean) {}
    fun lockTouch(on: Boolean) {}
    /** Leaves one way on, see [Node.onlyWay]. */
    fun onlyWay(via: String?) {}
    fun relay(on: Boolean) {}
    fun language(l: String) {}
    fun openTo(v: OpenTo) {}
    fun hidden(on: Boolean) {}
    fun acceptPerson(id: String) {}
    fun refuse(id: String) {}
    fun undoRefusal(id: String) {}
    fun requestsSeen() {}
    /** One line of the call log, or all of it. */
    fun forgetCalls(id: String?) {}
    fun answerServer(yes: Boolean) {}
    fun startOver() {}
    /** Reports about errors of the app, see [Reports]. */
    /** [to] is the server that the screen named, for automatic sending. */
    fun reporting(m: Reporting, to: Recipient?) {}
    fun reportSite(on: Boolean) {}
    fun draftReport(done: (String) -> Unit) {}
    /** The question after a crash is on the screen. */
    fun crashShown() {}
    fun draftSeen(id: String) {}
    /** Without [to] it stays a draft. */
    fun keepReport(draft: String, note: String, site: Boolean, to: Recipient?) {}
    fun dropReport(draft: String) {}
    /** My devices, see [DeviceDesk]. */
    fun devices(what: DeviceDesk.() -> Unit) {}
    fun removeDevice(id: String) {}
    fun closeNews() {}
    fun stopJoining(from: String) {}
    /** Looks for servers before this phone has an account. */
    fun seekServers() {}
    /** Asks for the phone's own screen lock. */
    fun askOwner(done: (OwnerAnswer) -> Unit) {}
    fun recoveryCode(done: (String?) -> Unit) {}
    fun recover(text: String, done: (Boolean) -> Unit) {}
    /** What is on the screen must not end up in a picture. */
    fun secret(on: Boolean) {}
    fun publishHelp(kind: HelpKind, people: Int?, place: String, details: String, position: String?, done: (String?) -> Unit) {}
    fun changeHelp(key: String, state: HelpState, eta: Int? = null) {}
    fun offerHelp(key: String, on: Boolean, eta: Int?, text: String) {}
    fun hideHelp(key: String) {}
    fun keepHelpers(key: String, ids: Set<String>) {}
    fun helpSound(k: HelpKind, on: Boolean) {}
    fun helpSeen() {}
    fun setTime(ms: Long) {}
    /** Where this phone is, asked for one request. Null if it could not be found. */
    fun position(done: (String?) -> Unit) {}
    fun stopPosition() {}
    fun send(chat: String, text: String) {}
    fun resend(key: String) {}
    fun opened(chat: String?) {}
    fun read(chat: String) {}
    fun block(id: String, on: Boolean) {}
    fun deleteChat(id: String) {}
    fun connect(s: ServerInfo) {}
    fun forget(id: String) {}
    fun joinWifi(s: ServerInfo) {}
    fun settings(action: String) {}
    fun answerInvite(id: String, join: Boolean) {}
    fun sendWifi(chat: String, w: WifiShare) {}
    /** Remembers the network on this phone, so it is typed only once. */
    fun keepWifi(w: WifiShare) {}
    fun forgetWifi() {}
    fun joinShared(w: WifiShare) {}
    fun sendFile(chat: String, p: Picked) {}
    fun fetchFile(key: String) {}
    fun stopFile(key: String) {}
    fun camera(then: () -> Unit) {}
    /** Starts recording a voice message, or asks for the microphone first. */
    fun recordVoice(chat: String) {}
    fun endVoice(send: Boolean) {}
    fun playVoice(key: String) {}
    /** Push-to-talk, see [PttDesk]. */
    fun talk(what: PttDesk.() -> Unit) {}
    fun allowMic() {}
    fun voiceSpeed() {}
    fun call(id: String, video: Boolean) {}
    fun accept(voiceOnly: Boolean) {}
    fun hangUp() {}
    fun callLevel(l: Level) {}
    fun closeEnded() {}
    fun takeUpdate() {}
    fun allowInstall() {}
    fun shareApp() {}
    fun mute(on: Boolean) {}
    fun speaker(on: Boolean) {}
    /** Asks for the missing ones of [needs] first, then runs [go] on the engine thread, whatever the answer was. */
    fun link(needs: List<String> = emptyList(), go: (Links) -> Unit) {}
    /** Exchange by touching two phones, while its screen is open. */
    fun touchPhones(on: Boolean) {}
}

class NodeActions(private val node: Node, private val a: MainActivity) : Actions {
    override fun setName(n: String) = node.setName(n)
    override fun askConnection() = a.askConnection()
    override fun askWifiList() = a.askWifiList()
    override fun askAll() = a.askAll()
    override fun radar(on: Boolean) = node.setRadar(on)
    override fun visible(on: Boolean) = node.setVisible(on)
    override fun pause(on: Boolean) = node.setPaused(on)
    override fun serverWay(on: Boolean) = node.setServerWay(on)
    override fun unlock(pin: String, done: (chat.lockdown.core.AppLock.Tried) -> Unit) { node.gate?.open(pin, done) }
    override fun lockWait() = node.gate?.waitMs() ?: 0
    private val guard get() = a.getSystemService(android.app.KeyguardManager::class.java)
    override fun overPhoneLock(on: Boolean) = a.overLock(on)
    override fun phoneLocked() = guard?.isKeyguardLocked == true
    override fun covered() = node.covered
    override fun pastPhoneLock(go: () -> Unit) { if (!phoneLocked()) go() else guard?.requestDismissKeyguard(a, object : android.app.KeyguardManager.KeyguardDismissCallback() { override fun onDismissSucceeded() = go() }) }
    override fun askTouch() { node.gate?.ask(a) }
    override fun setLock(pin: String?, done: () -> Unit) { node.gate?.set(pin) { if (pin != null) Notices.forgetNames(a); done() } }
    override fun lockUsed(u: Used?) { node.gate?.used(u) }
    override fun lockTalk(on: Boolean) { node.gate?.talk(on) }
    override fun answerLan(yes: Boolean) = if (yes) a.withPermissions(Links.permissions(chat.lockdown.links.Via.LAN)) { node.answerLan(true) } else node.answerLan(false)
    override fun lockAfter(ms: Long) { node.gate?.after(ms) }
    override fun lockTouch(on: Boolean) { node.gate?.touch(on) }
    override fun onlyWay(via: String?) = if (via == null || via == Node.BLE || via == chat.lockdown.core.ServerClient.VIA) node.onlyWay(via) else a.withPermissions(Links.permissions(via)) { node.onlyWay(via) }
    override fun relay(on: Boolean) = node.setRelay(on)
    override fun openTo(v: OpenTo) = node.setOpenTo(v)
    override fun hidden(on: Boolean) = node.setHidden(on)
    override fun acceptPerson(id: String) = node.accept(id)
    override fun refuse(id: String) = node.refuse(id)
    override fun undoRefusal(id: String) = node.undoRefusal(id)
    override fun requestsSeen() = node.requestsSeen()
    override fun forgetCalls(id: String?) = node.forgetCalls(id)
    override fun answerServer(yes: Boolean) = node.answerServer(yes)
    override fun startOver() = node.startOver()
    override fun reporting(m: Reporting, to: Recipient?) = node.setReporting(m, to)
    override fun reportSite(on: Boolean) = node.setReportSite(on)
    override fun draftReport(done: (String) -> Unit) = node.draftReport { d -> a.runOnUiThread { done(d) } }
    override fun crashShown() { Faults.journal?.shown() }
    override fun draftSeen(id: String) = node.draftSeen(id)
    override fun keepReport(draft: String, note: String, site: Boolean, to: Recipient?) = node.keepReport(draft, note, site, to)
    override fun dropReport(draft: String) = node.dropReport(draft)
    override fun devices(what: DeviceDesk.() -> Unit) = node.onDevices(what)
    override fun removeDevice(id: String) = node.removeDevice(id)
    override fun closeNews() = node.closeNews()
    override fun stopJoining(from: String) = node.stopJoining(from)
    override fun seekServers() = a.withPermissions(if (Build.VERSION.SDK_INT >= 37) listOf(android.Manifest.permission.ACCESS_LOCAL_NETWORK) else emptyList()) { node.seek() }
    override fun askOwner(done: (OwnerAnswer) -> Unit) = a.askOwner(done)
    override fun recoveryCode(done: (String?) -> Unit) = node.recoveryCode { c -> a.runOnUiThread { done(c) } }
    override fun recover(text: String, done: (Boolean) -> Unit) = node.recover(text) { ok -> a.runOnUiThread { done(ok) } }
    override fun secret(on: Boolean) = a.secret(on)
    override fun language(l: String) = a.setLanguage(l)
    override fun publishHelp(kind: HelpKind, people: Int?, place: String, details: String, position: String?, done: (String?) -> Unit) = node.publishHelp(kind, people, place, details, position) { a.runOnUiThread { done(it) } }
    override fun changeHelp(key: String, state: HelpState, eta: Int?) = node.changeHelp(key, state, eta)
    override fun offerHelp(key: String, on: Boolean, eta: Int?, text: String) = node.offerHelp(key, on, eta, text)
    override fun hideHelp(key: String) = node.hideHelp(key)
    override fun keepHelpers(key: String, ids: Set<String>) = node.keepHelpers(key, ids)
    override fun helpSound(k: HelpKind, on: Boolean) = node.helpSound(k, on)
    override fun helpSeen() = Notices.helpSeen(a)
    override fun setTime(ms: Long) = node.setTime(ms)
    override fun position(done: (String?) -> Unit) = a.withPermissions(listOf(android.Manifest.permission.ACCESS_FINE_LOCATION)) { Place.find(a, done) }
    override fun stopPosition() = Place.stop()
    override fun send(chat: String, text: String) = node.send(chat, text)
    override fun resend(key: String) = node.resend(key)
    override fun opened(chat: String?) { node.openChat = chat }
    override fun read(chat: String) = node.markRead(chat)
    override fun block(id: String, on: Boolean) = node.setBlocked(id, on)
    override fun deleteChat(id: String) = node.deleteChat(id)
    override fun connect(s: ServerInfo) = node.connect(s)
    override fun forget(id: String) = node.forget(id)
    override fun answerInvite(id: String, join: Boolean) = node.answerInvite(id, join)
    override fun sendWifi(chat: String, w: WifiShare) = node.sendWifi(chat, w)
    override fun sendFile(chat: String, p: Picked) = node.sendFile(chat, p)
    override fun fetchFile(key: String) = node.fetchFile(key)
    override fun stopFile(key: String) = node.stopFile(key)
    override fun camera(then: () -> Unit) = a.withCamera(then)
    override fun keepWifi(w: WifiShare) = node.keepWifi(w)
    override fun forgetWifi() = node.forgetWifi()
    override fun joinShared(w: WifiShare) = join(w.ssid, w.pass.takeIf { w.sec != WifiShare.OPEN }, w.sec == WifiShare.SAE)
    override fun recordVoice(chat: String) = a.withCallPermissions(false, silent = true) { node.recordVoice(chat) }
    override fun endVoice(send: Boolean) = node.endVoice(send)
    override fun playVoice(key: String) = node.playVoice(key)
    override fun talk(what: PttDesk.() -> Unit) = node.talk(what)
    override fun allowMic() = a.askMic()
    override fun voiceSpeed() = node.voiceSpeed()
    override fun call(id: String, video: Boolean) = a.withCallPermissions(video) { v -> node.call(id, v) }
    override fun accept(voiceOnly: Boolean) = a.withCallPermissions(!voiceOnly) { v -> node.acceptCall(!v) }
    override fun hangUp() = node.hangUp()
    override fun callLevel(l: Level) = if (l == Level.VIDEO) a.withCallPermissions(true) { v -> node.callLevel(if (v) l else Level.VOICE) } else node.callLevel(l)
    override fun closeEnded() = node.closeEnded()
    override fun takeUpdate() { node.updater.take() }
    override fun allowInstall() { try { a.startActivity(Updater.allow(a)) } catch (_: android.content.ActivityNotFoundException) {} }
    override fun shareApp() { node.updater.copyToShare { f -> a.runOnUiThread {
        val uri = androidx.core.content.FileProvider.getUriForFile(a, a.packageName + ".files", f)
        val i = Intent(Intent.ACTION_SEND).setType("application/vnd.android.package-archive").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri(null, uri)
        try { a.startActivity(Intent.createChooser(i, null)) } catch (_: android.content.ActivityNotFoundException) {}
    } } }
    override fun mute(on: Boolean) = node.mute(on)
    override fun speaker(on: Boolean) = node.speaker(on)
    override fun link(needs: List<String>, go: (Links) -> Unit) = a.withPermissions(needs) { node.link(go) }
    override fun touchPhones(on: Boolean) = node.link { it.touch(a.takeIf { on }) }
    override fun settings(action: String) { try { a.startActivity(Intent(action).apply { if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) data = android.net.Uri.fromParts("package", a.packageName, null) }) } catch (_: android.content.ActivityNotFoundException) {} }
    /** Android 11 and later saves the network with the user's consent. Before that we open Wi-Fi settings. */
    override fun joinWifi(s: ServerInfo) = join(s.wifiSsid!!, s.wifiPass, false)
    private fun join(ssid: String, pass: String?, sae: Boolean) {
        if (Build.VERSION.SDK_INT < 30 || (pass != null && pass.length !in 8..63)) return settings(Settings.ACTION_WIFI_SETTINGS)
        val net = WifiNetworkSuggestion.Builder().setSsid(ssid).apply { pass?.let { if (sae) setWpa3Passphrase(it) else setWpa2Passphrase(it) } }.build()
        try { a.startActivity(Intent(Settings.ACTION_WIFI_ADD_NETWORKS).putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(net))) }
        catch (_: android.content.ActivityNotFoundException) { settings(Settings.ACTION_WIFI_SETTINGS) }
    }
}
