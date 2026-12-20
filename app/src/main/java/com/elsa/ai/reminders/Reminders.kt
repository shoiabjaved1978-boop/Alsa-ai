package com.elsa.ai.reminders

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.elsa.ai.MainActivity
import com.elsa.ai.R
import com.elsa.ai.data.ListStore
import com.elsa.ai.data.Prefs
import org.json.JSONObject

object Reminders {
    fun store(context: Context) = ListStore(Prefs(context), "reminders")

    fun add(context: Context, text: String, at: Long) {
        val id = System.currentTimeMillis()
        store(context).add(JSONObject().put("id", id).put("text", text).put("at", at))
        schedule(context, id, at)
    }

    fun schedule(context: Context, id: Long, at: Long) =
        context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(context, id))

    fun cancel(context: Context, id: Long) {
        context.getSystemService(AlarmManager::class.java).cancel(pending(context, id))
        store(context).remove(id)
    }

    private fun pending(context: Context, id: Long) = PendingIntent.getBroadcast(context, 0,
        Intent(context, ReminderReceiver::class.java).setData(Uri.parse("elsa://reminder/$id")),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment?.toLongOrNull() ?: return
        val item = Reminders.store(context).all().firstOrNull { it.optLong("id") == id } ?: return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("reminders", "Reminders", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(id.toInt(), Notification.Builder(context, "reminders")
            .setSmallIcon(R.drawable.ic_elsa).setContentTitle("ELSA reminder")
            .setContentText(item.optString("text")).setContentIntent(open).setAutoCancel(true).build())
        Reminders.store(context).remove(id)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        for (r in Reminders.store(context).all()) {
            Reminders.schedule(context, r.getLong("id"), maxOf(r.getLong("at"), System.currentTimeMillis() + 5000))
        }
    }
}
