package com.venusta.server.monitoring

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable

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
