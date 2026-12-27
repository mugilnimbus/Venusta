package com.venusta.app.edits

import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import com.venusta.app.data.PendingOperation
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Where every edit is written. The app writes to the encrypted ledger and queues the sync; a test uses a ledger in memory. */
interface LedgerWriter {
    val state: FinanceState

    /** Writes one change with its sync operations. Returns false when the ledger refuses it, for example in a locked month. */
    fun update(operations: List<PendingOperation> = emptyList(), transform: (FinanceState) -> FinanceState): Boolean
}

@PublishedApi internal val editJson = Json { encodeDefaults = true }

internal inline fun <reified T> saved(type: String, id: String, item: T) = FinanceRepository.upsert(type, id, "PERSONAL", "SELF", editJson.encodeToString(item))
internal fun deleted(type: String, id: String) = FinanceRepository.delete(type, id, "PERSONAL", "SELF")
internal inline fun <reified T> savedInGroup(type: String, id: String, groupId: String, item: T) = FinanceRepository.upsert(type, id, "GROUP", groupId, editJson.encodeToString(item))
internal fun deletedInGroup(type: String, id: String, groupId: String) = FinanceRepository.delete(type, id, "GROUP", groupId)
