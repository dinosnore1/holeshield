package com.dino.holeshield

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.RenderingHints
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.util.function.Consumer
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JSlider
import javax.swing.JTextField
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.plaf.basic.BasicSliderUI

object DesktopAccentPicker {

    @JvmStatic
    fun show(parent: Component?, initial: AccentPalette, save: Consumer<String>) {
        val theme = Theme.get()
        val rgb = if (initial === AccentPalette.DEFAULT && !theme.dark) {
            0x0E7C55
        } else {
            initial.chosen(theme.dark)
        }
        val field = Field(rgb)
        val body = JPanel(BorderLayout(0, 8))
        body.isOpaque = false
        val top = JPanel(BorderLayout(8, 0))
        top.isOpaque = false
        val preview = JLabel()
        preview.preferredSize = Dimension(32, 32)
        preview.isOpaque = true
        preview.border = BorderFactory.createLineBorder(theme.border)
        top.add(preview, BorderLayout.WEST)
        val hex = JTextField(AccentPalette.hex(rgb))
        hex.accessibleContext.accessibleName = "Hex color"
        top.add(hex)
        body.add(top, BorderLayout.NORTH)
        body.add(field)
        val brightness = JSlider(0, 255, Math.round(field.hsv[2] * 255))
        brightness.isOpaque = false
        brightness.setUI(object : BasicSliderUI(brightness) {
            override fun paintTrack(g: Graphics?) {
                if (trackRect.width <= 0) return
                val draw = g!!.create() as Graphics2D
                draw.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON,
                )
                draw.setPaint(
                    GradientPaint(
                        trackRect.x.toFloat(), 0f, Color.BLACK,
                        (trackRect.x + trackRect.width).toFloat(), 0f,
                        brightness.foreground,
                    ),
                )
                val y = trackRect.y + (trackRect.height - 14) / 2
                draw.fillRoundRect(trackRect.x, y, trackRect.width, 14, 14, 14)
                draw.dispose()
            }
        })
        brightness.accessibleContext.accessibleName = "Brightness"
        body.add(brightness, BorderLayout.SOUTH)
        val apply = JButton("Apply")
        val reset = JButton("Reset")
        val cancel = JButton("Cancel")
        val pane = JOptionPane(
            body, JOptionPane.PLAIN_MESSAGE,
            JOptionPane.DEFAULT_OPTION, null,
            arrayOf<Any>(reset, cancel, apply), apply,
        )
        val dialog: JDialog = pane.createDialog(parent, "Accent color")
        dialog.rootPane.defaultButton = apply
        apply.addActionListener {
            dialog.dispose()
            save.accept(AccentPalette.fromId(hex.text).id)
        }
        reset.addActionListener {
            dialog.dispose()
            save.accept("default")
        }
        cancel.addActionListener { dialog.dispose() }
        var syncing = false
        val refresh = Runnable {
            preview.background = Color(field.rgb())
            brightness.foreground = Color.getHSBColor(field.hsv[0], field.hsv[1], 1f)
            field.repaint()
        }
        field.changed = Runnable {
            syncing = true
            hex.text = AccentPalette.hex(field.rgb())
            brightness.value = Math.round(field.hsv[2] * 255)
            syncing = false
            apply.isEnabled = true
            refresh.run()
        }
        hex.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent?) {
                update()
            }

            override fun removeUpdate(e: DocumentEvent?) {
                update()
            }

            override fun changedUpdate(e: DocumentEvent?) {
                update()
            }

            private fun update() {
                if (syncing) return
                val valid = hex.text.matches(Regex("#?[0-9a-fA-F]{6}"))
                apply.isEnabled = valid
                if (!valid) return
                field.setRgb(AccentPalette.fromId(hex.text).chosen(theme.dark))
                syncing = true
                brightness.value = Math.round(field.hsv[2] * 255)
                syncing = false
                refresh.run()
            }
        })
        brightness.addChangeListener {
            if (syncing) return@addChangeListener
            field.hsv[2] = brightness.value / 255f
            field.changed?.run()
        }
        refresh.run()
        dialog.isVisible = true
        dialog.dispose()
    }

    private class Field(rgb: Int) : JPanel() {
        val hsv = FloatArray(3)
        var changed: Runnable? = null

        init {
            setRgb(rgb)
            preferredSize = Dimension(320, 140)
            isFocusable = true
            accessibleContext.accessibleName = "Hue and saturation"
            val mouse = object : MouseAdapter() {
                override fun mousePressed(e: MouseEvent?) {
                    requestFocusInWindow()
                    if (e != null) update(e)
                }

                override fun mouseDragged(e: MouseEvent?) {
                    if (e != null) update(e)
                }

                private fun update(e: MouseEvent) {
                    hsv[0] = minOf(.99999f, clamp(e.x / width.toFloat()))
                    hsv[1] = 1 - clamp(e.y / height.toFloat())
                    changed?.run()
                }
            }
            addMouseListener(mouse)
            addMouseMotionListener(mouse)
            addKeyListener(object : KeyAdapter() {
                override fun keyPressed(e: KeyEvent?) {
                    if (e == null) return
                    when (e.keyCode) {
                        KeyEvent.VK_LEFT -> hsv[0] = (hsv[0] + .99f) % 1f
                        KeyEvent.VK_RIGHT -> hsv[0] = (hsv[0] + .01f) % 1f
                        KeyEvent.VK_UP -> hsv[1] = clamp(hsv[1] + .04f)
                        KeyEvent.VK_DOWN -> hsv[1] = clamp(hsv[1] - .04f)
                        else -> return
                    }
                    changed?.run()
                    e.consume()
                }
            })
        }

        fun setRgb(rgb: Int) {
            Color.RGBtoHSB((rgb shr 16) and 255, (rgb shr 8) and 255, rgb and 255, hsv)
        }

        fun rgb(): Int = Color.HSBtoRGB(hsv[0], hsv[1], hsv[2])

        override fun paintComponent(g: Graphics?) {
            super.paintComponent(g)
            val w = width
            val h = height
            if (w < 2 || h < 2) return
            val draw = g!!.create() as Graphics2D
            draw.paint = LinearGradientPaint(
                0f, 0f, w.toFloat(), 0f,
                floatArrayOf(0f, 1f / 6, 2f / 6, .5f, 4f / 6, 5f / 6, 1f),
                arrayOf(
                    Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN,
                    Color.BLUE, Color.MAGENTA, Color.RED,
                ),
            )
            draw.fillRect(0, 0, w, h)
            draw.paint = GradientPaint(
                0f, 0f, Color(255, 255, 255, 0), 0f, h.toFloat(), Color.WHITE,
            )
            draw.fillRect(0, 0, w, h)
            val x = ((w - 18) * hsv[0]).toInt()
            val y = ((h - 18) * (1 - hsv[1])).toInt()
            draw.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            draw.color = Color.WHITE
            draw.fillOval(x, y, 18, 18)
            draw.color = Color(rgb())
            draw.fillOval(x + 2, y + 2, 14, 14)
            draw.dispose()
        }

        private fun clamp(v: Float): Float = maxOf(0f, minOf(1f, v))
    }
}
