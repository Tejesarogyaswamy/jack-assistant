package com.jack.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer

/** Keeps listening in the background for "Hey Partha". */
class WakeService : Service() {
    companion object {
        var instance: WakeService? = null
        fun start(c: Context) {
            val i = Intent(c, WakeService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
        fun stop(c: Context) { c.stopService(Intent(c, WakeService::class.java)) }
    }

    private var sr: SpeechRecognizer? = null
    private val h = Handler(Looper.getMainLooper())
    private val safety = Handler(Looper.getMainLooper())
    private var running = false
    private var paused = false
    private var errorsInRow = 0

    override fun onBind(i: Intent?): IBinder? = null

    private val unlock = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_USER_PRESENT) Handler(Looper.getMainLooper()).postDelayed({ Briefing.onUnlock(this@WakeService) }, 1200)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        try {
            val f = android.content.IntentFilter(Intent.ACTION_USER_PRESENT)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(unlock, f, Context.RECEIVER_EXPORTED) else registerReceiver(unlock, f)
        } catch (e: Exception) {}
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        startFg()
        if (!running) {
            running = true
            listenSoon(400)
        }
        return START_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("wake", "Partha listening", NotificationManager.IMPORTANCE_LOW))
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "wake")
            .setContentTitle(if (Prefs.wake(this)) "Partha is listening" else "Partha is ready")
            .setContentText(if (Prefs.wake(this)) "Say \"Hey Partha\" anytime" else "Partha will wish you when you wake up")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, n)
    }

    fun pause() {
        paused = true
        h.removeCallbacksAndMessages(null)
        try { sr?.cancel() } catch (e: Exception) {}
    }

    fun resume() {
        safety.removeCallbacksAndMessages(null)
        paused = false
        listenSoon(600)
    }

    private fun listenSoon(ms: Long) {
        h.removeCallbacksAndMessages(null)
        h.postDelayed({ listen() }, ms)
    }

    private fun listen() {
        if (!running || paused) return
        if (!Prefs.wake(this)) return   // service may run only for the morning greeting
        try {
            if (sr == null) {
                sr = Recog.create(this)
                sr!!.setRecognitionListener(listener)
            }
            sr!!.startListening(Recog.intent(this, false))
        } catch (e: Exception) {
            listenSoon(3000)
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(p: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(v: Float) {}
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(b: Bundle?) {}
        override fun onEvent(t: Int, b: Bundle?) {}
        override fun onResults(b: Bundle?) {
            errorsInRow = 0
            val list = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
            for (t in list) {
                val cmd = Recog.afterWake(t)
                if (cmd != null) { trigger(cmd); return }
            }
            listenSoon(200)
        }
        override fun onError(e: Int) {
            errorsInRow++
            val wait = when {
                e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1500L
                e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> 30000L
                errorsInRow > 20 -> 5000L
                else -> 300L
            }
            if (e == SpeechRecognizer.ERROR_CLIENT || e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                try { sr?.destroy() } catch (x: Exception) {}
                sr = null
            }
            listenSoon(wait)
        }
    }

    private fun trigger(cmd: String) {
        paused = true
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("wake", true)
            .putExtra("command", cmd)
        try { startActivity(i) } catch (e: Exception) {}
        // If the app could not come up (e.g. "Display over other apps" not allowed), start listening again.
        safety.removeCallbacksAndMessages(null)
        safety.postDelayed({ if (paused && !MainActivity.active) resume() }, 8000)
    }

    override fun onDestroy() {
        try { unregisterReceiver(unlock) } catch (e: Exception) {}
        running = false
        h.removeCallbacksAndMessages(null)
        safety.removeCallbacksAndMessages(null)
        try { sr?.destroy() } catch (e: Exception) {}
        sr = null
        instance = null
        super.onDestroy()
    }
}

/** Lets Partha be chosen as the phone's default digital assistant. */
class ParthaVoiceService : VoiceInteractionService()

class ParthaSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = ParthaSession(this)
}

class ParthaSession(c: Context) : VoiceInteractionSession(c) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        val i = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("listen", true)
        try { startAssistantActivity(i) } catch (e: Exception) {
            try { context.startActivity(i) } catch (x: Exception) {}
        }
        hide()
    }
}

/** Placeholder required by Android for assistant apps. Partha itself uses Google's recognizer. */
class ParthaRecognitionService : RecognitionService() {
    override fun onStartListening(i: Intent?, cb: Callback?) {
        try { cb?.error(SpeechRecognizer.ERROR_CLIENT) } catch (e: Exception) {}
    }
    override fun onCancel(cb: Callback?) {}
    override fun onStopListening(cb: Callback?) {}
}
