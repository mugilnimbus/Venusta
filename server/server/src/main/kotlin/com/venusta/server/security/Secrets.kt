package com.venusta.server.security

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.encodeToString

private val secureRandom = SecureRandom()

internal fun randomToken(): String = ByteArray(32).also(secureRandom::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

/** A code that a person can read out: no 0, O, 1 or I. */
internal fun randomCode(length: Int): String {
    val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    return buildString(length) { repeat(length) { append(alphabet[secureRandom.nextInt(alphabet.length)]) } }
}

internal fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)).joinToString("") { "%02x".format(it) }

internal fun constantTimeEquals(left: String, right: String): Boolean = MessageDigest.isEqual(left.toByteArray(), right.toByteArray())
