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
    override fun onConfigurationChanged(now: android.content.res.Configuration) { super.onConfigurationChanged(now); Notices.renew(this) }
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        Notices.channels(this)
        val n = Notices.alive(this)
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
        if (i?.hasExtra(ON) == true) Node.of(this).setPaused(false)
        Node.of(this).start()
        return START_STICKY
    }
    companion object {
        private const val CALL = "call"
        private const val ON = "on"
        fun turnOn(c: Context): PendingIntent = PendingIntent.getForegroundService(c, 75, Intent(c, NodeService::class.java).putExtra(ON, true), PendingIntent.FLAG_IMMUTABLE)
        fun off(c: Context) { c.stopService(Intent(c, NodeService::class.java)) }
        fun startIfAllowed(c: Context) { try { start(c) } catch (_: IllegalStateException) {} }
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
    /** Only the notice itself knows it, so another app cannot answer a call. New with every start of the app. */
    val OWN = chat.lockdown.core.Bytes.hex(chat.lockdown.core.Crypto.randomBytes(16))
    private var shownCall: String? = null

    /** With the app's lock on, a notice says what kind of thing came, and not from whom or what it says. */
    private fun quietly(c: Context) = Node.of(c).gate?.on == true
    /** What was shown before the lock was turned on. */
    fun forgetNames(c: Context) { val nm = c.getSystemService(NotificationManager::class.java); nm.activeNotifications.filter { it.id == 2 || it.id == HELP_ID }.forEach { nm.cancel(it.tag, it.id) } }

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(ALIVE, Lang.wrap(c).getString(R.string.ch_alive), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(MESSAGES, Lang.wrap(c).getString(R.string.ch_msg), NotificationManager.IMPORTANCE_HIGH))
    }

    /** Asks to stop everything, in place of a chat's id. */
    const val STOP = "stop"
    /** While stopped there is no running service, only this notice, which can be swiped away. */
    fun stopped(c: Context, on: Boolean) {
        val nm = c.getSystemService(NotificationManager::class.java); if (!on) return nm.cancel(7)
        channels(c); val t = Lang.wrap(c)
        nm.notify(7, NotificationCompat.Builder(c, ALIVE).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(t.getString(R.string.stopped)).setContentText(t.getString(R.string.stopped_b)).setSilent(true)
            .setContentIntent(open(c, null)).addAction(0, t.getString(R.string.turn_on), NodeService.turnOn(c)).build())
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
        val person = androidx.core.app.Person.Builder().setName(if (quietly(c)) t.getString(R.string.app_name) else name ?: t.getString(R.string.unknown_person)).setImportant(true).build()
        val screen = PendingIntent.getActivity(c, 71, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val end = PendingIntent.getBroadcast(c, 72, Intent(c, HangUp::class.java), PendingIntent.FLAG_IMMUTABLE)
        val yes = PendingIntent.getActivity(c, 73, Intent(c, MainActivity::class.java).putExtra(EXTRA_ACCEPT, OWN), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(c, if (incoming) RING else ALIVE).setSmallIcon(R.drawable.ic_stat_lockdown).setOngoing(true).setContentIntent(screen).setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentTitle(person.name).setContentText(t.getString(if (incoming) R.string.call_in else R.string.call_on)).setFullScreenIntent(screen, incoming)
            .setStyle(if (incoming) NotificationCompat.CallStyle.forIncomingCall(person, end, yes) else NotificationCompat.CallStyle.forOngoingCall(person, end))
        nm.notify(CALL_ID, b.build().apply { if (incoming) flags = flags or Notification.FLAG_INSISTENT })
    }
    private const val CALL_ID = 3

    /** The lasting notice that Android requires while the app works in the background. */
    fun alive(c: Context) = Lang.wrap(c).let { t ->
        NotificationCompat.Builder(c, ALIVE).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(t.getString(R.string.svc_title))
            .setContentText(t.getString(R.string.svc_body)).setOngoing(true).setContentIntent(open(c, null))
            // Opens the app, which says first what will not arrive
            .addAction(0, t.getString(R.string.stop_all), open(c, STOP)).build()
    }
    /** Writes the lasting notice and the names of the channels again, after the language changed. */
    fun renew(c: Context) {
        channels(c); val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.activeNotifications.any { it.id == 1 && it.tag == null }) nm.notify(1, alive(c))
    }

    fun open(c: Context, chat: String?): PendingIntent = PendingIntent.getActivity(c, chat?.hashCode() ?: 0,
        Intent(c, MainActivity::class.java).putExtra(EXTRA_CHAT, chat), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun message(c: Context, m: ChatMessage, name: String?) {
        channels(c); val calm = quietly(c); val t = Lang.wrap(c)
        val n = NotificationCompat.Builder(c, MESSAGES).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(if (calm) t.getString(R.string.app_name) else name ?: t.getString(R.string.n_unknown)).setContentText(if (calm) t.getString(R.string.n_locked) else shownText(m.text) { t.getString(it) })
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(open(c, m.chatId)).build()
        c.getSystemService(NotificationManager::class.java).notify(m.chatId, 2, n)
    }
    /** Silent, and without the name or the words of someone I never accepted. */
    fun request(c: Context) = quiet(c, 4, R.string.n_request, open(c, REQUESTS))
    /** The connected server, or one I am joining, needs an answer. */
    fun serverAsk(c: Context) { if (!Node.of(c).foreground) quiet(c, 5, R.string.n_server_ask, open(c, null)) }
    /** Another device can read and write in my name from now on. */
    fun device(c: Context, name: String) { channels(c); val t = Lang.wrap(c)
        c.getSystemService(NotificationManager::class.java).notify(8, NotificationCompat.Builder(c, MESSAGES).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(t.getString(R.string.n_device)).setContentText(if (quietly(c)) t.getString(R.string.n_locked_open) else name.ifEmpty { t.getString(R.string.dev_unnamed) }).setAutoCancel(true).setContentIntent(open(c, DEVICES)).build()) }
    const val DEVICES = "devices"
    fun removed(c: Context) = quiet(c, 9, R.string.dev_gone, open(c, null))
    private fun quiet(c: Context, id: Int, text: Int, go: PendingIntent) {
        val t = Lang.wrap(c); val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(QUIET, t.getString(R.string.ch_quiet), NotificationManager.IMPORTANCE_LOW))
        nm.notify(id, NotificationCompat.Builder(c, QUIET).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(t.getString(R.string.app_name)).setContentText(t.getString(text)).setSilent(true).setAutoCancel(true).setContentIntent(go).build())
    }
    // ---- Requests for help ----

    private const val HELP_RING = "help"
    /** Where a request, or their list, opens. */
    const val HELP = "help:"
    private const val HELP_ID = 6
    private val rung = ArrayDeque<String>()
    private var calm = 0
    private fun helpChannel(c: Context, t: Context, nm: NotificationManager) = nm.createNotificationChannel(NotificationChannel(HELP_RING, t.getString(R.string.ch_help), NotificationManager.IMPORTANCE_HIGH).apply {
        // By name: its number changes from one version to the next, and a channel keeps the address it was made with. As a notice and not as an alarm clock, so that the phone's own silent mode wins
        setSound(android.net.Uri.parse("android.resource://${c.packageName}/raw/help"), android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        enableVibration(true); vibrationPattern = longArrayOf(0, 500, 150, 500, 150, 900)
    })
    private fun helpNotice(c: Context, tag: String, ring: Boolean, title: String, text: String, go: String) {
        val t = Lang.wrap(c); val nm = c.getSystemService(NotificationManager::class.java); helpChannel(c, t, nm)
        nm.createNotificationChannel(NotificationChannel(QUIET, t.getString(R.string.ch_quiet), NotificationManager.IMPORTANCE_LOW))
        val channel = if (ring) HELP_RING else QUIET
        val open = NotificationCompat.Builder(c, channel).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(t.getString(R.string.help_list)).build()
        nm.notify(tag, HELP_ID, NotificationCompat.Builder(c, channel).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSilent(!ring).setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(open).setContentIntent(open(c, go)).build())
    }
    fun help(c: Context, h: chat.lockdown.core.HelpRequest, name: String?, ring: Boolean) {
        val t = Lang.wrap(c); val calmly = quietly(c); val title = if (calmly) t.getString(helpName(h.need.kind)) else t.getString(R.string.n_help, t.getString(helpName(h.need.kind)), name ?: t.getString(R.string.unknown_person))
        val text = if (calmly) t.getString(R.string.n_locked_open) else listOf(h.need.place, h.need.details).filter { it.isNotEmpty() }.joinToString(". ").ifEmpty { t.getString(R.string.help_no_details) }
        // Android shows a limited number of notices for one app, and quiet ones must not use them up
        if (!ring) { calm++; return helpNotice(c, "calm", false, if (calm == 1) title else t.getString(R.string.n_help_many, "$calm"), if (calm == 1) text else "", if (calm == 1) HELP + h.key else HELP) }
        rung.remove(h.key); rung.addLast(h.key); while (rung.size > 15) c.getSystemService(NotificationManager::class.java).cancel(rung.removeFirst(), HELP_ID)
        helpNotice(c, h.key, true, title, text, HELP + h.key)
    }
    fun helper(c: Context, h: chat.lockdown.core.HelpRequest, name: String?, id: String, ring: Boolean) {
        val t = Lang.wrap(c); val x = h.helpers.first { it.id == id }; val n = h.helpers.count { it.on }; val who = name ?: t.getString(R.string.unknown_person)
        if (quietly(c)) return helpNotice(c, "offer:${h.key}", ring, t.getString(R.string.help_list), t.getString(R.string.n_locked_offer), HELP + h.key)
        val text = if (!x.on) t.getString(R.string.n_helper_off, who) else listOf(x.eta?.let { t.resources.getQuantityString(R.plurals.help_eta, it, it) } ?: t.getString(R.string.help_can), x.text).filter { it.isNotEmpty() }.joinToString(". ")
        helpNotice(c, "offer:${h.key}", ring, if (n > 1) t.getString(R.string.n_helpers, "$n") else who, if (n > 1 && x.on) "$who: $text" else text, HELP + h.key)
    }
    /** @param q 1 whether anyone arrived, 2 whether the help is still needed */
    fun helpAsk(c: Context, h: chat.lockdown.core.HelpRequest, q: Int) = Lang.wrap(c).let { t -> helpNotice(c, "ask:${h.key}", true, t.getString(if (q == 1) R.string.help_arrived else R.string.help_still), t.getString(helpName(h.need.kind)), HELP + h.key) }
    fun helpOver(c: Context, key: String) { val nm = c.getSystemService(NotificationManager::class.java); rung.remove(key); listOf(key, "offer:$key", "ask:$key").forEach { nm.cancel(it, HELP_ID) } }
    /** The list was opened. */
    fun helpSeen(c: Context) { calm = 0; c.getSystemService(NotificationManager::class.java).cancel("calm", HELP_ID) }

    private const val QUIET = "quiet"
    /** Stands for a chat's id where the list of requests should open. */
    const val REQUESTS = "requests"
    fun cancel(c: Context, chat: String) = c.getSystemService(NotificationManager::class.java).cancel(chat, 2)
}

/** The hang up or decline button of the call notice. */
class HangUp : android.content.BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { Node.of(c).hangUp() } }
