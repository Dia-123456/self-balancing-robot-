package com.grafito.balancebot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/** Round thumb joystick. jx = turn (-1..1, right +), jy = drive (-1..1, forward +). Springs back to centre. */
class Joystick(context: Context) : View(context) {
    var jx = 0f; private set
    var jy = 0f; private set
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 46, 56) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(90, 100, 115); style = Paint.Style.STROKE; strokeWidth = 4f
    }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(224, 86, 27) }

    override fun onMeasure(w: Int, h: Int) {
        val s = min(MeasureSpec.getSize(w), (220 * resources.displayMetrics.density).toInt())
        setMeasuredDimension(MeasureSpec.getSize(w), s)
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = height / 2f - 6f
        c.drawCircle(cx, cy, r, base)
        c.drawCircle(cx, cy, r * 0.5f, ring)
        c.drawCircle(cx + jx * r * 0.75f, cy - jy * r * 0.75f, r * 0.25f, knob)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val r = height / 2f * 0.75f
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                var dx = (e.x - width / 2f) / r
                var dy = -(e.y - height / 2f) / r
                val m = hypot(dx, dy)
                if (m > 1f) { dx /= m; dy /= m }
                jx = dx; jy = dy
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { jx = 0f; jy = 0f }
        }
        invalidate()
        return true
    }
}
