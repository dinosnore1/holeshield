package com.dino.holeshield

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Small helpers for the programmatic, D-pad and touch UI.
 *
 * Material 3 roles with fixed palettes for consistent phone and TV styling.
 */
object Ui {

    // Graphite and violet dark palette, also used by the web dashboard.
    private val F_SECONDARY: Int = 0xFFA7BFFFu.toInt()
    private val F_ON_SECONDARY: Int = 0xFF152544u.toInt()
    private val F_SECONDARY_CONTAINER: Int = 0xFF222F52u.toInt()
    private val F_ON_SECONDARY_CONTAINER: Int = 0xFFDBE5FFu.toInt()
    private val F_TERTIARY: Int = 0xFFF5C98Bu.toInt()
    private val F_ON_TERTIARY: Int = 0xFF422905u.toInt()
    private val F_TERTIARY_CONTAINER: Int = 0xFF493019u.toInt()
    private val F_ON_TERTIARY_CONTAINER: Int = 0xFFFFDDB1u.toInt()
    private val F_ERROR: Int = 0xFFFFACA9u.toInt()
    private val F_ON_ERROR: Int = 0xFF551A24u.toInt()
    private val F_ERROR_CONTAINER: Int = 0xFF4F212Fu.toInt()
    private val F_ON_ERROR_CONTAINER: Int = 0xFFFFD9D7u.toInt()
    private val F_SURFACE: Int = 0xFF171717u.toInt()
    private val F_ON_SURFACE: Int = 0xFFF2F2F2u.toInt()
    private val F_SURFACE_VARIANT: Int = 0xFF303030u.toInt()
    private val F_ON_SURFACE_VARIANT: Int = 0xFFC1C1C1u.toInt()
    private val F_SURFACE_LOWEST: Int = 0xFF111111u.toInt()
    private val F_SURFACE_LOW: Int = 0xFF1B1B1Bu.toInt()
    private val F_SURFACE_CONTAINER: Int = 0xFF202020u.toInt()
    private val F_SURFACE_HIGH: Int = 0xFF262626u.toInt()
    private val F_SURFACE_HIGHEST: Int = 0xFF303030u.toInt()
    private val F_OUTLINE: Int = 0xFF929292u.toInt()
    private val F_OUTLINE_VARIANT: Int = 0xFF404040u.toInt()

    // Keep the existing Material 3 light scheme.
    private val L_SECONDARY: Int = 0xFF4D6357u.toInt()
    private val L_ON_SECONDARY: Int = 0xFFFFFFFFu.toInt()
    private val L_SECONDARY_CONTAINER: Int = 0xFFCFE9D9u.toInt()
    private val L_ON_SECONDARY_CONTAINER: Int = 0xFF0A1F16u.toInt()
    private val L_TERTIARY: Int = 0xFF3D6373u.toInt()
    private val L_ON_TERTIARY: Int = 0xFFFFFFFFu.toInt()
    private val L_TERTIARY_CONTAINER: Int = 0xFFC1E9FBu.toInt()
    private val L_ON_TERTIARY_CONTAINER: Int = 0xFF001F29u.toInt()
    private val L_ERROR: Int = 0xFFBA1A1Au.toInt()
    private val L_ON_ERROR: Int = 0xFFFFFFFFu.toInt()
    private val L_ERROR_CONTAINER: Int = 0xFFFFDAD6u.toInt()
    private val L_ON_ERROR_CONTAINER: Int = 0xFF410002u.toInt()
    private val L_SURFACE: Int = 0xFFF7FBF7u.toInt()
    private val L_ON_SURFACE: Int = 0xFF191C19u.toInt()
    private val L_SURFACE_VARIANT: Int = 0xFFDFE4DEu.toInt()
    private val L_ON_SURFACE_VARIANT: Int = 0xFF414942u.toInt()
    private val L_SURFACE_LOWEST: Int = 0xFFFFFFFFu.toInt()
    private val L_SURFACE_LOW: Int = 0xFFF1F5F1u.toInt()
    private val L_SURFACE_CONTAINER: Int = 0xFFEBEFEBu.toInt()
    private val L_SURFACE_HIGH: Int = 0xFFE5EAE5u.toInt()
    private val L_SURFACE_HIGHEST: Int = 0xFFDFE4DFu.toInt()
    private val L_OUTLINE: Int = 0xFF717971u.toInt()
    private val L_OUTLINE_VARIANT: Int = 0xFFC1C9C1u.toInt()

