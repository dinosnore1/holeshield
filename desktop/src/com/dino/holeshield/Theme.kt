package com.dino.holeshield

import java.awt.Color
import java.awt.Font
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import javax.swing.UIManager

/** Shared palette and typography for the desktop control panel. */
class Theme private constructor(dark: Boolean, palette: AccentPalette) {

    @JvmField val dark: Boolean = dark

    @JvmField val bg: Color
    @JvmField val surface: Color
    @JvmField val surfaceAlt: Color
    @JvmField val card: Color
    @JvmField val cardHover: Color
    @JvmField val border: Color
    @JvmField val text: Color
    @JvmField val muted: Color
    @JvmField val faint: Color
    @JvmField val accent: Color
    @JvmField val accentAlt: Color
    @JvmField val onAccent: Color
    @JvmField val accentSoft: Color
    @JvmField val onAccentSoft: Color
    @JvmField val danger: Color
    @JvmField val dangerSoft: Color
    @JvmField val success: Color
    @JvmField val warn: Color
    @JvmField val track: Color
    @JvmField val shadow: Color
    @JvmField val selection: Color

    init {
        val custom = palette !== AccentPalette.DEFAULT
        if (dark) {
            bg = Color(0x111111)
            surface = Color(0x171717)
            surfaceAlt = Color(0x262626)
            card = Color(0x202020)
            cardHover = Color(0x303030)
            border = Color(0x404040)
            text = Color(0xF2F2F2)
            muted = Color(0xC1C1C1)
            faint = Color(0xA6A6A6)
            accent = Color(palette.primary(true))
            accentAlt = if (custom) mix(accent, text, .24) else Color(0xA7BFFF)
            onAccent = Color(palette.onPrimary(true))
            accentSoft = Color(palette.container(true))
            onAccentSoft = Color(palette.onContainer(true))
            danger = Color(0xFFACA9)
            dangerSoft = Color(0x4F212F)
            success = accent
            warn = Color(0xF5C98B)
            track = Color(0x303030)
            shadow = Color(0, 0, 0, 96)
            selection = accentSoft
        } else {
            bg = Color(0xF5F8F6)
            surface = Color(0xFFFFFF)
            surfaceAlt = Color(0xF1F6F2)
            card = Color(0xFFFFFF)
            cardHover = Color(0xEDF4EF)
            border = Color(0xDFE8E1)
            text = Color(0x0D1A13)
            muted = Color(0x5A6B60)
            faint = Color(0x82948A)
            accent = Color(if (custom) palette.primary(false) else 0x0E7C55)
            accentAlt = if (custom) mix(accent, text, .18) else Color(0x0A6B49)
            onAccent = Color(palette.onPrimary(false))
            accentSoft = Color(if (custom) palette.container(false) else 0xDCF3E7)
            onAccentSoft = Color(if (custom) palette.onContainer(false) else 0x07331F)
            danger = Color(0xB42318)
            dangerSoft = Color(0xFEE4E2)
            success = accent
            warn = Color(0x8A6100)
            track = Color(0xEDF2EE)
            shadow = Color(24, 46, 34, 22)
            selection = accentSoft
        }
    }

    companion object {
        const val MODE_SYSTEM = "system"
        const val MODE_DARK = "dark"
        const val MODE_LIGHT = "light"

        @Volatile
        private var current: Theme? = null

        private var family: String = "SansSerif"
        private var monoFamily: String? = null

        @JvmStatic
        fun get(): Theme {
            val existing = current
            if (existing != null) return existing
            val created = Theme(detectSystemDark(), AccentPalette.DEFAULT)
            current = created
            return created
        }

        @JvmStatic
        fun setMode(mode: String?, accentId: String?) {
            val darkMode = mode == MODE_DARK ||
                (mode != MODE_LIGHT && detectSystemDark())
            current = Theme(darkMode, AccentPalette.fromId(accentId))
            applyDefaults()
        }

        @JvmStatic
        fun modeLabel(mode: String?): String = when (mode) {
            MODE_DARK -> "Dark"
            MODE_LIGHT -> "Light"
            else -> "System"
        }

        @JvmStatic
        fun font(size: Float): Font = font(size, Font.PLAIN)

        @JvmStatic
        fun font(size: Float, style: Int): Font =
            Font(family, style, Math.round(size))

        @JvmStatic
        fun mono(size: Float): Font {
            // Resolved once: listing every installed family is far too slow to
            // repeat for each table cell on every repaint.
            var resolved = monoFamily
            if (resolved == null) {
                val mono = if (System.getProperty("os.name", "").lowercase()
                    .contains("mac")
                ) {
                    "Menlo"
                } else {
                    "Consolas"
                }
                resolved = if (fontExists(mono)) mono else Font.MONOSPACED
                monoFamily = resolved
            }
            return Font(resolved, Font.PLAIN, Math.round(size))
        }

        private fun fontExists(name: String): Boolean {
            for (candidate in java.awt.GraphicsEnvironment
                .getLocalGraphicsEnvironment().availableFontFamilyNames
            ) {
                if (candidate.equals(name, ignoreCase = true)) return true
            }
            return false
        }

        @JvmStatic
        fun install() {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
            } catch (ignored: Exception) {
            }
            val base = UIManager.getFont("Label.font")
            val baseFamily = base?.family
            if (!baseFamily.isNullOrEmpty()) family = baseFamily
            applyDefaults()
        }

