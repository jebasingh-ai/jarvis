package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Shader
import android.graphics.RadialGradient
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min
import kotlin.math.max
import kotlin.math.cos
import kotlin.math.sin

/**
 * Status orb: a plain disc that breathes when ready, sends out rings while listening and has a
 * thin spinning arc while working.
 */
class ArcReactorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    enum class Mode { OFF, IDLE, LISTENING, WORKING }

    var mode: Mode = Mode.OFF
        set(value) { field = value; invalidate() }

    /** Disable for screenshots/tests so a single static frame is drawn. */
    var animate = true

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val arc = RectF()
    private val startTime = System.currentTimeMillis()

    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** A glowing arc-reactor: a tick ring, counter-rotating segments, pulses while listening, and a bright core. */
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = if (animate) (System.currentTimeMillis() - startTime) / 1000f else 0.4f
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f
        val core = r * 0.3f

        val color = when (mode) {
            Mode.OFF -> Color.rgb(44, 64, 70)
            Mode.WORKING -> Color.rgb(255, 255, 255)
            else -> Color.rgb(125, 249, 255)
        }
        val speed = when (mode) { Mode.OFF -> 0f; Mode.IDLE -> 0.35f; Mode.LISTENING -> 0.9f; Mode.WORKING -> 2.4f }
        val bright = if (mode == Mode.OFF) 0.4f else 1f

        // Soft glow behind everything.
        glow.shader = RadialGradient(cx, cy, r, intArrayOf(withAlpha(color, (95 * bright).toInt()), withAlpha(color, 0)), floatArrayOf(0.3f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r, glow)

        // Outer ring of ticks, turning slowly.
        ring.strokeWidth = max(1f, r * 0.012f)
        ring.color = withAlpha(color, (170 * bright).toInt())
        canvas.save()
        canvas.rotate(t * speed * 18f, cx, cy)
        for (i in 0 until 60) {
            val len = if (i % 5 == 0) r * 0.075f else r * 0.035f
            val a = Math.toRadians(i * 6.0)
            val c = cos(a).toFloat()
            val sn = sin(a).toFloat()
            canvas.drawLine(cx + c * r * 0.94f, cy + sn * r * 0.94f, cx + c * (r * 0.94f - len), cy + sn * (r * 0.94f - len), ring)
        }
        canvas.restore()

        // Three bright segments turning the other way.
        val ar = r * 0.72f
        arc.set(cx - ar, cy - ar, cx + ar, cy + ar)
        ring.strokeWidth = r * 0.04f
        ring.color = withAlpha(color, (230 * bright).toInt())
        for (k in 0 until 3) canvas.drawArc(arc, -t * speed * 50f + k * 120f, 72f, false, ring)

        // Thin inner ring and a second set of short segments.
        ring.strokeWidth = max(1f, r * 0.014f)
        ring.color = withAlpha(color, (120 * bright).toInt())
        canvas.drawCircle(cx, cy, r * 0.54f, ring)
        val br = r * 0.43f
        arc.set(cx - br, cy - br, cx + br, cy + br)
        ring.strokeWidth = r * 0.025f
        ring.color = withAlpha(color, (200 * bright).toInt())
        for (k in 0 until 6) canvas.drawArc(arc, t * speed * 70f + k * 60f, 28f, false, ring)

        if (mode == Mode.LISTENING) {
            // Two rings expanding outwards and fading.
            ring.strokeWidth = r * 0.02f
            for (i in 0 until 2) {
                val p = ((t * 0.8f + i * 0.5f) % 1f)
                ring.color = withAlpha(color, (110 * (1 - p)).toInt())
                canvas.drawCircle(cx, cy, core + (r * 0.95f - core) * p, ring)
            }
        }

        // The core: bright in the middle, colour at the edge.
        val breathe = if (mode == Mode.IDLE) 1f + 0.05f * sin(t * 1.6f) else 1f
        fill.shader = RadialGradient(cx, cy, core * breathe, intArrayOf(Color.WHITE, color, withAlpha(color, 200)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, core * breathe, fill)

        if (animate && mode != Mode.OFF && isAttachedToWindow) postInvalidateOnAnimation()
    }

    private fun withAlpha(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
}
