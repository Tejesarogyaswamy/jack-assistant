package com.jack.assistant

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONArray

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("jack", Context.MODE_PRIVATE)
    fun key(c: Context): String = p(c).getString("key", "") ?: ""
    fun setKey(c: Context, v: String) = p(c).edit().putString("key", v.trim()).apply()
    fun wake(c: Context): Boolean = p(c).getBoolean("wake", false)
    fun setWake(c: Context, v: Boolean) = p(c).edit().putBoolean("wake", v).apply()
    fun lang(c: Context): String = p(c).getString("lang", "en-IN") ?: "en-IN"
    fun setLang(c: Context, v: String) = p(c).edit().putString("lang", v).apply()
    fun brief(c: Context): Boolean = p(c).getBoolean("brief", true)
    fun setBrief(c: Context, v: Boolean) = p(c).edit().putBoolean("brief", v).apply()
    fun briefHour(c: Context): Int = p(c).getInt("bh", 7)
    fun briefMin(c: Context): Int = p(c).getInt("bm", 0)
    fun setBriefTime(c: Context, h: Int, m: Int) = p(c).edit().putInt("bh", h.coerceIn(0, 23)).putInt("bm", m.coerceIn(0, 59)).apply()
    fun rate(c: Context): Float = p(c).getFloat("rate", 1.0f)
    fun setRate(c: Context, v: Float) = p(c).edit().putFloat("rate", v).apply()
    fun name(c: Context): String = p(c).getString("uname", "") ?: ""
    fun setName(c: Context, v: String) = p(c).edit().putString("uname", v.trim()).apply()
    fun voice(c: Context): String = p(c).getString("voice", "") ?: ""
    fun setVoice(c: Context, v: String) = p(c).edit().putString("voice", v).apply()
    fun notes(c: Context): MutableList<String> {
        val a = try { JSONArray(p(c).getString("notes", "[]")) } catch (e: Exception) { JSONArray() }
        return MutableList(a.length()) { a.getString(it) }
    }
    fun setNotes(c: Context, l: List<String>) = p(c).edit().putString("notes", JSONArray(l).toString()).apply()
}

object Recog {
    /** Uses the phone's real speech recognizer (Google), never Partha's own placeholder service. */
    fun create(c: Context): SpeechRecognizer {
        val own = c.packageName
        val list = c.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
        val pick = list.firstOrNull { it.serviceInfo.packageName == "com.google.android.googlequicksearchbox" }
            ?: list.firstOrNull { it.serviceInfo.packageName == "com.google.android.tts" }
            ?: list.firstOrNull { it.serviceInfo.packageName != own }
        return if (pick != null) {
            SpeechRecognizer.createSpeechRecognizer(c, ComponentName(pick.serviceInfo.packageName, pick.serviceInfo.name))
        } else {
            SpeechRecognizer.createSpeechRecognizer(c)
        }
    }

    fun intent(c: Context, partial: Boolean): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Prefs.lang(c))
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, partial)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, c.packageName)
    }

    val WAKE = Regex("""(?i)(?:^|\b)(?:hey|hi|hai|ok|okay|hello|he|a)?\s*(?:partha|parta|parth|paarth|paartha|pardha|पार्थ|ಪಾರ್ಥ)\b[\s,.!?:-]*(.*)$""")

    /** Returns null if no wake word, else the command after it (may be empty). */
    fun afterWake(text: String): String? = WAKE.find(text)?.groupValues?.get(1)?.trim()
}