        @JvmStatic
        fun applyDefaults() {
            val t = get()
            UIManager.put("Panel.background", t.bg)
            UIManager.put("Label.foreground", t.text)
            UIManager.put("Label.font", font(13f))
            UIManager.put("TextField.background", t.surface)
            UIManager.put("TextField.foreground", t.text)
            UIManager.put("TextField.caretForeground", t.accent)
            UIManager.put("TextField.selectionBackground", t.accentSoft)
            UIManager.put("TextField.selectionForeground", t.onAccentSoft)
            UIManager.put("TextArea.background", t.surface)
            UIManager.put("TextArea.foreground", t.text)
            UIManager.put("ComboBox.background", t.surface)
            UIManager.put("ComboBox.foreground", t.text)
            UIManager.put("ComboBox.selectionBackground", t.accentSoft)
            UIManager.put("ComboBox.selectionForeground", t.onAccentSoft)
            UIManager.put("ComboBox.buttonBackground", t.surfaceAlt)
            UIManager.put("List.background", t.surface)
            UIManager.put("List.foreground", t.text)
            UIManager.put("Table.background", t.surface)
            UIManager.put("Table.foreground", t.text)
            UIManager.put("Table.selectionBackground", t.accentSoft)
            UIManager.put("Table.selectionForeground", t.onAccentSoft)
            UIManager.put("Table.gridColor", t.border)
            UIManager.put("TableHeader.background", t.surfaceAlt)
            UIManager.put("TableHeader.foreground", t.muted)
            UIManager.put("TableHeader.font", font(11.5f, Font.BOLD))
            UIManager.put("ScrollPane.background", t.bg)
            UIManager.put("Viewport.background", t.bg)
            UIManager.put("ScrollBar.thumb", t.border)
            UIManager.put("ScrollBar.track", t.bg)
            UIManager.put("ToolTip.background", t.card)
            UIManager.put("ToolTip.foreground", t.text)
            UIManager.put(
                "ToolTip.border",
                javax.swing.BorderFactory.createLineBorder(t.border),
            )
            UIManager.put("OptionPane.background", t.surface)
            UIManager.put("OptionPane.messageForeground", t.text)
            UIManager.put("Button.background", t.surfaceAlt)
            UIManager.put("Button.foreground", t.text)
            UIManager.put("PopupMenu.background", t.card)
            UIManager.put("PopupMenu.foreground", t.text)
            UIManager.put(
                "PopupMenu.border",
                javax.swing.BorderFactory.createLineBorder(t.border),
            )
            UIManager.put("MenuBar.background", t.surface)
            UIManager.put("MenuBar.foreground", t.text)
            UIManager.put("MenuBar.font", font(12.5f))
            UIManager.put(
                "MenuBar.border",
                javax.swing.BorderFactory.createMatteBorder(0, 0, 1, 0, t.border),
            )
            UIManager.put("MenuItem.background", t.card)
            UIManager.put("MenuItem.foreground", t.text)
            UIManager.put("MenuItem.font", font(12.5f))
            UIManager.put("MenuItem.acceleratorForeground", t.faint)
            UIManager.put("MenuItem.selectionBackground", t.accentSoft)
            UIManager.put("MenuItem.selectionForeground", t.onAccentSoft)
            UIManager.put("MenuItem.acceleratorSelectionForeground", t.onAccentSoft)
            UIManager.put("Menu.background", t.card)
            UIManager.put("Menu.foreground", t.text)
            UIManager.put("Menu.selectionBackground", t.accentSoft)
            UIManager.put("Menu.selectionForeground", t.onAccentSoft)
            UIManager.put("Menu.acceleratorForeground", t.faint)
            UIManager.put("Menu.acceleratorSelectionForeground", t.onAccentSoft)
            UIManager.put("RadioButtonMenuItem.background", t.card)
            UIManager.put("RadioButtonMenuItem.foreground", t.text)
            UIManager.put("RadioButtonMenuItem.font", font(12.5f))
            UIManager.put("RadioButtonMenuItem.selectionBackground", t.accentSoft)
            UIManager.put("RadioButtonMenuItem.selectionForeground", t.onAccentSoft)
            UIManager.put("CheckBoxMenuItem.background", t.card)
            UIManager.put("CheckBoxMenuItem.foreground", t.text)
            UIManager.put("CheckBoxMenuItem.font", font(12.5f))
            UIManager.put("CheckBoxMenuItem.selectionBackground", t.accentSoft)
            UIManager.put("CheckBoxMenuItem.selectionForeground", t.onAccentSoft)
            UIManager.put("Separator.foreground", t.border)
            UIManager.put("ProgressBar.background", t.surfaceAlt)
            UIManager.put("ProgressBar.foreground", t.accent)
        }

