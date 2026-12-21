package com.grafito.balancebot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/**
 * Scrolling line chart: the last [windowS] seconds of one or more series,
 * y axis symmetric around zero and scaled to fit (never below [minSpan]).
 */
class LiveChart(
    context: Context,
    private val title: String,
    private val unit: String,
    private val minSpan: Float,
    private val series: List<Pair<String, Int>>,   // label, colour; a second series is drawn dashed
    private val windowS: Float = 10f,
) : View(context) {
    private val cap = 4000
    private val t = FloatArray(cap)
    private val v = Array(series.size) { FloatArray(cap) }
    private var n = 0
    private var head = 0                             // index of the oldest sample

    private val density = resources.displayMetrics.density
    private val grid = Paint().apply { color = Color.rgb(44, 51, 61); strokeWidth = 1f }
    private val axis = Paint().apply { color = Color.rgb(90, 100, 115); strokeWidth = 1.5f }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(151, 162, 174); textSize = 11f * density }
    private val head1 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(230, 234, 239); textSize = 13f * density; isFakeBoldText = true }
    private val lines = series.mapIndexed { k, (_, c) ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = c; style = Paint.Style.STROKE; strokeWidth = 2f * density
            if (k > 0) pathEffect = DashPathEffect(floatArrayOf(8f * density, 6f * density), 0f)
        }
    }
    private val path = Path()

    fun add(time: Float, vararg values: Float) {
        val i = (head + n) % cap
        t[i] = time
        for (k in series.indices) v[k][i] = values.getOrElse(k) { Float.NaN }
        if (n < cap) n++ else head = (head + 1) % cap
        postInvalidate()
    }

    fun clear() { n = 0; head = 0; invalidate() }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (150 * density).toInt())

    override fun onDraw(c: Canvas) {
        val left = 44f * density; val top = 22f * density
        val right = width - 8f * density; val bottom = height - 16f * density
        val now = if (n > 0) t[(head + n - 1) % cap] else 0f
        val t0 = now - windowS

        var span = minSpan
        for (j in 0 until n) {
            val i = (head + j) % cap
            if (t[i] < t0) continue
            for (k in series.indices) if (!v[k][i].isNaN()) span = max(span, abs(v[k][i]) * 1.15f)
        }
        fun x(time: Float) = left + (time - t0) / windowS * (right - left)
        fun y(value: Float) = (top + bottom) / 2 - value / span * (bottom - top) / 2

        // grid, zero line, labels
        for (f in listOf(-1f, -0.5f, 0.5f, 1f)) c.drawLine(left, y(f * span), right, y(f * span), grid)
        c.drawLine(left, y(0f), right, y(0f), axis)
        c.drawText(fmt(span), 2f * density, y(span) + 4f * density, label)
        c.drawText("0", 2f * density, y(0f) + 4f * density, label)
        c.drawText(fmt(-span), 2f * density, y(-span) + 4f * density, label)
        c.drawText("−${windowS.toInt()} s", left, height - 2f * density, label)
        c.drawText("now", right - 22f * density, height - 2f * density, label)

        // series
        for (k in series.indices) {
            path.reset()
            var started = false
            for (j in 0 until n) {
                val i = (head + j) % cap
                if (t[i] < t0 || v[k][i].isNaN()) { started = false; continue }
                val px = x(t[i]); val py = y(v[k][i].coerceIn(-span, span))
                if (started) path.lineTo(px, py) else { path.moveTo(px, py); started = true }
            }
            c.drawPath(path, lines[k])
        }

        // title with the latest values
        val latest = if (n > 0) series.indices.joinToString("   ") { k ->
            val value = v[k][(head + n - 1) % cap]
            "${series[k].first} ${if (value.isNaN()) "—" else fmt(value)}"
        } else ""
        c.drawText("$title ($unit)   $latest", left, 15f * density, head1)
    }

    private fun fmt(x: Float) = when {
        abs(x) >= 100 -> "%.0f".format(x)
        abs(x) >= 10 -> "%.1f".format(x)
        else -> "%.2f".format(x)
    }
}
