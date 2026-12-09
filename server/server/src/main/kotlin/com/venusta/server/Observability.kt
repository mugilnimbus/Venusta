package com.venusta.server

import io.ktor.server.application.ApplicationCall
import io.ktor.util.AttributeKey
import kotlinx.serialization.Serializable
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

// ---------------------------------------------------------------- request ID (Issue #17, BASE-05)

internal val RequestIdKey = AttributeKey<String>("requestId")
internal const val REQUEST_ID_HEADER = "X-Request-ID"
private val REQUEST_ID_PATTERN = Regex("[A-Za-z0-9-]{8,64}")

/** A caller's own request ID when it is a safe token, else a new one. It joins every log line of the request. */
internal fun requestIdFor(supplied: String?): String = supplied?.trim()?.takeIf { it.matches(REQUEST_ID_PATTERN) } ?: UUID.randomUUID().toString()

internal val ApplicationCall.requestId: String get() = attributes.getOrNull(RequestIdKey) ?: "none"

/** Text for one key=value log field: no spaces, quotes or line breaks, so a value cannot forge another field. */
internal fun logValue(value: String): String = value.replace(Regex("[\\s\"=]"), "_").take(200)

// ---------------------------------------------------------------- metrics (Issue #18, BASE-10)

/** The journeys the owner watches, by route. Null for every other route. */
internal fun journeyOf(method: String, path: String): String? = when {
    method == "POST" && path == "/v1/auth/login" -> "sign_in"
    method == "POST" && path == "/v1/sync/push" -> "sync_push"
    method == "GET" && (path == "/v1/sync/pull" || path == "/v1/sync/bootstrap") -> "sync_pull"
    method == "POST" && (path == "/v1/responses" || path.startsWith("/v1/inference/")) -> "ai_relay"
    else -> null
}

@Serializable
data class JourneyMetrics(val journey: String, val requests: Long, val errors: Long, val p50Millis: Long, val p95Millis: Long, val maxMillis: Long)

/** Request count, server errors and latency per journey, since the API started. In memory only. */
internal class Metrics {
    private class Journey {
        val requests = AtomicLong()
        val errors = AtomicLong()
        val max = AtomicLong()
        val buckets = AtomicLongArray(BOUNDS.size + 1)
    }

    private val journeys = ConcurrentHashMap<String, Journey>()

    /** A 5xx answer is an error; a refusal (4xx) is the client's mistake and not counted as one. */
    fun record(journey: String, status: Int, millis: Long) {
        val j = journeys.computeIfAbsent(journey) { Journey() }
        j.requests.incrementAndGet()
        if (status >= 500) j.errors.incrementAndGet()
        j.max.accumulateAndGet(millis) { a, b -> maxOf(a, b) }
        j.buckets.incrementAndGet(BOUNDS.indexOfFirst { millis <= it }.let { if (it < 0) BOUNDS.size else it })
    }

    fun snapshot(): List<JourneyMetrics> = JOURNEYS.map { name ->
        val j = journeys[name]
        if (j == null) JourneyMetrics(name, 0, 0, 0, 0, 0)
        else JourneyMetrics(name, j.requests.get(), j.errors.get(), percentile(j, 0.50), percentile(j, 0.95), j.max.get())
    }

    /** The upper bound of the bucket holding the quantile; the maximum for the last, open bucket. */
    private fun percentile(j: Journey, q: Double): Long {
        val total = (0 until j.buckets.length()).sumOf { j.buckets.get(it) }
        if (total == 0L) return 0
        val target = kotlin.math.ceil(total * q).toLong()
        var seen = 0L
        for (i in 0 until j.buckets.length()) {
            seen += j.buckets.get(i)
            if (seen >= target) return if (i < BOUNDS.size) BOUNDS[i] else j.max.get()
        }
        return j.max.get()
    }

    /** Prometheus text format, for `venusta.py status` and any scraper on the server computer. */
    fun prometheus(backup: BackupStatus): String = buildString {
        snapshot().forEach { m ->
            appendLine("""venusta_requests_total{journey="${m.journey}"} ${m.requests}""")
            appendLine("""venusta_errors_total{journey="${m.journey}"} ${m.errors}""")
            appendLine("""venusta_latency_p95_ms{journey="${m.journey}"} ${m.p95Millis}""")
        }
        appendLine("venusta_backup_ok ${if (backup.ok) 1 else 0}")
        appendLine("venusta_backup_age_seconds ${backup.ageSeconds ?: -1}")
    }

    companion object {
        val JOURNEYS = listOf("sign_in", "sync_push", "sync_pull", "ai_relay")
        private val BOUNDS = longArrayOf(10, 25, 50, 100, 250, 500, 1_000, 2_500, 5_000, 10_000, 30_000)
    }
}

// ---------------------------------------------------------------- backups

@Serializable
data class BackupStatus(val ok: Boolean, val ageSeconds: Long?, val message: String)

/**
 * The daily backup, from the marker the backup container writes after each verified backup. A backup older than
 * two intervals and an hour, or none at all, is an alert (the same rule as the container health check).
 */
internal fun backupStatus(directory: Path, intervalSeconds: Long, nowEpochSeconds: Long = System.currentTimeMillis() / 1000): BackupStatus {
    val marker = directory.resolve(".last-success-epoch")
    val last = runCatching { Files.readString(marker).trim().toLong() }.getOrNull()
        ?: return BackupStatus(false, null, "No verified backup has been made yet.")
    val age = (nowEpochSeconds - last).coerceAtLeast(0)
    val limit = intervalSeconds * 2 + 3_600
    return if (age <= limit) BackupStatus(true, age, "The last verified backup is ${age / 3_600} hours old.")
    else BackupStatus(false, age, "The last verified backup is ${age / 3_600} hours old. Check the finance-backup container.")
}