        @JvmStatic
        fun alpha(color: Color, alpha: Int): Color =
            Color(color.red, color.green, color.blue, alpha)

        @JvmStatic
        fun mix(a: Color, b: Color, amount: Double): Color {
            val t = maxOf(0.0, minOf(1.0, amount))
            return Color(
                Math.round(a.red * (1 - t) + b.red * t).toInt(),
                Math.round(a.green * (1 - t) + b.green * t).toInt(),
                Math.round(a.blue * (1 - t) + b.blue * t).toInt(),
            )
        }

        /** Like [mix] but also blends the alpha channel. */
        @JvmStatic
        fun mixAlpha(a: Color, b: Color, amount: Double): Color {
            val t = maxOf(0.0, minOf(1.0, amount))
            return Color(
                Math.round(a.red * (1 - t) + b.red * t).toInt(),
                Math.round(a.green * (1 - t) + b.green * t).toInt(),
                Math.round(a.blue * (1 - t) + b.blue * t).toInt(),
                Math.round(a.alpha * (1 - t) + b.alpha * t).toInt(),
            )
        }

        private fun detectSystemDark(): Boolean {
            try {
                if (AppDirs.isMac()) {
                    val p = ProcessBuilder(
                        "defaults", "read", "-g", "AppleInterfaceStyle",
                    ).redirectErrorStream(true).start()
                    val out = read(p)
                    p.waitFor(800, TimeUnit.MILLISECONDS)
                    return out.lowercase().contains("dark")
                }
                if (AppDirs.isWindows()) {
                    val p = ProcessBuilder(
                        "reg", "query",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                        "/v", "AppsUseLightTheme",
                    ).redirectErrorStream(true).start()
                    val out = read(p)
                    p.waitFor(800, TimeUnit.MILLISECONDS)
                    return out.contains("0x0")
                }
                val gtk = System.getenv("GTK_THEME")
                if (gtk != null && gtk.lowercase().contains("dark")) return true
                val p = ProcessBuilder(
                    "gsettings", "get",
                    "org.gnome.desktop.interface", "color-scheme",
                ).redirectErrorStream(true).start()
                val out = read(p)
                p.waitFor(800, TimeUnit.MILLISECONDS)
                if (out.lowercase().contains("dark")) return true
            } catch (ignored: Exception) {
            }
            val panel = UIManager.getColor("Panel.background")
            return panel != null && panel.red + panel.green + panel.blue < 380
        }

        private fun read(process: Process): String {
            return try {
                BufferedReader(
                    InputStreamReader(process.inputStream, StandardCharsets.UTF_8),
                ).use { reader ->
                    val out = StringBuilder()
                    var line = reader.readLine()
                    while (line != null) {
                        out.append(line).append('\n')
                        if (out.length > 4096) break
                        line = reader.readLine()
                    }
                    out.toString()
                }
            } catch (e: Exception) {
                ""
            }
        }
    }
}
