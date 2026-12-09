package com.venusta.app

import com.venusta.app.data.AccountNature
import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Investment
import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.domain.BusinessMoment
import com.venusta.app.domain.CanonicalId
import com.venusta.app.domain.CurrencyUnit
import com.venusta.app.domain.JournalDraft
import com.venusta.app.domain.JournalPostingDraft
import com.venusta.app.domain.JournalSourceType
import com.venusta.app.domain.LEDGER_MINOR_UNIT_DIGITS
import com.venusta.app.domain.LedgerAccount
import com.venusta.app.domain.LedgerAccountClass
import com.venusta.app.domain.LedgerAccountSubtype
import com.venusta.app.domain.LedgerBook
import com.venusta.app.domain.LedgerBookType
import com.venusta.app.domain.Money
import com.venusta.app.domain.ScopeRef
import com.venusta.app.domain.ScopeType
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId

/** One personal book built from the records of FinanceState. */
data class LedgerConversion(
    val book: LedgerBook,
    /** Every account any posting uses, plus one per FinancialAccount, loan, investment, group member and category. */
    val accounts: List<LedgerAccount>,
    /**
     * Balanced transactions ordered by day, then opening first and adjustment last, then minute and ID.
     * [JournalDraft.sourceId] names the source record: canonicalId("record", raw record ID), which keeps a
     * UUID record ID as is. One record can produce several transactions: a loan gives its start and,
     * when reconciled, an adjustment; a FinancialAccount gives its opening balance.
     */
    val transactions: List<JournalDraft>,
    val accountIdForAccount: Map<String, CanonicalId>,
    val accountIdForLoan: Map<String, CanonicalId>,
    val accountIdForInvestment: Map<String, CanonicalId>,
    val accountIdsForGroup: Map<String, Map<String, CanonicalId>>,
    val skipped: List<SkippedRecord>
)

/** One record whose postings depend only on itself and the structure (accounts, loans, investments, groups, categories). */
internal sealed interface LedgerRecord {
    val id: String
    data class Entry(val item: Transaction) : LedgerRecord { override val id get() = item.id }
    data class Transfer(val item: AccountTransfer) : LedgerRecord { override val id get() = item.id }
    data class GroupEntry(val groupId: String, val item: SharedExpense) : LedgerRecord { override val id get() = item.id }
    data class GroupSettlement(val groupId: String, val item: Settlement) : LedgerRecord { override val id get() = item.id }
    data class Payment(val item: LoanPayment) : LedgerRecord { override val id get() = item.id }
    data class InvestmentMove(val item: InvestmentEntry) : LedgerRecord { override val id get() = item.id }
}

/**
 * Converts single records against the structure of [state], without converting every record.
 * Gives the same postings as [ledgerConversion] for the same record, when no record ID is duplicated.
 * Null when the profile currency or [zoneId] is invalid: then nothing posts.
 */
internal class RecordPostings private constructor(private val builder: ConversionBuilder) {
    /** The record's transactions; empty when it is skipped or its group does not exist. */
    fun of(record: LedgerRecord): List<JournalDraft> {
        builder.post(record)
        return builder.drain()
    }

    /** Loan reconciliations and account openings, from the record postings that [postedThrough] sums. */
    fun derived(postedThrough: (CanonicalId, Long) -> Long): List<JournalDraft> {
        builder.postDerived(postedThrough)
        return builder.drain()
    }

    companion object {
        fun of(state: FinanceState, zoneId: String = "UTC"): RecordPostings? {
            val currency = runCatching { CurrencyUnit.ledger(state.currencyCode) }.getOrNull() ?: return null
            if (runCatching { ZoneId.of(zoneId) }.isFailure) return null
            return RecordPostings(ConversionBuilder(state, currency, zoneId, 0L).apply { registerStructure() })
        }
    }
}

data class SkippedRecord(val recordId: String, val reason: String)

data class BalanceDifference(val what: String, val expectedMinor: Long, val postedMinor: Long)

/**
 * Turns today's records into one personal double-entry book (docs/MONEY_MODEL.md sections 2-10).
 *
 * Every returned transaction balances per currency and passes [JournalDraft.validate]. Records
 * dated before an account's tracking start are still posted; the account's opening transaction
 * absorbs their effect, so balances from the tracking start match today's rules
 * (MONEY_MODEL.md section 8, "Adding older history later"). A record that cannot be converted,
 * and every duplicate record ID after the first, goes to [LedgerConversion.skipped] with the
 * reason. An invalid profile currency or [zoneId] gives an empty conversion with one skipped record,
 * "currency" or "zoneId". A reason that starts with "internal: " is a defect in the conversion, not in
 * the data; a reason that starts with "posted with warning: " belongs to a record that was still posted.
 * Pure and deterministic: the same state always gives equal output, including every ID.
 */
fun ledgerConversion(state: FinanceState, zoneId: String = "UTC", recordedAtEpochMillis: Long = 0L): LedgerConversion {
    val currency = try {
        CurrencyUnit.ledger(state.currencyCode)
    } catch (e: IllegalArgumentException) {
        return emptyConversion(CurrencyUnit("XXX", LEDGER_MINOR_UNIT_DIGITS), "currency", e.message ?: "invalid currency ${state.currencyCode}")
    }
    try {
        ZoneId.of(zoneId)
        BusinessMoment(0L, null, recordedAtEpochMillis, zoneId)
    } catch (e: DateTimeException) {
        return emptyConversion(currency, "zoneId", e.message ?: "invalid zone ID $zoneId")
    } catch (e: IllegalArgumentException) {
        return emptyConversion(currency, "zoneId", e.message ?: "invalid zone ID $zoneId")
    }
    return ConversionBuilder(state, currency, zoneId, recordedAtEpochMillis).build()
}

