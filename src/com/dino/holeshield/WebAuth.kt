package com.dino.holeshield

import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Web dashboard credential checks. Kept free of Android imports so the desktop
 * checks can exercise it.
 *
 * A password is the switch: an empty password leaves the dashboard open, and
 * an optional username is only enforced when both a username and a password
 * are configured. New passwords are stored as a PBKDF2 hash; a legacy
 * plaintext value is still accepted so upgrades keep working.
 */
object WebAuth {

    private const val ITERATIONS = 120000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val PREFIX = "pbkdf2"
    private val RANDOM = SecureRandom()

    @JvmStatic
    fun passwordRequired(storedPassword: String?): Boolean =
        !storedPassword.isNullOrEmpty()

    @JvmStatic
    fun usernameRequired(username: String?): Boolean =
        !username.isNullOrEmpty()

    /** True when the stored value is a PBKDF2 record rather than plaintext. */
    @JvmStatic
    fun isHashed(storedPassword: String?): Boolean =
        storedPassword != null && storedPassword.startsWith("$PREFIX$")

    /** Creates a salted PBKDF2 record. Empty input means "no password". */
    @JvmStatic
    fun hash(password: String?): String {
        if (password.isNullOrEmpty()) return ""
        val salt = ByteArray(SALT_BYTES)
        RANDOM.nextBytes(salt)
        val derived = pbkdf2(password, salt, ITERATIONS, KEY_BITS)
        return PREFIX + "$" + ITERATIONS + "$" +
            Base64.getEncoder().encodeToString(salt) + "$" +
            Base64.getEncoder().encodeToString(derived)
    }

    /**
     * Verifies a supplied password against a stored hash or a legacy plaintext
     * value. An empty stored value means no login is configured.
     */
    @JvmStatic
    fun verify(storedPassword: String?, suppliedPassword: String?): Boolean {
        if (!passwordRequired(storedPassword)) return true
        if (suppliedPassword == null) return false
        if (!isHashed(storedPassword)) {
            return constantTimeEquals(storedPassword, suppliedPassword)
        }
        try {
            val parts = storedPassword!!.split('$')
            if (parts.size != 4) return false
            val iterations = parts[1].toInt()
            if (iterations < 1000 || iterations > 1000000) return false
            val salt = Base64.getDecoder().decode(parts[2])
            val expected = Base64.getDecoder().decode(parts[3])
            if (salt.size < 8 || expected.size < 16) return false
            val actual = pbkdf2(suppliedPassword, salt, iterations, expected.size * 8)
            return constantTimeEquals(expected, actual)
        } catch (e: Exception) {
            return false
        }
    }

    @JvmStatic
    fun valid(
        configuredUsername: String?,
        configuredPassword: String?,
        suppliedUsername: String?,
        suppliedPassword: String?,
    ): Boolean {
        if (!passwordRequired(configuredPassword)) return true
        if (!verify(configuredPassword, suppliedPassword)) return false
        if (!usernameRequired(configuredUsername)) return true
        return constantTimeEquals(configuredUsername, suppliedUsername)
    }

    /**
     * Validates the legacy `auth=...` query parameter. With a username
     * configured, the value is `username:password`; otherwise it is the
     * password alone.
     */
    @JvmStatic
    fun validAuthParam(
        configuredUsername: String?,
        configuredPassword: String?,
        auth: String?,
    ): Boolean {
        if (!passwordRequired(configuredPassword)) return true
        if (auth.isNullOrEmpty()) return false
        var username = ""
        var password = auth
        if (usernameRequired(configuredUsername)) {
            val colon = auth.indexOf(':')
            if (colon < 0) return false
            username = auth.substring(0, colon)
            password = auth.substring(colon + 1)
        }
        return valid(configuredUsername, configuredPassword, username, password)
    }

    /** Length-safe comparison for passwords and usernames. */
    @JvmStatic
    fun constantTimeEquals(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return constantTimeEquals(
            a.toByteArray(StandardCharsets.UTF_8),
            b.toByteArray(StandardCharsets.UTF_8),
        )
    }

    private fun constantTimeEquals(left: ByteArray?, right: ByteArray?): Boolean {
        if (left == null || right == null) return false
        var diff = left.size xor right.size
        val length = maxOf(left.size, right.size)
        for (i in 0 until length) {
            val l = if (i < left.size) left[i].toInt() else 0
            val r = if (i < right.size) right[i].toInt() else 0
            diff = diff or (l xor r)
        }
        return diff == 0
    }

    private fun pbkdf2(
        password: String,
        salt: ByteArray,
        iterations: Int,
        keyBits: Int,
    ): ByteArray {
        try {
            val spec = PBEKeySpec(password.toCharArray(), salt, iterations, keyBits)
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).encoded
        } catch (e: Exception) {
            // Every Android 8+ device ships this algorithm. Fall back to the
            // older SHA-1 variant only if a vendor image is missing it.
            try {
                val spec = PBEKeySpec(password.toCharArray(), salt, iterations, keyBits)
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
                    .generateSecret(spec).encoded
            } catch (ignored: Exception) {
                return ByteArray(0)
            }
        }
    }
}
