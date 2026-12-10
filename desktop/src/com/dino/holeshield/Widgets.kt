package com.dino.holeshield

import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.LinearGradientPaint
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.util.Locale
import java.util.function.Consumer
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultListCellRenderer
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JSlider
import javax.swing.JTable
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.SwingConstants
import javax.swing.border.AbstractBorder
import javax.swing.border.EmptyBorder
import javax.swing.plaf.basic.BasicComboBoxUI
import javax.swing.plaf.basic.BasicScrollBarUI
import javax.swing.plaf.basic.BasicSliderUI
import javax.swing.table.DefaultTableCellRenderer

/** Small Swing widget kit used by the desktop control panel. */
object Widgets {

    const val PRIMARY = 0
    const val TONAL = 1
    const val GHOST = 2
    const val DANGER = 3
    const val OUTLINE = 4

    // ------------------------------------------------------------------ labels

    class ThemedLabel(text: String?, role: Int, align: Int) : JLabel(text, align) {
        private val roleValue: Int = role

        init {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
        }

        override fun getForeground(): Color {
            val t = Theme.get()
            return when (roleValue) {
                1 -> t.muted
                2 -> t.faint
                3 -> t.accent
                4 -> t.danger
                5 -> t.onAccentSoft
                6 -> t.warn
                else -> t.text
            }
        }
    }

    @JvmStatic
    fun label(text: String?, size: Float, style: Int, role: Int): JLabel {
        val label = ThemedLabel(text, role, SwingConstants.LEFT)
        label.font = Theme.font(size, style)
        return label
    }

    @JvmStatic
    fun title(text: String?): JLabel = label(text, 20f, Font.BOLD, 0)

    @JvmStatic
    fun section(text: String?): JLabel {
        val label = label(text, 11f, Font.BOLD, 1)
        label.border = EmptyBorder(0, 1, 7, 0)
        return label
    }

    @JvmStatic
    fun hint(text: String?): JLabel {
        val label = label(text, 11.5f, Font.PLAIN, 1)
        label.border = EmptyBorder(4, 0, 0, 0)
        return label
    }

    @JvmStatic
    fun muted(text: String?): JLabel = label(text, 12f, Font.PLAIN, 1)

    // ------------------------------------------------------------------- cards

    open class RoundedPanel : JPanel {
        private var fillValue: Color? = null
        private var borderValue: Color? = null
        private var radiusValue = 16
        private var shadowValue = false
        private var clipValue = false

        constructor() : super() {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
        }

        constructor(layout: java.awt.LayoutManager) : super(layout) {
            isOpaque = false
            alignmentX = LEFT_ALIGNMENT
        }

        fun setFill(color: Color?) {
            fillValue = color
        }

        fun setBorderColor(color: Color?) {
            borderValue = color
        }

        fun setRadius(radius: Int) {
            radiusValue = radius
        }

        fun setShadow(shadow: Boolean) {
            shadowValue = shadow
        }

        /** Keeps square children (tables, scroll panes) inside the rounded edge. */
        fun setClipChildren(clipChildren: Boolean) {
            clipValue = clipChildren
        }

        override fun paintChildren(g: Graphics?) {
            if (!clipValue) {
                super.paintChildren(g)
                return
            }
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            g2.clip(
                RoundRectangle2D.Double(
                    0.0, 0.0, width.toDouble(), height.toDouble(),
                    radiusValue.toDouble(), radiusValue.toDouble(),
                ),
            )
            super.paintChildren(g2)
            g2.dispose()
        }

        override fun paintComponent(g: Graphics?) {
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val w = width
            val h = height
            val shape = RoundRectangle2D.Double(
                0.5, 0.5,
                maxOf(0, w - 1).toDouble(), maxOf(0, h - 1).toDouble(),
                radiusValue.toDouble(), radiusValue.toDouble(),
            )
            if (shadowValue) {
                // Two stacked offsets give a soft edge without a blur filter.
                for (i in 2 downTo 1) {
                    g2.color = Theme.alpha(t.shadow, t.shadow.alpha / (i * 2))
                    g2.fill(
                        RoundRectangle2D.Double(
                            0.5, (i + 0.5),
                            maxOf(0, w - 1).toDouble(), maxOf(0, h - 1).toDouble(),
                            radiusValue.toDouble(), radiusValue.toDouble(),
                        ),
                    )
                }
            }
            g2.color = fillValue ?: t.card
            g2.fill(shape)
            g2.color = borderValue ?: Theme.alpha(t.border, 210)
            g2.stroke = BasicStroke(1f)
            g2.draw(shape)
            g2.dispose()
            super.paintComponent(g)
        }
    }

    @JvmStatic
    fun card(): RoundedPanel {
        val panel = RoundedPanel(BorderLayout())
        panel.border = EmptyBorder(18, 18, 18, 18)
        return panel
    }

    @JvmStatic
    fun padded(
        layout: java.awt.LayoutManager,
        top: Int,
        left: Int,
        bottom: Int,
        right: Int,
    ): RoundedPanel {
        val panel = RoundedPanel(layout)
        panel.border = EmptyBorder(top, left, bottom, right)
        return panel
    }

    @JvmStatic
    fun header(title: String?, subtitle: String?, right: JComponent?): JPanel {
        val row = JPanel(BorderLayout(12, 0))
        row.isOpaque = false
        val copy = JPanel()
        copy.isOpaque = false
        copy.layout = BoxLayout(copy, BoxLayout.Y_AXIS)
        copy.add(label(title, 15f, Font.BOLD, 0))
        if (!subtitle.isNullOrEmpty()) {
            val sub = hint(subtitle)
            sub.border = EmptyBorder(2, 0, 0, 0)
            copy.add(sub)
        }
        row.add(copy, BorderLayout.CENTER)
        if (right != null) row.add(right, BorderLayout.EAST)
        return row
    }

    // ----------------------------------------------------------------- buttons

    open class PillButton(text: String?, iconName: String?, variant: Int) : JButton(text) {
        private val variantValue: Int = variant
        private var iconNameValue: String? = iconName
        private val iconSizeValue: Int = 17
        private var iconRoleValue = -1
        private var iconScale = 1.0
        private var iconTween: Motion.Tween? = null
        private var spinTimer: javax.swing.Timer? = null
        private var spinAngle = 0.0
        private var selectedStateValue = false
        private var hoverAmt = 0.0
        private var pressAmt = 0.0
        private var selectAmt = 0.0
        private var hoverTarget = 0.0
        private var pressTarget = 0.0
        private var selectTarget = 0.0
        private var hoverTween: Motion.Tween? = null
        private var pressTween: Motion.Tween? = null
        private var selectTween: Motion.Tween? = null

        constructor(text: String?, iconName: String?) : this(text, iconName, TONAL)

        init {
            font = Theme.font(12.5f, Font.BOLD)
            border = EmptyBorder(8, 15, 8, 15)
            setContentAreaFilled(false)
            setFocusPainted(false)
            setBorderPainted(false)
            setRolloverEnabled(true)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            isOpaque = false
            preferredSize = Dimension(preferredWidth(), 36)
            minimumSize = Dimension(36, 36)
            model.addChangeListener { syncStates() }
        }