/** A conversion that posts nothing, because an input every record needs is invalid. */
private fun emptyConversion(currency: CurrencyUnit, recordId: String, reason: String) = LedgerConversion(
    book = personalBook(currency),
    accounts = emptyList(),
    transactions = emptyList(),
    accountIdForAccount = emptyMap(),
    accountIdForLoan = emptyMap(),
    accountIdForInvestment = emptyMap(),
    accountIdsForGroup = emptyMap(),
    skipped = listOf(SkippedRecord(recordId, reason))
)

/**
 * Sum of an account's postings dated on or before [throughEpochDay], debit positive
 * ("money arriving is positive", MONEY_MODEL.md section 2). A liability balance of -300 means 300 owed.
 */
fun LedgerConversion.postedBalance(accountId: CanonicalId, throughEpochDay: Long = Long.MAX_VALUE): Long =
    transactions.sumPostings(accountId) { it.moment.epochDay <= throughEpochDay }

/**
 * Compares, on a date on or after every record date, the posted balances with today's rules:
 * accountBalances(state, asOf) for each FinancialAccount (liabilities compared as amount owed),
 * loanOutstandingPrincipal for each loan, groupBalances(group)[ownerName] for each group (sum of its counterparty accounts),
 * and the cost basis of each investment (contributed minus basis disposed, as in investmentSummary).
 * Returns an empty list when everything matches.
 *
 * Each account created for an unknown account reference is compared with accountBalances(state, asOf)[reference].
 * Any other asset or liability account that none of these rules covers is compared with 0, so no
 * balance-sheet account escapes the comparison.
 *
 * [asOf] limits only the account figures (FinancialAccounts and unknown references) and the investment
 * cost basis. Loans and groups use today's undated rules, so their posted balances include every date.
 * [asOf] should be on or after every openingEpochDay. This is not enforced, because callers compare as
 * of today while records may be dated in the future. Accrued interest, valuations and investment profit
 * are not postings (MONEY_MODEL.md M-11 and section 13) and are not compared. An overpaid loan
 * shows here, because today's figure stops at 0.
 */
fun compareWithCurrentBalances(state: FinanceState, conversion: LedgerConversion, asOf: LocalDate): List<BalanceDifference> {
    val through = asOf.toEpochDay()
    val covered = hashSetOf<CanonicalId>()
    fun posted(id: CanonicalId?, throughEpochDay: Long = through): Long =
        id?.let { covered += it; conversion.postedBalance(it, throughEpochDay) } ?: 0L
    val today = accountBalances(state, asOf)
    return buildList {
        fun compare(what: String, expected: Long, actual: Long) {
            if (expected != actual) add(BalanceDifference(what, expected, actual))
        }
        state.financialAccounts.distinctBy { it.id }.forEach { account ->
            val balance = posted(conversion.accountIdForAccount[account.id])
            val actual = if (account.nature == AccountNature.LIABILITY) Math.negateExact(balance) else balance
            compare("account ${account.name} (${account.id})", today[account.id] ?: 0L, actual)
        }
        val ledgerIds = conversion.accounts.mapTo(hashSetOf()) { it.id }
        accountReferences(state).distinct()
            .filter { reference -> resolveFinancialAccount(state, reference) == null }
            .forEach { reference ->
                val id = unknownAccountId(reference)
                if (id in ledgerIds) compare("unknown account reference $reference", today[reference] ?: 0L, posted(id))
            }
        state.loans.distinctBy { it.id }.forEach { loan ->
            val balance = posted(conversion.accountIdForLoan[loan.id], Long.MAX_VALUE)
            val actual = if (loan.direction == LoanDirection.BORROWED) Math.negateExact(balance) else balance
            compare("loan ${loan.counterparty} (${loan.id})", loanOutstandingPrincipal(loan, state), actual)
        }
        state.groups.distinctBy { it.id }.forEach { group ->
            val actual = conversion.accountIdsForGroup[group.id].orEmpty().values
                .fold(0L) { total, id -> Math.addExact(total, posted(id, Long.MAX_VALUE)) }
            compare("group ${group.name} (${group.id})", groupBalances(group)[state.ownerName] ?: 0L, actual)
        }
        state.investments.distinctBy { it.id }.forEach { investment ->
            compare(
                "investment ${investment.name} (${investment.id}) cost basis",
                investmentSummary(state, investment, asOf).costBasisMinor,
                posted(conversion.accountIdForInvestment[investment.id])
            )
        }
        conversion.accounts
            .filter { it.accountClass == LedgerAccountClass.ASSET || it.accountClass == LedgerAccountClass.LIABILITY }
            .filter { it.id !in covered }
            .forEach { account -> compare("account ${account.name} (${account.id}) has no rule to compare", 0L, posted(account.id)) }
    }
}

// ---------- shared private helpers ----------

private fun List<JournalDraft>.sumPostings(accountId: CanonicalId, include: (JournalDraft) -> Boolean): Long =
    asSequence()
        .filter(include)
        .flatMap { it.postings.asSequence() }
        .filter { it.accountId == accountId }
        .fold(0L) { total, posting -> Math.addExact(total, posting.amount.minor) }

/** Resolves like today's canonical() in accountBalances: by ID, then by name ignoring case. */
private fun resolveFinancialAccount(state: FinanceState, reference: String): FinancialAccount? =
    state.financialAccounts.firstOrNull { it.id == reference }
        ?: state.financialAccounts.firstOrNull { it.name.equals(reference, true) }

private fun unknownAccountId(reference: String): CanonicalId = canonicalId(NS_UNKNOWN_ACCOUNT, key(reference))

