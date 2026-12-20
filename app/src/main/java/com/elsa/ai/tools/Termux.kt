package com.elsa.ai.tools

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Runs one shell command in the Termux app and waits for its output. */
object Termux {
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val HOME = "/data/data/com.termux/files/home"

    fun run(context: Context, command: String, cancelled: AtomicBoolean): JSONObject {
        check(context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) {
            "Allow Termux commands in ELSA Settings (Termux must be installed first)"
        }
        val action = "com.elsa.ai.TERMUX_${UUID.randomUUID()}"
        val latch = CountDownLatch(1)
        var result: Bundle? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                result = intent.getBundleExtra("result")
                latch.countDown()
            }
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, IntentFilter(action))
        try {
            // Termux fills in the result, so the PendingIntent has to be mutable.
            val flags = PendingIntent.FLAG_ONE_SHOT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val reply = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), flags)
            context.startForegroundService(Intent("com.termux.RUN_COMMAND")
                .setClassName("com.termux", "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", command))
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", reply))

            var waited = 0
            while (!latch.await(1, TimeUnit.SECONDS)) {
                check(!cancelled.get()) { "Stopped waiting; the command may still be running in Termux" }
                check(++waited < 900) { "No result after 15 minutes. Check Termux and allow-external-apps." }
            }
        } finally { context.unregisterReceiver(receiver) }

        val r = result ?: error("Termux returned no result")
        return JSONObject()
            .put("exitCode", r.getInt("exitCode", -1))
            .put("output", r.getString("stdout").orEmpty().takeLast(6000))
            .put("errors", (r.getString("stderr").orEmpty() + r.getString("errmsg").orEmpty()).takeLast(6000))
    }
}
