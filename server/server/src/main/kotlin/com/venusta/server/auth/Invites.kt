package com.venusta.server.auth

import com.venusta.server.security.randomCode
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.serialization.Serializable

@Serializable data class InviteResponse(val code: String, val expiresAt: String)

/** A new invitation code of [length] characters that ends in [hours] hours. */
internal fun newInvite(length: Int, hours: Int) = InviteResponse(randomCode(length), Instant.now().plus(hours.toLong(), ChronoUnit.HOURS).toString())