/** Every account reference today's accountBalances reads. */
private fun accountReferences(state: FinanceState): List<String> = buildList {
    state.transactions.forEach { add(it.account) }
    state.transfers.forEach { add(it.fromAccount); add(it.toAccount) }
    state.groups.forEach { group ->
        group.expenses.forEach { add(it.account) }
        group.settlements.forEach { add(settlementAccountId(state, it)) }
    }
    state.loans.forEach { add(it.account) }
    state.loanPayments.forEach { add(it.account) }
    state.investmentEntries.forEach { entry -> entry.personalAccountId?.let(::add) }
}

private fun personalBook(currency: CurrencyUnit) = LedgerBook(
    id = canonicalId(NS_BOOK, "personal"),
    type = LedgerBookType.PERSONAL,
    ownerScope = ScopeRef(ScopeType.PERSONAL, canonicalId(NS_SCOPE, "personal")),
    name = "Personal",
    baseCurrency = currency
)

private class Line(val accountId: CanonicalId, val minor: Long)

/** Thrown inside one record's conversion to skip it with a reason. */
private class SkipRecord(reason: String) : RuntimeException(reason)

private fun skip(reason: String): Nothing = throw SkipRecord(reason)

/** Collects lines; an account is resolved (and so created) only for a non-zero amount. */
private class LinesBuilder {
    val lines = mutableListOf<Line>()
    fun post(minor: Long, account: () -> CanonicalId) {
        if (minor != 0L) lines += Line(account(), minor)
    }
}

private fun lines(block: LinesBuilder.() -> Unit): List<Line> = LinesBuilder().apply(block).lines

/** Joins parts without ambiguity, so different records never produce the same raw ID. */
private fun key(vararg parts: String): String = parts.joinToString("|") { "${it.length}:$it" }

private const val DUPLICATE = "duplicate record ID"
private const val OTHER_CURRENCY_PLANNED = "an account in a currency other than the home currency here is not supported yet"

private const val NS_BOOK = "ledger-book"
private const val NS_SCOPE = "ledger-scope"
private const val NS_ACCOUNT = "ledger-account"
private const val NS_UNKNOWN_ACCOUNT = "ledger-account-unknown"
private const val NS_EXPENSE = "ledger-category-expense"
private const val NS_INCOME = "ledger-category-income"
private const val NS_FIXED = "ledger-fixed-account"
private const val NS_LOAN = "ledger-loan"
private const val NS_INVESTMENT = "ledger-investment-cost"
private const val NS_COUNTERPARTY = "ledger-counterparty"
private const val NS_COLLISION = "ledger-account-collision"
private const val NS_TRANSACTION = "ledger-transaction"
private const val NS_RECORD = "record"
private const val NS_POSTING = "ledger-posting"

/** Openings first and adjustments last on a day, so each reads the day's records in order. */
private fun JournalSourceType.rank(): Int = when (this) {
    JournalSourceType.OPENING_BALANCE -> 0
    JournalSourceType.ADJUSTMENT -> 2
    else -> 1
}

