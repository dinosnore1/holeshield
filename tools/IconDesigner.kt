import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.Point2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Draws the Hole Shield master icon and every launcher/banner size.
 * Run with tools/make-icons.sh.
 */
class IconDesigner {

    companion object {
        private val BG_TOP = Color(0x26203A)
        private val BG_BOTTOM = Color(0x11111A)
        private val VIOLET_TOP = Color(0xEADFFF)
        private val VIOLET = Color(0xC9B5FF)
        private val VIOLET_BOTTOM = Color(0xA68BE9)
        private val INK = Color(0x23183D)

        @JvmStatic
        @Throws(Exception::class)
        fun main(args: Array<String>) {
            val root = File(if (args.isNotEmpty()) args[0] else ".")
            val master = master(1024)
            write(File(root, "desktop/resources/icon-master.png"), master)

            val sizes = intArrayOf(48, 72, 96, 144, 192)
            val dirs = arrayOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")
            for (i in sizes.indices) {
                write(
                    File(root, "res/mipmap-" + dirs[i] + "/ic_launcher.png"),
                    resize(master, sizes[i]),
                )
            }
            write(File(root, "res/drawable/ic_launcher.png"), resize(master, 192))
            write(
                File(root, "res/drawable/ic_launcher_foreground.png"),
                foreground(432),
            )
            write(File(root, "res/drawable/banner.png"), resize(banner(), 320, 180))
            println("wrote icons under " + root.absolutePath)
        }

        private fun master(size: Int): BufferedImage {
            val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val g = graphics(image)
            val s = size.toFloat()
            val background = RoundRectangle2D.Double(
                0.0, 0.0, s.toDouble(), s.toDouble(), s * 0.22, s * 0.22,
            )
            g.paint = LinearGradientPaint(
                0f, 0f, 0f, s,
                floatArrayOf(0f, 1f), arrayOf(BG_TOP, BG_BOTTOM),
            )
            g.fill(background)

            g.clip = background
            g.paint = RadialGradientPaint(
                Point2D.Double(s * 0.34, s * 0.22),
                s * 0.72f, floatArrayOf(0f, 1f),
                arrayOf(violetGlow(44), violetGlow(0)),
            )
            g.fillRect(0, 0, size, size)
            g.clip = null

            g.color = Color(255, 255, 255, 18)
            g.stroke = BasicStroke(s * 0.006f)
            g.draw(
                RoundRectangle2D.Double(
                    s * 0.012, s * 0.012,
                    s * 0.976, s * 0.976, s * 0.205, s * 0.205,
                ),
            )

            drawShield(g, s * 0.5, s * 0.5, s * 0.56, s * 0.64, s * 0.035)
            g.dispose()
            return image
        }

        private fun foreground(size: Int): BufferedImage {
            val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val g = graphics(image)
            val s = size.toFloat()
            drawShield(g, s * 0.5, s * 0.5, s * 0.60, s * 0.68, s * 0.03)
            g.dispose()
            return image
        }

        private fun drawShield(
            g: Graphics2D, cx: Double, cy: Double,
            w: Double, h: Double, shadow: Double,
        ) {
            val shield = shield(cx, cy, w, h)

            g.color = Color(0, 0, 0, 82)
            g.translate(0.0, shadow)
            g.fill(shield)
            g.translate(0.0, -shadow)

            g.paint = LinearGradientPaint(
                (cx - w / 2).toFloat(), (cy - h / 2).toFloat(),
                (cx + w / 2).toFloat(), (cy + h / 2).toFloat(),
                floatArrayOf(0f, 0.45f, 1f),
                arrayOf(VIOLET_TOP, VIOLET, VIOLET_BOTTOM),
            )
            g.fill(shield)

            g.color = Color(255, 255, 255, 46)
            g.stroke = BasicStroke((w * 0.012).toFloat())
            g.draw(shield)

            val check = Path2D.Double()
            check.moveTo(cx - w * 0.22, cy + h * 0.01)
            check.lineTo(cx - w * 0.04, cy + h * 0.19)
            check.lineTo(cx + w * 0.26, cy - h * 0.17)
            g.color = INK
            g.stroke = BasicStroke(
                (w * 0.115).toFloat(), BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND,
            )
            g.draw(check)
        }

        private fun shield(cx: Double, cy: Double, w: Double, h: Double): Path2D {
            val left = cx - w / 2
            val right = cx + w / 2
            val top = cy - h / 2
            val bottom = cy + h / 2
            val shoulder = top + h * 0.13
            val p = Path2D.Double()
            p.moveTo(cx, top)
            p.curveTo(
                cx + w * 0.24, top + h * 0.02,
                right - w * 0.03, shoulder - h * 0.01, right, shoulder,
            )
            p.lineTo(right, cy + h * 0.01)
            p.curveTo(right, cy + h * 0.30, cx + w * 0.30, cy + h * 0.43, cx, bottom)
            p.curveTo(
                cx - w * 0.30, cy + h * 0.43, left, cy + h * 0.30, left,
                cy + h * 0.01,
            )
            p.lineTo(left, shoulder)
            p.curveTo(
                left + w * 0.03, shoulder - h * 0.01,
                cx - w * 0.24, top + h * 0.02, cx, top,
            )
            p.closePath()
            return p
        }

        private fun banner(): BufferedImage {
            val w = 640
            val h = 360
            val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = graphics(image)
            g.paint = LinearGradientPaint(
                0f, 0f, w.toFloat(), h.toFloat(),
                floatArrayOf(0f, 1f),
                arrayOf(BG_TOP, BG_BOTTOM),
            )
            g.fillRect(0, 0, w, h)
            g.paint = RadialGradientPaint(
                Point2D.Double(120.0, 40.0), 300f,
                floatArrayOf(0f, 1f),
                arrayOf(violetGlow(34), violetGlow(0)),
            )
            g.fillRect(0, 0, w, h)

            val icon = resize(master(512), 190)
            g.drawImage(icon, 38, 85, null)

            g.color = Color(0xF2EDF9)
            g.font = Font("SansSerif", Font.BOLD, 52)
            g.drawString("HOLE SHIELD", 252, 170)
            g.color = VIOLET
            g.font = Font("SansSerif", Font.BOLD, 24)
            g.drawString("TV · DNS FILTER", 255, 212)
            g.color = Color(0xBDB7CC)
            g.font = Font("SansSerif", Font.PLAIN, 17)
            g.drawString("BLOCK ADS · TRACKERS · TELEMETRY", 255, 247)

            g.color = violetGlow(90)
            g.stroke = BasicStroke(2f)
            g.drawLine(255, 270, 588, 270)
            g.dispose()
            return image
        }

        private fun violetGlow(alpha: Int): Color =
            Color(VIOLET.red, VIOLET.green, VIOLET.blue, alpha)

        private fun graphics(image: BufferedImage): Graphics2D {
            val g = image.createGraphics()
            g.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            g.setRenderingHint(
                RenderingHints.KEY_STROKE_CONTROL,
                RenderingHints.VALUE_STROKE_PURE,
            )
            g.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BICUBIC,
            )
            g.setRenderingHint(
                RenderingHints.KEY_RENDERING,
                RenderingHints.VALUE_RENDER_QUALITY,
            )
            return g
        }

        private fun resize(source: BufferedImage, size: Int): BufferedImage =
            resize(source, size, size)

        private fun resize(source: BufferedImage, w: Int, h: Int): BufferedImage {
            val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = graphics(image)
            g.drawImage(source, 0, 0, w, h, null)
            g.dispose()
            return image
        }

        @Throws(Exception::class)
        private fun write(file: File, image: BufferedImage) {
            val parent = file.parentFile
            if (parent != null) parent.mkdirs()
            ImageIO.write(image, "png", file)
        }
    }
}
