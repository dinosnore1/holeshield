package com.dino.holeshield

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View

/**
 * Tonal Material 3 background with three soft colour glows. It is drawn only
 * when its size changes: a moving full-screen backdrop forces the whole window
 * to redraw every frame, which made the TV drop frames on every screen.
 */
class Backdrop(c: Context) : View(c) {

    private val basePaint = Paint()
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var base: LinearGradient? = null
    private var primaryGlow: RadialGradient? = null
    private var secondaryGlow: RadialGradient? = null
    private var tertiaryGlow: RadialGradient? = null
    private var w = 0
    private var h = 0

    init {
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
        glowPaint.setDither(true)
    }

    override fun onSizeChanged(width: Int, height: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(width, height, oldw, oldh)
        w = maxOf(1, width)
        h = maxOf(1, height)
        base = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                Ui.mix(Ui.BG, Ui.PRIMARY_CONTAINER, 0.28f),
                Ui.mix(Ui.BG, Ui.SURFACE_CONTAINER_LOW, 0.45f),
                Ui.mix(Ui.BG, Ui.TERTIARY_CONTAINER, 0.16f),
            ),
            floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP,
        )
        basePaint.shader = base

        val r = maxOf(w, h) * 0.55f
        primaryGlow = RadialGradient(
            0f, 0f, r,
            intArrayOf(
                Ui.withAlpha(Ui.PRIMARY, 0x30),
                Ui.withAlpha(Ui.PRIMARY, 0x14), Ui.withAlpha(Ui.PRIMARY, 0x00),
            ),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
        secondaryGlow = RadialGradient(
            0f, 0f, r * 0.9f,
            intArrayOf(
                Ui.withAlpha(Ui.SECONDARY, 0x26),
                Ui.withAlpha(Ui.SECONDARY, 0x10), Ui.withAlpha(Ui.SECONDARY, 0x00),
            ),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        tertiaryGlow = RadialGradient(
            0f, 0f, r * 0.8f,
            intArrayOf(
                Ui.withAlpha(Ui.TERTIARY, 0x22),
                Ui.withAlpha(Ui.TERTIARY, 0x0D), Ui.withAlpha(Ui.TERTIARY, 0x00),
            ),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), basePaint)
        drawGlow(canvas, primaryGlow, w * 0.20f, h * 0.10f, maxOf(w, h) * 0.55f, 190)
        drawGlow(canvas, secondaryGlow, w * 0.82f, h * 0.22f, maxOf(w, h) * 0.50f, 170)
        drawGlow(canvas, tertiaryGlow, w * 0.62f, h * 0.95f, maxOf(w, h) * 0.45f, 150)
    }

    private fun drawGlow(
        canvas: Canvas,
        shader: RadialGradient?,
        x: Float,
        y: Float,
        r: Float,
        alpha: Int,
    ) {
        if (shader == null) return
        glowPaint.shader = shader
        glowPaint.alpha = alpha
        canvas.save()
        canvas.translate(x, y)
        canvas.drawCircle(0f, 0f, r, glowPaint)
        canvas.restore()
    }
}
