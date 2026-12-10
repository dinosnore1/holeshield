package com.dino.holeshield

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View

/** A drawn shield: primary when protected, muted surface with a pause bar when off. */
class ShieldView(c: Context) : View(c) {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shield = Path()
    private val check = Path()
    private val dot = RectF()
    private var on = false
    private var w = 0
    private var h = 0
    private var start: Long

    init {
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        stroke.style = Paint.Style.STROKE
        mark.style = Paint.Style.STROKE
        mark.strokeCap = Paint.Cap.ROUND
        mark.strokeJoin = Paint.Join.ROUND
        halo.style = Paint.Style.STROKE
        start = SystemClock.uptimeMillis()
    }

    fun setOn(value: Boolean) {
        if (on == value) return
        on = value
        if (w > 0 && h > 0) build()
        invalidate()
    }

    override fun onSizeChanged(width: Int, height: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(width, height, oldw, oldh)
        w = maxOf(1, width)
        h = maxOf(1, height)
        build()
    }

    private fun build() {
        val s = minOf(w, h) * 0.86f
        val ox = (w - s) / 2f
        val oy = (h - s) / 2f
        shield.reset()
        shield.moveTo(ox + s * 0.50f, oy + s * 0.05f)
        shield.lineTo(ox + s * 0.89f, oy + s * 0.18f)
        shield.lineTo(ox + s * 0.89f, oy + s * 0.47f)
        shield.cubicTo(
            ox + s * 0.89f, oy + s * 0.72f,
            ox + s * 0.70f, oy + s * 0.88f,
            ox + s * 0.50f, oy + s * 0.96f,
        )
        shield.cubicTo(
            ox + s * 0.30f, oy + s * 0.88f,
            ox + s * 0.11f, oy + s * 0.72f,
            ox + s * 0.11f, oy + s * 0.47f,
        )
        shield.lineTo(ox + s * 0.11f, oy + s * 0.18f)
        shield.close()

        check.reset()
        check.moveTo(ox + s * 0.32f, oy + s * 0.50f)
        check.lineTo(ox + s * 0.44f, oy + s * 0.62f)
        check.lineTo(ox + s * 0.69f, oy + s * 0.36f)

        val r = s * 0.035f
        dot.set(
            ox + s * 0.50f - r, oy + s * 0.70f - r,
            ox + s * 0.50f + r, oy + s * 0.70f + r,
        )

        val top = if (on) Ui.PRIMARY else Ui.SURFACE_CONTAINER_HIGH
        val bottom = if (on) Ui.PRIMARY_CONTAINER else Ui.SURFACE_CONTAINER_LOWEST
        fill.shader = LinearGradient(0f, oy, 0f, oy + s, top, bottom, Shader.TileMode.CLAMP)
        stroke.strokeWidth = maxOf(2f, s * 0.012f)
        stroke.color = if (on) Ui.withAlpha(Ui.PRIMARY, 0x99) else Ui.withAlpha(Ui.OUTLINE, 0x66)
        mark.strokeWidth = s * 0.085f
        mark.color = if (on) Ui.ON_PRIMARY else Ui.ON_SURFACE_VARIANT
        halo.strokeWidth = maxOf(2f, s * 0.010f)
        halo.color = Ui.PRIMARY
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = minOf(w, h) * 0.86f
        val cx = w / 2f
        val cy = h / 2f

        if (on) {
            val t = SystemClock.uptimeMillis() - start
            val phase = ((t % 2600) / 2600.0).toFloat()
            halo.alpha = (55 * (1 - phase)).toInt()
            canvas.drawCircle(cx, cy, s * (0.48f + 0.16f * phase), halo)
            postInvalidateOnAnimation()
        }

        canvas.drawPath(shield, fill)
        canvas.drawPath(shield, stroke)

        if (on) {
            canvas.drawPath(check, mark)
        } else {
            canvas.drawLine(cx, cy - s * 0.15f, cx, cy + s * 0.05f, mark)
            canvas.drawCircle(cx, cy + s * 0.16f, s * 0.035f, mark)
        }
    }
}
