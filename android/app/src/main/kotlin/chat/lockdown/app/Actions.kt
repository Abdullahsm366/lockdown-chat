package chat.lockdown.app

import android.content.Intent
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.provider.Settings
import chat.lockdown.core.ServerInfo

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
}

class NodeActions(private val node: Node, private val a: MainActivity) : Actions {
    override fun setName(n: String) = node.setName(n)
    override fun askConnection() = a.askConnection()
    override fun askWifiList() = a.askWifiList()
    override fun askAll() = a.askAll()
    override fun radar(on: Boolean) = node.setRadar(on)
    override fun visible(on: Boolean) = node.setVisible(on)
    override fun relay(on: Boolean) = node.setRelay(on)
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
    override fun settings(action: String) { try { a.startActivity(Intent(action).apply { if (action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS) data = android.net.Uri.fromParts("package", a.packageName, null) }) } catch (_: android.content.ActivityNotFoundException) {} }
    /** Android 11 and later saves the network with the user's consent. Before that we open Wi-Fi settings. */
    override fun joinWifi(s: ServerInfo) {
        val pass = s.wifiPass
        if (Build.VERSION.SDK_INT < 30 || (pass != null && pass.length !in 8..63)) return settings(Settings.ACTION_WIFI_SETTINGS)
        val net = WifiNetworkSuggestion.Builder().setSsid(s.wifiSsid!!).apply { pass?.let(::setWpa2Passphrase) }.build()
        try { a.startActivity(Intent(Settings.ACTION_WIFI_ADD_NETWORKS).putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(net))) }
        catch (_: android.content.ActivityNotFoundException) { settings(Settings.ACTION_WIFI_SETTINGS) }
    }
}
