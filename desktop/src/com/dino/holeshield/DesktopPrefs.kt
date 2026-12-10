package com.dino.holeshield

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * Persistent desktop settings. Values live in a plain properties file under
 * the per-user application data directory, so they can be inspected and edited.
 */
class DesktopPrefs(dir: File) {

    companion object {
        const val DEFAULT_DOH = "https://cloudflare-dns.com/dns-query"
        const val DEFAULT_PLAIN = "1.1.1.1"

        private fun hostOf(url: String?): String {
            return try {
                val value = (url ?: "").replaceFirst(Regex("^https?://"), "")
                val slash = value.indexOf('/')
                if (slash < 0) value else value.substring(0, slash)
            } catch (e: Exception) {
                url ?: ""
            }
        }
    }

    private val fileState: File = File(dir, "settings.properties")
    private val values = Properties()
    private var loaded = false

    @Synchronized
    fun load() {
        if (loaded) return
        loaded = true
        if (fileState.isFile) {
            try {
                FileInputStream(fileState).use { input ->
                    values.load(input)
                }
            } catch (ignored: Exception) {
            }
        }
        if (!values.containsKey("blocklistUrls")) {
            set("blocklistUrls", Blocklists.presetText())
        }
        if (!values.containsKey("dnsPort")) set("dnsPort", "53")
        if (!values.containsKey("webPort")) set("webPort", "8080")
        if (!values.containsKey("bindAddress")) set("bindAddress", "0.0.0.0")
        if (!values.containsKey("webBind")) set("webBind", "0.0.0.0")
        if (!values.containsKey("upstreamMode")) set("upstreamMode", "doh")
        if (!values.containsKey("dohUrl")) set("dohUrl", DEFAULT_DOH)
        if (!values.containsKey("plainUpstream")) set("plainUpstream", DEFAULT_PLAIN)
        if (!values.containsKey("theme")) set("theme", "system")
        if (!values.containsKey("blockedResponse")) set("blockedResponse", "0")
        if (!values.containsKey("blockSubdomains")) set("blockSubdomains", "true")
        if (!values.containsKey("blockCname")) set("blockCname", "true")
        if (!values.containsKey("categoryAds")) set("categoryAds", "true")
        if (!values.containsKey("categoryTrackers")) set("categoryTrackers", "true")
        if (!values.containsKey("categoryMalware")) set("categoryMalware", "true")
        if (!values.containsKey("categoryAdult")) set("categoryAdult", "false")
        if (!values.containsKey("categoryPiracy")) set("categoryPiracy", "false")
        if (!values.containsKey("categoryGambling")) set("categoryGambling", "false")
        if (!values.containsKey("categoryDating")) set("categoryDating", "false")
        if (!values.containsKey("categorySocial")) set("categorySocial", "false")
        if (!values.containsKey("categoryOther")) set("categoryOther", "true")
        if (!values.containsKey("gravityCapEnabled")) {
            set("gravityCapEnabled", values.getProperty("capEnabled", "true"))
        }
        if (!values.containsKey("gravityCap")) {
            set(
                "gravityCap",
                if (values.getProperty("gravityCapEnabled", "true")
                    .equals("true", ignoreCase = true)
                ) {
                    "1510000"
                } else {
                    "-1"
                },
            )
        }
        values.remove("capEnabled")
        val urls = blocklistUrls()
        for (key in Blocklists.CATEGORY_KEYS) {
            val name = "level" + key[0].uppercaseChar() + key.substring(1)
            if (!values.containsKey(name)) set(name, Blocklists.detectLevel(urls, key))
        }
        if (!values.containsKey("filtering")) set("filtering", "true")
        if (!values.containsKey("pauseUntil")) set("pauseUntil", "0")
        if (!values.containsKey("launchAtLogin")) set("launchAtLogin", "false")
        if (!values.containsKey("closeToTray")) set("closeToTray", "true")
        if (!values.containsKey("logQueries")) set("logQueries", "true")
        if (!values.containsKey("autoUpdateCheck")) set("autoUpdateCheck", "true")
        if (!values.containsKey("showUpdateNotes")) set("showUpdateNotes", "true")
        if (!values.containsKey("lastUpdateCheck")) set("lastUpdateCheck", "0")
    }

    @Synchronized
    fun get(key: String, fallback: String): String {
        load()
        return values.getProperty(key) ?: fallback
    }

    @Synchronized
    fun getInt(key: String, fallback: Int): Int {
        return try {
            get(key, fallback.toString()).trim().toInt()
        } catch (e: Exception) {
            fallback
        }
    }

    @Synchronized
    fun getLong(key: String, fallback: Long): Long {
        return try {
            get(key, fallback.toString()).trim().toLong()
        } catch (e: Exception) {
            fallback
        }
    }

    @Synchronized
    fun getBool(key: String, fallback: Boolean): Boolean {
        val value = get(key, fallback.toString())
        return value.equals("true", ignoreCase = true) || value == "1" ||
            value.equals("yes", ignoreCase = true)
    }

