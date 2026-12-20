package com.elsa.ai.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ElsaAccessibilityService : AccessibilityService() {
    private var nodes = listOf<AccessibilityNodeInfo>()

    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { instance = null; super.onDestroy() }

    fun currentPackage(): String = rootInActiveWindow?.packageName?.toString() ?: ""

    /** Numbered list of visible elements. Password contents are never read. */
    fun readScreen(): String {
        val root = rootInActiveWindow ?: return "No readable window"
        val found = mutableListOf<AccessibilityNodeInfo>()
        val out = StringBuilder("app: ${root.packageName}\n")
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (found.size >= 150 || depth > 40) return
            val text = if (n.isPassword) "(password field)" else own(n)
            if (n.isVisibleToUser && (n.isClickable || n.isEditable || n.isScrollable || text.isNotBlank())) {
                val kind = when {
                    n.isEditable -> "input"
                    n.isCheckable -> if (n.isChecked) "toggle:on" else "toggle:off"
                    n.isClickable -> "button"
                    n.isScrollable -> "scrollable"
                    else -> "text"
                }
                out.append("[${found.size}] $kind \"${(if (n.isPassword) text else label(n)).take(120)}\"\n")
                found += n
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        nodes = found
        return out.toString()
    }

    private fun own(n: AccessibilityNodeInfo) =
        listOfNotNull(n.text, n.contentDescription, n.hintText).joinToString(" ").trim()

    /** Own text, or the text of children for unlabeled containers. */
    fun label(n: AccessibilityNodeInfo, depth: Int = 0): String {
        if (n.isPassword) return "password field"
        val mine = own(n)
        if (mine.isNotEmpty() || depth > 3) return mine
        return (0 until n.childCount).mapNotNull { n.getChild(it) }
            .joinToString(" ") { label(it, depth + 1) }.trim()
    }

    /** The node from the last read_screen, or null if the screen has changed. */
    fun node(index: Int): AccessibilityNodeInfo? = nodes.getOrNull(index)?.takeIf { it.refresh() && it.isVisibleToUser }

    fun click(node: AccessibilityNodeInfo): Boolean {
        var n: AccessibilityNodeInfo? = node
        while (n != null && !n.isClickable) n = n.parent
        if (n?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        val r = Rect().also { node.getBoundsInScreen(it) }
        return gesture(r.exactCenterX(), r.exactCenterY(), r.exactCenterX(), r.exactCenterY(), 60)
    }

    /** x and y are 0..1000 fractions of the screen. */
    fun tap(x: Int, y: Int) = gesture(px(x), py(y), px(x), py(y), 60)

    fun scroll(down: Boolean): Boolean =
        if (down) gesture(px(500), py(750), px(500), py(300), 350) else gesture(px(500), py(300), px(500), py(750), 350)

    fun swipeSideways(left: Boolean): Boolean =
        if (left) gesture(px(850), py(500), px(150), py(500), 300) else gesture(px(150), py(500), px(850), py(500), 300)

    private fun px(v: Int) = resources.displayMetrics.widthPixels * v.coerceIn(1, 999) / 1000f
    private fun py(v: Int) = resources.displayMetrics.heightPixels * v.coerceIn(1, 999) / 1000f

    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms)
        val latch = CountDownLatch(1)
        var ok = false
        val sent = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { ok = true; latch.countDown() }
            override fun onCancelled(d: GestureDescription?) { latch.countDown() }
        }, null)
        if (sent) latch.await(3, TimeUnit.SECONDS)
        return ok
    }

    fun focusedInput(): AccessibilityNodeInfo? = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    fun setText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun navigate(action: String): Boolean {
        val code = when (action) {
        "back" -> GLOBAL_ACTION_BACK
        "home" -> GLOBAL_ACTION_HOME
        "recents" -> GLOBAL_ACTION_RECENTS
        "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return false
        }
        return performGlobalAction(code)
    }

    /** JPEG screenshot as base64. Android 11+; secure windows are refused by the system. */
    fun screenshot(): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        val latch = CountDownLatch(1)
        var data: String? = null
        takeScreenshot(Display.DEFAULT_DISPLAY, { Thread(it).start() }, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val buffer = result.hardwareBuffer
                Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)?.let { full ->
                    val scale = minOf(1f, 1280f / maxOf(full.width, full.height))
                    val small = Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
                    val bytes = ByteArrayOutputStream()
                    small.compress(Bitmap.CompressFormat.JPEG, 80, bytes)
                    data = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
                }
                buffer.close()
                latch.countDown()
            }
            override fun onFailure(errorCode: Int) = latch.countDown()
        })
        latch.await(5, TimeUnit.SECONDS)
        return data
    }

    companion object { @Volatile var instance: ElsaAccessibilityService? = null }
}
