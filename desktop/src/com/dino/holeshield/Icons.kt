package com.dino.holeshield

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import javax.swing.Icon

/** Hand-drawn vector icons, so the desktop port needs no image assets. */
object Icons {

    class ThemedIcon(
        @JvmField val name: String?,
        @JvmField val size: Int,
        @JvmField val color: Int,
    ) : Icon {

        override fun paintIcon(c: Component?, g: Graphics?, x: Int, y: Int) {
            val g2 = g!!.create() as Graphics2D
            g2.translate(x, y)
            val t = Theme.get()
            val value: Color = when (color) {
                1 -> t.accent
                2 -> t.muted
                3 -> t.danger
                4 -> t.onAccent
                5 -> t.warn
                6 -> t.success
                7 -> t.faint
                else -> t.text
            }
            paint(g2, name, size, value)
            g2.dispose()
        }

        override fun getIconWidth(): Int = size

        override fun getIconHeight(): Int = size
    }

    @JvmStatic
    fun icon(name: String?, size: Int, color: Int): Icon = ThemedIcon(name, size, color)

    @JvmStatic
    fun image(name: String?, size: Int, color: Color): BufferedImage {
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        paint(g, name, size, color)
        g.dispose()
        return image
    }

    @JvmStatic
    fun paint(g: Graphics2D, name: String?, size: Int, color: Color) {
        if (name == null) return
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(
            RenderingHints.KEY_ANTIALIASING,
            RenderingHints.VALUE_ANTIALIAS_ON,
        )
        g2.setRenderingHint(
            RenderingHints.KEY_STROKE_CONTROL,
            RenderingHints.VALUE_STROKE_PURE,
        )
        val scale = size / 24.0
        g2.scale(scale, scale)
        g2.color = color
        g2.stroke = BasicStroke(
            1.85f, BasicStroke.CAP_ROUND,
            BasicStroke.JOIN_ROUND,
        )
        when (name) {
            "shield" -> {
                g2.draw(shieldPath())
            }
            "shield-check" -> {
                g2.draw(shieldPath())
                val check = Path2D.Double()
                check.moveTo(8.2, 12.0)
                check.lineTo(10.9, 14.7)
                check.lineTo(16.0, 9.2)
                g2.draw(check)
            }
            "shield-fill" -> {
                g2.fill(shieldPath())
            }
            "dashboard" -> {
                val p = Path2D.Double()
                p.moveTo(3.5, 10.5)
                p.lineTo(12.0, 3.6)
                p.lineTo(20.5, 10.5)
                p.lineTo(20.5, 20.0)
                p.lineTo(14.5, 20.0)
                p.lineTo(14.5, 14.2)
                p.lineTo(9.5, 14.2)
                p.lineTo(9.5, 20.0)
                p.lineTo(3.5, 20.0)
                p.closePath()
                g2.draw(p)
            }
            "list" -> {
                g2.drawLine(4, 6, 20, 6)
                g2.drawLine(4, 12, 20, 12)
                g2.drawLine(4, 18, 14, 18)
            }
            "rules" -> {
                g2.drawLine(4, 7, 20, 7)
                g2.drawLine(4, 17, 20, 17)
                g2.fillOval(14, 4, 6, 6)
                g2.fillOval(5, 14, 6, 6)
            }
            "settings" -> {
                g2.drawOval(9, 9, 6, 6)
                for (i in 0 until 8) {
                    val a = Math.PI * i / 4.0
                    val x1 = 12 + Math.cos(a) * 7.2
                    val y1 = 12 + Math.sin(a) * 7.2
                    val x2 = 12 + Math.cos(a) * 9.4
                    val y2 = 12 + Math.sin(a) * 9.4
                    g2.draw(Line2D.Double(x1, y1, x2, y2))
                }
            }
            "play" -> {
                val p = Path2D.Double()
                p.moveTo(8.0, 5.5)
                p.lineTo(18.5, 12.0)
                p.lineTo(8.0, 18.5)
                p.closePath()
                g2.fill(p)
            }
            "stop" -> {
                g2.fillRoundRect(6, 6, 12, 12, 3, 3)
            }
            "pause" -> {
                g2.fillRoundRect(7, 5, 4, 14, 2, 2)
                g2.fillRoundRect(13, 5, 4, 14, 2, 2)
            }
            "refresh" -> {
                g2.drawArc(4, 4, 16, 16, 40, 280)
                val p = Path2D.Double()
                p.moveTo(18.4, 3.4)
                p.lineTo(19.2, 8.4)
                p.lineTo(14.2, 7.4)
                g2.draw(p)
            }
            "external" -> {
                g2.drawRoundRect(4, 7, 12, 13, 2, 2)
                g2.drawLine(13, 4, 20, 4)
                g2.drawLine(20, 4, 20, 11)
                g2.drawLine(20, 4, 11, 13)
            }
            "search" -> {
                g2.drawOval(4, 4, 12, 12)
                g2.draw(Line2D.Double(15.2, 15.2, 20.5, 20.5))
            }
            "plus" -> {
                g2.drawLine(12, 5, 12, 19)
                g2.drawLine(5, 12, 19, 12)
            }
            "trash" -> {
                g2.drawLine(4, 7, 20, 7)
                g2.draw(Line2D.Double(9.0, 7.0, 9.8, 4.5))
                g2.draw(Line2D.Double(15.0, 7.0, 14.2, 4.5))
                val p = Path2D.Double()
                p.moveTo(6.0, 7.0)
                p.lineTo(7.2, 20.0)
                p.lineTo(16.8, 20.0)
                p.lineTo(18.0, 7.0)
                g2.draw(p)
                g2.drawLine(10, 11, 10, 16)
                g2.drawLine(14, 11, 14, 16)
            }
            "check" -> {
                val p = Path2D.Double()
                p.moveTo(5.0, 12.5)
                p.lineTo(9.8, 17.3)
                p.lineTo(19.0, 7.2)
                g2.draw(p)
            }
            "x" -> {
                g2.drawLine(6, 6, 18, 18)
                g2.drawLine(18, 6, 6, 18)
            }
            "chevron" -> {
                val p = Path2D.Double()
                p.moveTo(9.0, 5.0)
                p.lineTo(16.0, 12.0)
                p.lineTo(9.0, 19.0)
                g2.draw(p)
            }
            "chevron-down" -> {
                val p = Path2D.Double()
                p.moveTo(5.0, 9.0)
                p.lineTo(12.0, 16.0)
                p.lineTo(19.0, 9.0)
                g2.draw(p)
            }
            "globe" -> {
                g2.drawOval(3, 3, 18, 18)
                g2.draw(Ellipse2D.Double(8.2, 3.0, 7.6, 18.0))
                g2.drawLine(3, 12, 21, 12)
            }
            "lock" -> {
                g2.drawRoundRect(5, 10, 14, 10, 3, 3)
                g2.drawArc(8, 4, 8, 11, 0, 180)
                g2.fillOval(11, 14, 2, 2)
            }
            "moon" -> {
                val p = Path2D.Double()
                p.moveTo(20.0, 14.2)
                p.curveTo(18.6, 15.1, 17.0, 15.5, 15.3, 15.5)
                p.curveTo(10.3, 15.5, 6.3, 11.5, 6.3, 6.5)
                p.curveTo(6.3, 5.3, 6.5, 4.1, 7.0, 3.0)
                p.curveTo(4.0, 4.6, 2.0, 7.8, 2.0, 11.5)
                p.curveTo(2.0, 16.7, 6.2, 21.0, 11.5, 21.0)
                p.curveTo(15.1, 21.0, 18.2, 18.9, 20.0, 14.2)
                p.closePath()
                g2.draw(p)
            }
            "sun" -> {
                g2.draw(Ellipse2D.Double(8.5, 8.5, 7.0, 7.0))
                for (i in 0 until 8) {
                    val a = Math.PI * i / 4.0
                    val x1 = 12 + Math.cos(a) * 8.0
                    val y1 = 12 + Math.sin(a) * 8.0
                    val x2 = 12 + Math.cos(a) * 10.0
                    val y2 = 12 + Math.sin(a) * 10.0
                    g2.draw(Line2D.Double(x1, y1, x2, y2))
                }
            }
            "monitor" -> {
                g2.drawRoundRect(3, 4, 18, 12, 2, 2)
                g2.drawLine(9, 20, 15, 20)
                g2.drawLine(12, 16, 12, 20)
            }
            "folder" -> {
                val p = Path2D.Double()
                p.moveTo(3.0, 7.0)
                p.lineTo(9.0, 7.0)
                p.lineTo(11.0, 9.0)
                p.lineTo(21.0, 9.0)
                p.lineTo(21.0, 19.0)
                p.lineTo(3.0, 19.0)
                p.closePath()
                g2.draw(p)
            }
            "power" -> {
                g2.drawArc(4, 5, 16, 16, -50, 280)
                g2.drawLine(12, 3, 12, 11)
            }
            "copy" -> {
                g2.drawRoundRect(8, 8, 12, 12, 2, 2)
                g2.drawRoundRect(4, 4, 12, 12, 2, 2)
            }
            "download" -> {
                g2.drawLine(12, 3, 12, 15)
                val p = Path2D.Double()
                p.moveTo(7.0, 10.5)
                p.lineTo(12.0, 15.5)
                p.lineTo(17.0, 10.5)
                g2.draw(p)
                g2.drawLine(4, 20, 20, 20)
            }
            "clock" -> {
                g2.drawOval(3, 3, 18, 18)
                g2.drawLine(12, 7, 12, 12)
                g2.drawLine(12, 12, 16, 14)
            }
            "chart" -> {
                g2.drawLine(4, 20, 20, 20)
                g2.fillRoundRect(6, 12, 3, 6, 1, 1)
                g2.fillRoundRect(11, 8, 3, 10, 1, 1)
                g2.fillRoundRect(16, 4, 3, 14, 1, 1)
            }
            "wifi" -> {
                g2.drawArc(-2, 2, 28, 24, 35, 110)
                g2.drawArc(2, 7, 20, 18, 35, 110)
                g2.fill(Ellipse2D.Double(10.5, 17.5, 3.0, 3.0))
            }
            "server" -> {
                g2.drawRoundRect(3, 4, 18, 6, 2, 2)
                g2.drawRoundRect(3, 14, 18, 6, 2, 2)
                g2.fill(Ellipse2D.Double(6.0, 6.5, 1.6, 1.6))
                g2.fill(Ellipse2D.Double(6.0, 16.5, 1.6, 1.6))
            }
            "filter" -> {
                val p = Path2D.Double()
                p.moveTo(3.0, 5.0)
                p.lineTo(21.0, 5.0)
                p.lineTo(14.0, 13.0)
                p.lineTo(14.0, 20.0)
                p.lineTo(10.0, 18.0)
                p.lineTo(10.0, 13.0)
                p.closePath()
                g2.draw(p)
            }
            "info" -> {
                g2.drawOval(3, 3, 18, 18)
                g2.fillOval(11, 7, 2, 2)
                g2.drawLine(12, 11, 12, 17)
            }
            "alert" -> {
                val p = Path2D.Double()
                p.moveTo(12.0, 3.0)
                p.lineTo(22.0, 20.5)
                p.lineTo(2.0, 20.5)
                p.closePath()
                g2.draw(p)
                g2.drawLine(12, 9, 12, 14)
                g2.fill(Ellipse2D.Double(11.0, 16.5, 2.0, 2.0))
            }
            else -> {
                g2.drawOval(4, 4, 16, 16)
            }
        }
        g2.dispose()
    }

    private fun shieldPath(): Path2D {
        val p = Path2D.Double()
        p.moveTo(12.0, 2.4)
        p.lineTo(20.0, 5.4)
        p.lineTo(20.0, 11.4)
        p.curveTo(20.0, 16.3, 16.7, 20.1, 12.0, 21.7)
        p.curveTo(7.3, 20.1, 4.0, 16.3, 4.0, 11.4)
        p.lineTo(4.0, 5.4)
        p.closePath()
        return p
    }
}