        private fun preferredWidth(): Int {
            val fm = getFontMetrics(font)
            val textStr = text ?: ""
            var width = fm.stringWidth(textStr)
            if (iconNameValue != null) {
                width += iconSizeValue + (if (textStr.isEmpty()) 0 else 8)
            }
            return maxOf(36, width + 30)
        }

        override fun getPreferredSize(): Dimension {
            val size = super.getPreferredSize()
            return Dimension(maxOf(size.width, preferredWidth()), 38)
        }

        fun setSelectedState(selected: Boolean) {
            selectedStateValue = selected
            animateSelect(if (selected) 1.0 else 0.0)
            repaint()
        }

        /** Swaps the leading glyph without rebuilding the button. */
        fun setIconName(name: String?) {
            if (iconNameValue == name) return
            iconNameValue = name
            revalidate()
            repaint()
        }

        /** Overrides the glyph colour with a theme role (6 is success, 3 danger). */
        fun setIconRole(role: Int) {
            if (iconRoleValue == role) return
            iconRoleValue = role
            repaint()
        }

        /** Draws a rotating ring in place of the glyph while work is in flight. */
        fun setSpinning(spinning: Boolean) {
            if (spinning == (spinTimer != null)) return
            if (spinning) {
                spinAngle = 0.0
                val timer = javax.swing.Timer(16) {
                    spinAngle = (spinAngle + 0.10) % (Math.PI * 2)
                    repaint()
                }
                spinTimer = timer
                timer.start()
            } else {
                spinTimer?.stop()
                spinTimer = null
            }
            repaint()
        }

        /** A short pop when the glyph changes to a confirmation mark. */
        fun popIcon() {
            iconScale = 0.4
            iconTween?.stop()
            iconTween = Motion.tween(0.4, 1.0, 220, Motion.EASE_OUT) { value ->
                iconScale = value
                repaint()
            }
        }

        /** Eases the hover/press/selection fills so state changes glide. */
        private fun syncStates() {
            val on = isEnabled
            animateHover(if (on && model.isRollover) 1.0 else 0.0)
            animatePress(if (on && model.isPressed) 1.0 else 0.0)
        }

        private fun animateHover(target: Double) {
            if (kotlin.math.abs(target - hoverTarget) < 0.001) return
            hoverTarget = target
            hoverTween?.stop()
            if (!isShowing) {
                hoverAmt = target
                return
            }
            hoverTween = Motion.tween(hoverAmt, target, 130, Motion.EASE_OUT) { value ->
                hoverAmt = value
                repaint()
            }
        }

        private fun animatePress(target: Double) {
            if (kotlin.math.abs(target - pressTarget) < 0.001) return
            pressTarget = target
            pressTween?.stop()
            if (!isShowing) {
                pressAmt = target
                return
            }
            pressTween = Motion.tween(pressAmt, target, 90, Motion.EASE_OUT) { value ->
                pressAmt = value
                repaint()
            }
        }

        private fun animateSelect(target: Double) {
            if (kotlin.math.abs(target - selectTarget) < 0.001) return
            selectTarget = target
            selectTween?.stop()
            if (!isShowing) {
                selectAmt = target
                return
            }
            selectTween = Motion.tween(selectAmt, target, 150, Motion.EASE_OUT) { value ->
                selectAmt = value
                repaint()
            }
        }

        /** Fill for the current animated state, blended from the base colours. */
        private fun fillFor(hover: Double, down: Double, sel: Double): Color {
            val t = Theme.get()
            return when (variantValue) {
                PRIMARY -> Theme.mix(
                    Theme.mix(t.accent, Theme.mix(t.accent, t.onAccent, 0.07), hover),
                    Theme.mix(t.accentAlt, t.onAccent, 0.16), down,
                )
                DANGER -> Theme.mix(
                    Theme.mix(
                        t.dangerSoft,
                        Theme.mix(t.dangerSoft, t.danger, 0.08), hover,
                    ),
                    Theme.mix(t.dangerSoft, t.danger, 0.15), down,
                )
                GHOST -> {
                    val off = Theme.mixAlpha(
                        Theme.mixAlpha(
                            Color(0, 0, 0, 0),
                            Theme.alpha(t.cardHover, 190), hover,
                        ),
                        t.cardHover, down,
                    )
                    val on = Theme.mix(
                        Theme.mix(t.accentSoft, Theme.mix(t.accentSoft, t.accent, 0.05), hover),
                        Theme.mix(t.accentSoft, t.accent, 0.10), down,
                    )
                    Theme.mixAlpha(off, on, sel)
                }
                OUTLINE -> Theme.mixAlpha(Color(0, 0, 0, 0), t.cardHover, hover)
                else -> Theme.mix(
                    Theme.mix(t.accentSoft, Theme.mix(t.accentSoft, t.accent, 0.06), hover),
                    Theme.mix(t.accentSoft, t.accent, 0.12), down,
                )
            }
        }

        override fun paintComponent(g: Graphics?) {
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val w = width
            val h = height
            val fillColor = fillFor(hoverAmt * (1 - pressAmt), pressAmt, selectAmt)
            var fg: Color = when (variantValue) {
                PRIMARY -> t.onAccent
                DANGER -> t.danger
                GHOST -> Theme.mix(t.text, t.onAccentSoft, selectAmt)
                else -> if (variantValue == OUTLINE) t.text else t.onAccentSoft
            }
            val shape = RoundRectangle2D.Double(
                0.0, 0.0, w.toDouble(), h.toDouble(), h.toDouble(), h.toDouble(),
            )
            if (variantValue == PRIMARY && isEnabled) {
                g2.color = Theme.alpha(t.shadow, minOf(60, t.shadow.alpha))
                g2.fill(
                    RoundRectangle2D.Double(
                        0.0, 1.5, w.toDouble(), h.toDouble(),
                        h.toDouble(), h.toDouble(),
                    ),
                )
                g2.paint = GradientPaint(
                    0f, 0f, fillColor, 0f, h.toFloat(),
                    Theme.mix(fillColor, t.accentAlt, 0.55),
                )
            } else {
                g2.color = fillColor
            }
            g2.fill(shape)
            if (variantValue == OUTLINE) {
                g2.color = Theme.alpha(t.border, 230)
                g2.stroke = BasicStroke(1f)
                g2.draw(
                    RoundRectangle2D.Double(
                        0.5, 0.5, (w - 1).toDouble(), (h - 1).toDouble(),
                        h.toDouble(), h.toDouble(),
                    ),
                )
            }
            if (isFocusOwner) {
                g2.color = Theme.alpha(t.accent, 120)
                g2.stroke = BasicStroke(1.6f)
                g2.draw(
                    RoundRectangle2D.Double(
                        1.6, 1.6, (w - 3.2), (h - 3.2), (h - 3.2), (h - 3.2),
                    ),
                )
            }
            if (!isEnabled) {
                g2.color = Theme.alpha(t.surface, 140)
                g2.fill(shape)
                fg = t.faint
            }
            val fm = g2.fontMetrics
            val textStr = text ?: ""
            var iconW = 0
            if (iconNameValue != null) {
                iconW = iconSizeValue + (if (textStr.isEmpty()) 0 else 8)
            }
            val textW = fm.stringWidth(textStr)
            var total = iconW + textW
            var x = (w - total) / 2
            val baseline = (h - fm.height) / 2 + fm.ascent
            val iconName = iconNameValue
            if (iconName != null) {
                var iconColor = fg
                if (iconRoleValue == 6) iconColor = t.success
                else if (iconRoleValue == 1) iconColor = t.accent
                else if (iconRoleValue == 3) iconColor = t.danger
                else if (iconRoleValue == 5) iconColor = t.warn
                val iconG = g2.create() as Graphics2D
                iconG.translate(x + iconSizeValue / 2.0, h / 2.0)
                iconG.scale(iconScale, iconScale)
                iconG.translate(-iconSizeValue / 2.0, -iconSizeValue / 2.0)
                if (spinTimer != null) {
                    iconG.setRenderingHint(
                        RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON,
                    )
                    iconG.color = iconColor
                    iconG.stroke = BasicStroke(
                        1.9f, BasicStroke.CAP_ROUND,
                        BasicStroke.JOIN_ROUND,
                    )
                    val inset = 2.6
                    iconG.draw(
                        java.awt.geom.Arc2D.Double(
                            inset, inset,
                            iconSizeValue - inset * 2, iconSizeValue - inset * 2,
                            Math.toDegrees(spinAngle), 280.0,
                            java.awt.geom.Arc2D.OPEN,
                        ),
                    )
                } else {
                    Icons.paint(iconG, iconName, iconSizeValue, iconColor)
                }
                iconG.dispose()
                x += iconSizeValue + (if (textStr.isEmpty()) 0 else 8)
            }
            total = total
            g2.color = fg
            g2.font = font
            g2.drawString(textStr, x, baseline)
            g2.dispose()
        }
    }

