package com.elsa.ai.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.WindowManager
import com.elsa.ai.control.ElsaAccessibilityService
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Asks the user to approve an action, over other apps when the accessibility service is on. */
object Confirm {
    var activity = WeakReference<Activity>(null)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var dismiss: (() -> Unit)? = null

    /** Blocks the calling worker thread. No answer within 60 seconds counts as No. */
    fun ask(message: String): Boolean {
        val latch = CountDownLatch(1)
        var allowed = false
        var dialog: AlertDialog? = null
        main.post {
            val service = ElsaAccessibilityService.instance
            val context = if (service != null) ContextThemeWrapper(service, android.R.style.Theme_Material_Dialog_Alert)
                          else activity.get()?.takeIf { !it.isFinishing }
            if (context == null) { latch.countDown(); return@post }
            try {
                dialog = AlertDialog.Builder(context)
                    .setTitle("ELSA needs your OK")
                    .setMessage(message)
                    .setCancelable(false)
                    .setPositiveButton("Allow") { _, _ -> allowed = true; latch.countDown() }
                    .setNegativeButton("No") { _, _ -> latch.countDown() }
                    .create()
                if (service != null) dialog?.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                dialog?.show()
            } catch (e: Exception) { latch.countDown() }
        }
        dismiss = { latch.countDown() }
        latch.await(60, TimeUnit.SECONDS)
        dismiss = null
        main.post { runCatching { dialog?.dismiss() } }
        // Give the dialog time to close before acting on the app underneath.
        Thread.sleep(400)
        return allowed
    }

    fun cancel() { dismiss?.invoke() }
}
