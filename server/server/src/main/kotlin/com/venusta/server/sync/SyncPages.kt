package com.venusta.server.sync

import com.venusta.server.changes.SyncChange

internal const val MAX_PAGE_PAYLOAD_CHARS = 32L * 1024L * 1024L

/** Keeps at least one record so a page always advances, then stops before the payload total passes the cap. */
internal fun withinPageBytes(records: List<SyncChange>, maxChars: Long = MAX_PAGE_PAYLOAD_CHARS): List<SyncChange> {
    var total = 0L
    val kept = mutableListOf<SyncChange>()
    for (record in records) {
        val size = record.payload?.toString()?.length?.toLong() ?: 0L
        if (kept.isNotEmpty() && total + size > maxChars) break
        kept += record
        total += size
    }
    return kept
}

/** One page of [records], which holds one more than [limit] when there are more. */
internal fun pageOf(records: List<SyncChange>, limit: Int): Pair<List<SyncChange>, Boolean> {
    val counted = records.take(limit)
    val page = withinPageBytes(counted)
    return page to (records.size > limit || page.size < counted.size)
}
