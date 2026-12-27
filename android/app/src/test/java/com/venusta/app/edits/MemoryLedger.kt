package com.venusta.app.edits

import com.venusta.app.data.FinanceState
import com.venusta.app.data.PendingOperation

/** A ledger in memory that remembers what would be synced. With [locked] it refuses every change, as a locked month does. */
internal class MemoryLedger(override var state: FinanceState = FinanceState()) : LedgerWriter {
    val operations = mutableListOf<PendingOperation>()
    var locked = false

    override fun update(operations: List<PendingOperation>, transform: (FinanceState) -> FinanceState): Boolean {
        if (locked) return false
        this.operations += operations
        state = transform(state)
        return true
    }

    /** Each queued change as "UPSERT TRANSACTION" or "DELETE LOAN", in order. */
    val synced: List<String> get() = operations.map { "${it.action} ${it.entityType}" }
}
