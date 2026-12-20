package com.elsa.ai.control

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import com.elsa.ai.Elsa
import com.elsa.ai.MainActivity
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Screen sharing. After the user allows it, ELSA keeps the last few frames of the screen in memory only
 * (nothing is saved or sent) and sends one frame to Gemini only when you ask about your screen.
 * Frames are not stored while ELSA itself is on screen, so ELSA sees the app you were using.
 */
class ScreenShareService : Service() {
    private class Frame(val at: Long, val jpeg: ByteArray)

    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var thread: HandlerThread? = null
    private val frames = ArrayDeque<Frame>()
    private var lastStored = 0L
    private var hiddenAt = 0L          // when ELSA came to the front (0 = it is not in front)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val grant: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (grant == null || code == 0) { stopSelf(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY

        // Android 14 requires the foreground service to be running before the projection is created.
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        try { begin(code, grant) } catch (e: Exception) { stopSelf(); return START_NOT_STICKY }
        instance = this
        return START_NOT_STICKY
    }

    private fun begin(code: Int, grant: Intent) {
        val worker = HandlerThread("elsa-share").also { it.start(); thread = it }
        val handler = Handler(worker.looper)
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, grant)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, handler)

        val dm = resources.displayMetrics
        val scale = minOf(1f, MAX_SIDE / max(dm.widthPixels, dm.heightPixels).toFloat())
        val w = (dm.widthPixels * scale).toInt().coerceAtLeast(2)
        val h = (dm.heightPixels * scale).toInt().coerceAtLeast(2)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        display = p.createVirtualDisplay("elsa-share", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
        r.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (Elsa.visible) { if (hiddenAt == 0L) hiddenAt = now; return@setOnImageAvailableListener }
                hiddenAt = 0L
                if (now - lastStored < 700) return@setOnImageAvailableListener
                lastStored = now
                val plane = image.planes[0]
                val rowPad = plane.rowStride - plane.pixelStride * w
                val wide = Bitmap.createBitmap(w + rowPad / plane.pixelStride, h, Bitmap.Config.ARGB_8888)
                wide.copyPixelsFromBuffer(plane.buffer)
                val bmp = Bitmap.createBitmap(wide, 0, 0, w, h)
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 70, out)
                synchronized(frames) {
                    frames.addLast(Frame(now, out.toByteArray()))
                    while (frames.size > KEEP) frames.removeFirst()
                }
            } catch (_: Exception) {
            } finally { image.close() }
        }, handler)
    }

    private fun pick(): ByteArray? = synchronized(frames) {
        if (frames.isEmpty()) return null
        // The screen may have been caught with the notification panel or ELSA sliding in, so use a frame
        // from just before ELSA came to the front.
        val limit = if (hiddenAt > 0) hiddenAt - 1500 else Long.MAX_VALUE
        (frames.lastOrNull { it.at <= limit } ?: frames.first()).jpeg
    }

    private fun notification(): Notification {
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(NotificationChannel(CHANNEL, "Screen sharing", NotificationManager.IMPORTANCE_LOW))
        val ask = PendingIntent.getActivity(this, 1,
            Intent(this, MainActivity::class.java).putExtra("ask", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 2,
            Intent(this, ScreenShareService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("ELSA can see your screen")
            .setContentText("Tap \"Ask ELSA\" and ask about what is on screen")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_btn_speak_now), "Ask ELSA", ask).build())
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop sharing", stop).build())
            .build()
    }

    override fun onDestroy() {
        instance = null
        runCatching { display?.release() }
        runCatching { reader?.close() }
        runCatching { projection?.stop() }
        thread?.quitSafely()
        synchronized(frames) { frames.clear() }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "grant"
        private const val ACTION_STOP = "com.elsa.ai.STOP_SHARE"
        private const val CHANNEL = "elsa_share"
        private const val NOTIFICATION_ID = 7
        private const val MAX_SIDE = 1024f
        private const val KEEP = 6

        @Volatile var instance: ScreenShareService? = null
        val active get() = instance != null

        /** The latest frame from before ELSA came to the front, as JPEG bytes. Null if sharing is off. */
        fun frame(): ByteArray? = instance?.pick()
    }
}
