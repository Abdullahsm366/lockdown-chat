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

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        enableEdgeToEdge()
        if (b == null) chatRequest.value = intent.getStringExtra(Notices.EXTRA_CHAT)
        setContent {
            val s by node.state.collectAsState()
            LaunchedEffect(s.myName != null) { if (s.myName != null) NodeService.start(this@MainActivity) }
            val l by lang.collectAsState()
            Localized(l) { LockdownTheme { Root(s, l, actions, node.db, chatRequest) } }
        }
    }

    fun setLanguage(l: String) { Lang.set(this, l); lang.value = l; node.start() }

    private fun nearby() = buildList {
        if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT); add(Manifest.permission.BLUETOOTH_ADVERTISE) }
        else add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
    private val location = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    fun askConnection() = ask.launch(nearby().toTypedArray())
    fun askWifiList() = ask.launch(location.toTypedArray())
    fun askAll() = ask.launch((nearby() + location + if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()).distinct().toTypedArray())

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.getStringExtra(Notices.EXTRA_CHAT)?.let { chatRequest.value = it } }
    override fun onStart() { super.onStart(); node.foreground = true }
    override fun onStop() { super.onStop(); node.foreground = false; node.setRadar(false) }
}
