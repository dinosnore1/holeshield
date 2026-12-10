package com.dino.holeshield

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * A small Material-style switch used by the settings rows. The row itself owns
 * the click action, so the switch is purely visual and never steals D-pad focus.
 */
class SwitchView(context: Context) : View(context) {

    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackRect = RectF()
    private var checkedState = false
    private var progress = 0f
    private var animator: ValueAnimator? = null

    init {
        isFocusable = false
        isClickable = false
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO)
    }

    fun setCheckedImmediate(value: Boolean) {
        checkedState = value
        progress = if (value) 1f else 0f
        invalidate()
    }

    fun isChecked(): Boolean = checkedState

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(Ui.dp(context, 50f), Ui.dp(context, 32f))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val trackH = Ui.dp(context, 22f).toFloat()
        val pad = Ui.dp(context, 3f).toFloat()
        trackRect.set(pad, (h - trackH) / 2f, w - pad, (h + trackH) / 2f)
        val radius = trackRect.height() / 2f

        track.style = Paint.Style.FILL
        track.color = if (checkedState) {
            if (Ui.dark) Ui.PRIMARY_CONTAINER else Ui.PRIMARY
        } else {
            Ui.SURFACE_CONTAINER_HIGHEST
        }
        canvas.drawRoundRect(trackRect, radius, radius, track)

        if (!checkedState) {
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = Ui.dp(context, 1f).toFloat()
            stroke.color = Ui.OUTLINE_VARIANT
            canvas.drawRoundRect(trackRect, radius, radius, stroke)
        }

        val thumbR = Ui.dp(context, 8.5f).toFloat()
        val travel = trackRect.width() - thumbR * 2f
        val cx = trackRect.left + thumbR + travel * progress
        val cy = trackRect.centerY()
        thumb.style = Paint.Style.FILL
        thumb.color = if (checkedState) {
            if (Ui.dark) Ui.TEXT else Ui.ON_PRIMARY
        } else {
            if (Ui.dark) Ui.TEXT else Ui.OUTLINE
        }
        canvas.drawCircle(cx, cy, thumbR, thumb)
    }

    fun animateTo(value: Boolean) {
        if (checkedState == value) return
        checkedState = value
        animator?.cancel()
        animator = ValueAnimator.ofFloat(progress, if (value) 1f else 0f)
        animator?.duration = 160L
        animator?.addUpdateListener { animation ->
            progress = animation.animatedValue as Float
            invalidate()
        }
        animator?.start()
    }
}