private class ConversionBuilder(
    private val state: FinanceState,
    private val currency: CurrencyUnit,
    private val zoneId: String,
    private val recordedAtEpochMillis: Long
) {
    private val book = personalBook(currency)
    private val accounts = linkedMapOf<CanonicalId, LedgerAccount>()
    private val accountPurpose = hashMapOf<CanonicalId, String>()
    private val transactions = mutableListOf<JournalDraft>()
    private val skipped = mutableListOf<SkippedRecord>()
    private val accountIdForAccount = linkedMapOf<String, CanonicalId>()
    private val accountIdForLoan = linkedMapOf<String, CanonicalId>()
    private val accountIdForInvestment = linkedMapOf<String, CanonicalId>()
    private val accountIdsForGroup = linkedMapOf<String, MutableMap<String, CanonicalId>>()

    private val financialAccounts = firstOfEach(state.financialAccounts) { it.id }
    private val loans = firstOfEach(state.loans) { it.id }
    private val loansById = loans.associateBy { it.id }
    private val investments = firstOfEach(state.investments) { it.id }
    private val investmentsById = investments.associateBy { it.id }
    private val groups = firstOfEach(state.groups) { it.id }

    /** Registers every account that depends only on structure: accounts, loans, investments, group members, categories. */
    fun registerStructure() {
        financialAccounts.forEach(::registerFinancialAccount)
        loans.forEach(::registerLoan)
        investments.forEach(::registerInvestment)
        groups.forEach(::registerGroupMembers)
        state.categories.sortedWith(compareBy({ it.type }, { it.name }, { it.id })).forEach { category(it.type, it.name) }
    }

    fun build(): LedgerConversion {
        registerStructure()
        firstOfEach(state.transactions) { it.id }.forEach { post(LedgerRecord.Entry(it)) }
        firstOfEach(state.transfers) { it.id }.forEach { post(LedgerRecord.Transfer(it)) }
        val seenEntries = hashSetOf<String>()
        val seenSettlements = hashSetOf<String>()
        groups.forEach { group ->
            firstOfEach(group.expenses, seenEntries) { it.id }.forEach { post(LedgerRecord.GroupEntry(group.id, it)) }
            firstOfEach(group.settlements, seenSettlements) { it.id }.forEach { post(LedgerRecord.GroupSettlement(group.id, it)) }
        }
        loans.forEach { loan ->
            record(loan.id, "loan-start", JournalSourceType.LOAN_ORIGINATION, loan.startEpochDay,
                loanName(loan)) { loanStartLines(loan) }
        }
        firstOfEach(state.loanPayments) { it.id }.forEach { post(LedgerRecord.Payment(it)) }
        firstOfEach(state.investmentEntries) { it.id }.forEach { post(LedgerRecord.InvestmentMove(it)) }
        val base = transactions.toList()
        postDerived { accountId, throughEpochDay -> base.sumPostings(accountId) { it.moment.epochDay <= throughEpochDay } }

        return LedgerConversion(
            book = book,
            accounts = accounts.values.toList(),
            transactions = transactions.sortedWith(
                compareBy<JournalDraft> { it.moment.epochDay }
                    .thenBy { it.sourceType.rank() }
                    .thenBy(nullsLast()) { it.moment.minuteOfDay }
                    .thenBy { it.id.value }
            ),
            accountIdForAccount = accountIdForAccount.toMap(),
            accountIdForLoan = accountIdForLoan.toMap(),
            accountIdForInvestment = accountIdForInvestment.toMap(),
            accountIdsForGroup = accountIdsForGroup.mapValues { it.value.toMap() },
            skipped = skipped.toList()
        )
    }

    /** Keeps the first record of each ID; every later one is reported as a duplicate. */
    private fun <T> firstOfEach(items: List<T>, seen: MutableSet<String> = hashSetOf(), id: (T) -> String): List<T> =
        items.filter { item ->
            seen.add(id(item)).also { first -> if (!first) skipped += SkippedRecord(id(item), DUPLICATE) }
        }

    /** Converts one record that is not structural. */
    fun post(item: LedgerRecord) {
        when (item) {
            is LedgerRecord.Entry -> item.item.let { tx ->
                record(tx.id, "transaction", JournalSourceType.TRANSACTION, tx.epochDay,
                    tx.note.ifBlank { tx.category }, tx.minuteOfDay) { transactionLines(tx) }
            }
            is LedgerRecord.Transfer -> item.item.let { transfer ->
                record(transfer.id, "transfer", JournalSourceType.TRANSFER, transfer.epochDay,
                    transfer.note.ifBlank { "Transfer" }) { transferLines(transfer) }
            }
            is LedgerRecord.GroupEntry -> {
                // Like build(): entries of a group that is not in the state never post.
                val group = groups.firstOrNull { it.id == item.groupId } ?: return
                record(item.item.id, "group-entry", JournalSourceType.GROUP_ENTRY, item.item.epochDay,
                    item.item.title.ifBlank { item.item.category }) { groupEntryLines(group, item.item) }
            }
            is LedgerRecord.GroupSettlement -> {
                val group = groups.firstOrNull { it.id == item.groupId } ?: return
                val settlement = item.item
                record(settlement.id, "group-settlement", JournalSourceType.GROUP_SETTLEMENT, settlement.epochDay,
                    "Settlement: ${settlement.from} paid ${settlement.to}") { settlementLines(group, settlement) }
            }
            is LedgerRecord.Payment -> item.item.let { payment ->
                record(payment.id, "loan-payment", JournalSourceType.LOAN_PAYMENT, payment.epochDay,
                    "Payment: ${loansById[payment.loanId]?.let(::loanName) ?: payment.loanId}") { loanPaymentLines(payment) }
            }
            is LedgerRecord.InvestmentMove -> {
                val entry = item.item
                val investment = investmentsById[entry.investmentId]
                val posted = record(entry.id, "investment-entry", JournalSourceType.INVESTMENT, entry.epochDay,
                    "${entry.type.label}: ${investment?.name ?: entry.investmentId}") { investmentLines(entry, investment) }
                if (posted && investment == null) {
                    skipped += SkippedRecord(entry.id, "posted with warning: investment ${entry.investmentId} does not exist; cash effect kept")
                }
            }
        }
    }

    /**
     * Posts the transactions that read other postings: loan reconciliations, then account openings.
     * [postedThrough] gives the sum of an account's record postings (not these) dated on or before a day.
     */
    fun postDerived(postedThrough: (CanonicalId, Long) -> Long) {
        loans.forEach { loan ->
            val reconciled = loan.reconciledBalanceMinor
            val reconciledOn = loan.reconciledEpochDay
            if (reconciled == null || reconciledOn == null) return@forEach
            record(loan.id, "loan-reconciliation", JournalSourceType.ADJUSTMENT, maxOf(reconciledOn, loan.startEpochDay),
                "Reconciled: ${loanName(loan)}", omitWhenZero = true) { loanReconciliationLines(loan, reconciled, reconciledOn, postedThrough) }
        }
        val firstRecordDay = firstRecordDay(state) ?: 0L
        financialAccounts.forEach { account ->
            record(account.id, "opening", JournalSourceType.OPENING_BALANCE, account.openingEpochDay ?: firstRecordDay,
                "Opening balance: ${account.name}", omitWhenZero = true) { openingLines(account, postedThrough) }
        }
    }

    /** Takes the transactions posted so far, leaving none. */
    fun drain(): List<JournalDraft> = transactions.toList().also { transactions.clear() }

    // ---------- the one place that builds and validates a JournalDraft ----------

    /** Returns true when a transaction was posted. */
    private fun record(
        recordId: String,
        kind: String,
        sourceType: JournalSourceType,
        epochDay: Long,
        description: String,
        minuteOfDay: Int? = null,
        omitWhenZero: Boolean = false,
        lines: () -> List<Line>
    ): Boolean {
        val reason = try {
            val merged = merge(lines())
            if (merged.isEmpty()) {
                if (omitWhenZero) return false
                skip("all postings are zero")
            }
            val id = canonicalId(NS_TRANSACTION, key(kind, recordId))
            val draft = JournalDraft(
                id = id,
                bookId = book.id,
                moment = BusinessMoment(epochDay, minuteOfDay?.takeIf { it in 0..1439 }, recordedAtEpochMillis, zoneId),
                description = description.trim().ifBlank { sourceType.name.lowercase() }.take(240),
                sourceType = sourceType,
                sourceId = canonicalId(NS_RECORD, recordId),
                postings = merged.map { line ->
                    JournalPostingDraft(
                        id = canonicalId(NS_POSTING, key(id.value, line.accountId.value)),
                        accountId = line.accountId,
                        amount = Money(line.minor, accounts.getValue(line.accountId).currency)
                    )
                }
            )
            draft.validate(accounts)
            transactions += draft
            return true
        } catch (e: SkipRecord) {
            e.message
        } catch (e: ArithmeticException) {
            "amount overflow: ${e.message}"
        } catch (e: IllegalArgumentException) {
            // Every data check is a SkipRecord or an overflow; a failed require here is a defect.
            "internal: ${e.message}"
        }
        skipped += SkippedRecord(recordId, reason?.takeIf { it.isNotBlank() } ?: "cannot be converted")
        return false
    }

    /** Adds lines of the same account (exactly) and drops zero results, keeping first-seen order. */
    private fun merge(lines: List<Line>): List<Line> {
        val totals = linkedMapOf<CanonicalId, Long>()
        lines.forEach { totals[it.accountId] = Math.addExact(totals[it.accountId] ?: 0L, it.minor) }
        return totals.filterValues { it != 0L }.map { (account, minor) -> Line(account, minor) }
    }

    // ---------- one function per record kind ----------

    private fun transactionLines(item: Transaction): List<Line> {
        val amount = item.amountMinor
        // The category posts in the account's currency (MONEY_MODEL section 4); totals convert it (M-12).
        val code = currencyOf(item.account)
        return if (item.type == TransactionType.INCOME) lines {
            post(amount) { accountFor(item.account) }
            post(Math.negateExact(amount)) { category(TransactionType.INCOME, item.category, code) }
        } else lines {
            post(Math.negateExact(amount)) { accountFor(item.account) }
            val itemsTotal = item.lineItems.fold(0L) { total, line -> Math.addExact(total, line.amountMinor) }
            if (item.lineItems.isNotEmpty() && itemsTotal == amount) {
                item.lineItems.groupBy { it.category }.toSortedMap().forEach { (name, items) ->
                    post(items.fold(0L) { total, line -> Math.addExact(total, line.amountMinor) }) {
                        category(TransactionType.EXPENSE, name, code)
                    }
                }
            } else {
                post(amount) { category(TransactionType.EXPENSE, item.category, code) }
            }
        }
    }

    /** Between currencies, each currency balances through its currency exchange account (M-03, MONEY_MODEL section 7). */
    private fun transferLines(transfer: AccountTransfer): List<Line> {
        val sent = currencyOf(transfer.fromAccount)
        val arrived = currencyOf(transfer.toAccount)
        val received = transferReceivedMinor(state, transfer) ?: skip("a transfer between currencies needs the amount received")
        return lines {
            post(Math.negateExact(transfer.amountMinor)) { accountFor(transfer.fromAccount) }
            if (sent != arrived) {
                post(transfer.amountMinor) { exchange(sent) }
                post(Math.negateExact(received)) { exchange(arrived) }
            }
            post(received) { accountFor(transfer.toAccount) }
        }
    }

    private fun groupEntryLines(group: FriendGroup, entry: SharedExpense): List<Line> {
        val owner = state.ownerName
        val direction = if (entry.type == TransactionType.EXPENSE) 1L else -1L
        val amount = entry.amountMinor
        val ownerPaid = entry.paidByUserId?.let { it == ownerUserId(group) } ?: (entry.paidBy == owner)
        if (ownerPaid && currencyOf(entry.account) != currency.code) skip(OTHER_CURRENCY_PLANNED)
        if (entry.participants.isEmpty()) {
            if (!ownerPaid) skip("the owner neither paid nor shares this entry")
            return lines {
                post(Math.multiplyExact(-direction, amount)) { accountFor(entry.account) }
                post(Math.multiplyExact(direction, amount)) { category(entry.type, entry.category) }
            }
        }
        if (ownerPaid != (group.currentName(entry.paidBy, entry.paidByUserId) == owner)) {
            skip("the payer is the owner by user ID but not by name, or the reverse")
        }
        val participantNames = group.participantNames(entry)
        val participantUserIds = entry.participantUserIds.takeIf { it.size == entry.participants.size }
        val ownerShare = sharedEntryShare(entry, owner, group)
        return when {
            ownerPaid -> lines {
                post(Math.multiplyExact(-direction, amount)) { accountFor(entry.account) }
                post(Math.multiplyExact(direction, ownerShare)) { category(entry.type, entry.category) }
                participantNames.indices
                    .filter { participantNames[it] != owner }
                    .distinctBy { participantNames[it] }
                    .sortedBy { participantNames[it] }
                    .forEach { index ->
                        post(Math.multiplyExact(direction, sharedEntryShare(entry, participantNames[index], group))) {
                            counterparty(group, participantUserIds?.get(index), entry.participants[index])
                        }
                    }
            }
            owner in participantNames -> lines {
                post(Math.multiplyExact(direction, ownerShare)) { category(entry.type, entry.category) }
                post(Math.multiplyExact(-direction, ownerShare)) { counterparty(group, entry.paidByUserId, entry.paidBy) }
            }
            else -> skip("the owner neither paid nor shares this entry")
        }
    }

    private fun settlementLines(group: FriendGroup, settlement: Settlement): List<Line> {
        val owner = state.ownerName
        val ownerUserId = ownerUserId(group)
        val ownerPays = settlement.fromUserId?.let { it == ownerUserId } ?: (settlement.from == owner)
        val ownerReceives = settlement.toUserId?.let { it == ownerUserId } ?: (settlement.to == owner)
        val from = group.currentName(settlement.from, settlement.fromUserId)
        val to = group.currentName(settlement.to, settlement.toUserId)
        val amount = settlement.amountMinor
        if (currencyOf(settlementAccountId(state, settlement)) != currency.code) skip(OTHER_CURRENCY_PLANNED)
        val settlementAccount = { accountFor(settlementAccountId(state, settlement)) }
        val mismatch = "settlement parties do not match the owner by user ID and by name"
        return when {
            ownerPays -> {
                if (from != owner || to == owner) skip(mismatch)
                lines {
                    post(Math.negateExact(amount), settlementAccount)
                    post(amount) { counterparty(group, settlement.toUserId, settlement.to) }
                }
            }
            ownerReceives -> {
                if (to != owner || from == owner) skip(mismatch)
                lines {
                    post(amount, settlementAccount)
                    post(Math.negateExact(amount)) { counterparty(group, settlement.fromUserId, settlement.from) }
                }
            }
            from == owner || to == owner -> skip(mismatch)
            else -> skip("settlement between two other members")
        }
    }

    private fun loanStartLines(loan: Loan): List<Line> {
        val borrowed = loan.direction == LoanDirection.BORROWED
        val loanChange = if (borrowed) Math.negateExact(loan.principalMinor) else loan.principalMinor
        val cashChange = loan.initialAccountChangeMinor
        val remainder = Math.negateExact(Math.addExact(loanChange, cashChange))
        val financed = borrowed && loan.purpose != LoanPurpose.CASH && loan.cashTreatment == LoanCashTreatment.FULL_HISTORY
        val code = currencyOf(loan.account)
        return lines {
            post(loanChange) { accountIdForLoan.getValue(loan.id) }
            post(cashChange) { accountFor(loan.account) }
            post(remainder) { if (financed) financedPurchase(loan.purpose, code) else openingBalances(code) }
        }
    }

    private fun loanPaymentLines(payment: LoanPayment): List<Line> {
        val loan = loansById[payment.loanId] ?: skip("loan ${payment.loanId} does not exist")
        val sign = if (loan.direction == LoanDirection.BORROWED) 1L else -1L
        val interest = Math.subtractExact(payment.amountMinor, payment.principalMinor)
        val code = currencyOf(loan.account)
        if (payment.affectsCashBalance && currencyOf(payment.account) != code) skip(OTHER_CURRENCY_PLANNED)
        val cash = { if (payment.affectsCashBalance) accountFor(payment.account) else openingBalances(code) }
        return lines {
            post(Math.multiplyExact(sign, payment.principalMinor)) { accountIdForLoan.getValue(loan.id) }
            post(Math.multiplyExact(sign, interest)) {
                if (sign > 0) fixed("interest-paid", "Interest paid", LedgerAccountClass.EXPENSE, LedgerAccountSubtype.CATEGORY_EXPENSE, code)
                else fixed("interest-received", "Interest received", LedgerAccountClass.INCOME, LedgerAccountSubtype.CATEGORY_INCOME, code)
            }
            post(Math.multiplyExact(-sign, payment.amountMinor), cash)
        }
    }

    /**
     * Moves the loan account to exactly the reconciled balance. Counts the origination and loan postings
     * dated on or before the reconciliation day, so later payments reduce the reconciled balance as today.
     */
    private fun loanReconciliationLines(
        loan: Loan, reconciled: Long, reconciledOn: Long, postedThrough: (CanonicalId, Long) -> Long
    ): List<Line> {
        val loanAccount = accountIdForLoan.getValue(loan.id)
        // The origination counts even when it is dated after the reconciliation day.
        val laterOrigination = if (loan.startEpochDay > reconciledOn) originationLoanLeg(loan, loanAccount) else 0L
        val before = Math.addExact(postedThrough(loanAccount, reconciledOn), laterOrigination)
        val target = if (loan.direction == LoanDirection.BORROWED) Math.negateExact(reconciled) else reconciled
        val change = Math.subtractExact(target, before)
        return lines {
            post(change) { loanAccount }
            post(Math.negateExact(change)) { openingBalances(currencyOf(loan.account)) }
        }
    }

    /** What the loan's origination posts to the loan account, or 0 when the origination is skipped. */
    private fun originationLoanLeg(loan: Loan, loanAccount: CanonicalId): Long = try {
        merge(loanStartLines(loan)).firstOrNull { it.accountId == loanAccount }?.minor ?: 0L
    } catch (_: SkipRecord) {
        0L
    } catch (_: ArithmeticException) {
        0L
    }

    /**
     * The personal leg follows investmentPersonalCashImpact. When the investment does not exist, every
     * other leg goes to "Opening balances", so today's personal account balance still holds.
     */
    private fun investmentLines(entry: InvestmentEntry, investment: Investment?): List<Line> {
        val other: (() -> CanonicalId) -> () -> CanonicalId =
            { account -> if (investment == null) ::openingBalances else account }
        val cost = other { accountIdForInvestment.getValue(entry.investmentId) }
        if (entry.personalAccountId?.let(::currencyOf)?.let { it != currency.code } == true) skip(OTHER_CURRENCY_PLANNED)
        val personal = { entry.personalAccountId?.let(::accountFor) ?: openingBalances() }
        val amount = entry.amountMinor
        val result = when (entry.type) {
            InvestmentEntryType.CONTRIBUTION -> lines {
                post(Math.negateExact(amount), personal)
                post(amount, cost)
            }
            InvestmentEntryType.INVESTMENT_FEE -> lines {
                post(Math.negateExact(amount), personal)
                post(amount, other { fixed("investment-fees", "Investment fees", LedgerAccountClass.EXPENSE, LedgerAccountSubtype.CATEGORY_EXPENSE) })
            }
            InvestmentEntryType.DIVIDEND -> lines {
                post(amount, personal)
                post(Math.negateExact(amount), other { fixed("dividends", "Dividends", LedgerAccountClass.INCOME, LedgerAccountSubtype.CATEGORY_INCOME) })
            }
            InvestmentEntryType.OWNER_SALARY -> lines {
                post(amount, personal)
                post(Math.negateExact(amount), other { fixed("owner-salary", "Owner salary", LedgerAccountClass.INCOME, LedgerAccountSubtype.CATEGORY_INCOME) })
            }
            InvestmentEntryType.CAPITAL_RETURN, InvestmentEntryType.INVESTMENT_SALE -> lines {
                post(amount, personal)
                post(Math.negateExact(entry.basisMinor), cost)
                post(
                    Math.negateExact(Math.subtractExact(amount, entry.basisMinor)),
                    other { fixed("investment-gains", "Investment gains and losses", LedgerAccountClass.INCOME, LedgerAccountSubtype.REALISED_GAIN) }
                )
            }
            InvestmentEntryType.OPERATING_INCOME, InvestmentEntryType.OPERATING_EXPENSE,
            InvestmentEntryType.ASSET_PURCHASE, InvestmentEntryType.ASSET_SALE,
            InvestmentEntryType.BUSINESS_LOAN_RECEIVED, InvestmentEntryType.BUSINESS_LOAN_PAYMENT,
            InvestmentEntryType.BUSINESS_TRANSFER -> skip("business book")
        }
        if (investment == null && entry.personalAccountId == null) {
            skip("investment ${entry.investmentId} does not exist and the entry moves no personal cash")
        }
        return result
    }

    /** Opening amount = today's opening balance minus what earlier records already posted to the account. */
    private fun openingLines(account: FinancialAccount, postedThrough: (CanonicalId, Long) -> Long): List<Line> {
        val id = accountIdForAccount.getValue(account.id)
        val opening = if (account.nature == AccountNature.LIABILITY) Math.negateExact(account.openingBalanceMinor) else account.openingBalanceMinor
        val earlier = account.openingEpochDay?.let { start -> postedThrough(id, Math.subtractExact(start, 1L)) } ?: 0L
        val amount = Math.subtractExact(opening, earlier)
        return lines {
            post(amount) { id }
            post(Math.negateExact(amount)) { openingBalances(accountCurrency(state, account)) }
        }
    }

    // ---------- accounts ----------

    /**
     * Creates the account once per purpose. If [preferredId] already belongs to another purpose
     * (for example a category UUID equal to an account UUID), the account gets a hashed ID instead,
     * so two accounts never share an ID.
     */
    private fun register(
        preferredId: CanonicalId,
        purpose: String,
        name: String,
        accountClass: LedgerAccountClass,
        subtype: LedgerAccountSubtype,
        fallbackName: String = "Account",
        currencyCode: String = currency.code
    ): CanonicalId {
        val owner = accountPurpose[preferredId]
        val id = if (owner == null || owner == purpose) preferredId else canonicalId(NS_COLLISION, purpose)
        require(accountPurpose[id].let { it == null || it == purpose }) { "ledger account ID collision" }
        accountPurpose[id] = purpose
        return accounts.getOrPut(id) {
            LedgerAccount(
                id = id,
                bookId = book.id,
                code = "${subtype.name}.${id.value.replace("-", "").uppercase()}",
                name = name.trim().ifBlank { fallbackName }.take(120),
                accountClass = accountClass,
                subtype = subtype,
                currency = unit(currencyCode)
            )
        }.id
    }

    private fun registerFinancialAccount(account: FinancialAccount) {
        val subtype = when (account.type) {
            FinancialAccountType.BANK -> LedgerAccountSubtype.BANK
            FinancialAccountType.CASH -> LedgerAccountSubtype.CASH
            FinancialAccountType.SAVINGS -> LedgerAccountSubtype.SAVINGS
            FinancialAccountType.CREDIT_CARD -> LedgerAccountSubtype.CREDIT_CARD
            FinancialAccountType.DIGITAL_WALLET -> LedgerAccountSubtype.DIGITAL_WALLET
            FinancialAccountType.OTHER -> LedgerAccountSubtype.OTHER
        }
        val accountClass = if (account.nature == AccountNature.LIABILITY) LedgerAccountClass.LIABILITY else LedgerAccountClass.ASSET
        // canonicalId keeps an ID that is already a UUID, so the ledger account shares the account's ID.
        accountIdForAccount[account.id] = register(
            canonicalId(NS_ACCOUNT, account.id), key("financial", account.id), account.name, accountClass, subtype,
            currencyCode = accountCurrency(state, account)
        )
    }

    private fun registerLoan(loan: Loan) {
        val borrowed = loan.direction == LoanDirection.BORROWED
        accountIdForLoan[loan.id] = register(
            canonicalId(NS_LOAN, key(loan.id)), key("loan", loan.id), loanName(loan),
            if (borrowed) LedgerAccountClass.LIABILITY else LedgerAccountClass.ASSET,
            if (borrowed) LedgerAccountSubtype.LOAN_PAYABLE else LedgerAccountSubtype.LOAN_RECEIVABLE,
            currencyCode = currencyOf(loan.account)
        )
    }

    private fun registerInvestment(investment: Investment) {
        accountIdForInvestment[investment.id] = register(
            canonicalId(NS_INVESTMENT, key(investment.id)), key("investment", investment.id),
            "${investment.name.trim()} (cost)", LedgerAccountClass.ASSET, LedgerAccountSubtype.INVESTMENT_COST_BASIS
        )
    }

    private fun registerGroupMembers(group: FriendGroup) {
        group.memberAccounts.filter { it.displayName != state.ownerName }
            .forEach { counterparty(group, it.userId, it.displayName) }
        group.members.filter { it != state.ownerName }.forEach { counterparty(group, null, it) }
    }

    private fun loanName(loan: Loan): String =
        if (loan.direction == LoanDirection.BORROWED) "Loan from ${loan.counterparty}" else "Loan to ${loan.counterparty}"

    private fun accountFor(reference: String): CanonicalId =
        resolveFinancialAccount(state, reference)?.let { accountIdForAccount.getValue(it.id) }
            ?: register(unknownAccountId(reference), key("unknown", reference), reference, LedgerAccountClass.ASSET, LedgerAccountSubtype.OTHER)

    /** Uses the LedgerCategory's ID when one of the same type has this name, so a renamed category keeps its account. */
    /**
     * One account per category and currency. The home-currency account keeps the LedgerCategory's ID when one of the
     * same type has this name, so a renamed category keeps its account; another currency gets "Name (CODE)".
     */
    private fun category(type: TransactionType, name: String, currencyCode: String = currency.code): CanonicalId {
        val known = state.categories.firstOrNull { it.type == type && it.name == name }
        val income = type == TransactionType.INCOME
        val namespace = if (income) NS_INCOME else NS_EXPENSE
        val homeId = known?.let { canonicalId(namespace, it.id) } ?: canonicalId(namespace, key(name))
        val home = currencyCode == currency.code
        return register(
            if (home) homeId else canonicalId(namespace, key(homeId.value, currencyCode)),
            if (home) key(namespace, name) else key(namespace, name, currencyCode),
            if (home) name else "${name.trim().ifBlank { "Other" }} ($currencyCode)",
            if (income) LedgerAccountClass.INCOME else LedgerAccountClass.EXPENSE,
            if (income) LedgerAccountSubtype.CATEGORY_INCOME else LedgerAccountSubtype.CATEGORY_EXPENSE,
            fallbackName = "Other",
            currencyCode = currencyCode
        )
    }

    /** One fixed account per currency; the home-currency one keeps its earlier ID. */
    private fun fixed(
        code: String, name: String, accountClass: LedgerAccountClass, subtype: LedgerAccountSubtype, currencyCode: String = currency.code
    ): CanonicalId =
        if (currencyCode == currency.code) register(canonicalId(NS_FIXED, key(code)), key("fixed", code), name, accountClass, subtype)
        else register(
            canonicalId(NS_FIXED, key(code, currencyCode)), key("fixed", code, currencyCode), "$name ($currencyCode)",
            accountClass, subtype, currencyCode = currencyCode
        )

    private fun openingBalances(currencyCode: String = currency.code): CanonicalId =
        fixed("opening-balances", "Opening balances", LedgerAccountClass.EQUITY, LedgerAccountSubtype.OPENING_EQUITY, currencyCode)

    private fun exchange(currencyCode: String): CanonicalId =
        fixed("currency-exchange", "Currency exchange", LedgerAccountClass.EQUITY, LedgerAccountSubtype.FX_CLEARING, currencyCode)

    private fun financedPurchase(purpose: LoanPurpose, currencyCode: String = currency.code): CanonicalId =
        fixed("financed-purchase-${purpose.name}", "Financed purchase: ${purpose.label}", LedgerAccountClass.EXPENSE, LedgerAccountSubtype.CATEGORY_EXPENSE, currencyCode)

    /** The currency of the account a record refers to; unknown references hold the home currency. */
    private fun currencyOf(reference: String): String =
        resolveFinancialAccount(state, reference)?.let { accountCurrency(state, it) } ?: currency.code

    private val units = hashMapOf<String, CurrencyUnit>()

    private fun unit(code: String): CurrencyUnit = units.getOrPut(code) { CurrencyUnit.ledger(code) }

    /**
     * The owner's position with one member. Keyed on the member's user ID when known, so a rename keeps
     * the ledger account ID; on the name only for members without a user ID. The map stays keyed by the
     * current display name.
     */
    private fun counterparty(group: FriendGroup, userId: String?, cachedName: String): CanonicalId {
        val knownUserId = userId ?: group.memberAccounts.firstOrNull { it.displayName == cachedName }?.userId
        val name = group.currentName(cachedName, knownUserId)
        val purpose = if (knownUserId != null) key("counterparty", group.id, "user", knownUserId) else key("counterparty", group.id, "name", name)
        val id = register(
            canonicalId(NS_COUNTERPARTY, purpose), purpose, "$name in ${group.name.trim()}",
            LedgerAccountClass.ASSET, LedgerAccountSubtype.ACCOUNTS_RECEIVABLE
        )
        val members = accountIdsForGroup.getOrPut(group.id) { linkedMapOf() }
        val existing = members[name]
        when {
            existing == null -> members[name] = id
            existing != id -> members.putIfAbsent("$name [${knownUserId ?: "no user ID"}]", id)
        }
        return id
    }

    private fun ownerUserId(group: FriendGroup): String? =
        group.memberAccounts.firstOrNull { it.displayName == state.ownerName }?.userId
}

/** The earliest day of any record that posts, or null when there is none. Used as the opening day of an account without one. */
internal fun firstRecordDay(state: FinanceState): Long? {
    var first = Long.MAX_VALUE
    fun see(day: Long) { if (day < first) first = day }
    state.transactions.forEach { see(it.epochDay) }
    state.transfers.forEach { see(it.epochDay) }
    state.groups.forEach { group ->
        group.expenses.forEach { see(it.epochDay) }
        group.settlements.forEach { see(it.epochDay) }
    }
    state.loans.forEach { see(it.startEpochDay) }
    state.loanPayments.forEach { see(it.epochDay) }
    state.investmentEntries.forEach { see(it.epochDay) }
    return first.takeIf { it != Long.MAX_VALUE }
}
