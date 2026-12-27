package com.cetap.app.billing

import com.cetap.app.BuildConfig
import java.security.MessageDigest

/**
 * Verifies an admin unlock code against the build-time salted SHA-256 digest
 * so the plaintext admin code is never stored inside the APK.
 */
object AdminUnlockVerifier {

    fun isConfigured(expectedHashHex: String = BuildConfig.ADMIN_UNLOCK_HASH): Boolean {
        return expectedHashHex.isNotBlank()
    }

    fun verify(
        inputCode: String,
        expectedHashHex: String = BuildConfig.ADMIN_UNLOCK_HASH,
        salt: String = BuildConfig.ADMIN_UNLOCK_SALT
    ): Boolean {
        val trimmedCode = inputCode.trim()
        val normalizedExpected = expectedHashHex.trim().lowercase()
        if (trimmedCode.isEmpty() || normalizedExpected.isEmpty()) {
            return false
        }

        val computedHash = sha256Hex("$salt:$trimmedCode")
        return MessageDigest.isEqual(
            computedHash.toByteArray(Charsets.UTF_8),
            normalizedExpected.toByteArray(Charsets.UTF_8)
        )
    }

    internal fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }
}
