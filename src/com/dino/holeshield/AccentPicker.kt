package com.dino.holeshield

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.SeekBar
import java.util.function.Consumer

object AccentPicker {

    @JvmStatic
    fun show(context: Context, initial: AccentPalette, save: Consumer<String>) {
        val body = Ui.column(context)
        val pad = Ui.dp(context, 20f)
        body.setPadding(pad, pad / 2, pad, pad / 2)
        val top = Ui.row(context)
        val swatch = View(context)
        val size = Ui.dp(context, 32f)
        top.addView(swatch, Ui.lp(size, size))
        val hex = EditText(context)
        hex.isSingleLine = true
        hex.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        hex.setTextColor(Ui.TEXT)
        hex.contentDescription = "Hex color"
        top.addView(hex, Ui.margins(Ui.lp(0, -2, 1f), pad / 2, 0, 0, 0))
        body.addView(top)
        val field = Field(context)
        body.addView(field, Ui.margins(Ui.lp(-1, Ui.dp(context, 134f)), 0, pad / 2, 0, 0))
        val brightness = SeekBar(context)
        brightness.max = 255
        brightness.contentDescription = "Brightness"
        body.addView(brightness, Ui.lp(-1, -2))
        if (Device.isTv(context)) {
            body.addView(
                Ui.text(
                    context,
                    "Select the color field to adjust with arrows. Select again to exit.",
                    12f, Ui.DIM, false,
                ),
            )
        }

        val dialog = Ui.builder(context).setTitle("Accent color").setView(body)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Reset") { _, _ -> save.accept("default") }
            .setPositiveButton("Apply") { _, _ ->
                save.accept(AccentPalette.fromId(hex.text.toString()).id)
            }
            .create()
        var syncing = false
        val refresh = Runnable {
            val color = Color.HSVToColor(field.hsv)
            swatch.background = Ui.rounded(context, color, 16f, 1, Ui.OUTLINE)
            val bright = Color.HSVToColor(floatArrayOf(field.hsv[0], field.hsv[1], 1f))
            val track = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.BLACK, bright),
            )
            track.cornerRadius = Ui.dp(context, 12f).toFloat()
            brightness.progressDrawable = track
            brightness.thumbTintList = ColorStateList.valueOf(Ui.TEXT)
            field.invalidate()
        }
        field.changed = Runnable {
            syncing = true
            hex.setText(AccentPalette.hex(Color.HSVToColor(field.hsv)))
            brightness.progress = Math.round(field.hsv[2] * 255)
            syncing = false
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = true
            refresh.run()
        }
        hex.setText(AccentPalette.hex(initial.chosen(Ui.dark)))
        Color.colorToHSV((0xFF000000L or initial.chosen(Ui.dark).toLong()).toInt(), field.hsv)
        brightness.progress = Math.round(field.hsv[2] * 255)
        hex.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (syncing) return
                val text = s.toString()
                val palette = AccentPalette.fromId(text)
                val valid = text.matches(Regex("#?[0-9a-fA-F]{6}"))
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).isEnabled = valid
                if (!valid) return
                Color.colorToHSV(
                    (0xFF000000L or palette.chosen(Ui.dark).toLong()).toInt(),
                    field.hsv,
                )
                brightness.progress = Math.round(field.hsv[2] * 255)
                refresh.run()
            }

            override fun afterTextChanged(text: Editable?) {
            }
        })
        brightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                field.hsv[2] = progress / 255f
                field.changed?.run()
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
            }
        })
        dialog.show()
        Ui.tintDialog(dialog)
        brightness.nextFocusUpId = field.id
        field.requestFocus()
        refresh.run()
    }

    private class Field(context: Context) : View(context) {
        val hsv = FloatArray(3)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var changed: Runnable? = null
        var adjusting = false

        init {
            id = View.generateViewId()
            isFocusable = true
            contentDescription = "Hue and saturation. Press Select to adjust with arrow keys."
        }

        override fun onDraw(canvas: Canvas) {
            val w = width
            val h = height
            if (w == 0 || h == 0) return
            paint.shader = LinearGradient(
                0f, 0f, w.toFloat(), 0f,
                intArrayOf(
                    Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN,
                    Color.BLUE, Color.MAGENTA, Color.RED,
                ),
                null, Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = LinearGradient(
                0f, 0f, 0f, h.toFloat(), 0x00FFFFFF, Color.WHITE, Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
            paint.shader = null
            val r = Ui.dp(context, 9f).toFloat()
            val x = r + (w - 2 * r) * hsv[0] / 360
            val y = r + (h - 2 * r) * (1 - hsv[1])
            paint.color = Color.WHITE
            canvas.drawCircle(x, y, r, paint)
            paint.color = Color.HSVToColor(hsv)
            canvas.drawCircle(x, y, r - 2, paint)
            if (hasFocus()) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = if (adjusting) 5f else 2f
                paint.color = Ui.PRIMARY
                canvas.drawRect(2f, 2f, w - 2f, h - 2f, paint)
                paint.style = Paint.Style.FILL
            }
        }

        override fun onTouchEvent(event: MotionEvent?): Boolean {
            val action = event!!.actionMasked
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                requestFocus()
                hsv[0] = minOf(359.99f, 360 * clamp(event.x / width))
                hsv[1] = 1 - clamp(event.y / height)
                changed?.run()
                return true
            }
            if (action == MotionEvent.ACTION_UP) {
                performClick()
                return true
            }
            return action == MotionEvent.ACTION_CANCEL
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (event!!.repeatCount == 0) {
                    adjusting = !adjusting
                    invalidate()
                }
                return true
            }
            if (adjusting) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> hsv[0] = (hsv[0] + 355) % 360
                    KeyEvent.KEYCODE_DPAD_RIGHT -> hsv[0] = (hsv[0] + 5) % 360
                    KeyEvent.KEYCODE_DPAD_UP -> hsv[1] = clamp(hsv[1] + .05f)
                    KeyEvent.KEYCODE_DPAD_DOWN -> hsv[1] = clamp(hsv[1] - .05f)
                    else -> return super.onKeyDown(keyCode, event)
                }
                changed?.run()
                return true
            }
            return super.onKeyDown(keyCode, event)
        }

        private fun clamp(f: Float): Float = maxOf(0f, minOf(1f, f))
    }
}
