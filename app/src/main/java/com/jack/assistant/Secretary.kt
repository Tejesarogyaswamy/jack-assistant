package com.jack.assistant

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CalendarContract
import android.provider.CallLog
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Partha's personal-secretary features: reminders, to-dos, calendar, missed calls, notifications. */
object Secretary {
    private fun p(c: Context) = c.getSharedPreferences("jack", Context.MODE_PRIVATE)
    private val fmt get() = SimpleDateFormat("EEE d MMM, h:mm a", Locale.ENGLISH)
    private fun has(c: Context, perm: String) = c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED

    // ---------- To-do list ----------
    fun todos(c: Context): JSONArray = try { JSONArray(p(c).getString("todos", "[]")) } catch (e: Exception) { JSONArray() }
    private fun saveTodos(c: Context, a: JSONArray) = p(c).edit().putString("todos", a.toString()).apply()

    fun addTodo(c: Context, text: String): String {
        val a = todos(c); a.put(text); saveTodos(c, a); return "Added to your to-do list (${a.length()} items)"
    }

    fun listTodos(c: Context): String {
        val a = todos(c)
        if (a.length() == 0) return "To-do list is empty."
        return (0 until a.length()).joinToString("\n") { "$it: ${a.getString(it)}" }
    }

    fun doneTodo(c: Context, i: Int): String {
        val a = todos(c)
        if (i !in 0 until a.length()) return "No to-do with that number."
        val t = a.getString(i); a.remove(i); saveTodos(c, a); return "Marked done: $t"
    }

    // ---------- Reminders (Partha speaks them) ----------
    private fun reminders(c: Context): JSONArray = try { JSONArray(p(c).getString("reminders", "[]")) } catch (e: Exception) { JSONArray() }
    private fun saveReminders(c: Context, a: JSONArray) = p(c).edit().putString("reminders", a.toString()).apply()