    class IconButton(iconName: String?, tooltip: String?, variant: Int) :
        PillButton("", iconName, variant) {

        init {
            toolTipText = tooltip
            preferredSize = Dimension(36, 36)
        }
    }

    // ------------------------------------------------------------------ toggle

    class ToggleSwitch(selected: Boolean) : JComponent() {
        private var selectedState: Boolean = selected
        private var onChangeAction: Consumer<Boolean>? = null
        private var pos: Double = if (selected) 1.0 else 0.0
        private var knobTween: Motion.Tween? = null

        init {
            preferredSize = Dimension(46, 28)
            minimumSize = Dimension(46, 28)
            maximumSize = Dimension(46, 28)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            isFocusable = true
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent?) {
                    if (!this@ToggleSwitch.isEnabled) return
                    this@ToggleSwitch.setSelected(!this@ToggleSwitch.selectedState)
                    onChangeAction?.accept(this@ToggleSwitch.selectedState)
                }
            })
            addKeyListener(object : KeyAdapter() {
                override fun keyPressed(e: KeyEvent?) {
                    if (e != null && (e.keyCode == KeyEvent.VK_SPACE ||
                        e.keyCode == KeyEvent.VK_ENTER)
                    ) {
                        this@ToggleSwitch.setSelected(!this@ToggleSwitch.selectedState)
                        onChangeAction?.accept(this@ToggleSwitch.selectedState)
                    }
                }
            })
        }

        fun setOnChange(onChange: Consumer<Boolean>?) {
            onChangeAction = onChange
        }

        fun isSelected(): Boolean = selectedState

        fun setSelected(selected: Boolean) {
            if (selectedState == selected) return
            selectedState = selected
            knobTween?.stop()
            val target = if (selected) 1.0 else 0.0
            if (!isShowing) {
                pos = target
                repaint()
                return
            }
            knobTween = Motion.tween(pos, target, 170, Motion.EASE_OUT) { value ->
                pos = value
                repaint()
            }
        }

        override fun paintComponent(g: Graphics?) {
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val h = minOf(height, 28)
            val w = minOf(width, 46)
            val y = (height - h) / 2
            val offTrack = Theme.mix(t.surfaceAlt, t.border, 0.85)
            val onTrack = if (isEnabled) t.accent else t.faint
            val trackColor = Theme.mix(offTrack, onTrack, pos)
            g2.color = trackColor
            g2.fill(
                RoundRectangle2D.Double(
                    0.0, y.toDouble(), w.toDouble(), h.toDouble(),
                    h.toDouble(), h.toDouble(),
                ),
            )
            if (pos < 0.999) {
                g2.color = Theme.alpha(t.border, Math.round(240 * (1 - pos)).toInt())
                g2.stroke = BasicStroke(1f)
                g2.draw(
                    RoundRectangle2D.Double(
                        0.5, y + 0.5, (w - 1).toDouble(), (h - 1).toDouble(),
                        h.toDouble(), h.toDouble(),
                    ),
                )
            }
            val thumb = h - 6
            val x = Math.round(3 + (w - thumb - 6) * pos).toInt()
            g2.color = Theme.alpha(t.shadow, 46)
            g2.fillOval(x, y + 4, thumb, thumb)
            g2.color = Theme.mix(Theme.mix(t.surface, t.text, 0.30), t.onAccent, pos)
            g2.fillOval(x, y + 3, thumb, thumb)
            if (isFocusOwner) {
                g2.color = Theme.alpha(t.accent, 150)
                g2.stroke = BasicStroke(2f)
                g2.draw(
                    RoundRectangle2D.Double(
                        1.0, (y + 1).toDouble(), (w - 2).toDouble(),
                        (h - 2).toDouble(), h.toDouble(), h.toDouble(),
                    ),
                )
            }
            g2.dispose()
        }
    }

    // --------------------------------------------------------------- navigation

    class NavItem(title: String?, iconName: String?) : JComponent() {
        private val titleText: String? = title
        private val iconNameValue: String = iconName ?: "shield"
        private var selectedState = false
        private var hoverState = false
        private var selAmt = 0.0
        private var hovAmt = 0.0
        private var selTarget = 0.0
        private var hovTarget = 0.0
        private var selTween: Motion.Tween? = null
        private var hovTween: Motion.Tween? = null
        private var onClickAction: Runnable? = null

        init {
            preferredSize = Dimension(196, 42)
            maximumSize = Dimension(Int.MAX_VALUE, 42)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            isFocusable = true
            addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent?) {
                    this@NavItem.animateHover(1.0)
                }

                override fun mouseExited(e: MouseEvent?) {
                    this@NavItem.animateHover(0.0)
                }

                override fun mouseClicked(e: MouseEvent?) {
                    onClickAction?.run()
                }
            })
            addKeyListener(object : KeyAdapter() {
                override fun keyPressed(e: KeyEvent?) {
                    if (e != null && (e.keyCode == KeyEvent.VK_ENTER ||
                        e.keyCode == KeyEvent.VK_SPACE)
                    ) {
                        onClickAction?.run()
                    }
                }
            })
        }

        fun setOnClick(onClick: Runnable?) {
            onClickAction = onClick
        }

        fun setSelected(selected: Boolean) {
            selectedState = selected
            animateSelect(if (selected) 1.0 else 0.0)
        }

        private fun animateSelect(target: Double) {
            if (kotlin.math.abs(target - selTarget) < 0.001) return
            selTarget = target
            selTween?.stop()
            if (!isShowing) {
                selAmt = target
                repaint()
                return
            }
            selTween = Motion.tween(selAmt, target, 170, Motion.EASE_OUT) { value ->
                selAmt = value
                repaint()
            }
        }

        private fun animateHover(target: Double) {
            hoverState = target > 0.5
            if (kotlin.math.abs(target - hovTarget) < 0.001) return
            hovTarget = target
            hovTween?.stop()
            if (!isShowing) {
                hovAmt = target
                repaint()
                return
            }
            hovTween = Motion.tween(hovAmt, target, 120, Motion.EASE_OUT) { value ->
                hovAmt = value
                repaint()
            }
        }

        override fun paintComponent(g: Graphics?) {
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val w = width
            val h = height
            if (selAmt > 0.001) {
                g2.color = Theme.alpha(
                    t.accentSoft,
                    Math.round(255 * minOf(1.0, selAmt)).toInt(),
                )
                g2.fill(
                    RoundRectangle2D.Double(
                        0.0, 0.0, w.toDouble(), h.toDouble(), 11.0, 11.0,
                    ),
                )
                g2.color = Theme.alpha(
                    t.accent,
                    Math.round(255 * minOf(1.0, selAmt)).toInt(),
                )
                g2.fill(
                    RoundRectangle2D.Double(
                        0.0, h / 2.0 - 8, 3.0, 16.0, 3.0, 3.0,
                    ),
                )
            }
            val hov = hovAmt * (1 - minOf(1.0, selAmt))
            if (hov > 0.001) {
                g2.color = Theme.alpha(t.cardHover, Math.round(210 * hov).toInt())
                g2.fill(
                    RoundRectangle2D.Double(
                        0.0, 0.0, w.toDouble(), h.toDouble(), 11.0, 11.0,
                    ),
                )
            }
            val active = selAmt > 0.5
            Icons.icon(iconNameValue, 18, if (active) 1 else 2)
                .paintIcon(this, g2, 15, (h - 18) / 2)
            g2.color = Theme.mix(t.muted, t.onAccentSoft, minOf(1.0, selAmt))
            g2.font = Theme.font(12.5f, if (active) Font.BOLD else Font.PLAIN)
            val fm = g2.fontMetrics
            g2.drawString(titleText, 43, (h - fm.height) / 2 + fm.ascent)
            if (isFocusOwner) {
                g2.color = Theme.alpha(t.accent, 120)
                g2.stroke = BasicStroke(1.5f)
                g2.draw(
                    RoundRectangle2D.Double(
                        1.0, 1.0, (w - 2).toDouble(), (h - 2).toDouble(), 10.0, 10.0,
                    ),
                )
            }
            g2.dispose()
        }
    }

    // -------------------------------------------------------------- stat cards

    class StatCard(label: String?, iconName: String?, tint: Int) : RoundedPanel() {
        private val labelText: String? = label
        private val iconNameText: String? = iconName
        private val tintValue: Int = tint
        private var valueText: String = "0"
        private var hintText: String = ""

        init {
            border = EmptyBorder(16, 16, 16, 16)
            preferredSize = Dimension(180, 112)
        }

        fun setValue(value: String?) {
            valueText = value ?: "0"
            repaint()
        }

        fun setHint(hint: String?) {
            hintText = hint ?: ""
            repaint()
        }

        override fun paintComponent(g: Graphics?) {
            super.paintComponent(g)
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val accentColor = when (tintValue) {
                1 -> t.danger
                2 -> t.warn
                else -> t.accent
            }
            g2.color = Theme.alpha(accentColor, if (t.dark) 34 else 26)
            g2.fill(RoundRectangle2D.Double(14.0, 13.0, 26.0, 26.0, 8.0, 8.0))
            val ig = g2.create() as Graphics2D
            ig.translate(19.0, 18.0)
            Icons.paint(ig, iconNameText, 16, accentColor)
            ig.dispose()

            g2.color = t.muted
            g2.font = Theme.font(11.5f, Font.BOLD)
            g2.drawString(labelText, 47, 30)
            g2.color = t.text
            g2.font = Theme.font(29f, Font.BOLD)
            g2.drawString(valueText, 14, 75)
            if (hintText.isNotEmpty()) {
                g2.color = t.faint
                g2.font = Theme.font(11f, Font.PLAIN)
                g2.drawString(hintText, 14, 95)
            }
            g2.dispose()
        }
    }

    // ------------------------------------------------------------------- chart

    internal class ChartPanel : JComponent() {
        private var dataValue: List<StatsStore.Bucket> = ArrayList()
        private var rangeText: String? = "24h"
        private var hoverIndex = -1
        private var fromQueries: DoubleArray? = null
        private var fromBlocked: DoubleArray? = null
        private var morph = 1.0
        private var morphTween: Motion.Tween? = null

        init {
            preferredSize = Dimension(100, 250)
            minimumSize = Dimension(100, 190)
            addMouseMotionListener(object : MouseAdapter() {
                override fun mouseMoved(e: MouseEvent?) {
                    val next = indexAt(e!!.x)
                    if (next != hoverIndex) {
                        hoverIndex = next
                        repaint()
                    }
                }
            })
            addMouseListener(object : MouseAdapter() {
                override fun mouseExited(e: MouseEvent?) {
                    hoverIndex = -1
                    repaint()
                }
            })
        }

        fun setData(data: List<StatsStore.Bucket>?, range: String?) {
            val next: List<StatsStore.Bucket> = data ?: ArrayList()
            rangeText = range
            val animate = next.size == dataValue.size && next.size > 1 &&
                dataValue.isNotEmpty()
            if (!animate) {
                morphTween?.stop()
                fromQueries = null
                fromBlocked = null
                morph = 1.0
                dataValue = next
                repaint()
                return
            }
            // Freeze the series where it is on screen, then ease to the new one.
            val prevQueries = fromQueries
            val prevBlocked = fromBlocked
            val progress = morph
            val newFromQueries = DoubleArray(next.size)
            val newFromBlocked = DoubleArray(next.size)
            for (i in next.indices) {
                val oldQueries = dataValue[i].queries
                val oldBlocked = dataValue[i].blocked
                newFromQueries[i] = if (prevQueries == null) {
                    oldQueries.toDouble()
                } else {
                    prevQueries[i] + (oldQueries - prevQueries[i]) * progress
                }
                newFromBlocked[i] = if (prevBlocked == null) {
                    oldBlocked.toDouble()
                } else {
                    prevBlocked[i] + (oldBlocked - prevBlocked[i]) * progress
                }
            }
            fromQueries = newFromQueries
            fromBlocked = newFromBlocked
            dataValue = next
            morph = 0.0
            morphTween?.stop()
            if (!isShowing) {
                morph = 1.0
                fromQueries = null
                fromBlocked = null
                repaint()
                return
            }
            morphTween = Motion.tween(0.0, 1.0, 260, Motion.EASE_OUT) { value ->
                morph = value
                repaint()
            }
        }

        private fun series(from: DoubleArray?, target: Long, index: Int): Double {
            if (from == null || index >= from.size) return target.toDouble()
            return from[index] + (target - from[index]) * morph
        }

        private fun indexAt(x: Int): Int {
            if (dataValue.size < 2) return if (dataValue.isEmpty()) -1 else 0
            val left = 44
            val right = 14
            val width = maxOf(1, this.width - left - right)
            val index = Math.round(
                (x - left) * (dataValue.size - 1.0) / width,
            ).toInt()
            return maxOf(0, minOf(dataValue.size - 1, index))
        }

        override fun paintComponent(g: Graphics?) {
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val w = width
            val h = height
            val left = 44
            val right = 14
            val top = 12
            val bottom = 26
            val plotW = maxOf(1, w - left - right)
            val plotH = maxOf(1, h - top - bottom)
            g2.font = Theme.font(10f, Font.PLAIN)
            if (dataValue.isEmpty()) {
                g2.color = t.faint
                val text = "No queries yet."
                val fm = g2.fontMetrics
                g2.drawString(text, (w - fm.stringWidth(text)) / 2, top + plotH / 2)
                g2.dispose()
                return
            }
            // Interpolate towards the live series so data changes glide in.
            val queriesAt = DoubleArray(dataValue.size)
            val blockedAt = DoubleArray(dataValue.size)
            var maxValue = 1L
            for (i in dataValue.indices) {
                queriesAt[i] = series(fromQueries, dataValue[i].queries, i)
                blockedAt[i] = series(fromBlocked, dataValue[i].blocked, i)
                maxValue = maxOf(
                    maxValue,
                    Math.ceil(maxOf(queriesAt[i], blockedAt[i])).toLong(),
                )
            }
            val nice = niceMax(maxValue)
            for (i in 0..4) {
                val value = nice * i / 4
                val y = top + plotH - (plotH * value.toDouble() / nice).toInt()
                g2.color = Theme.alpha(t.border, 130)
                g2.stroke = BasicStroke(
                    1f, BasicStroke.CAP_BUTT,
                    BasicStroke.JOIN_MITER, 10f, floatArrayOf(2f, 4f), 0f,
                )
                g2.drawLine(left, y, left + plotW, y)
                g2.color = t.faint
                val label = compact(value)
                val fm = g2.fontMetrics
                g2.drawString(label, left - 7 - fm.stringWidth(label), y + 3)
            }
            val slot = plotW / maxOf(1.0, dataValue.size - 1.0)
            val xs = DoubleArray(dataValue.size)
            val yq = DoubleArray(dataValue.size)
            val yb = DoubleArray(dataValue.size)
            for (i in dataValue.indices) {
                xs[i] = left + slot * i
                yq[i] = top + plotH - plotH * queriesAt[i] / nice
                yb[i] = top + plotH - plotH * blockedAt[i] / nice
            }
            val queriesPath = smooth(xs, yq)
            val blockedPath = smooth(xs, yb)
            val area = queriesPath.clone() as Path2D
            area.lineTo(xs[xs.size - 1], (top + plotH).toDouble())
            area.lineTo(xs[0], (top + plotH).toDouble())
            area.closePath()
            g2.paint = GradientPaint(
                left.toFloat(), top.toFloat(), Theme.alpha(t.accent, 110),
                left.toFloat(), (top + plotH).toFloat(), Theme.alpha(t.accent, 0),
            )
            g2.fill(area)
            g2.stroke = BasicStroke(
                2.2f, BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND,
            )
            g2.color = t.accent
            g2.draw(queriesPath)
            g2.stroke = BasicStroke(
                1.8f, BasicStroke.CAP_ROUND,
                BasicStroke.JOIN_ROUND,
            )
            g2.color = t.danger
            g2.draw(blockedPath)

            g2.font = Theme.font(10f, Font.PLAIN)
            g2.color = t.faint
            val startLabel = rangeLabel(0)
            val endLabel = if (rangeText == "live") "now" else rangeLabel(dataValue.size - 1)
            g2.drawString(startLabel, left, h - 8)
            val endWidth = g2.fontMetrics.stringWidth(endLabel)
            g2.drawString(endLabel, left + plotW - endWidth, h - 8)

            if (hoverIndex >= 0 && hoverIndex < dataValue.size) {
                val x = xs[hoverIndex]
                g2.color = Theme.alpha(t.muted, 90)
                g2.stroke = BasicStroke(
                    1f, BasicStroke.CAP_BUTT,
                    BasicStroke.JOIN_MITER, 10f, floatArrayOf(3f, 3f), 0f,
                )
                g2.drawLine(x.toInt(), top, x.toInt(), top + plotH)
                g2.color = t.card
                g2.fillOval(x.toInt() - 5, yq[hoverIndex].toInt() - 5, 10, 10)
                g2.color = t.accent
                g2.fillOval(x.toInt() - 4, yq[hoverIndex].toInt() - 4, 8, 8)
                g2.color = t.danger
                g2.fillOval(x.toInt() - 3, yb[hoverIndex].toInt() - 3, 6, 6)
                val label = rangeLabel(hoverIndex) + "  ·  " +
                    Math.round(queriesAt[hoverIndex]) +
                    " queries  ·  " + Math.round(blockedAt[hoverIndex]) + " blocked"
                g2.font = Theme.font(10.5f, Font.PLAIN)
                val fm = g2.fontMetrics
                val labelW = fm.stringWidth(label) + 18
                val lx = maxOf(
                    4.0,
                    minOf((w - labelW - 4).toDouble(), x - labelW / 2.0),
                ).toInt()
                g2.color = Theme.alpha(t.shadow, 40)
                g2.fillRoundRect(lx, 2, labelW, 24, 10, 10)
                g2.color = Theme.alpha(t.card, 248)
                g2.fillRoundRect(lx, 1, labelW, 24, 10, 10)
                g2.color = Theme.alpha(t.border, 220)
                g2.stroke = BasicStroke(1f)
                g2.drawRoundRect(lx, 1, labelW, 24, 10, 10)
                g2.color = t.text
                g2.drawString(label, lx + 9, 17)
            }
            g2.dispose()
        }

        private fun rangeLabel(index: Int): String {
            if (index < 0 || index >= dataValue.size) return ""
            val date = java.util.Date(dataValue[index].start)
            val fmt = when (rangeText) {
                "week", "month" -> java.text.SimpleDateFormat("MMM d", Locale.US)
                else -> java.text.SimpleDateFormat("HH:mm", Locale.US)
            }
            return fmt.format(date)
        }
    }

    /** Catmull-Rom smoothing so the series read as trends, not zig-zags. */
    private fun smooth(xs: DoubleArray, ys: DoubleArray): Path2D {
        val path = Path2D.Double()
        if (xs.isEmpty()) return path
        path.moveTo(xs[0], ys[0])
        if (xs.size == 1) return path
        for (i in 0 until xs.size - 1) {
            val x0 = if (i > 0) xs[i - 1] else xs[i]
            val y0 = if (i > 0) ys[i - 1] else ys[i]
            val x3 = if (i + 2 < xs.size) xs[i + 2] else xs[i + 1]
            val y3 = if (i + 2 < ys.size) ys[i + 2] else ys[i + 1]
            val c1x = xs[i] + (xs[i + 1] - x0) / 6.0
            val c1y = ys[i] + (ys[i + 1] - y0) / 6.0
            val c2x = xs[i + 1] - (x3 - xs[i]) / 6.0
            val c2y = ys[i + 1] - (y3 - ys[i]) / 6.0
            path.curveTo(c1x, c1y, c2x, c2y, xs[i + 1], ys[i + 1])
        }
        return path
    }

    private fun niceMax(value: Long): Long {
        if (value <= 4) return 4
        val pow = Math.pow(10.0, Math.floor(Math.log10(value.toDouble())))
        val n = value / pow
        val step = when {
            n <= 1 -> 1.0
            n <= 2 -> 2.0
            n <= 5 -> 5.0
            else -> 10.0
        }
        return (step * pow).toLong()
    }

    private fun compact(value: Long): String {
        if (value >= 1_000_000) {
            return String.format(Locale.US, "%.1fM", value / 1_000_000.0)
        }
        if (value >= 1000) {
            return String.format(Locale.US, "%.1fk", value / 1000.0)
        }
        return value.toString()
    }

    // ------------------------------------------------------------------ bar list

    internal class BarList : JComponent() {
        private var rowsValue: MutableList<StatsStore.Top> = ArrayList()
        private var emptyText: String? = "Nothing yet."
        private var dangerValue = false

        init {
            preferredSize = Dimension(100, 140)
        }

        fun setData(rows: List<StatsStore.Top>?, empty: String?) {
            rowsValue = rows?.toMutableList() ?: ArrayList()
            emptyText = empty
            preferredSize = Dimension(
                100,
                maxOf(54, rowsValue.size * 32 + 6),
            )
            revalidate()
            repaint()
        }

        fun setDanger(danger: Boolean) {
            dangerValue = danger
        }

        override fun paintComponent(g: Graphics?) {
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            if (rowsValue.isEmpty()) {
                g2.color = t.faint
                g2.font = Theme.font(11.5f, Font.PLAIN)
                val text = emptyText ?: ""
                val fm = g2.fontMetrics
                g2.drawString(
                    text,
                    maxOf(2, (width - fm.stringWidth(text)) / 2),
                    maxOf(18, height / 2 + 4),
                )
                g2.dispose()
                return
            }
            var max = 1
            for (row in rowsValue) max = maxOf(max, row.count)
            g2.font = Theme.font(11.5f, Font.BOLD)
            val countMetrics = g2.fontMetrics
            var countW = 0
            for (row in rowsValue) {
                countW = maxOf(
                    countW,
                    countMetrics.stringWidth(
                        DesktopApp.formatNumber(row.count.toLong()),
                    ),
                )
            }
            var y = 2
            for (row in rowsValue) {
                g2.font = Theme.font(11.8f, Font.PLAIN)
                g2.color = t.text
                val name = row.key ?: ""
                val fm = g2.fontMetrics
                val nameW = maxOf(80, width * 45 / 100)
                var shown = name
                while (fm.stringWidth(shown) > nameW - 8 && shown.length > 4) {
                    shown = shown.substring(0, shown.length - 2) + "…"
                }
                g2.drawString(shown, 0, y + 14)
                val barX = nameW
                val barW = maxOf(30, width - nameW - countW - 14)
                g2.color = t.track
                g2.fillRoundRect(barX, y + 8, barW, 6, 6, 6)
                g2.color = if (dangerValue) t.danger else t.accent
                val fill = maxOf(6, (barW * row.count.toDouble() / max).toInt())
                g2.fillRoundRect(barX, y + 8, fill, 6, 6, 6)
                val countText = DesktopApp.formatNumber(row.count.toLong())
                g2.color = t.muted
                g2.font = Theme.font(11.5f, Font.BOLD)
                g2.drawString(
                    countText,
                    width - countMetrics.stringWidth(countText),
                    y + 15,
                )
                y += 32
            }
            g2.dispose()
        }
    }

    // -------------------------------------------------------------- segmented

    class SegmentedControl(options: Array<String>, selected: Int) :
        JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)) {

        private val buttons: MutableList<PillButton> = ArrayList()
        private var selectedIndex: Int = selected
        private var onChangeAction: Consumer<Int>? = null

        init {
            isOpaque = false
            for (i in options.indices) {
                val index = i
                val button = PillButton(options[i], null, GHOST)
                button.setSelectedState(i == selectedIndex)
                button.font = Theme.font(11.5f, Font.BOLD)
                button.preferredSize = Dimension(button.preferredSize.width, 30)
                button.addActionListener { select(index, true) }
                buttons.add(button)
                add(button)
            }
        }

        fun setOnChange(onChange: Consumer<Int>?) {
            onChangeAction = onChange
        }

        fun select(index: Int, notify: Boolean) {
            selectedIndex = index
            rebuildVariants()
            if (notify) onChangeAction?.accept(index)
        }

        fun selected(): Int = selectedIndex

        private fun rebuildVariants() {
            // The visual selected state is painted through the button model.
            for (i in buttons.indices) {
                buttons[i].setSelectedState(i == selectedIndex)
            }
        }
    }

    // ------------------------------------------------------------------- table

    @JvmStatic
    fun styleTable(table: JTable) {
        val t = Theme.get()
        table.background = t.surface
        table.foreground = t.text
        table.font = Theme.font(12f)
        table.rowHeight = 36
        table.setShowHorizontalLines(true)
        table.setShowVerticalLines(false)
        table.gridColor = Theme.alpha(t.border, 120)
        table.intercellSpacing = Dimension(0, 0)
        table.fillsViewportHeight = true
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
        table.selectionBackground = t.accentSoft
        table.selectionForeground = t.onAccentSoft
        val header = table.tableHeader
        header.background = t.surfaceAlt
        header.foreground = t.muted
        header.font = Theme.font(11f, Font.BOLD)
        header.border = BorderFactory.createMatteBorder(0, 0, 1, 0, t.border)
        header.reorderingAllowed = false
        header.preferredSize = Dimension(100, 34)
        header.defaultRenderer = object : DefaultTableCellRenderer() {
            override fun getTableCellRendererComponent(
                table: JTable?,
                value: Any?,
                selected: Boolean,
                focus: Boolean,
                row: Int,
                column: Int,
            ): Component {
                val label = super.getTableCellRendererComponent(
                    table, value, selected, focus, row, column,
                ) as JLabel
                val theme = Theme.get()
                label.isOpaque = true
                label.background = theme.surfaceAlt
                label.foreground = theme.muted
                label.font = Theme.font(10.5f, Font.BOLD)
                label.border = EmptyBorder(0, 11, 0, 8)
                return label
            }
        }
        table.autoCreateRowSorter = false
    }

    @JvmStatic
    fun scroll(view: Component): JScrollPane {
        val t = Theme.get()
        val pane = JScrollPane(view)
        pane.border = BorderFactory.createEmptyBorder()
        pane.isOpaque = false
        pane.viewport.isOpaque = true
        pane.viewport.background = t.bg
        pane.verticalScrollBar.unitIncrement = 18
        pane.horizontalScrollBar.unitIncrement = 18
        pane.background = t.bg
        pane.verticalScrollBar.setUI(SlimScrollBarUI())
        pane.horizontalScrollBar.setUI(SlimScrollBarUI())
        pane.verticalScrollBar.isOpaque = false
        pane.horizontalScrollBar.isOpaque = false
        pane.verticalScrollBar.preferredSize = Dimension(11, 10)
        pane.horizontalScrollBar.preferredSize = Dimension(10, 11)
        return pane
    }

    /** Thin, chrome-free scrollbar that only shows a thumb when needed. */
    class SlimScrollBarUI : BasicScrollBarUI() {

        private var thumbAmt = 0.0
        private var thumbTarget = 0.0
        private var thumbTween: Motion.Tween? = null

        override fun createDecreaseButton(orientation: Int): JButton = zeroButton()

        override fun createIncreaseButton(orientation: Int): JButton = zeroButton()

        private fun zeroButton(): JButton {
            val button = JButton()
            button.preferredSize = Dimension(0, 0)
            button.minimumSize = Dimension(0, 0)
            button.maximumSize = Dimension(0, 0)
            return button
        }

        override fun paintTrack(g: Graphics?, c: JComponent?, track: Rectangle?) {
            // The surface behind the bar already provides the track colour.
        }

        override fun paintThumb(g: Graphics?, c: JComponent?, thumb: Rectangle?) {
            if (thumb == null || thumb.isEmpty || !scrollbar.isEnabled) return
            animateThumb(if (isDragging || isThumbRollover()) 1.0 else 0.0)
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val alpha = Math.round(
                THUMB_IDLE_ALPHA + (THUMB_ACTIVE_ALPHA - THUMB_IDLE_ALPHA) * thumbAmt,
            ).toInt()
            g2.color = Theme.alpha(t.muted, alpha)
            val pad = 2
            g2.fillRoundRect(
                thumb.x + pad, thumb.y + pad,
                maxOf(2, thumb.width - pad * 2),
                maxOf(2, thumb.height - pad * 2), 8, 8,
            )
            g2.dispose()
        }

        /** Fades the thumb between its resting and hover alpha. */
        private fun animateThumb(target: Double) {
            if (kotlin.math.abs(target - thumbTarget) < 0.001) return
            thumbTarget = target
            thumbTween?.stop()
            if (!scrollbar.isShowing) {
                thumbAmt = target
                return
            }
            thumbTween = Motion.tween(thumbAmt, target, 130, Motion.EASE_OUT) { value ->
                thumbAmt = value
                scrollbar.repaint()
            }
        }

        companion object {
            private const val THUMB_IDLE_ALPHA = 85
            private const val THUMB_ACTIVE_ALPHA = 140
        }
    }

    @JvmStatic
    fun scrollSurface(view: Component): JScrollPane {
        val pane = scroll(view)
        pane.background = Theme.get().surface
        pane.viewport.background = Theme.get().surface
        return pane
    }

    // ------------------------------------------------------------------ slider

    @JvmStatic
    fun styleSlider(slider: JSlider) {
        slider.isOpaque = false
        slider.setUI(SlimSliderUI(slider))
    }

    /** Flat 5px rail with an outlined knob; the platform UI draws a glossy bar. */
    class SlimSliderUI(slider: JSlider) : BasicSliderUI(slider) {

        override fun getThumbSize(): Dimension = Dimension(16, 16)

        override fun paintFocus(g: Graphics?) {
        }

        override fun paintTrack(g: Graphics?) {
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val h = 5
            val y = trackRect.y + (trackRect.height - h) / 2
            g2.color = t.track
            g2.fillRoundRect(trackRect.x, y, trackRect.width, h, h, h)
            val filled = thumbRect.x + thumbRect.width / 2 - trackRect.x
            if (filled > 0) {
                g2.color = if (slider.isEnabled) t.accent else t.faint
                g2.fillRoundRect(
                    trackRect.x, y,
                    minOf(filled, trackRect.width), h, h, h,
                )
            }
            g2.dispose()
        }

        override fun paintThumb(g: Graphics?) {
            val t = Theme.get()
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val size = 16
            val x = thumbRect.x + (thumbRect.width - size) / 2
            val y = thumbRect.y + (thumbRect.height - size) / 2
            g2.color = Theme.alpha(t.shadow, 46)
            g2.fillOval(x, y + 1, size, size)
            g2.color = t.card
            g2.fillOval(x, y, size, size)
            g2.color = if (slider.isEnabled) t.accent else t.faint
            g2.stroke = BasicStroke(2f)
            g2.drawOval(x + 1, y + 1, size - 2, size - 2)
            g2.dispose()
        }
    }

    // ------------------------------------------------------------------- input

    class RoundedBorder(
        fillIn: Color?,
        lineIn: Color?,
        radiusIn: Int,
        padIn: Insets,
    ) : AbstractBorder() {
        private var fillColor: Color? = fillIn
        private var lineColor: Color? = lineIn
        private val radiusValue: Int = radiusIn
        private val padValue: Insets = padIn

        fun setColors(fill: Color?, line: Color?) {
            fillColor = fill
            lineColor = line
        }

        override fun paintBorder(
            c: Component?,
            g: Graphics?,
            x: Int,
            y: Int,
            w: Int,
            h: Int,
        ) {
            if (w <= 0 || h <= 0) return
            val g2 = g!!.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON,
            )
            val shape = RoundRectangle2D.Double(
                x + 0.5, y + 0.5,
                maxOf(0, w - 1).toDouble(), maxOf(0, h - 1).toDouble(),
                radiusValue.toDouble(), radiusValue.toDouble(),
            )
            val fill = fillColor
            if (fill != null) {
                g2.color = fill
                g2.fill(shape)
            }
            g2.color = lineColor
            g2.stroke = BasicStroke(1f)
            g2.draw(shape)
            g2.dispose()
        }

        override fun getBorderInsets(c: Component?): Insets =
            Insets(padValue.top, padValue.left, padValue.bottom, padValue.right)

        override fun getBorderInsets(c: Component?, insets: Insets?): Insets {
            insets!!.set(padValue.top, padValue.left, padValue.bottom, padValue.right)
            return insets
        }

        override fun isBorderOpaque(): Boolean = false
    }

    class PlaceholderField(columns: Int) : JTextField(columns) {
        private var placeholderText: String? = null

        fun setPlaceholder(placeholder: String?) {
            placeholderText = placeholder
            repaint()
        }

        override fun paintComponent(g: Graphics?) {
            paintInputSurface(g!!, this)
            super.paintComponent(g)
            val placeholder = placeholderText
            if (placeholder.isNullOrEmpty()) return
            if (!text.isNullOrEmpty()) return
            if (isFocusOwner) return
            val t = Theme.get()
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(
                RenderingHints.KEY_TEXT_ANTIALIASING,
                RenderingHints.VALUE_TEXT_ANTIALIAS_ON,
            )
            g2.color = t.faint
            g2.font = font
            val insetsObj = insets
            val fm = g2.fontMetrics
            val y = (height - fm.height) / 2 + fm.ascent
            g2.drawString(placeholder, insetsObj.left, y)
            g2.dispose()
        }
    }

    @JvmStatic
    fun field(placeholder: String?, columns: Int): JTextField {
        val t = Theme.get()
        val field = PlaceholderField(columns)
        field.setPlaceholder(placeholder)
        field.font = Theme.font(12.5f)
        field.foreground = t.text
        field.caretColor = t.accent
        field.selectionColor = t.accentSoft
        field.selectedTextColor = t.onAccentSoft
        field.isOpaque = false
        field.border = inputBorder(t, inputLine(t))
        field.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent?) {
                field.border = inputBorder(Theme.get(), Theme.get().accent)
            }

            override fun focusLost(e: FocusEvent?) {
                field.border = inputBorder(Theme.get(), inputLine(Theme.get()))
            }
        })
        return field
    }

    private fun inputBorder(t: Theme, line: Color?): RoundedBorder =
        RoundedBorder(null, line, 10, Insets(8, 11, 8, 11))

    /** Rounded surface painted beneath text; a border fill would cover the text. */
    private fun paintInputSurface(g: Graphics, c: JComponent) {
        val t = Theme.get()
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(
            RenderingHints.KEY_ANTIALIASING,
            RenderingHints.VALUE_ANTIALIAS_ON,
        )
        g2.color = t.surfaceAlt
        g2.fill(
            RoundRectangle2D.Double(
                0.5, 0.5,
                maxOf(0, c.width - 1).toDouble(),
                maxOf(0, c.height - 1).toDouble(),
                10.0, 10.0,
            ),
        )
        g2.dispose()
    }

    /** Dark surfaces need a touch more contrast than the hairline divider. */
    private fun inputLine(t: Theme): Color =
        if (t.dark) Theme.mix(t.border, t.muted, 0.32) else t.border

    class RoundedPasswordField(columns: Int) : JPasswordField(columns) {

        override fun paintComponent(g: Graphics?) {
            paintInputSurface(g!!, this)
            super.paintComponent(g)
        }
    }

    @JvmStatic
    fun passwordField(columns: Int): JPasswordField {
        val t = Theme.get()
        val field = RoundedPasswordField(columns)
        field.font = Theme.font(12.5f)
        field.foreground = t.text
        field.caretColor = t.accent
        field.selectionColor = t.accentSoft
        field.selectedTextColor = t.onAccentSoft
        field.isOpaque = false
        field.border = inputBorder(t, inputLine(t))
        field.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent?) {
                field.border = inputBorder(Theme.get(), Theme.get().accent)
            }

            override fun focusLost(e: FocusEvent?) {
                field.border = inputBorder(Theme.get(), inputLine(Theme.get()))
            }
        })
        return field
    }

    @JvmStatic
    fun combo(items: Array<String>, selected: String?): JComboBox<String> {
        val t = Theme.get()
        val combo = object : JComboBox<String>(items) {
            override fun paintComponent(g: Graphics?) {
                paintInputSurface(g!!, this)
                super.paintComponent(g)
            }
        }
        combo.font = Theme.font(12.5f)
        combo.background = t.surfaceAlt
        combo.foreground = t.text
        combo.isFocusable = true
        combo.isOpaque = false
        combo.border = RoundedBorder(null, inputLine(t), 10, Insets(1, 11, 1, 2))
        combo.setUI(object : BasicComboBoxUI() {
            override fun createArrowButton(): JButton {
                val button = JButton(Icons.icon("chevron-down", 12, 2))
                button.border = BorderFactory.createEmptyBorder()
                button.isContentAreaFilled = false
                button.isFocusable = false
                button.isOpaque = false
                button.preferredSize = Dimension(22, 22)
                return button
            }

            override fun paintCurrentValueBackground(
                g: Graphics?,
                bounds: Rectangle?,
                hasFocus: Boolean,
            ) {
                // The rounded border paints the field surface.
            }

            override fun getDefaultSize(): Dimension =
                Dimension(super.getDefaultSize().width, 28)
        })
        combo.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent?) {
                combo.border = RoundedBorder(
                    null, Theme.get().accent, 10, Insets(1, 11, 1, 2),
                )
            }

            override fun focusLost(e: FocusEvent?) {
                val theme = Theme.get()
                combo.border = RoundedBorder(
                    null, inputLine(theme), 10, Insets(1, 11, 1, 2),
                )
            }
        })
        combo.renderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?,
                value: Any?,
                index: Int,
                selected: Boolean,
                focus: Boolean,
            ): Component {
                val label = super.getListCellRendererComponent(
                    list, value, index, selected, focus,
                ) as JLabel
                val theme = Theme.get()
                // index -1 is the closed combo: keep it flat, like a text field.
                val inList = index >= 0
                label.border = if (inList) {
                    EmptyBorder(5, 9, 5, 9)
                } else {
                    EmptyBorder(0, 3, 0, 3)
                }
                label.font = Theme.font(12.5f)
                label.isOpaque = inList
                label.background = if (inList && selected) theme.accentSoft else theme.surface
                label.foreground = if (inList && selected) theme.onAccentSoft else theme.text
                return label
            }
        }
        if (selected != null) combo.selectedItem = selected
        return combo
    }

    @JvmStatic
    fun row(gap: Int, vararg components: Component): JPanel {
        val row = JPanel(FlowLayout(FlowLayout.LEFT, gap, 0))
        row.isOpaque = false
        for (component in components) row.add(component)
        return row
    }

    @JvmStatic
    fun column(gap: Int, vararg components: Component): JPanel {
        val column = JPanel()
        column.isOpaque = false
        column.layout = BoxLayout(column, BoxLayout.Y_AXIS)
        for (i in components.indices) {
            if (i > 0) column.add(Box.createVerticalStrut(gap))
            column.add(components[i])
        }
        return column
    }

    @JvmStatic
    fun spacer(width: Int, height: Int): Component =
        Box.createRigidArea(Dimension(width, height))

    @JvmStatic
    fun alignLeft(component: JComponent): JPanel {
        val row = JPanel(BorderLayout())
        row.isOpaque = false
        row.add(component, BorderLayout.WEST)
        return row
    }

    @JvmStatic
    fun badge(text: String?, danger: Boolean): JLabel {
        val label = ThemedLabel(text, if (danger) 4 else 3, SwingConstants.LEFT)
        label.font = Theme.font(10.5f, Font.BOLD)
        label.isOpaque = false
        label.border = EmptyBorder(2, 7, 2, 7)
        return label
    }

    @JvmStatic
    fun divider(): JPanel {
        val divider = JPanel()
        divider.isOpaque = false
        divider.preferredSize = Dimension(1, 1)
        divider.maximumSize = Dimension(Int.MAX_VALUE, 1)
        divider.border = BorderFactory.createMatteBorder(1, 0, 0, 0, Theme.get().border)
        return divider
    }

    @JvmStatic
    fun gap(panel: JPanel, height: Int) {
        panel.add(Box.createVerticalStrut(height))
    }

    @JvmStatic
    fun insets(component: JComponent, top: Int, left: Int, bottom: Int, right: Int) {
        component.border = EmptyBorder(top, left, bottom, right)
    }

    @JvmStatic
    fun insets(all: Int): Insets = Insets(all, all, all, all)
}
