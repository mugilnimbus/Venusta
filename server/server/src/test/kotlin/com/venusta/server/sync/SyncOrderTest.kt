package com.venusta.server.sync

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class SyncOrderTest {
    private fun operation(type: String, action: String = "UPSERT") = SyncOperation(
        UUID.randomUUID().toString(), type, UUID.randomUUID().toString(), action, "PERSONAL", "SELF", payload = null
    )

    @Test fun `a record comes after the records it refers to`() {
        val payment = operation("LOAN_PAYMENT"); val loan = operation("LOAN"); val account = operation("FINANCIAL_ACCOUNT")
        assertEquals(listOf(account, loan, payment), orderedSyncOperations(listOf(payment, loan, account)))
    }

    @Test fun `deletions come last and children first`() {
        val account = operation("FINANCIAL_ACCOUNT", "DELETE"); val expense = operation("TRANSACTION", "DELETE"); val added = operation("TRANSACTION")
        assertEquals(listOf(added, expense, account), orderedSyncOperations(listOf(account, expense, added)))
    }

    @Test fun `records of one kind keep the order of the phone`() {
        val batch = List(5) { operation("TRANSACTION") }
        assertEquals(batch, orderedSyncOperations(batch))
    }
}
