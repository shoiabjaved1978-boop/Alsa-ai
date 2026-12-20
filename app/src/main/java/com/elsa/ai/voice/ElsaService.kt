package com.elsa.ai.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.elsa.ai.Elsa
import com.elsa.ai.MainActivity
import com.elsa.ai.control.ElsaAccessibilityService

/** Keeps ELSA alive off screen and listens for "Elsa". Shows a notification the whole time. */
class ElsaService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var listener: Listener
    private var waitingForCommand = false
    private var pauseUntil = 0L

    private val tick = object : Runnable {
        override fun run() {
            if (!Elsa.visible && !Elsa.busy && !Elsa.speaking && !listener.active &&
                System.currentTimeMillis() >= pauseUntil) listen()
            main.postDelayed(this, 1500)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Elsa.init(this)
        listener = Listener(this, Elsa.prefs)
        instance = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { Elsa.prefs.put("halted", true); Elsa.stop(); stopSelf(); return START_NOT_STICKY }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopSelf(); return START_NOT_STICKY
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 30)
                startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(ID, notification())
        }.onFailure { stopSelf(); return START_NOT_STICKY }
        main.removeCallbacks(tick)
        main.postDelayed(tick, 1500)
        // A microphone service may only be started while the app is on screen, so no auto restart.
        return START_NOT_STICKY
    }

    private fun listen() {
        listener.start(onText = { heard ->
            val match = Elsa.WAKE.find(heard)
            val command = when {
                waitingForCommand -> heard
                match != null -> heard.substring(match.range.last + 1).trim(' ', ',', '.')
                else -> null
            }
            waitingForCommand = command != null && command.isEmpty()
            // Only the accessibility service lets an app open its screen from the background.
            val opener = ElsaAccessibilityService.instance
            if (waitingForCommand && opener != null) {
                waitingForCommand = false
                Elsa.listenOnOpen = true
                opener.startActivity(Intent(opener, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else if (waitingForCommand) Elsa.speaker.speak(if (Elsa.prefs.language == "hi-IN") "हाँ, बोलिए" else "Yes?")
            else if (command != null) Elsa.send(command)
        }, onEnd = { error ->
            // Wait longer after a real error so the recognizer is not restarted in a tight loop.
            if (error != null) pauseUntil = System.currentTimeMillis() + 10_000
        })
    }

    fun pause() { waitingForCommand = false; listener.stop() }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "ELSA in background", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ElsaService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("ELSA is listening")
            .setContentText("Say \"Elsa\" and your request")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        listener.stop()
        instance = null
        super.onDestroy()
    }

    companion object {
        var instance: ElsaService? = null
            private set
        private const val STOP = "com.elsa.ai.STOP"
        private const val CHANNEL = "background"
        private const val ID = 42
    }
}
