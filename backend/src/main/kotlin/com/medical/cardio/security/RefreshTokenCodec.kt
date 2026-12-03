package com.medical.cardio.security

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat

internal object RefreshTokenCodec {
    private val secureRandom = SecureRandom()

    fun generate(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun hash(rawToken: String): String {
        val tokenBytes = rawToken.toByteArray(Charsets.UTF_8)
        val hashBytes = MessageDigest.getInstance("SHA-256").digest(tokenBytes)
        return HexFormat.of().formatHex(hashBytes)
    }
}
