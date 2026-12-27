package com.venusta.server.sync

/**
 * Every kind of record that a phone can send. [rank] orders a batch: a record must exist before one that refers to it.
 * A [shared] record belongs to a group, any other to one user.
 */
internal enum class RecordType(val rank: Int, val shared: Boolean = false) {
    PROFILE(0), GROUP(0, shared = true),
    FINANCIAL_ACCOUNT(10), CATEGORY(10), INVESTMENT(10), EXCHANGE_RATE(10), MONTH_LOCK(10),
    EXPENSE_SET(20), SCHEDULED_PAYMENT(20), LOAN(20), BUDGET(20),
    TRANSFER(30), INVESTMENT_ACCOUNT(30), GROUP_EXPENSE(30, shared = true), SETTLEMENT(30, shared = true), BALANCE_CHECK(30),
    TRANSACTION(40), LOAN_PAYMENT(40), INVESTMENT_ENTRY(40), INVESTMENT_VALUATION(40);

    companion object {
        fun of(name: String): RecordType? = entries.firstOrNull { it.name == name.uppercase() }
    }
}

/** Parents before their children, and deletions last in the reverse order. */
internal fun orderedSyncOperations(operations: List<SyncOperation>): List<SyncOperation> = operations.sortedWith(
    compareBy({ it.isDelete }, { operation ->
        val rank = RecordType.of(operation.entityType)?.rank ?: RecordType.entries.maxOf { it.rank }
        if (operation.isDelete) -rank else rank
    })
)

private val SyncOperation.isDelete get() = action.equals("DELETE", ignoreCase = true)
