package com.livetvnow.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val chId = i.getStringExtra("ch") ?: return
        val chName = i.getStringExtra("chName") ?: ""
        val title = i.getStringExtra("title") ?: ""
        val start = i.getLongExtra("start", 0L)
        val stop = i.getLongExtra("stop", 0L)
        val progId = i.getStringExtra("progId") ?: ""
        val progRealId = i.getStringExtra("progRealId") ?: ""
        val archiveDays = i.getIntExtra("archiveDays", 0)
        // If the app already showed this reminder while open, do nothing.
        if (!Reminders.remove(c, chId, start)) return
        Reminders.addMissedFromReceiver(c, Reminders.R(chId, chName, title, start, stop, progId, progRealId, archiveDays))
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("reminders", "Program reminders", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val open = Intent(c, LoginActivity::class.java)
            .putExtra("remind_ch", chId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val code = (chId + "|" + start).hashCode()
        val pi = PendingIntent.getActivity(c, code, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(c, "reminders")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title + " is starting")
            .setContentText(chName + "   " + Ui.fmtTime(start))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        try { nm.notify(code, n) } catch (e: Exception) { }
    }
}
