package com.jack.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    companion object { var active = false }

    private val BG = Color.parseColor("#1D0B07")
    private val CARD = Color.parseColor("#2C140D")
    private val SAFFRON = Color.parseColor("#FF7A00")
    private val INK = Color.parseColor("#FFEEDD")
    private val MUTED = Color.parseColor("#C99B7D")

    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var mic: Button
    private lateinit var wakeBtn: Button

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var sr: SpeechRecognizer? = null
    private var listening = false
    private var busy = false
    private var lastByVoice = false
    private var lastReply = ""
    private val history = JSONArray()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var actions: Actions

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        actions = Actions(this)
        buildUi()
        tts = TextToSpeech(this) { st ->
            ttsReady = st == TextToSpeech.SUCCESS
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) { ui.post { afterSpeak(id) } }
                @Deprecated("old api")
                override fun onError(id: String?) { ui.post { afterSpeak(id) } }
            })
        }
        askPerms()
        if (Prefs.key(this).isBlank()) {
            addMsg(false, "Hi! I'm Jack. 👋\nFirst, tap ⚙ Settings and paste your Claude API key. Then tap the mic or say \"Hey Jack\".")
        } else {
            addMsg(false, "Hi! I'm Jack. Tap the mic or say \"Hey Jack\" and tell me what to do.")
        }
        if (Prefs.wake(this) && has(Manifest.permission.RECORD_AUDIO)) WakeService.start(this)
        handle(intent)
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        handle(i)
    }

    override fun onResume() { super.onResume(); active = true; refreshWakeBtn() }

    override fun onPause() {
        super.onPause()
        active = false
        if (listening) { try { sr?.cancel() } catch (e: Exception) {}; listening = false; setMic(false) }
        if (!busy) resumeWake()
    }

    override fun onDestroy() {
        try { sr?.destroy() } catch (e: Exception) {}
        tts?.shutdown()
        super.onDestroy()
    }

    private fun handle(i: Intent?) {
        if (i == null) return
        val wake = i.getBooleanExtra("wake", false)
        val listen = i.getBooleanExtra("listen", false) || i.action == Intent.ACTION_ASSIST || i.action == Intent.ACTION_VOICE_COMMAND
        val cmd = i.getStringExtra("command") ?: ""
        i.removeExtra("wake"); i.removeExtra("listen"); i.removeExtra("command")
        if (wake && cmd.isNotBlank()) { lastByVoice = true; ask(cmd) }
        else if (wake || listen) ui.postDelayed({ beep(); startListening() }, 350)
    }

    // ---------- UI ----------
    private fun round(color: Int, r: Int): GradientDrawable = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    private fun pill(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; isAllCaps = false; setTextColor(INK); textSize = 14f
        background = round(CARD, 22); setPadding(dp(14), 0, dp(14), 0); minHeight = dp(44); minimumHeight = dp(44)
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); setPadding(dp(16), dp(16), dp(16), dp(10)) }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply { text = "Jack"; textSize = 30f; setTextColor(INK); typeface = Typeface.DEFAULT_BOLD }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(pill("⚙ Settings") { showSettings() })
        root.addView(top)

        status = TextView(this).apply { text = "Tap the mic and speak"; setTextColor(MUTED); textSize = 15f; setPadding(0, dp(2), 0, dp(8)) }
        root.addView(status)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wakeBtn = pill("Hey Jack: OFF") { toggleWake() }
        row.addView(wakeBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        row.addView(pill("New chat") { newChat() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        row.addView(pill("Setup") { showSetup() }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(row)

        scroll = ScrollView(this).apply { isFillViewport = true }
        chat = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, dp(10)) }
        scroll.addView(chat)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        mic = Button(this).apply {
            text = "🎤"; textSize = 34f; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(SAFFRON) }
            setOnClickListener { if (listening) stopListening() else { lastByVoice = true; startListening() } }
        }
        val micWrap = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(10)) }
        micWrap.addView(mic, LinearLayout.LayoutParams(dp(92), dp(92)))
        root.addView(micWrap)

        val inRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        input = EditText(this).apply {
            hint = "Type to Jack…"; setHintTextColor(MUTED); setTextColor(INK); textSize = 16f
            background = round(CARD, 24); setPadding(dp(18), dp(12), dp(18), dp(12))
            imeOptions = EditorInfo.IME_ACTION_SEND; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setOnEditorActionListener { _, _, _ -> sendTyped(); true }
        }
        inRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        inRow.addView(Button(this).apply {
            text = "➤"; textSize = 20f; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(SAFFRON) }
            setOnClickListener { sendTyped() }
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        root.addView(inRow)

        setContentView(root)
    }

    private fun addMsg(me: Boolean, text: String): TextView {
        val tv = TextView(this).apply {
            this.text = text; textSize = 16f; setTextIsSelectable(true)
            setTextColor(if (me) Color.WHITE else INK)
            background = round(if (me) SAFFRON else CARD, 18)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val wrap = LinearLayout(this).apply { gravity = if (me) Gravity.END else Gravity.START; setPadding(0, dp(5), 0, dp(5)) }
        wrap.addView(tv, LinearLayout.LayoutParams(-2, -2).apply { if (me) marginStart = dp(48) else marginEnd = dp(48) })
        chat.addView(wrap)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        return tv
    }

    private fun setStatus(s: String) { status.text = s }
    private fun setMic(on: Boolean) {
        (mic.background as GradientDrawable).setColor(if (on) Color.parseColor("#D7263D") else SAFFRON)
        mic.text = if (on) "■" else "🎤"
    }

    private fun sendTyped() {
        val t = input.text.toString().trim()
        if (t.isEmpty()) return
        input.setText("")
        lastByVoice = false
        ask(t)
    }

    private fun newChat() {
        while (history.length() > 0) history.remove(0)
        chat.removeAllViews()
        addMsg(false, "New chat started. What can I do for you?")
    }

    // ---------- Settings / setup ----------
    private fun showSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(10), dp(20), 0) }
        val key = EditText(this).apply {
            hint = "Paste Claude API key (sk-ant-…)"
            setText(Prefs.key(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(TextView(this).apply { text = "Claude API key (from console.anthropic.com):" })
        box.addView(key)
        box.addView(TextView(this).apply { text = "\nListening language:" })
        val langs = arrayOf("en-IN", "hi-IN", "kn-IN", "ta-IN", "te-IN", "ml-IN", "mr-IN", "bn-IN", "en-US")
        val names = arrayOf("English (India)", "Hindi", "Kannada", "Tamil", "Telugu", "Malayalam", "Marathi", "Bengali", "English (US)")
        var lang = Prefs.lang(this)
        val langBtn = Button(this).apply {
            isAllCaps = false
            text = names[langs.indexOf(lang).coerceAtLeast(0)]
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setItems(names) { _, w -> lang = langs[w]; text = names[w] }.show()
            }
        }
        box.addView(langBtn)
        AlertDialog.Builder(this)
            .setTitle("Jack settings")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                Prefs.setKey(this, key.text.toString()); Prefs.setLang(this, lang)
                try { sr?.destroy() } catch (e: Exception) {}; sr = null
                addMsg(false, if (Prefs.key(this).isBlank()) "No key saved yet." else "Saved! Tap the mic and talk to me.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSetup() {
        val items = arrayOf(
            "1. Allow microphone, contacts, calls, notifications",
            "2. Allow \"Display over other apps\" (so Hey Jack can pop up)",
            "3. Stop battery saver from closing Jack",
            "4. Make Jack the default assistant (long-press power/home)"
        )
        AlertDialog.Builder(this).setTitle("Set up Jack").setItems(items) { _, w ->
            try {
                when (w) {
                    0 -> { askPerms(); startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                    1 -> startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    2 -> startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                    3 -> startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                }
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }.show()
    }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun askPerms() {
        val want = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
        if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = want.filter { !has(it) }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun toggleWake() {
        if (Prefs.wake(this)) {
            Prefs.setWake(this, false); WakeService.stop(this)
            addMsg(false, "Hands-free is off. Tap the mic to talk to me.")
        } else {
            if (!has(Manifest.permission.RECORD_AUDIO)) { askPerms(); return }
            Prefs.setWake(this, true); WakeService.start(this)
            addMsg(false, "Hands-free is on. Say \"Hey Jack\" anytime, even from other apps.")
            if (!Settings.canDrawOverlays(this)) {
                AlertDialog.Builder(this)
                    .setTitle("One more permission")
                    .setMessage("To pop up when you say \"Hey Jack\" while using other apps, Jack needs \"Display over other apps\". Turn it on in the next screen.")
                    .setPositiveButton("Open") { _, _ -> try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } catch (e: Exception) {} }
                    .setNegativeButton("Later", null).show()
            }
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (e: Exception) {}
            }
        }
        refreshWakeBtn()
    }

    private fun refreshWakeBtn() {
        val on = Prefs.wake(this)
        wakeBtn.text = if (on) "Hey Jack: ON" else "Hey Jack: OFF"
        wakeBtn.background = round(if (on) SAFFRON else CARD, 22)
    }

    private fun resumeWake() { if (Prefs.wake(this)) WakeService.instance?.resume() }

    // ---------- Voice ----------
    private fun beep() { try { ToneGenerator(AudioManager.STREAM_MUSIC, 70).startTone(ToneGenerator.TONE_PROP_BEEP, 150) } catch (e: Exception) {} }

    private fun startListening() {
        if (!has(Manifest.permission.RECORD_AUDIO)) { askPerms(); return }
        if (busy) return
        WakeService.instance?.pause()
        tts?.stop()
        if (sr == null) {
            sr = Recog.create(this)
            sr!!.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { setStatus("Listening… speak now") }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) { mic.scaleX = 1f + (v.coerceIn(0f, 10f) / 60f); mic.scaleY = mic.scaleX }
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() { setStatus("Got it…") }
                override fun onEvent(t: Int, b: Bundle?) {}
                override fun onPartialResults(b: Bundle?) {
                    val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (!t.isNullOrBlank()) setStatus("“$t”")
                }
                override fun onResults(b: Bundle?) {
                    listening = false; setMic(false); mic.scaleX = 1f; mic.scaleY = 1f
                    var t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                    val after = Recog.afterWake(t)
                    if (after != null) t = after
                    if (t.isBlank()) { setStatus("Yes? Tap the mic and tell me."); resumeWake(); return }
                    lastByVoice = true
                    ask(t)
                }
                override fun onError(e: Int) {
                    listening = false; setMic(false); mic.scaleX = 1f; mic.scaleY = 1f
                    setStatus(when (e) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Tap the mic to try again."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "No internet for voice. Check your connection."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission needed (tap Setup)."
                        else -> "Mic problem ($e). Tap to try again."
                    })
                    if (e == SpeechRecognizer.ERROR_CLIENT || e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) { try { sr?.destroy() } catch (x: Exception) {}; sr = null }
                    resumeWake()
                }
            })
        }
        try {
            sr!!.startListening(Recog.intent(this, true))
            listening = true; setMic(true); setStatus("Listening…")
        } catch (e: Exception) {
            setStatus("Couldn't start the mic. Try again."); resumeWake()
        }
    }

    private fun stopListening() {
        try { sr?.stopListening() } catch (e: Exception) {}
        listening = false; setMic(false)
    }

    private fun speak(t: String) {
        lastReply = t
        if (!ttsReady || t.isBlank()) { afterSpeak("answer"); return }
        val hindi = Regex("[\\u0900-\\u097F]").containsMatchIn(t)
        val lang = Prefs.lang(this)
        val loc = if (hindi) Locale("hi", "IN") else if (lang.startsWith("en")) Locale("en", "IN") else Locale.forLanguageTag(lang)
        try { tts?.language = loc } catch (e: Exception) {}
        val clean = t.replace(Regex("[*#_`]"), "")
        tts?.speak(clean.take(3900), TextToSpeech.QUEUE_FLUSH, null, "answer")
    }

    private fun afterSpeak(id: String?) {
        if (id != "answer") return
        if (lastByVoice && lastReply.trim().endsWith("?") && active) {
            ui.postDelayed({ startListening() }, 300)
        } else {
            setStatus(if (Prefs.wake(this)) "Say \"Hey Jack\" or tap the mic" else "Tap the mic and speak")
            resumeWake()
        }
    }

    // ---------- Brain ----------
    private fun systemPrompt(): String {
        val now = SimpleDateFormat("EEEE, d MMMM yyyy, h:mm a", Locale.ENGLISH).format(Date())
        val notes = Prefs.notes(this)
        return """
You are Jack, a friendly, smart personal voice assistant living inside the user's Android phone. The user calls you by saying "Hey Jack".
Current local date and time: $now (India). Phone battery: ${actions.battery()}%.

How to behave:
- Reply in the same language the user speaks (English, Hindi, Hinglish, Kannada, Tamil, Telugu, etc.).
- Your replies are read out loud, so keep them short and natural: 1 to 3 sentences, plain text, no markdown, no bullet symbols, no emojis. If the user asks for something long (a letter, essay, explanation, list), write it fully in plain text.
- You can help with anything: questions, maths, writing, translation, advice, ideas, studies, cooking, health info, coding.
- Use your tools to actually do things on the phone: calls, SMS, WhatsApp, alarms, timers, opening apps, YouTube, Spotify, maps and navigation, flashlight, volume, settings screens, camera, email, calendar, notes. After a tool runs, confirm briefly in one sentence.
- For anything live or recent (news, weather, cricket scores, prices, trains, movie times) use web_search.
- Android does not let apps press Send in WhatsApp/SMS/email or switch Wi-Fi/Bluetooth by themselves; when relevant, tell the user to tap Send or the switch on the screen you opened.
- If a contact is not found, ask the user for the exact name as saved or the number.
- Ask a short question (ending with ?) only when you really need more info.

Things the user asked you to remember:
${if (notes.isEmpty()) "(nothing yet)" else notes.mapIndexed { i, s -> "$i: $s" }.joinToString("\n")}
""".trim()
    }

    private fun trimHistory() {
        if (history.length() <= 40) return
        while (history.length() > 30) history.remove(0)
        // history must start with a plain user text message
        while (history.length() > 0) {
            val m = history.getJSONObject(0)
            if (m.getString("role") == "user" && m.opt("content") is String) break
            history.remove(0)
        }
    }

    private fun ask(text: String) {
        if (busy) return
        val key = Prefs.key(this)
        addMsg(true, text)
        if (key.isBlank()) {
            addMsg(false, "Please add your Claude API key first: tap ⚙ Settings.")
            showSettings(); return
        }
        busy = true
        WakeService.instance?.pause()
        setStatus("Jack is thinking…")
        val startIdx = history.length()
        history.put(JSONObject().put("role", "user").put("content", text))
        val sys = systemPrompt()
        Thread {
            var reply = ""
            var failed = false
            try {
                for (round in 0 until 6) {
                    val res = Claude.send(key, sys, history, Actions.TOOLS)
                    val content = res.getJSONArray("content")
                    history.put(JSONObject().put("role", "assistant").put("content", content))
                    val texts = StringBuilder()
                    val results = JSONArray()
                    for (i in 0 until content.length()) {
                        val blk = content.getJSONObject(i)
                        when (blk.getString("type")) {
                            "text" -> texts.append(blk.getString("text")).append(" ")
                            "tool_use" -> {
                                val name = blk.getString("name")
                                ui.post { setStatus("Doing: ${name.replace('_', ' ')}…") }
                                val out = actions.run(name, blk.optJSONObject("input") ?: JSONObject())
                                results.put(JSONObject().put("type", "tool_result").put("tool_use_id", blk.getString("id")).put("content", out))
                            }
                        }
                    }
                    if (texts.isNotBlank()) reply = texts.toString().trim()
                    if (res.optString("stop_reason") != "tool_use" || results.length() == 0) break
                    history.put(JSONObject().put("role", "user").put("content", results))
                }
            } catch (e: Exception) {
                failed = true
                reply = "Sorry, " + (e.message ?: "something went wrong. Check your internet.")
            }
            ui.post {
                if (failed) while (history.length() > startIdx) history.remove(history.length() - 1)
                else trimHistory()
                busy = false
                val shown = reply.ifBlank { "Done." }
                addMsg(false, shown)
                setStatus("")
                speak(shown)
            }
        }.start()
    }
}
