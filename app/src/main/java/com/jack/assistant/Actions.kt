package com.jack.assistant

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.ZoneId

class Actions(private val a: Activity) {

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun start(i: Intent) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        a.startActivity(i)
    }

    fun battery(): Int = try {
        (a.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    } catch (e: Exception) { -1 }

    fun run(name: String, inp: JSONObject): String = try {
        when (name) {
            "call" -> call(inp.getString("who"))
            "send_sms" -> sms(inp.getString("who"), inp.optString("message"))
            "whatsapp" -> whatsapp(inp.optString("who"), inp.optString("message"))
            "set_alarm" -> alarm(inp.getInt("hour"), inp.getInt("minute"), inp.optString("label", "Partha alarm"))
            "set_timer" -> timer(inp.getInt("seconds"), inp.optString("label", "Partha timer"))
            "open_app" -> openApp(inp.getString("name"))
            "open_url" -> { start(Intent(Intent.ACTION_VIEW, Uri.parse(inp.getString("url")))); "Opened ${inp.getString("url")}" }
            "open_google" -> { start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + enc(inp.getString("query"))))); "Opened Google search results" }
            "play_youtube" -> youtube(inp.getString("query"))
            "play_spotify" -> { start(Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/" + Uri.encode(inp.getString("query"))))); "Opened Spotify search" }
            "maps" -> maps(inp.getString("query"), inp.optBoolean("navigate", false))
            "flashlight" -> torch(inp.getBoolean("on"))
            "volume" -> volume(inp.getString("action"), inp.optInt("percent", -1))
            "open_settings" -> settings(inp.getString("page"))
            "camera" -> { start(Intent(if (inp.optBoolean("video", false)) MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)); "Camera opened" }
            "email" -> email(inp.optString("to"), inp.optString("subject"), inp.optString("body"))
            "calendar_event" -> calendar(inp.getString("title"), inp.getString("start"), inp.optInt("minutes", 60))
            "share_text" -> { start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, inp.getString("text")), "Share")); "Share menu opened" }
            "set_briefing_time" -> {
                val on = inp.optBoolean("on", true)
                Prefs.setBrief(a, on)
                if (inp.has("hour")) Prefs.setBriefTime(a, inp.getInt("hour"), inp.optInt("minute", 0))
                Briefing.schedule(a)
                if (on) "Daily briefing set for %02d:%02d".format(Prefs.briefHour(a), Prefs.briefMin(a)) else "Daily briefing turned off"
            }
            "voice_speed" -> { Prefs.setRate(a, when (inp.getString("speed")) { "slow" -> 0.8f; "fast" -> 1.25f; else -> 1.0f }); "Voice speed changed" }
            "add_todo" -> Secretary.addTodo(a, inp.getString("text"))
            "list_todos" -> Secretary.listTodos(a)
            "done_todo" -> Secretary.doneTodo(a, inp.getInt("index"))
            "set_reminder" -> Secretary.addReminder(a, inp.getString("text"), inp.getString("when"))
            "list_reminders" -> Secretary.listReminders(a)
            "cancel_reminder" -> Secretary.cancelReminder(a, inp.getInt("id"))
            "my_schedule" -> Secretary.schedule(a, inp.optInt("days", 1))
            "missed_calls" -> Secretary.missedCalls(a)
            "recent_messages" -> Secretary.recentNotifications(a)
            "save_note" -> { val n = Prefs.notes(a); n.add(inp.getString("text")); Prefs.setNotes(a, n); "Saved. Total notes: ${n.size}" }
            "list_notes" -> { val n = Prefs.notes(a); if (n.isEmpty()) "No notes saved." else n.mapIndexed { i, s -> "$i: $s" }.joinToString("\n") }
            "delete_note" -> { val n = Prefs.notes(a); val i = inp.getInt("index"); if (i in n.indices) { val r = n.removeAt(i); Prefs.setNotes(a, n); "Deleted: $r" } else "No note with that number." }
            else -> "Unknown action $name"
        }
    } catch (e: Exception) {
        "Failed: ${e.message}"
    }

    private fun has(p: String) = a.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Returns (name, number) for a contact name or a raw phone number. */
    private fun lookup(who: String): Pair<String, String>? {
        val digits = who.filter { it.isDigit() || it == '+' }
        if (digits.count { it.isDigit() } >= 6) return Pair(who, digits)
        if (!has(Manifest.permission.READ_CONTACTS)) return null
        val nameCol = ContactsContract.Contacts.DISPLAY_NAME
        val numCol = ContactsContract.CommonDataKinds.Phone.NUMBER
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val tries = listOf(who, who.trim().split(" ").firstOrNull() ?: who)
        for (q in tries) {
            a.contentResolver.query(uri, arrayOf(nameCol, numCol), "$nameCol LIKE ?", arrayOf("%$q%"), "$nameCol ASC")?.use { cur ->
                var best: Pair<String, String>? = null
                while (cur.moveToNext()) {
                    val n = cur.getString(0) ?: continue
                    val num = cur.getString(1) ?: continue
                    if (n.equals(q, true)) return Pair(n, num)
                    if (best == null) best = Pair(n, num)
                }
                if (best != null) return best
            }
        }
        return null
    }

    private fun notFound(who: String) =
        if (!has(Manifest.permission.READ_CONTACTS)) "Could not look up '$who' because contacts permission is not given. Ask the user to allow Contacts for Partha."
        else "No contact named '$who' found in the phone."

    private fun call(who: String): String {
        val c = lookup(who) ?: return notFound(who)
        val uri = Uri.parse("tel:" + Uri.encode(c.second))
        return if (has(Manifest.permission.CALL_PHONE)) {
            start(Intent(Intent.ACTION_CALL, uri)); "Calling ${c.first} (${c.second})"
        } else {
            start(Intent(Intent.ACTION_DIAL, uri)); "Opened the dialer for ${c.first}; the user must tap call"
        }
    }

    private fun sms(who: String, msg: String): String {
        val c = lookup(who) ?: return notFound(who)
        start(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(c.second))).putExtra("sms_body", msg))
        return "SMS to ${c.first} is ready; the user must tap Send"
    }

    private fun whatsapp(who: String, msg: String): String {
        var label = "WhatsApp"
        var num = ""
        if (who.isNotBlank()) {
            val c = lookup(who) ?: return notFound(who)
            label = c.first
            num = c.second.filter { it.isDigit() }
            if (num.length == 10) num = "91$num"
            if (num.startsWith("0") && num.length == 11) num = "91" + num.substring(1)
        }
        val url = "https://wa.me/$num" + if (msg.isNotBlank()) "?text=" + enc(msg) else ""
        start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        return "WhatsApp opened for $label with the message typed; the user must tap Send"
    }

    private fun alarm(h: Int, m: Int, label: String): String {
        start(Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
        return "Alarm set for %02d:%02d".format(h, m)
    }

    private fun timer(s: Int, label: String): String {
        start(Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, s).putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
        return "Timer set for $s seconds"
    }

    private fun openApp(name: String): String {
        val pm = a.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val q = name.lowercase().trim()
        val pick = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == q }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().startsWith(q) }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(q) }
            ?: apps.firstOrNull { it.activityInfo.packageName.lowercase().contains(q.replace(" ", "")) }
            ?: return "No app called '$name' is installed."
        val i = pm.getLaunchIntentForPackage(pick.activityInfo.packageName) ?: return "Could not open $name"
        start(i)
        return "Opened ${pick.loadLabel(pm)}"
    }

    private fun youtube(q: String): String {
        try {
            start(Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube").putExtra("query", q))
        } catch (e: Exception) {
            start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + enc(q))))
        }
        return "Opened YouTube results for $q; the user taps the video to play"
    }

    private fun maps(q: String, nav: Boolean): String {
        val uri = if (nav) Uri.parse("google.navigation:q=" + Uri.encode(q)) else Uri.parse("geo:0,0?q=" + Uri.encode(q))
        try { start(Intent(Intent.ACTION_VIEW, uri)) } catch (e: Exception) {
            start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/" + Uri.encode(q))))
        }
        return if (nav) "Started navigation to $q" else "Showing $q on the map"
    }

    private fun torch(on: Boolean): String {
        val cm = a.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cm.cameraIdList.firstOrNull {
            cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "This phone has no flashlight."
        cm.setTorchMode(id, on)
        return if (on) "Flashlight on" else "Flashlight off"
    }

    private fun volume(action: String, pct: Int): String {
        val am = a.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val s = AudioManager.STREAM_MUSIC
        when (action) {
            "up" -> repeat(3) { am.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, if (it == 2) AudioManager.FLAG_SHOW_UI else 0) }
            "down" -> repeat(3) { am.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, if (it == 2) AudioManager.FLAG_SHOW_UI else 0) }
            "mute" -> am.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            "unmute" -> am.adjustStreamVolume(s, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
            "set" -> { val max = am.getStreamMaxVolume(s); am.setStreamVolume(s, (max * pct.coerceIn(0, 100)) / 100, AudioManager.FLAG_SHOW_UI) }
            else -> return "Unknown volume action"
        }
        return "Volume: $action"
    }

    private fun settings(page: String): String {
        val act = when (page) {
            "wifi" -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
            "internet", "mobile_data" -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_DATA_ROAMING_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "hotspot", "network" -> Settings.ACTION_WIRELESS_SETTINGS
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "date_time" -> Settings.ACTION_DATE_SETTINGS
            "language" -> Settings.ACTION_LOCALE_SETTINGS
            "storage" -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "assistant" -> Settings.ACTION_VOICE_INPUT_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        start(Intent(act))
        return "Opened $page settings; the user can switch it there"
    }

    private fun email(to: String, subject: String, body: String): String {
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:"))
            .putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, body)
        if (to.isNotBlank()) i.putExtra(Intent.EXTRA_EMAIL, arrayOf(to))
        start(i)
        return "Email draft opened; the user must tap Send"
    }

    private fun calendar(title: String, startIso: String, minutes: Int): String {
        val t = LocalDateTime.parse(startIso).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        start(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, t)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, t + minutes * 60000L))
        return "Calendar event screen opened; the user taps Save"
    }

    companion object {
        private fun tool(name: String, desc: String, props: JSONObject, req: List<String>) = JSONObject()
            .put("name", name).put("description", desc)
            .put("input_schema", JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(req)))

        private fun s(d: String) = JSONObject().put("type", "string").put("description", d)
        private fun n(d: String) = JSONObject().put("type", "integer").put("description", d)
        private fun b(d: String) = JSONObject().put("type", "boolean").put("description", d)
        private fun e(d: String, vararg v: String) = JSONObject().put("type", "string").put("description", d).put("enum", JSONArray(v.toList()))

        val TOOLS: JSONArray = JSONArray().apply {
            // Real internet search done by Claude itself (news, weather, scores, prices...)
            put(JSONObject().put("type", "web_search_20250305").put("name", "web_search").put("max_uses", 8)
                .put("user_location", JSONObject().put("type", "approximate").put("country", "IN").put("timezone", "Asia/Kolkata")))
            put(tool("set_briefing_time", "Turn on Partha's daily spoken morning news briefing at a time, or turn it off.", JSONObject().put("on", b("true to turn on")).put("hour", n("0-23")).put("minute", n("0-59")), listOf("on")))
            put(tool("voice_speed", "Change how fast Partha speaks.", JSONObject().put("speed", e("Speed", "slow", "normal", "fast")), listOf("speed")))
            put(tool("call", "Phone call a contact by name or a phone number.", JSONObject().put("who", s("Contact name or phone number")), listOf("who")))
            put(tool("send_sms", "Prepare an SMS text message to a contact or number.", JSONObject().put("who", s("Contact name or number")).put("message", s("Message text")), listOf("who", "message")))
            put(tool("whatsapp", "Open WhatsApp with a message typed for a contact (or no contact to pick one).", JSONObject().put("who", s("Contact name or number, may be empty")).put("message", s("Message text")), listOf("message")))
            put(tool("set_alarm", "Set an alarm (24h clock).", JSONObject().put("hour", n("0-23")).put("minute", n("0-59")).put("label", s("Label")), listOf("hour", "minute")))
            put(tool("set_timer", "Start a countdown timer.", JSONObject().put("seconds", n("Length in seconds")).put("label", s("Label")), listOf("seconds")))
            put(tool("open_app", "Open an installed app by its name, e.g. Instagram, Camera, Calculator, PhonePe, Gallery.", JSONObject().put("name", s("App name")), listOf("name")))
            put(tool("open_url", "Open a website link (https).", JSONObject().put("url", s("Full https URL")), listOf("url")))
            put(tool("open_google", "Open Google search results on the screen for the user to look at.", JSONObject().put("query", s("Search words")), listOf("query")))
            put(tool("play_youtube", "Find and play songs or videos on YouTube.", JSONObject().put("query", s("Song, artist or video")), listOf("query")))
            put(tool("play_spotify", "Find music on Spotify.", JSONObject().put("query", s("Song, artist or playlist")), listOf("query")))
            put(tool("maps", "Show a place on Google Maps or start navigation.", JSONObject().put("query", s("Place or address")).put("navigate", b("true to start turn-by-turn navigation")), listOf("query")))
            put(tool("flashlight", "Turn the flashlight/torch on or off.", JSONObject().put("on", b("true for on")), listOf("on")))
            put(tool("volume", "Change media volume.", JSONObject().put("action", e("What to do", "up", "down", "mute", "unmute", "set")).put("percent", n("0-100, only for set")), listOf("action")))
            put(tool("open_settings", "Open a phone settings screen so the user can toggle it.", JSONObject().put("page", e("Which settings", "wifi", "bluetooth", "internet", "mobile_data", "hotspot", "airplane", "location", "brightness", "sound", "battery", "apps", "date_time", "language", "storage", "assistant", "all")), listOf("page")))
            put(tool("camera", "Open the camera.", JSONObject().put("video", b("true for video")), listOf()))
            put(tool("email", "Write an email draft in the email app.", JSONObject().put("to", s("Email address, may be empty")).put("subject", s("Subject")).put("body", s("Body")), listOf("subject", "body")))
            put(tool("calendar_event", "Add a calendar event.", JSONObject().put("title", s("Title")).put("start", s("Local start time, format 2026-12-08T15:30")).put("minutes", n("Duration in minutes")), listOf("title", "start")))
            put(tool("share_text", "Share some text with any app.", JSONObject().put("text", s("Text")), listOf("text")))
            put(tool("set_reminder", "Set a reminder; Partha will pop up and say it out loud at that time. Use this for 'remind me to...'.", JSONObject().put("text", s("What to remind")).put("when", s("Local date-time, format 2026-12-08T17:30")), listOf("text", "when")))
            put(tool("list_reminders", "List upcoming reminders.", JSONObject(), listOf()))
            put(tool("cancel_reminder", "Cancel a reminder by id.", JSONObject().put("id", n("Reminder id from list_reminders")), listOf("id")))
            put(tool("add_todo", "Add a task to the user's to-do list.", JSONObject().put("text", s("Task")), listOf("text")))
            put(tool("list_todos", "Read the user's to-do list.", JSONObject(), listOf()))
            put(tool("done_todo", "Mark a to-do as done (removes it).", JSONObject().put("index", n("Number from list_todos")), listOf("index")))
            put(tool("my_schedule", "Read the user's calendar events (meetings, birthdays, plans).", JSONObject().put("days", n("How many days from today, 1 = today")), listOf()))
            put(tool("missed_calls", "List recent missed calls.", JSONObject(), listOf()))
            put(tool("recent_messages", "Read the user's latest notifications and messages (WhatsApp, SMS, Gmail, Instagram, etc.).", JSONObject(), listOf()))
            put(tool("save_note", "Remember a fact about the user or something they want remembered (birthdays, preferences, where they kept things).", JSONObject().put("text", s("What to remember")), listOf("text")))
            put(tool("list_notes", "List everything the user asked Partha to remember.", JSONObject(), listOf()))
            put(tool("delete_note", "Delete a saved note by its number from list_notes.", JSONObject().put("index", n("Note number")), listOf("index")))
        }
    }
}