    @JvmField var PRIMARY = 0
    @JvmField var ON_PRIMARY = 0
    @JvmField var PRIMARY_CONTAINER = 0
    @JvmField var ON_PRIMARY_CONTAINER = 0
    @JvmField var SECONDARY = 0
    @JvmField var ON_SECONDARY = 0
    @JvmField var SECONDARY_CONTAINER = 0
    @JvmField var ON_SECONDARY_CONTAINER = 0
    @JvmField var TERTIARY = 0
    @JvmField var ON_TERTIARY = 0
    @JvmField var TERTIARY_CONTAINER = 0
    @JvmField var ON_TERTIARY_CONTAINER = 0
    @JvmField var ERROR = 0
    @JvmField var ON_ERROR = 0
    @JvmField var ERROR_CONTAINER = 0
    @JvmField var ON_ERROR_CONTAINER = 0
    @JvmField var SURFACE = 0
    @JvmField var ON_SURFACE = 0
    @JvmField var SURFACE_VARIANT = 0
    @JvmField var ON_SURFACE_VARIANT = 0
    @JvmField var SURFACE_CONTAINER_LOWEST = 0
    @JvmField var SURFACE_CONTAINER_LOW = 0
    @JvmField var SURFACE_CONTAINER = 0
    @JvmField var SURFACE_CONTAINER_HIGH = 0
    @JvmField var SURFACE_CONTAINER_HIGHEST = 0
    @JvmField var OUTLINE = 0
    @JvmField var OUTLINE_VARIANT = 0

    // Friendly names used throughout the screens.
    @JvmField var BG = 0
    @JvmField var TEXT = 0
    @JvmField var DIM = 0
    @JvmField var FAINT = 0
    @JvmField var CARD = 0
    @JvmField var CARD_FOCUS = 0
    @JvmField var STROKE = 0
    @JvmField var STROKE_FOCUS = 0
    @JvmField var GREEN = 0 // primary / success
    @JvmField var GREEN_DARK = 0 // primary container
    @JvmField var BLUE = 0 // secondary
    @JvmField var AMBER = 0 // tertiary / paused
    @JvmField var RED = 0 // error

    /** True when the current palette is dark. */
    @JvmField
    var dark = true

    private var accent: AccentPalette = AccentPalette.DEFAULT

    /** Smaller paddings and controls while running on a phone. */
    @JvmField
    var compact = false

    init {
        applyPalette(true, AccentPalette.DEFAULT)
    }

    @JvmStatic
    fun setCompact(on: Boolean) {
        compact = on
    }

    private fun setDark() {
        SECONDARY = F_SECONDARY
        ON_SECONDARY = F_ON_SECONDARY
        SECONDARY_CONTAINER = F_SECONDARY_CONTAINER
        ON_SECONDARY_CONTAINER = F_ON_SECONDARY_CONTAINER
        TERTIARY = F_TERTIARY
        ON_TERTIARY = F_ON_TERTIARY
        TERTIARY_CONTAINER = F_TERTIARY_CONTAINER
        ON_TERTIARY_CONTAINER = F_ON_TERTIARY_CONTAINER
        ERROR = F_ERROR
        ON_ERROR = F_ON_ERROR
        ERROR_CONTAINER = F_ERROR_CONTAINER
        ON_ERROR_CONTAINER = F_ON_ERROR_CONTAINER
        SURFACE = F_SURFACE
        ON_SURFACE = F_ON_SURFACE
        SURFACE_VARIANT = F_SURFACE_VARIANT
        ON_SURFACE_VARIANT = F_ON_SURFACE_VARIANT
        SURFACE_CONTAINER_LOWEST = F_SURFACE_LOWEST
        SURFACE_CONTAINER_LOW = F_SURFACE_LOW
        SURFACE_CONTAINER = F_SURFACE_CONTAINER
        SURFACE_CONTAINER_HIGH = F_SURFACE_HIGH
        SURFACE_CONTAINER_HIGHEST = F_SURFACE_HIGHEST
        OUTLINE = F_OUTLINE
        OUTLINE_VARIANT = F_OUTLINE_VARIANT
    }

