package com.jack.assistant

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import java.util.Calendar

object Briefing {
    const val PROMPT = "Give me my morning briefing now, like a personal secretary. Wish me good morning warmly by name if you know it, and say today's day and date. " +
        "First check my_schedule for today, list_reminders, list_todos and missed_calls, and tell me in a few short sentences what my day looks like (skip anything empty). " +
        "Then use web search to find the most important news from the last 24 hours and tell me the TOP 3 stories in each of these: " +
        "1) Education (world and India), 2) Finance and markets (Sensex, Nifty, world markets, rupee, oil), " +
        "3) Wars and conflicts, 4) Other hot topics (tech and AI, politics, sports, science). " +
        "Speak it naturally like a radio news presenter: one or two short sentences per story, no lists symbols, no links. " +
        "End with one line of motivation for my day. Keep it under 2 minutes when read aloud."

    private fun pending(c: Context): PendingIntent =
        PendingIntent.getBroadcast(c, 7, Intent(c, BriefReceiver::class.java).setAction("com.jack.assistant.BRIEF"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun schedule(c: Context) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pending(c))
        if (!Prefs.brief(c)) return
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, Prefs.briefHour(c)); set(Calendar.MINUTE, Prefs.briefMin(c))
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 30000) add(Calendar.DAY_OF_YEAR, 1)
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pending(c))
    }

    private fun today(): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    /** Called when the phone is unlocked. The first unlock between 4 AM and noon counts as waking up. */
    fun onUnlock(c: Context) {
        if (!Prefs.brief(c)) return
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (h in 4..11) fire(c)
    }

    fun fire(c: Context) {
        val p = c.getSharedPreferences("jack", Context.MODE_PRIVATE)
        if (p.getString("greeted", "") == today()) return   // already wished today
        p.edit().putString("greeted", today()).apply()
        val open = Intent(c, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("brief", true)
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("brief", "Morning briefing", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(c, 8, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, "brief")
            .setContentTitle("☀️ Good morning!")
            .setContentText("Tap to hear today's top news from Partha")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(8, n)
        // If Partha may pop up over other apps, start talking straight away.
        if (Settings.canDrawOverlays(c)) {
            try { c.startActivity(open); nm.cancel(8) } catch (e: Exception) {}
        }
    }
}

class BriefReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            "com.jack.assistant.BRIEF" -> { Briefing.fire(c); Briefing.schedule(c) }
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Briefing.schedule(c)
        }
    }
}
