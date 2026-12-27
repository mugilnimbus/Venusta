package com.venusta.server.http

import io.ktor.server.application.ApplicationCall
import io.ktor.util.AttributeKey
import java.util.UUID

internal val RequestIdKey = AttributeKey<String>("requestId")

internal const val REQUEST_ID_HEADER = "X-Request-ID"

private val REQUEST_ID_PATTERN = Regex("[A-Za-z0-9-]{8,64}")

/** A caller's own request ID when it is a safe token, else a new one. It joins every log line of the request. */
internal fun requestIdFor(supplied: String?): String = supplied?.trim()?.takeIf { it.matches(REQUEST_ID_PATTERN) } ?: UUID.randomUUID().toString()

internal val ApplicationCall.requestId: String get() = attributes.getOrNull(RequestIdKey) ?: "none"

/** Text for one key=value log field: no spaces, quotes or line breaks, so a value cannot forge another field. */
internal fun logValue(value: String): String = value.replace(Regex("[\\s\"=]"), "_").take(200)
