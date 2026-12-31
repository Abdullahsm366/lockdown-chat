package chat.lockdown.app

import android.content.Intent
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.provider.Settings
import chat.lockdown.core.Level
import chat.lockdown.core.OpenTo
import chat.lockdown.core.ServerInfo
import chat.lockdown.core.WifiShare

/** What the UI can ask for. Separate from the implementation so tests can show screens without a device. */
interface Actions {
    fun setName(n: String) {}
    fun askConnection() {}
    fun askWifiList() {}
    fun askAll() {}
    fun radar(on: Boolean) {}
    fun visible(on: Boolean) {}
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
    override fun language(l: String) = a.setLanguage(l)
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
