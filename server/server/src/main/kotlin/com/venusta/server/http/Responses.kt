package com.venusta.server.http

import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable data class ApiError(val code: String, val message: String)

/** The answer holds private data: no cache may keep it. */
internal fun ApplicationCall.noStore() {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
}

internal fun String?.asUuid(label: String): UUID = this?.let(::uuidOrNull) ?: throw IllegalArgumentException("$label must be a UUID")

internal fun uuidOrNull(value: String): UUID? = runCatching { UUID.fromString(value) }.getOrNull()
