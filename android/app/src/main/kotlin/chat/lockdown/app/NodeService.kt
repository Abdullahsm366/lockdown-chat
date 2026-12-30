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
import chat.lockdown.core.ChatMessage

/** Keeps the connection alive in the background, with the visible notification Android requires. */
class NodeService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        Notices.channels(this)
        val n = NotificationCompat.Builder(this, Notices.ALIVE).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(Lang.wrap(this).getString(R.string.svc_title))
            .setContentText(Lang.wrap(this).getString(R.string.svc_body)).setOngoing(true).setContentIntent(Notices.open(this, null)).build()
        try {
            ServiceCompat.startForeground(this, 1, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        } catch (e: IllegalStateException) { stopSelf(); return START_NOT_STICKY } // Android refused a background start
        Node.of(this).start()
        return START_STICKY
    }
    companion object { fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, NodeService::class.java)) }
}

object Notices {
    const val ALIVE = "alive"
    private const val MESSAGES = "messages"
    const val EXTRA_CHAT = "chat"

    fun channels(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(ALIVE, Lang.wrap(c).getString(R.string.ch_alive), NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(MESSAGES, Lang.wrap(c).getString(R.string.ch_msg), NotificationManager.IMPORTANCE_HIGH))
    }
    fun open(c: Context, chat: String?): PendingIntent = PendingIntent.getActivity(c, chat?.hashCode() ?: 0,
        Intent(c, MainActivity::class.java).putExtra(EXTRA_CHAT, chat), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun message(c: Context, m: ChatMessage, name: String?) {
        channels(c)
        val n = NotificationCompat.Builder(c, MESSAGES).setSmallIcon(R.drawable.ic_stat_lockdown).setContentTitle(name ?: Lang.wrap(c).getString(R.string.n_unknown)).setContentText(shownText(m.text) { Lang.wrap(c).getString(it) })
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true).setContentIntent(open(c, m.chatId)).build()
        c.getSystemService(NotificationManager::class.java).notify(m.chatId, 2, n)
    }
    fun cancel(c: Context, chat: String) = c.getSystemService(NotificationManager::class.java).cancel(chat, 2)
}
