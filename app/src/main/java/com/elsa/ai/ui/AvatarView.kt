package com.elsa.ai.ui

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.sin

/** Original animated avatar drawn in code: blinking face with glowing state rings. */
class AvatarView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    enum class State { IDLE, LISTENING, THINKING, SPEAKING }
    var state = State.IDLE
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    private fun fill(color: Int) = paint.apply { this.color = color; style = Paint.Style.FILL }
    private fun line(color: Int, width: Float) = paint.apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        val t = SystemClock.uptimeMillis() / 1000f
        val u = height / 200f
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(u, u)

        val glow = when (state) {
            State.LISTENING -> 0xFF22D3EE.toInt()
            State.THINKING -> 0xFF3B82F6.toInt()
            else -> 0xFF8B5CF6.toInt()
        }
        val pulse = if (state == State.IDLE) 1f else 4f
        for (i in 0..2) {
            val r = 78f + i * 8 + sin(t * pulse + i) * pulse
            canvas.drawCircle(0f, 0f, r, line(glow and 0x00FFFFFF or ((150 - i * 45) shl 24), 3f))
        }
        if (state == State.THINKING) {
            box.set(-88f, -88f, 88f, 88f)
            canvas.drawArc(box, t * 240 % 360, 80f, false, line(0xFF22D3EE.toInt(), 5f))
        }

        box.set(-50f, -62f, 50f, 68f); canvas.drawOval(box, fill(0xFF5B3BB5.toInt()))   // hair
        box.set(-36f, -42f, 36f, 52f); canvas.drawOval(box, fill(0xFFF2C9B4.toInt()))   // face
        box.set(-40f, -56f, 46f, -20f); canvas.drawOval(box, fill(0xFF6D4AD0.toInt()))  // fringe
        val blink = if (t % 4f < 0.15f) 1f else 6f
        for (x in listOf(-15f, 15f)) {
            box.set(x - 6, -blink, x + 6, blink); canvas.drawOval(box, fill(0xFF1B2A4A.toInt()))
            canvas.drawCircle(x + 2, -blink / 3, blink / 4, fill(0xFF22D3EE.toInt()))
        }
        if (state == State.SPEAKING) {
            val open = 2f + abs(sin(t * 11)) * 7
            box.set(-9f, 25f - open / 2, 9f, 25f + open); canvas.drawOval(box, fill(0xFF9B3B5A.toInt()))
        } else {
            box.set(-12f, 10f, 12f, 30f); canvas.drawArc(box, 30f, 120f, false, line(0xFF9B3B5A.toInt(), 3f))
        }
        if (state == State.LISTENING || state == State.SPEAKING) {
            for (side in listOf(-1, 1)) for (i in 0..4) {
                val h = 6f + abs(sin(t * 7 + i * 1.3f)) * 22
                val x = side * (112f + i * 10)
                canvas.drawLine(x, -h, x, h, line(0xFF22D3EE.toInt(), 4f))
            }
        }
        canvas.restore()
        if (isShown) postInvalidateDelayed(if (state == State.IDLE) 66 else 33)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate()
    }
}
