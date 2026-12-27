package com.venusta.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

@Serializable
data class ProfilePayload(val ownerName: String, val currencyCode: String, val monthStartDay: Int = 1)
@Serializable
data class GroupMemberPayload(val userId: String, val username: String = "", val displayName: String)

/**
 * The server sends its copy in the order of the last change. A group that changed after its expenses comes later than
 * they do, so groups go first; everything else keeps the server's order.
 */
internal fun snapshotOrder(records: List<SyncChange>): List<SyncChange> =
    records.sortedWith(compareBy({ if (it.entityType == "GROUP" && it.action != "DELETE") 0 else 1 }, { it.serverSeq }))

private val json = Json { ignoreUnknownKeys = true }

/** The ledger after one change from the server. */
internal fun mergeRemote(state: FinanceState, change: SyncChange): FinanceState {
    val delete = change.action == "DELETE"
    return when (change.entityType) {
            "PROFILE" -> if (delete) state else json.decodeFromJsonElement(ProfilePayload.serializer(), change.payload!!).let {
                state.copy(ownerName = it.ownerName, currencyCode = it.currencyCode, monthStartDay = it.monthStartDay.coerceIn(1, 31))
            }
            "FINANCIAL_ACCOUNT" -> {
                if (delete) state.copy(financialAccounts = state.financialAccounts.map {
                    if (it.id == change.entityId) it.copy(active = false) else it
                }) else {
                    // The order counts: new entries start with the first account.
                    val incoming = json.decodeFromJsonElement(FinancialAccount.serializer(), change.payload!!)
                    val known = state.financialAccounts.any { it.id == change.entityId }
                    state.copy(financialAccounts = if (known) state.financialAccounts.map { if (it.id == change.entityId) incoming else it } else state.financialAccounts + incoming)
                }
            }
            "CATEGORY" -> state.copy(categories = mergeItem(state.categories, change.entityId, delete, change.payload) { json.decodeFromJsonElement(LedgerCategory.serializer(), it) })
            "TRANSACTION" -> state.copy(transactions = mergeItem(state.transactions, change.entityId, delete, change.payload) { json.decodeFromJsonElement(Transaction.serializer(), it) })
            "EXPENSE_SET" -> state.copy(expenseSets = mergeItem(state.expenseSets, change.entityId, delete, change.payload) { json.decodeFromJsonElement(ExpenseSet.serializer(), it) })
            "TRANSFER" -> state.copy(transfers = mergeItem(state.transfers, change.entityId, delete, change.payload) { json.decodeFromJsonElement(AccountTransfer.serializer(), it) })
            "LOAN" -> state.copy(loans = mergeItem(state.loans, change.entityId, delete, change.payload) { json.decodeFromJsonElement(Loan.serializer(), it) })
            "LOAN_PAYMENT" -> state.copy(loanPayments = mergeItem(state.loanPayments, change.entityId, delete, change.payload) { json.decodeFromJsonElement(LoanPayment.serializer(), it) })
            "SCHEDULED_PAYMENT" -> state.copy(scheduledPayments = mergeItem(state.scheduledPayments, change.entityId, delete, change.payload) { json.decodeFromJsonElement(ScheduledPayment.serializer(), it) })
            "INVESTMENT" -> state.copy(investments = mergeItem(state.investments, change.entityId, delete, change.payload) { json.decodeFromJsonElement(Investment.serializer(), it) })
            "INVESTMENT_ACCOUNT" -> state.copy(investmentAccounts = mergeItem(state.investmentAccounts, change.entityId, delete, change.payload) { json.decodeFromJsonElement(InvestmentAccount.serializer(), it) })
            "INVESTMENT_ENTRY" -> state.copy(investmentEntries = mergeItem(state.investmentEntries, change.entityId, delete, change.payload) { json.decodeFromJsonElement(InvestmentEntry.serializer(), it) })
            "INVESTMENT_VALUATION" -> state.copy(investmentValuations = mergeItem(state.investmentValuations, change.entityId, delete, change.payload) { json.decodeFromJsonElement(InvestmentValuation.serializer(), it) })
            // Rates for totals in one currency. Older versions still send them, and nothing uses them.
            "EXCHANGE_RATE" -> state
            "BALANCE_CHECK" -> state.copy(balanceChecks = mergeItem(state.balanceChecks, change.entityId, delete, change.payload) { json.decodeFromJsonElement(BalanceCheck.serializer(), it) })
            "MONTH_LOCK" -> state.copy(monthLocks = mergeItem(state.monthLocks, change.entityId, delete, change.payload) { json.decodeFromJsonElement(MonthLock.serializer(), it) })
            "BUDGET" -> {
                val incoming = if (delete) null else json.decodeFromJsonElement(Budget.serializer(), change.payload!!)
                state.copy(budgets = state.budgets.filterNot { FinanceRepository.stableId("budget:${it.category}") == change.entityId } + listOfNotNull(incoming))
            }
            "GROUP" -> {
                if (delete) state.copy(groups = state.groups.filterNot { it.id == change.entityId }) else {
                    val incoming = json.decodeFromJsonElement(FriendGroup.serializer(), change.payload!!)
                    val local = state.groups.firstOrNull { it.id == incoming.id }
                    val merged = incoming.copy(
                        members = (incoming.members + (local?.members ?: emptyList())).distinct(),
                        memberAccounts = (incoming.memberAccounts + (local?.memberAccounts ?: emptyList())).distinctBy { it.userId },
                        expenses = local?.expenses ?: incoming.expenses,
                        settlements = local?.settlements ?: incoming.settlements
                    )
                    state.copy(groups = state.groups.filterNot { it.id == incoming.id } + merged)
                }
            }
            "GROUP_EXPENSE" -> state.copy(groups = state.groups.map { group ->
                if (group.id != change.scopeId) group else group.copy(expenses = mergeItem(group.expenses, change.entityId, delete, change.payload) { json.decodeFromJsonElement(SharedExpense.serializer(), it) })
            })
            "SETTLEMENT" -> state.copy(groups = state.groups.map { group ->
                if (group.id != change.scopeId) group else group.copy(settlements = mergeItem(group.settlements, change.entityId, delete, change.payload) { json.decodeFromJsonElement(Settlement.serializer(), it) })
            })
            "GROUP_MEMBER" -> {
                val member = json.decodeFromJsonElement(GroupMemberPayload.serializer(), change.payload!!)
                if (delete) {
                    state.copy(groups = state.groups.map {
                        if (it.id == change.scopeId) it.copy(
                            members = it.members.filterNot { name -> name == member.displayName },
                            memberAccounts = it.memberAccounts.filterNot { account -> account.userId == member.userId }
                        ) else it
                    })
                } else {
                    val account = GroupMemberAccount(member.userId, member.username, member.displayName)
                    state.copy(groups = state.groups.map {
                        if (it.id == change.scopeId) it.copy(
                            members = (it.members + member.displayName).distinct(),
                            memberAccounts = (it.memberAccounts.filterNot { existing -> existing.userId == member.userId } + account).distinctBy { existing -> existing.userId }
                        ) else it
                    })
                }
            }
            else -> error("Unsupported synchronized entity type: ${change.entityType}")
        }
}

private inline fun <reified T : Any> mergeItem(items: List<T>, id: String, delete: Boolean, payload: JsonElement?, decode: (JsonElement) -> T): List<T> {
    val kept = items.filterNot { itemId(it) == id }
    return if (delete || payload == null) kept else listOf(decode(payload)) + kept
}

private fun itemId(item: Any): String = when (item) {
    is Transaction -> item.id
    is LedgerCategory -> item.id
    is ExpenseSet -> item.id
    is AccountTransfer -> item.id
    is Loan -> item.id
    is LoanPayment -> item.id
    is ScheduledPayment -> item.id
    is Investment -> item.id
    is InvestmentAccount -> item.id
    is InvestmentEntry -> item.id
    is InvestmentValuation -> item.id
    is SharedExpense -> item.id
    is Settlement -> item.id
    is BalanceCheck -> item.id
    is MonthLock -> item.id
    else -> error("no sync ID for ${item::class.simpleName}")
}