    @Synchronized
    fun set(key: String, value: String?) {
        load()
        if (value == null) values.remove(key) else values.setProperty(key, value)
    }

    @Synchronized
    fun setBool(key: String, value: Boolean) {
        set(key, if (value) "true" else "false")
    }

    @Synchronized
    fun setInt(key: String, value: Int) {
        set(key, value.toString())
    }

    @Synchronized
    fun blocklistUrls(): String = get("blocklistUrls", Blocklists.presetText())

    @Synchronized
    fun customBlocked(): String = get("customBlocked", "")

    @Synchronized
    fun customAllowed(): String = get("customAllowed", "")

    @Synchronized
    fun clientRules(): String = get("clientRules", "")

    @Synchronized
    fun categoryEnabled(key: String): Boolean {
        val name = "category" + key[0].uppercaseChar() + key.substring(1)
        return getBool(name, false)
    }

    @Synchronized
    fun categoryLevel(key: String): String {
        val name = "level" + key[0].uppercaseChar() + key.substring(1)
        return get(name, Blocklists.detectLevel(blocklistUrls(), key))
    }

    @Synchronized
    fun setCategoryLevel(key: String, level: String?) {
        val name = "level" + key[0].uppercaseChar() + key.substring(1)
        set(name, level ?: "max")
    }

    @Synchronized
    fun categoryMask(): Int {
        var mask = 0
        if (getBool("categoryAds", true)) mask = mask or Gravity.ADS
        if (getBool("categoryTrackers", true)) mask = mask or Gravity.TRACKERS
        if (getBool("categoryMalware", true)) mask = mask or Gravity.MALWARE
        if (getBool("categoryAdult", false)) mask = mask or Gravity.ADULT
        if (getBool("categoryPiracy", false)) mask = mask or Gravity.PIRACY
        if (getBool("categoryGambling", false)) mask = mask or Gravity.GAMBLING
        if (getBool("categoryDating", false)) mask = mask or Gravity.DATING
        if (getBool("categorySocial", false)) mask = mask or Gravity.SOCIAL
        if (getBool("categoryOther", true)) mask = mask or Gravity.OTHER
        return mask
    }

    @Synchronized
    fun blockingActive(): Boolean {
        if (!getBool("filtering", true)) return false
        val until = getLong("pauseUntil", 0L)
        if (until < 0) return false
        if (until > 0 && System.currentTimeMillis() >= until) {
            set("pauseUntil", "0")
            save()
            return true
        }
        return until == 0L
    }

    @Synchronized
    fun pause(seconds: Long) {
        if (seconds <= 0) {
            set("pauseUntil", "-1")
        } else {
            set("pauseUntil", (System.currentTimeMillis() + seconds * 1000L).toString())
        }
        save()
    }

    @Synchronized
    fun resume() {
        set("pauseUntil", "0")
        save()
    }

    @Synchronized
    fun pauseRemainingSeconds(): Long {
        val until = getLong("pauseUntil", 0L)
        if (until <= 0) return if (until < 0) -1 else 0
        val left = (until - System.currentTimeMillis()) / 1000L
        return maxOf(0L, left)
    }

    @Synchronized
    fun blockedResponseMode(): Int {
        return try {
            val mode = get("blockedResponse", "0").toInt()
            if (mode < 0 || mode > 2) 0 else mode
        } catch (e: Exception) {
            0
        }
    }

    @Synchronized
    fun blockedResponseLabel(): String {
        val mode = blockedResponseMode()
        return if (mode == 1) "NXDOMAIN" else if (mode == 2) "NODATA" else "0.0.0.0"
    }

    @Synchronized
    fun upstreamLabel(): String {
        if (get("upstreamMode", "doh") == "plain") {
            return "Plain DNS · " + get("plainUpstream", DEFAULT_PLAIN)
        }
        return "Encrypted DoH · " + hostOf(get("dohUrl", DEFAULT_DOH))
    }

    @Synchronized
    fun hasWebPassword(): Boolean = get("webPassword", "").isNotEmpty()

    @Synchronized
    fun webUsername(): String = get("webUsername", "")

    @Synchronized
    fun webPassword(): String = get("webPassword", "")

    @Synchronized
    fun setWebPassword(plain: String?) {
        set("webPassword", WebAuth.hash(plain))
        save()
    }

    @Synchronized
    fun save() {
        val parent = fileState.parentFile
        parent?.mkdirs()
        val target = fileState.toPath()
        val temp = File(parent, fileState.name + ".tmp").toPath()
        try {
            FileOutputStream(temp.toFile()).use { out ->
                values.store(out, "Hole Shield desktop settings")
            }
        } catch (ignored: Exception) {
            return
        }
        try {
            Files.move(
                temp, target,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (e: Exception) {
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
            } catch (ignored: Exception) {
            }
        }
    }

    fun file(): File = fileState

}