    private fun setLight() {
        SECONDARY = L_SECONDARY
        ON_SECONDARY = L_ON_SECONDARY
        SECONDARY_CONTAINER = L_SECONDARY_CONTAINER
        ON_SECONDARY_CONTAINER = L_ON_SECONDARY_CONTAINER
        TERTIARY = L_TERTIARY
        ON_TERTIARY = L_ON_TERTIARY
        TERTIARY_CONTAINER = L_TERTIARY_CONTAINER
        ON_TERTIARY_CONTAINER = L_ON_TERTIARY_CONTAINER
        ERROR = L_ERROR
        ON_ERROR = L_ON_ERROR
        ERROR_CONTAINER = L_ERROR_CONTAINER
        ON_ERROR_CONTAINER = L_ON_ERROR_CONTAINER
        SURFACE = L_SURFACE
        ON_SURFACE = L_ON_SURFACE
        SURFACE_VARIANT = L_SURFACE_VARIANT
        ON_SURFACE_VARIANT = L_ON_SURFACE_VARIANT
        SURFACE_CONTAINER_LOWEST = L_SURFACE_LOWEST
        SURFACE_CONTAINER_LOW = L_SURFACE_LOW
        SURFACE_CONTAINER = L_SURFACE_CONTAINER
        SURFACE_CONTAINER_HIGH = L_SURFACE_HIGH
        SURFACE_CONTAINER_HIGHEST = L_SURFACE_HIGHEST
        OUTLINE = L_OUTLINE
        OUTLINE_VARIANT = L_OUTLINE_VARIANT
    }

    private fun syncAliases() {
        BG = SURFACE
        TEXT = ON_SURFACE
        DIM = ON_SURFACE_VARIANT
        FAINT = OUTLINE
        CARD = withAlpha(SURFACE_CONTAINER, 0xF2)
        CARD_FOCUS = SURFACE_CONTAINER_HIGH
        STROKE = withAlpha(OUTLINE_VARIANT, 0x99)
        STROKE_FOCUS = withAlpha(PRIMARY, 0xCC)
        GREEN = PRIMARY
        GREEN_DARK = PRIMARY_CONTAINER
        BLUE = SECONDARY
        AMBER = TERTIARY
        RED = ERROR
    }

    /**
     * Loads the current Material 3 palette. Returns true when the palette
     * differs from the one already applied to this process.
     */
    @JvmStatic
    fun init(darkMode: Boolean, accentId: String?): Boolean {
        val next = AccentPalette.fromId(accentId)
        if (dark == darkMode && accent.id == next.id) return false
        applyPalette(darkMode, next)
        return true
    }

    private fun applyPalette(darkMode: Boolean, next: AccentPalette) {
        if (darkMode) setDark() else setLight()
        dark = darkMode
        accent = next
        PRIMARY = 0xFF000000u.toInt() or next.primary(dark)
        ON_PRIMARY = 0xFF000000u.toInt() or next.onPrimary(dark)
        PRIMARY_CONTAINER = 0xFF000000u.toInt() or next.container(dark)
        ON_PRIMARY_CONTAINER = 0xFF000000u.toInt() or next.onContainer(dark)
        syncAliases()
    }

