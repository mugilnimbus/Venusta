package com.venusta.server.sync

import com.venusta.server.database.exists
import com.venusta.server.groups.isActiveMember
import com.venusta.server.http.asUuid
import com.venusta.server.http.uuidOrNull
import java.sql.Connection
import java.util.UUID
import kotlinx.serialization.json.JsonElement

/** Refuses a record that refers to something that does not exist. It runs in the transaction of the batch. */
internal fun Connection.validateReferences(type: RecordType, payload: JsonElement, scopeId: UUID) {
    fun requirePersonal(target: RecordType, id: String?, label: String) {
        if (id != null) require(recordExists(target, id, scopeId)) { "$label does not exist or is inactive" }
    }
    when (type) {
        RecordType.TRANSACTION -> payload.read<TransactionPayload>().also {
            requirePersonal(RecordType.FINANCIAL_ACCOUNT, it.account, "Transaction account")
            requirePersonal(RecordType.EXPENSE_SET, it.expenseSetId, "Expense set")
            requirePersonal(RecordType.SCHEDULED_PAYMENT, it.scheduledPaymentId, "Scheduled payment")
        }
        RecordType.TRANSFER -> payload.read<TransferPayload>().also {
            requirePersonal(RecordType.FINANCIAL_ACCOUNT, it.fromAccount, "Source account")
            requirePersonal(RecordType.FINANCIAL_ACCOUNT, it.toAccount, "Destination account")
        }
        RecordType.LOAN -> payload.read<LoanPayload>().also { requirePersonal(RecordType.FINANCIAL_ACCOUNT, it.account, "Loan account") }
        RecordType.LOAN_PAYMENT -> payload.read<LoanPaymentPayload>().also {
            requirePersonal(RecordType.LOAN, it.loanId, "Loan")
            requirePersonal(RecordType.FINANCIAL_ACCOUNT, it.account, "Loan payment account")
        }
        RecordType.SCHEDULED_PAYMENT -> payload.read<ScheduledPaymentPayload>().also { requirePersonal(RecordType.FINANCIAL_ACCOUNT, it.account, "Scheduled payment account") }
        RecordType.INVESTMENT_ACCOUNT -> payload.read<InvestmentAccountPayload>().also { requirePersonal(RecordType.INVESTMENT, it.investmentId, "Investment") }
        RecordType.INVESTMENT_ENTRY -> payload.read<InvestmentEntryPayload>().also {
            requirePersonal(RecordType.INVESTMENT, it.investmentId, "Investment")
            requirePersonal(RecordType.FINANCIAL_ACCOUNT, it.personalAccountId, "Personal account")
            requirePersonal(RecordType.INVESTMENT_ACCOUNT, it.investmentAccountId, "Investment account")
            requirePersonal(RecordType.INVESTMENT_ACCOUNT, it.toInvestmentAccountId, "Destination investment account")
        }
        RecordType.INVESTMENT_VALUATION -> payload.read<InvestmentValuationPayload>().also { requirePersonal(RecordType.INVESTMENT, it.investmentId, "Investment") }
        RecordType.GROUP_EXPENSE -> payload.read<GroupExpensePayload>().also {
            (listOfNotNull(it.paidByUserId) + it.participantUserIds).distinct().forEach { userId ->
                val id = userId.asUuid("group member user ID")
                require(isActiveMember(id, scopeId)) { "Shared entry references a user who is not an active group member" }
            }
        }
        RecordType.SETTLEMENT -> payload.read<SettlementPayload>().also {
            listOfNotNull(it.fromUserId, it.toUserId).distinct().forEach { userId ->
                val id = userId.asUuid("group member user ID")
                require(isActiveMember(id, scopeId)) { "Settlement references a user who is not an active group member" }
            }
        }
        else -> Unit
    }
}

private fun Connection.recordExists(type: RecordType, id: String, userId: UUID): Boolean {
    val entityId = uuidOrNull(id) ?: return false
    return exists(
        "SELECT 1 FROM sync_entities WHERE entity_type=? AND entity_id=? AND scope_type='PERSONAL' AND scope_id=? AND deleted_at IS NULL",
        type.name, entityId, userId
    )
}
