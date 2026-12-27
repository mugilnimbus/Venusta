package com.venusta.app.data

import java.time.LocalDate
import java.util.UUID

/**
 * Upgrades legacy name-based account references to stable IDs. Unknown legacy
 * names are preserved as user accounts instead of losing their ledger history.
 */
internal fun normalizeFinanceState(source: FinanceState): FinanceState {
    require(source.schemaVersion in 1..3) { "Unsupported finance schema version ${source.schemaVersion}" }
    val accounts = linkedMapOf<String, FinancialAccount>()
    source.financialAccounts.forEach { accounts[it.id] = it }
    if (accounts.isEmpty()) FinanceState.defaultFinancialAccounts.forEach { accounts[it.id] = it }

    val byName = accounts.values.associateBy { it.name.trim().lowercase() }.toMutableMap()
    fun inferType(name: String): FinancialAccountType = when {
        name.contains("cash", true) -> FinancialAccountType.CASH
        name.contains("saving", true) -> FinancialAccountType.SAVINGS
        name.contains("credit", true) || name.contains("card", true) -> FinancialAccountType.CREDIT_CARD
        name.contains("wallet", true) -> FinancialAccountType.DIGITAL_WALLET
        name.contains("bank", true) || name.contains("current", true) || name.contains("checking", true) -> FinancialAccountType.BANK
        else -> FinancialAccountType.OTHER
    }
    fun resolve(reference: String): String {
        val clean = reference.trim()
        if (clean.isBlank()) return DEFAULT_BANK_ACCOUNT_ID
        if (accounts.containsKey(clean)) return clean
        byName[clean.lowercase()]?.let { return it.id }
        val incomingId = runCatching { UUID.fromString(clean).toString() }.getOrNull()
        val id = incomingId ?: FinanceRepository.stableId("financial-account:$clean")
        val defaultName = FinanceState.defaultFinancialAccounts.firstOrNull { it.id == id }?.name
        val created = FinancialAccount(id, defaultName ?: if (incomingId != null) "Synced account" else clean.take(80), inferType(defaultName ?: clean))
        accounts[id] = created
        byName[clean.lowercase()] = created
        return id
    }
    fun resolveShared(reference: String): String {
        val clean = reference.trim()
        if (clean.isBlank()) return DEFAULT_BANK_ACCOUNT_ID
        if (accounts.containsKey(clean)) return clean
        return byName[clean.lowercase()]?.id ?: clean
    }
    fun completedOccurrences(payment: ScheduledPayment): List<Long> {
        if (payment.completedDueEpochDays.isNotEmpty() || payment.lastCompletedDueEpochDay == null) {
            return payment.completedDueEpochDays.distinct().sorted()
        }
        val start = LocalDate.ofEpochDay(payment.startEpochDay)
        val cutoff = payment.lastCompletedDueEpochDay
        return buildList {
            for (occurrence in 0 until 20_000) {
                val multiplier = payment.intervalCount.toLong() * occurrence
                val due = when (payment.intervalUnit) {
                    ScheduleIntervalUnit.DAYS -> start.plusDays(multiplier)
                    ScheduleIntervalUnit.WEEKS -> start.plusWeeks(multiplier)
                    ScheduleIntervalUnit.MONTHS -> start.plusMonths(multiplier)
                    ScheduleIntervalUnit.YEARS -> start.plusYears(multiplier)
                }.toEpochDay()
                if (due > cutoff) break
                add(due)
            }
        }
    }

    return source.copy(
        schemaVersion = 3,
        categories = (source.categories + FinanceState.defaultCategories).distinctBy { "${it.type}:${it.name.trim().lowercase()}" },
        transactions = source.transactions.map { transaction ->
            val cleanLines = transaction.lineItems.mapNotNull { line ->
                val description = line.description.trim().take(160)
                val category = line.category.trim().take(80)
                if (description.isBlank() || category.isBlank() || line.amountMinor <= 0) null
                else line.copy(description = description, category = category)
            }.take(200)
            transaction.copy(
                account = resolve(transaction.account),
                lineItems = cleanLines.takeIf { it.size == transaction.lineItems.size && it.sumOf { line -> line.amountMinor } == transaction.amountMinor }.orEmpty(),
                minuteOfDay = transaction.minuteOfDay?.takeIf { it in 0..1439 },
                paymentMethod = transaction.paymentMethod.trim().take(80)
            )
        },
        transfers = source.transfers.map { it.copy(fromAccount = resolve(it.fromAccount), toAccount = resolve(it.toAccount)) },
        // A friend's group entry may carry their owner-scoped account UUID.
        // Keep unknown shared references out of this user's private account catalogue.
        groups = source.groups.map { group -> group.copy(expenses = group.expenses.map { it.copy(account = resolveShared(it.account)) }) },
        loans = source.loans.map { it.copy(account = resolve(it.account)) },
        loanPayments = source.loanPayments.map { payment ->
            // The payment total is canonical. Earlier builds could persist a
            // one-cent component mismatch after independently rounding principal
            // and interest. Preserve a valid principal and derive the exact
            // interest remainder so every downstream calculation balances.
            balanceLoanPaymentComponents(payment).copy(account = resolve(payment.account))
        },
        scheduledPayments = source.scheduledPayments.map { payment ->
            val completed = completedOccurrences(payment)
            payment.copy(account = resolve(payment.account), completedDueEpochDays = completed, lastCompletedDueEpochDay = completed.maxOrNull())
        },
        investmentEntries = source.investmentEntries.map { entry ->
            entry.copy(personalAccountId = entry.personalAccountId?.let(::resolve))
        },
        financialAccounts = accounts.values.toList()
    )
}

internal fun balanceLoanPaymentComponents(payment: LoanPayment): LoanPayment {
    val principal = when {
        payment.principalMinor in 0..payment.amountMinor -> payment.principalMinor
        payment.interestMinor in 0..payment.amountMinor -> payment.amountMinor - payment.interestMinor
        else -> payment.amountMinor.coerceAtLeast(0L)
    }
    return payment.copy(
        principalMinor = principal,
        interestMinor = (payment.amountMinor - principal).coerceAtLeast(0L)
    )
}