    @JvmStatic
    fun dp(c: Context, value: Float): Int {
        return Math.round(
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, c.resources.displayMetrics,
            ),
        )
    }

    @JvmStatic
    fun text(c: Context, value: String?, sp: Float, color: Int, medium: Boolean): TextView {
        val t = TextView(c)
        t.text = value
        t.textSize = sp
        t.setTextColor(color)
        t.includeFontPadding = false
        t.typeface = if (medium) {
            Typeface.create("sans-serif-medium", Typeface.NORMAL)
        } else {
            Typeface.create("sans-serif", Typeface.NORMAL)
        }
        return t
    }

    @JvmStatic
    fun column(c: Context): LinearLayout {
        val l = LinearLayout(c)
        l.orientation = LinearLayout.VERTICAL
        return l
    }

    @JvmStatic
    fun row(c: Context): LinearLayout {
        val l = LinearLayout(c)
        l.orientation = LinearLayout.HORIZONTAL
        l.gravity = Gravity.CENTER_VERTICAL
        return l
    }

    @JvmStatic
    fun lp(w: Int, h: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h)

    @JvmStatic
    fun lp(w: Int, h: Int, weight: Float): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h, weight)

    @JvmStatic
    fun margins(p: LinearLayout.LayoutParams, l: Int, t: Int, r: Int, b: Int): LinearLayout.LayoutParams {
        p.setMargins(l, t, r, b)
        return p
    }

    @JvmStatic
    fun spacer(c: Context, heightDp: Int): View {
        val v = View(c)
        v.layoutParams = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, heightDp.toFloat()))
        return v
    }

    @JvmStatic
    fun rounded(c: Context, fill: Int, radiusDp: Float): GradientDrawable {
        val d = GradientDrawable()
        d.setColor(fill)
        d.cornerRadius = dp(c, radiusDp).toFloat()
        return d
    }

    @JvmStatic
    fun rounded(c: Context, fill: Int, radiusDp: Float, strokeWidthDp: Int, stroke: Int): GradientDrawable {
        val d = rounded(c, fill, radiusDp)
        if (strokeWidthDp > 0) d.setStroke(dp(c, strokeWidthDp.toFloat()), stroke)
        return d
    }

    @JvmStatic
    fun focusableBg(c: Context, radiusDp: Float): StateListDrawable {
        val s = StateListDrawable()
        s.addState(intArrayOf(android.R.attr.state_focused), focusLayer(c, radiusDp))
        s.addState(intArrayOf(android.R.attr.state_pressed), focusLayer(c, radiusDp))
        s.addState(intArrayOf(), rounded(c, CARD, radiusDp, 1, STROKE))
        return s
    }

    /** Focused card: tinted surface, bright outline and a left accent bar. */
    private fun focusLayer(c: Context, radiusDp: Float): LayerDrawable {
        val base = rounded(c, mix(CARD, PRIMARY, 0.12f), radiusDp, 3, PRIMARY)
        val bar = rounded(c, PRIMARY, 99f)
        val layer = LayerDrawable(arrayOf<Drawable>(base, bar))
        layer.setLayerWidth(1, dp(c, 6f))
        layer.setLayerGravity(1, Gravity.LEFT or Gravity.CENTER_VERTICAL)
        layer.setLayerInset(1, 0, dp(c, 14f), 0, dp(c, 14f))
        return layer
    }

    /** A short hardware-layer lift and scale for focus changes. */
    @JvmStatic
    fun focusScale(v: View) {
        v.setOnFocusChangeListener { view, focused ->
            val z = if (focused) dp(view.context, 4f).toFloat() else 0f
            val scale = if (focused) 1.01f else 1f
            view.animate()
                .translationZ(z)
                .scaleX(scale)
                .scaleY(scale)
                .setDuration(110)
                .setInterpolator(DecelerateInterpolator())
                .withLayer()
                .start()
        }
    }

    /** Slides a newly shown screen into place. Translation only: a full-screen
     * layer here dropped frames on slower devices. */
    @JvmStatic
    fun animateIn(view: View) {
        view.translationY = dp(view.context, 10f).toFloat()
        view.animate()
            .translationY(0f)
            .setDuration(160)
            .setInterpolator(DecelerateInterpolator())
            .withLayer()
            .start()
    }

    /** A focusable card used for clickable rows and buttons. */
    @JvmStatic
    fun focusableCard(c: Context, radiusDp: Float): LinearLayout {
        val l = column(c)
        l.background = focusableBg(c, radiusDp)
        l.isFocusable = true
        l.isClickable = true
        val h = if (compact) 16 else 22
        val v = if (compact) 13 else 16
        l.setPadding(dp(c, h.toFloat()), dp(c, v.toFloat()), dp(c, h.toFloat()), dp(c, v.toFloat()))
        focusScale(l)
        return l
    }

    @JvmStatic
    fun button(c: Context, label: String?, primaryParam: Boolean): TextView {
        val b = text(
            c, label, if (compact) 14f else 15f,
            if (primaryParam) ON_PRIMARY else PRIMARY, true,
        )
        b.gravity = Gravity.CENTER
        val h = if (compact) 18 else 28
        val v = if (compact) 12 else 14
        b.setPadding(dp(c, h.toFloat()), dp(c, v.toFloat()), dp(c, h.toFloat()), dp(c, v.toFloat()))
        b.minimumWidth = dp(c, if (compact) 0f else 160f)
        b.isFocusable = true
        b.isClickable = true

        val colors: ColorStateList
        val s = StateListDrawable()
        if (primaryParam) {
            colors = ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_focused),
                    intArrayOf(android.R.attr.state_pressed),
                    intArrayOf(),
                ),
                intArrayOf(ON_PRIMARY, ON_PRIMARY, ON_PRIMARY),
            )
            s.addState(
                intArrayOf(android.R.attr.state_focused),
                rounded(c, PRIMARY, 999f, 2, withAlpha(ON_PRIMARY, 0xCC)),
            )
            s.addState(intArrayOf(android.R.attr.state_pressed), rounded(c, PRIMARY, 999f, 2, ON_PRIMARY))
            s.addState(intArrayOf(), rounded(c, PRIMARY, 999f, 1, PRIMARY))
        } else {
            colors = ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_focused),
                    intArrayOf(android.R.attr.state_pressed),
                    intArrayOf(),
                ),
                intArrayOf(ON_PRIMARY_CONTAINER, ON_SECONDARY_CONTAINER, PRIMARY),
            )
            s.addState(
                intArrayOf(android.R.attr.state_focused),
                rounded(c, PRIMARY_CONTAINER, 999f, 2, PRIMARY),
            )
            s.addState(
                intArrayOf(android.R.attr.state_pressed),
                rounded(c, SECONDARY_CONTAINER, 999f, 2, SECONDARY),
            )
            s.addState(intArrayOf(), rounded(c, Color.TRANSPARENT, 999f, 1, OUTLINE))
        }
        b.setTextColor(colors)
        b.background = s
        focusScale(b)
        return b
    }

    @JvmStatic
    fun chip(c: Context): TextView {
        val t = text(c, "", if (compact) 10.5f else 11f, ON_PRIMARY_CONTAINER, true)
        t.letterSpacing = 0.12f
        t.gravity = Gravity.CENTER
        val h = if (compact) 12 else 15
        val v = if (compact) 6 else 8
        t.setPadding(dp(c, h.toFloat()), dp(c, v.toFloat()), dp(c, h.toFloat()), dp(c, v.toFloat()))
        t.background = rounded(c, PRIMARY_CONTAINER, 999f, 1, withAlpha(PRIMARY, 0x66))
        return t
    }

    @JvmStatic
    fun setChip(chip: TextView, label: String?, foreground: Int, background: Int, stroke: Int) {
        chip.text = label
        chip.setTextColor(foreground)
        chip.background = rounded(chip.context, background, 999f, 1, stroke)
    }

    @JvmStatic
    fun caption(c: Context, value: String?): TextView {
        val t = text(c, value, if (compact) 11f else 12f, FAINT, true)
        t.letterSpacing = if (compact) 0.12f else 0.14f
        return t
    }

    @JvmStatic
    fun styleInput(input: EditText) {
        input.setTextColor(TEXT)
        input.setHintTextColor(FAINT)
        input.setHighlightColor(withAlpha(PRIMARY, 0x44))
        input.backgroundTintList = ColorStateList.valueOf(PRIMARY)
    }

    @JvmStatic
    fun builder(c: Context): AlertDialog.Builder = ThemedBuilder(c)

    /** A builder whose show() also matches the dialog text to the dynamic palette. */
    private class ThemedBuilder(c: Context) : AlertDialog.Builder(
        c,
        if (dark) R.style.Theme_HoleShield_Dialog else R.style.Theme_HoleShield_Dialog_Light,
    ) {
        override fun show(): AlertDialog {
            val dialog = super.show()
            tintDialog(dialog)
            return dialog
        }
    }

    @JvmStatic
    fun tintDialog(dialog: AlertDialog?) {
        if (dialog == null) return
        val window = dialog.window
        if (window != null) {
            window.setDimAmount(0.68f)
            val decor = window.decorView
            decor.alpha = 0f
            decor.scaleX = 0.96f
            decor.scaleY = 0.96f
            decor.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(160)
                .setInterpolator(DecelerateInterpolator())
                .withLayer()
                .start()
        }
        val titleId = dialog.context.resources
            .getIdentifier("alertTitle", "id", "android")
        val title: TextView? = if (titleId == 0) null else dialog.findViewById(titleId)
        title?.setTextColor(TEXT)
        val message: TextView? = dialog.findViewById(android.R.id.message)
        message?.setTextColor(DIM)
        val buttons = intArrayOf(android.R.id.button1, android.R.id.button2, android.R.id.button3)
        for (id in buttons) {
            val v: TextView? = dialog.findViewById(id)
            v?.setTextColor(PRIMARY)
        }
    }

    @JvmStatic
    fun mix(a: Int, b: Int, amount: Float): Int {
        val t = maxOf(0f, minOf(1f, amount))
        return Color.rgb(
            Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
            Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
            Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t),
        )
    }

    @JvmStatic
    fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    @JvmStatic
    fun toast(c: Context, message: String?) {
        Toast.makeText(c, message, Toast.LENGTH_SHORT).show()
    }

    @JvmStatic
    fun count(n: Long): String = String.format(Locale.US, "%,d", n)

    /** Short form for big counts that must fit a stat card, e.g. 1,357,708 to 1.36M. */
    @JvmStatic
    fun compactCount(n: Long): String {
        if (n >= 1000000) return String.format(Locale.US, "%.2fM", n / 1000000.0)
        if (n >= 100000) return "${n / 1000}K"
        return count(n)
    }

    @JvmStatic
    fun percent(p: Double): String = String.format(Locale.US, "%.1f%%", p)

    @JvmStatic
    fun ago(millis: Long): String {
        if (millis <= 0) return "never"
        val s = maxOf(0L, (System.currentTimeMillis() - millis) / 1000L)
        if (s < 60) return "just now"
        if (s < 3600) return "${s / 60} min ago"
        if (s < 86400) return "${s / 3600} h ago"
        return "${s / 86400} d ago"
    }

    /**
     * A rotating ring used in place of a button glyph while work is in flight.
     * Start it when the work begins and stop it before swapping the compound
     * drawable back to a static icon.
     */
    class SpinnerDrawable(c: Context, color: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val animator: ValueAnimator
        private val size: Int
        private var angle = 0f

        init {
            size = dp(c, 18f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(c, 2f).toFloat()
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = color
            animator = ValueAnimator.ofFloat(0f, 360f)
            animator.duration = 850
            animator.repeatCount = ValueAnimator.INFINITE
            animator.interpolator = LinearInterpolator()
            animator.addUpdateListener { animation ->
                angle = animation.animatedValue as Float
                invalidateSelf()
            }
        }

        fun start() {
            if (!animator.isStarted) animator.start()
        }

        fun stop() {
            animator.cancel()
            angle = 0f
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val inset = maxOf(1.5f, size * 0.12f)
            canvas.drawArc(
                b.left + inset, b.top + inset,
                b.right - inset, b.bottom - inset,
                angle, 270f, false, paint,
            )
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(filter: ColorFilter?) {
            paint.colorFilter = filter
        }

        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun getIntrinsicWidth(): Int = size

        override fun getIntrinsicHeight(): Int = size
    }
}
