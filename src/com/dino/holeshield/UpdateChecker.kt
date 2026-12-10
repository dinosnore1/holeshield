package com.dino.holeshield

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Reads the public release manifest used by the in-app updater. Every
 * download is checked against the SHA-256 published here before it is
 * installed.
 */
object UpdateChecker {

    const val MANIFEST_URL: String =
        "https://dinosnore1.github.io/holeshield/latest.json"

    class Release(
        channel: String?,
        version: String?,
        versionCode: Int,
        url: String?,
        apk: String?,
        sha256: String?,
        size: Long,
        notes: String?,
    ) {
        @JvmField val channel: String = channel ?: "stable"
        @JvmField val version: String = version ?: ""
        @JvmField val versionCode: Int = versionCode
        @JvmField val url: String = url ?: ""
        @JvmField val apk: String = apk ?: ""
        @JvmField val sha256: String = sha256 ?: ""
        @JvmField val size: Long = size
        @JvmField val notes: String = notes ?: ""
    }

    @JvmStatic
    @Throws(Exception::class)
    fun check(context: Context, channel: String?): Release {
        val wanted = if (channel.isNullOrEmpty()) "stable" else channel
        val c = URL(MANIFEST_URL).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.instanceFollowRedirects = true
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "Hole-Shield/" + Device.versionName(context))
        try {
            val code = c.responseCode
            if (code != 200) throw Exception("Update server returned HTTP $code")
            val body: ByteArray
            c.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var n = input.read(buf)
                while (n > 0) {
                    out.write(buf, 0, n)
                    if (out.size() > 128 * 1024) throw Exception("Update manifest is too large")
                    n = input.read(buf)
                }
                body = out.toByteArray()
            }
            val root = JSONObject(String(body, StandardCharsets.UTF_8))
            var item = root.optJSONObject(wanted)
            if (item == null) item = root.optJSONObject("stable")
            if (item == null) throw Exception("No release information is available")
            return Release(
                wanted,
                item.optString("version", ""),
                item.optInt("versionCode", 0),
                item.optString("url", ""),
                item.optString("apk", ""),
                item.optString("sha256", ""),
                item.optLong("size", 0L),
                item.optString("notes", ""),
            )
        } finally {
            c.disconnect()
        }
    }

    @JvmStatic
    fun isNewer(release: Release?, installedVersionCode: Int): Boolean =
        release != null && release.versionCode > installedVersionCode
}
