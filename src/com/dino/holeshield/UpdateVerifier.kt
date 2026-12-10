package com.dino.holeshield

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException

/** Checksum and version checks for downloaded updates. No Android dependencies. */
object UpdateVerifier {

    @JvmStatic
    @Throws(IOException::class, NoSuchAlgorithmException::class)
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(64 * 1024)
            var n = input.read(buf)
            while (n > 0) {
                digest.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        val hex = StringBuilder(64)
        for (b in digest.digest()) {
            hex.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
            hex.append(Character.forDigit(b.toInt() and 0xF, 16))
        }
        return hex.toString()
    }

    /** True only when both values are present and equal, ignoring case. */
    @JvmStatic
    fun matches(expected: String?, actual: String?): Boolean =
        !expected.isNullOrEmpty() && actual != null &&
            expected.trim().equals(actual.trim(), ignoreCase = true)

    /** Compares dotted numeric versions such as 2.3.5 and 2.10.0. */
    @JvmStatic
    fun compareVersions(a: String?, b: String?): Int {
        val left = (a ?: "").split('.')
        val right = (b ?: "").split('.')
        val count = maxOf(left.size, right.size)
        for (i in 0 until count) {
            val x = if (i < left.size) numberAt(left[i]) else 0L
            val y = if (i < right.size) numberAt(right[i]) else 0L
            if (x != y) return if (x < y) -1 else 1
        }
        return 0
    }

    private fun numberAt(part: String): Long {
        var end = 0
        while (end < part.length && part[end].isDigit()) end++
        if (end == 0) return 0
        return try {
            part.substring(0, end).toLong()
        } catch (e: NumberFormatException) {
            0
        }
    }
}