    private fun pi(c: Context, id: Int): PendingIntent = PendingIntent.getBroadcast(
        c, 1000 + id, Intent(c, ReminderReceiver::class.java).setAction("com.jack.assistant.REMIND").putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun arm(c: Context, id: Int, at: Long) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, id))
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(c, id))
    }

    fun addReminder(c: Context, text: String, whenIso: String): String {
        val at = LocalDateTime.parse(whenIso).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (at < System.currentTimeMillis()) return "That time has already passed. Ask the user for a future time."
        val id = p(c).getInt("rid", 0) + 1
        p(c).edit().putInt("rid", id).apply()
        val a = reminders(c); a.put(JSONObject().put("id", id).put("text", text).put("at", at)); saveReminders(c, a)
        arm(c, id, at)
        return "Reminder set for ${fmt.format(Date(at))}: $text"
    }

    fun listReminders(c: Context): String {
        val a = reminders(c)
        if (a.length() == 0) return "No upcoming reminders."
        return (0 until a.length()).joinToString("\n") { val o = a.getJSONObject(it); "id ${o.getInt("id")}: ${fmt.format(Date(o.getLong("at")))} - ${o.getString("text")}" }
    }

    fun cancelReminder(c: Context, id: Int): String {
        val a = reminders(c); val out = JSONArray(); var found = ""
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.getInt("id") == id) found = o.getString("text") else out.put(o) }
        saveReminders(c, out)
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi(c, id))
        return if (found.isEmpty()) "No reminder with id $id" else "Cancelled reminder: $found"
    }

    fun rearmAll(c: Context) {
        val a = reminders(c); val now = System.currentTimeMillis()
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); arm(c, o.getInt("id"), maxOf(o.getLong("at"), now + 5000)) }
    }

    fun fireReminder(c: Context, id: Int) {
        val a = reminders(c); val out = JSONArray(); var text = "Reminder"
        for (i in 0 until a.length()) { val o = a.getJSONObject(i); if (o.getInt("id") == id) text = o.getString("text") else out.put(o) }
        saveReminders(c, out)
        val open = Intent(c, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("say", "Reminder: $text")
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("remind", "Partha reminders", NotificationManager.IMPORTANCE_HIGH))
        val n = Notification.Builder(c, "remind")
            .setContentTitle("⏰ Reminder from Partha").setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(R.drawable.ic_mic).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(c, 2000 + id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        nm.notify(2000 + id, n)
        if (Settings.canDrawOverlays(c)) try { c.startActivity(open) } catch (e: Exception) {}
    }

    // ---------- Calendar ----------
    fun schedule(c: Context, days: Int): String {
        if (!has(c, Manifest.permission.READ_CALENDAR)) return "Calendar permission not given. Ask the user to allow Calendar for Partha in Setup."
        val start = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
        val end = start + days.coerceIn(1, 31) * 86400000L
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, start); android.content.ContentUris.appendId(it, end)
        }.build()
        val out = StringBuilder()
        c.contentResolver.query(uri, arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
            null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cur ->
            while (cur.moveToNext()) {
                val allDay = cur.getInt(2) == 1
                val time = if (allDay) "all day" else fmt.format(Date(cur.getLong(1)))
                val loc = cur.getString(3)
                out.append("- ").append(time).append(": ").append(cur.getString(0) ?: "(no title)")
                if (!loc.isNullOrBlank()) out.append(" @ ").append(loc)
                out.append("\n")
            }
        }
        return if (out.isEmpty()) "No calendar events in the next $days day(s)." else out.toString()
    }

    // ---------- Missed calls ----------
    fun missedCalls(c: Context): String {
        if (!has(c, Manifest.permission.READ_CALL_LOG)) return "Call log permission not given. Ask the user to allow Call logs for Partha in Setup."
        val out = StringBuilder()
        c.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.DATE),
            CallLog.Calls.TYPE + "=" + CallLog.Calls.MISSED_TYPE, null, CallLog.Calls.DATE + " DESC")?.use { cur ->
            var n = 0
            while (cur.moveToNext() && n < 10) {
                out.append("- ").append(cur.getString(0) ?: cur.getString(1)).append(" at ").append(fmt.format(Date(cur.getLong(2)))).append("\n"); n++
            }
        }
        return if (out.isEmpty()) "No missed calls." else out.toString()
    }

    // ---------- Recent notifications (messages from WhatsApp, SMS, Gmail, etc.) ----------
    fun notificationAccess(c: Context): Boolean {
        val flat = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: return false
        return flat.contains(ComponentName(c, ParthaNotificationListener::class.java).flattenToString())
    }

    fun recentNotifications(c: Context): String {
        if (!notificationAccess(c)) return "Notification access is off. Ask the user to turn on Notification access for Partha in Setup."
        val a = try { JSONArray(p(c).getString("notifs", "[]")) } catch (e: Exception) { JSONArray() }
        if (a.length() == 0) return "No new notifications."
        return (0 until a.length()).joinToString("\n") { val o = a.getJSONObject(it); "- [${o.getString("app")}] ${o.getString("title")}: ${o.getString("text")} (${fmt.format(Date(o.getLong("t")))})" }
    }

    fun storeNotification(c: Context, app: String, title: String, text: String) {
        val a = try { JSONArray(p(c).getString("notifs", "[]")) } catch (e: Exception) { JSONArray() }
        val out = JSONArray().put(JSONObject().put("app", app).put("title", title).put("text", text.take(300)).put("t", System.currentTimeMillis()))
        for (i in 0 until minOf(a.length(), 29)) out.put(a.get(i))
        p(c).edit().putString("notifs", out.toString()).apply()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            "com.jack.assistant.REMIND" -> Secretary.fireReminder(c, i.getIntExtra("id", -1))
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Secretary.rearmAll(c)
        }
    }
}

/** Lets Partha read out new messages and notifications when the user asks. */
class ParthaNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName || sbn.isOngoing) return
        val ex = sbn.notification.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        if (text.isBlank()) return
        val app = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() } catch (e: Exception) { sbn.packageName }
        Secretary.storeNotification(this, app, title, text)
    }
}
