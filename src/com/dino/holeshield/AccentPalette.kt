package com.dino.holeshield

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Accent color and derived contrast roles, independent of UI toolkit. */
class AccentPalette private constructor(
    @JvmField val id: String,
    private val rgb: Int,
) {
    companion object {
        @JvmField
        val DEFAULT: AccentPalette = AccentPalette("default", -1)

        private val HEX = Regex("#?[0-9a-fA-F]{6}")

        @JvmStatic
        fun fromId(valueIn: String?): AccentPalette {
            if (valueIn == null) return DEFAULT
            var value = valueIn
            when (value) {
                "blue" -> value = "#99CAFF"
                "rose" -> value = "#FFB3DA"
                "slate" -> value = "#C5CEDD"
            }
            if (!HEX.matches(value)) return DEFAULT
            val hex = if (value[0] == '#') value else "#$value"
            return AccentPalette(
                hex.uppercase(Locale.ROOT),
                hex.substring(1).toInt(16),
            )
        }

        @JvmStatic
        fun hex(rgb: Int): String = String.format(Locale.ROOT, "#%06X", rgb and 0xFFFFFF)

        private fun mix(a: Int, b: Int, fraction: Double): Int {
            var color = 0
            for (shift in 0..16 step 8) {
                val x = (a shr shift) and 255
                val y = (b shr shift) and 255
                color = color or ((x + (y - x) * fraction).roundToInt() shl shift)
            }
            return color
        }

        private fun contrast(a: Int, b: Int): Double {
            val x = luminance(a)
            val y = luminance(b)
            return (max(x, y) + .05) / (min(x, y) + .05)
        }

        private fun luminance(color: Int): Double =
            .2126 * linear(color shr 16) + .7152 * linear(color shr 8) + .0722 * linear(color)

        private fun linear(channel: Int): Double {
            val x = (channel and 255) / 255.0
            return if (x <= .04045) x / 12.92 else ((x + .055) / 1.055).pow(2.4)
        }
    }

    fun chosen(dark: Boolean): Int = if (rgb < 0) {
        if (dark) 0xC9B5FF else 0x1B7F5C
    } else {
        rgb
    }

    fun primary(dark: Boolean): Int {
        var color = chosen(dark)
        val bg = if (dark) 0x262626 else 0xFFFFFF
        val toward = if (dark) 0xFFFFFF else 0
        while (contrast(color, bg) < 4.5) color = mix(color, toward, .12)
        return color
    }

    fun onPrimary(dark: Boolean): Int {
        if (this === DEFAULT) return if (dark) 0x23183D else 0xFFFFFF
        val color = primary(dark)
        return if (contrast(color, 0) >= contrast(color, 0xFFFFFF)) 0 else 0xFFFFFF
    }

    fun container(dark: Boolean): Int {
        if (this === DEFAULT) return if (dark) 0x35275C else 0xA9F2CD
        return mix(if (dark) 0x202020 else 0xFFFFFF, chosen(dark), .24)
    }

    fun onContainer(dark: Boolean): Int {
        if (this === DEFAULT) return if (dark) 0xEADFFF else 0x002115
        return if (dark) 0xFFFFFF else 0x171717
    }
}
