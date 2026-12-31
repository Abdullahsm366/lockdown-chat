package chat.lockdown.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import chat.lockdown.core.CallPhase
import chat.lockdown.core.CallView
import chat.lockdown.core.ChatMessage

/** Keeps the connection alive in the background, with the visible notification Android requires. */
class NodeService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        Notices.channels(this)
        val n = NotificationCompat.Builder(this, Notices.ALIVE).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(Lang.wrap(this).getString(R.string.svc_title))
            .setContentText(Lang.wrap(this).getString(R.string.svc_body)).setOngoing(true).setContentIntent(Notices.open(this, null)).build()
        val inCall = i?.getStringExtra(CALL)
        val base = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        // Android gives the microphone in the background only to a service that says so
        val more = if (inCall == null || Build.VERSION.SDK_INT < 30) 0 else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try { ServiceCompat.startForeground(this, 1, n, base or more) }
        catch (e: Exception) {
            if (e !is IllegalStateException && e !is SecurityException) throw e
            if (more == 0) { stopSelf(); return START_NOT_STICKY } // Android refused a background start
            ServiceCompat.startForeground(this, 1, n, base)
        }
        Node.of(this).start()
        return START_STICKY
    }
    companion object {
        private const val CALL = "call"
        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, NodeService::class.java))
        /** @return whether Android allowed it. It refuses when the app is not on screen. */
        fun inCall(c: Context, on: Boolean) = try { c.startService(Intent(c, NodeService::class.java).apply { if (on) putExtra(CALL, "1") }); true } catch (_: IllegalStateException) { false }
    }
}

object Notices {
    const val ALIVE = "alive"
    const val MESSAGES = "messages"
    private const val RING = "ring"
    const val EXTRA_CHAT = "chat"
    const val EXTRA_ACCEPT = "accept"
    private var shownCall: String? = null

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(ALIVE, Lang.wrap(c).getString(R.string.ch_alive), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(MESSAGES, Lang.wrap(c).getString(R.string.ch_msg), NotificationManager.IMPORTANCE_HIGH))
    }

    /** Rings for an incoming call until it is answered or ends. During a call the shown notice leads back to it. */
    fun call(c: Context, v: CallView?, name: String?) {
        val nm = c.getSystemService(NotificationManager::class.java)
        val now = v?.takeIf { it.phase == CallPhase.INCOMING || it.phase == CallPhase.ACTIVE }?.let { "${it.id}${it.phase}" }
        if (now == shownCall) return
        shownCall = now
        if (now == null) return nm.cancel(CALL_ID)
        val t = Lang.wrap(c); val incoming = v.phase == CallPhase.INCOMING
        val sound = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE)
        nm.createNotificationChannel(NotificationChannel(RING, t.getString(R.string.ch_ring), NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(sound, android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()); enableVibration(true); vibrationPattern = longArrayOf(0, 900, 900)
        })
        channels(c)
        val person = androidx.core.app.Person.Builder().setName(name ?: t.getString(R.string.unknown_person)).setImportant(true).build()
        val screen = PendingIntent.getActivity(c, 71, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val end = PendingIntent.getBroadcast(c, 72, Intent(c, HangUp::class.java), PendingIntent.FLAG_IMMUTABLE)
        val yes = PendingIntent.getActivity(c, 73, Intent(c, MainActivity::class.java).putExtra(EXTRA_ACCEPT, true), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(c, if (incoming) RING else ALIVE).setSmallIcon(R.drawable.ic_stat_lockdown).setOngoing(true).setContentIntent(screen).setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentTitle(person.name).setContentText(t.getString(if (incoming) R.string.call_in else R.string.call_on)).setFullScreenIntent(screen, incoming)
            .setStyle(if (incoming) NotificationCompat.CallStyle.forIncomingCall(person, end, yes) else NotificationCompat.CallStyle.forOngoingCall(person, end))
        nm.notify(CALL_ID, b.build().apply { if (incoming) flags = flags or Notification.FLAG_INSISTENT })
    }
    private const val CALL_ID = 3

    fun open(c: Context, chat: String?): PendingIntent = PendingIntent.getActivity(c, chat?.hashCode() ?: 0,
        Intent(c, MainActivity::class.java).putExtra(EXTRA_CHAT, chat), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun message(c: Context, m: ChatMessage, name: String?) {
        channels(c)
        val n = NotificationCompat.Builder(c, MESSAGES).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(name ?: Lang.wrap(c).getString(R.string.n_unknown)).setContentText(shownText(m.text) { Lang.wrap(c).getString(it) })
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(open(c, m.chatId)).build()
        c.getSystemService(NotificationManager::class.java).notify(m.chatId, 2, n)
    }
    /** Silent, and without the name or the words of someone I never accepted. */
    fun request(c: Context) = quiet(c, 4, R.string.n_request, open(c, REQUESTS))
    /** The connected server, or one I am joining, needs an answer. */
    fun serverAsk(c: Context) { if (!Node.of(c).foreground) quiet(c, 5, R.string.n_server_ask, open(c, null)) }
    private fun quiet(c: Context, id: Int, text: Int, go: PendingIntent) {
        val t = Lang.wrap(c); val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(QUIET, t.getString(R.string.ch_quiet), NotificationManager.IMPORTANCE_LOW))
        nm.notify(id, NotificationCompat.Builder(c, QUIET).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(t.getString(R.string.app_name)).setContentText(t.getString(text)).setSilent(true).setAutoCancel(true).setContentIntent(go).build())
    }
    private const val QUIET = "quiet"
    /** Stands for a chat's id where the list of requests should open. */
    const val REQUESTS = "requests"
    fun cancel(c: Context, chat: String) = c.getSystemService(NotificationManager::class.java).cancel(chat, 2)
}

/** The hang up or decline button of the call notice. */
class HangUp : android.content.BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { Node.of(c).hangUp() } }
