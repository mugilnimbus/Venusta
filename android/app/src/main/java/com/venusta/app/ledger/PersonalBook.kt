package com.venusta.app.ledger

import com.venusta.app.data.AccountLiquidity
import com.venusta.app.data.AccountNature
import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanFee
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.data.UnpaidInterest
import java.time.LocalDate
import kotlin.math.abs

/**
 * The user's own book: one posting rule for each kind of record (docs/MONEY_MODEL.md sections 6 to 10).
 * Money that changes currency passes through the currency exchange accounts (M-03). Unpaid interest is added to a loan on the
 * due dates before [today].
 */
class PersonalBook(val state: FinanceState, private val today: LocalDate = LocalDate.now()) {
    val home = homeCurrency(state)
    private val ownAccounts = hashMapOf<String, LedgerAccount>()
    private val paymentsByLoan by lazy { state.loanPayments.asReversed().groupBy { it.loanId } }
    private val investmentIds by lazy { state.investments.mapTo(hashSetOf()) { it.id } }

    val journal: Journal by lazy {
        val records = state.transactions.asReversed().map(::transaction) + state.transfers.asReversed().mapNotNull(::transfer) +
            state.groups.flatMap { group -> group.expenses.asReversed().mapNotNull { groupEntry(group, it) } + group.settlements.asReversed().mapNotNull { settlement(group, it) } } +
            state.loans.flatMap(::loan) + state.investmentEntries.asReversed().mapNotNull(::investmentEntry)
        Journal(openings(Journal(records)) + records)
    }

    /** The user's account that a record names, by ID or by name. A name that no account has gets an account of its own. */
    fun own(reference: String): LedgerAccount = ownAccounts.getOrPut(reference) {
        val account = state.accountNamed(reference)
        LedgerAccount(
            AccountKey.Own(account?.id ?: reference),
            if (account?.nature == AccountNature.LIABILITY) AccountKind.LIABILITY else AccountKind.ASSET,
            accountCurrency(state, account),
            liquid = account == null || (account.nature == AccountNature.ASSET && account.liquidity == AccountLiquidity.LIQUID)
        )
    }

    /** The balance of an own account at the end of [day], in its currency. A card or other debt account shows what is owed. */
    fun balance(reference: String, day: LocalDate): Long =
        own(reference).let { if (it.kind == AccountKind.LIABILITY) -journal.balance(it, day) else journal.balance(it, day) }

    /** Every currency the user has money or entries in, with the home currency first. Figures never mix two of them (M-12). */
    val currencies: List<String> by lazy {
        val used = state.financialAccounts.filter { it.active }.map { accountCurrency(state, it) } + journal.accounts.map { it.currency }
        (listOf(home) + used.sorted()).distinct()
    }

    /** The entries between two currencies that still need the real amount of one account. */
    val incomplete: List<String> by lazy {
        state.transfers.filter { transferReceivedMinor(state, it) == null }.map { it.note.ifBlank { "Transfer" } } +
            journal.entries.filter { entry -> entry.postings.any { it.account.key is AccountKey.AwaitingAmount } }.map { it.description }
    }

    private fun transaction(item: Transaction): JournalEntry {
        val account = own(item.account)
        val income = item.type == TransactionType.INCOME
        val sign = if (income) 1L else -1L
        fun category(name: String, amount: Long, detail: String = "") =
            Posting(LedgerAccount(AccountKey.Category(name), if (income) AccountKind.INCOME else AccountKind.EXPENSE, account.currency), -sign * amount, detail)
        val split = item.lineItems.isNotEmpty() && item.lineItems.all { it.amountMinor > 0 } && item.lineItems.sumExact { it.amountMinor } == item.amountMinor
        return JournalEntry(
            RecordRef(RecordKind.TRANSACTION, item.id), item.epochDay, item.note.ifBlank { item.category },
            listOf(Posting(account, sign * item.amountMinor)) +
                if (split) item.lineItems.map { category(it.category, it.amountMinor, it.description) } else listOf(category(item.category, item.amountMinor)),
            item.minuteOfDay
        )
    }

    /** A transfer between currencies moves nothing until the user enters the amount received. */
    private fun transfer(item: AccountTransfer): JournalEntry? {
        val received = transferReceivedMinor(state, item) ?: return null
        val from = own(item.fromAccount)
        val to = own(item.toAccount)
        val exchange = if (from.currency == to.currency) emptyList()
        else listOf(exchange(from.currency, item.amountMinor), exchange(to.currency, -received))
        return JournalEntry(
            RecordRef(RecordKind.TRANSFER, item.id), item.epochDay, item.note.ifBlank { "Transfer" },
            listOf(Posting(from, -item.amountMinor)) + exchange + Posting(to, received)
        )
    }

    /** The user's side of a shared entry: the money the user paid or received, the user's own share, and what the others owe. */
    private fun groupEntry(group: FriendGroup, entry: SharedExpense): JournalEntry? {
        val shares = group.shares(entry)
        val payer = group.payer(entry)
        val direction = if (entry.type == TransactionType.EXPENSE) 1L else -1L
        val category = LedgerAccount(AccountKey.Category(entry.category), if (entry.type == TransactionType.EXPENSE) AccountKind.EXPENSE else AccountKind.INCOME, home)
        val ownShare = shares[state.ownerName] ?: 0L
        val postings = when {
            payer == state.ownerName -> cash(entry.account, -direction * entry.amountMinor, home, entry.accountAmountMinor) +
                Posting(category, direction * ownShare) +
                (shares - state.ownerName).map { (name, share) -> Posting(member(group, name), direction * share) }
            state.ownerName in shares -> listOf(Posting(category, direction * ownShare), Posting(member(group, payer), -direction * ownShare))
            else -> return null
        }
        return JournalEntry(RecordRef(RecordKind.GROUP_ENTRY, entry.id, group.id), entry.epochDay, entry.title.ifBlank { entry.category }, postings.filter { it.amountMinor != 0L })
    }

    private fun settlement(group: FriendGroup, item: Settlement): JournalEntry? {
        val from = group.currentName(item.from, item.fromUserId)
        val to = group.currentName(item.to, item.toUserId)
        val (moneyIn, other) = when (state.ownerName) {
            from -> -item.amountMinor to to
            to -> item.amountMinor to from
            else -> return null
        }
        return JournalEntry(
            RecordRef(RecordKind.SETTLEMENT, item.id, group.id), item.epochDay, "Settlement: ${item.from} paid ${item.to}",
            settlementCash(item, moneyIn) + Posting(member(group, other), -moneyIn)
        )
    }

    /** Group records are shared, so an account that another member recorded counts only when it is the user's own. */
    private fun settlementCash(item: Settlement, moneyIn: Long): List<Posting> {
        val account = item.account?.takeIf { id -> state.financialAccounts.any { it.id == id } }
            ?: return cash(DEFAULT_BANK_ACCOUNT_ID, moneyIn, home, null)
        return cash(account, moneyIn, home, item.accountAmountMinor)
    }

    /** A loan's start, its fees and payments, the lender's balance, and the unpaid interest that became part of it. */
    fun loan(loan: Loan): List<JournalEntry> {
        val history = listOf(loanStart(loan)) + loan.fees.map { loanFee(loan, it) } + paymentsByLoan[loan.id].orEmpty().map { loanPayment(loan, it) }
        val dueDays = if (loan.unpaidInterest == UnpaidInterest.ADDED) loanScheduleDates(loan).map { it.toEpochDay() }.filter { it < today.toEpochDay() } else emptyList()
        val (before, after) = dueDays.partition { due -> loan.reconciledEpochDay?.let { due <= it } == true }
        val told = withUnpaidInterest(loan, history, before).let { it + listOfNotNull(reconciliation(loan, it)) }
        return withUnpaidInterest(loan, told, after)
    }

    /** Adds the interest that is still unpaid on each of [dueDays] to the loan. */
    private fun withUnpaidInterest(loan: Loan, entries: List<JournalEntry>, dueDays: List<Long>): List<JournalEntry> {
        if (dueDays.isEmpty()) return entries
        val postings = LoanPostings(loan, entries)
        return entries + dueDays.mapNotNull { due -> postings.unpaidInterest(due).takeIf { it > 0L }?.let { interestAdded(loan, due, it) }?.also(postings::add) }
    }

    fun loanAccount(loan: Loan) = LedgerAccount(
        AccountKey.LoanWith(loan.id), if (loan.direction == LoanDirection.BORROWED) AccountKind.LIABILITY else AccountKind.ASSET, own(loan.account).currency
    )

    /** The principal is never income or spending. Money paid at the start of a financed purchase is spending. */
    private fun loanStart(loan: Loan): JournalEntry {
        val account = loanAccount(loan)
        val principal = if (loan.direction == LoanDirection.BORROWED) -loan.principalMinor else loan.principalMinor
        val moneyIn = loan.initialAccountChangeMinor
        val downPayment = if (loan.purpose != LoanPurpose.CASH && loan.downPaymentMinor > 0 && moneyIn < 0) -moneyIn else 0L
        return JournalEntry(
            RecordRef(RecordKind.LOAN, loan.id), loan.startEpochDay, loanName(loan),
            listOf(
                Posting(account, principal),
                Posting(own(loan.account), moneyIn),
                Posting(LedgerAccount(AccountKey.DownPayment(loan.id), AccountKind.EXPENSE, account.currency), downPayment),
                startingPosition(account.currency, -(principal + moneyIn + downPayment))
            ).filter { it.amountMinor != 0L }
        )
    }

    /** A payment from before the user tracked the account takes no money from it. */
    private fun loanPayment(loan: Loan, item: LoanPayment): JournalEntry {
        val account = loanAccount(loan)
        val sign = if ((loan.direction == LoanDirection.BORROWED) == (item.kind == LoanEntryKind.REPAYMENT)) 1L else -1L
        val money = if (item.affectsCashBalance) cash(item.account, -sign * item.amountMinor, account.currency, item.accountAmountMinor)
        else listOf(startingPosition(account.currency, -sign * item.amountMinor))
        return JournalEntry(
            RecordRef(RecordKind.LOAN_PAYMENT, item.id), item.epochDay, (if (item.kind == LoanEntryKind.ADVANCE) "" else "Payment: ") + loanName(loan),
            (money + Posting(account, sign * item.principalMinor) + Posting(loanInterest(loan), sign * (item.amountMinor - item.principalMinor))).filter { it.amountMinor != 0L }
        )
    }

    /** A fee costs the borrower. Without an account it makes the loan larger. */
    private fun loanFee(loan: Loan, item: LoanFee): JournalEntry {
        val account = loanAccount(loan)
        val cost = if (loan.direction == LoanDirection.BORROWED) item.amountMinor else -item.amountMinor
        val fees = LedgerAccount(AccountKey.LoanFees(loan.id), if (cost > 0) AccountKind.EXPENSE else AccountKind.INCOME, account.currency)
        val money = item.account?.let { cash(it, -cost, account.currency, null) } ?: listOf(Posting(account, -cost))
        return JournalEntry(RecordRef(RecordKind.LOAN_FEE, item.id), item.epochDay, "Fee: ${loanName(loan)}", money + Posting(fees, cost))
    }

    private fun interestAdded(loan: Loan, day: Long, amountMinor: Long): JournalEntry {
        val cost = if (loan.direction == LoanDirection.BORROWED) amountMinor else -amountMinor
        return JournalEntry(
            RecordRef(RecordKind.LOAN_INTEREST_ADDED, "${loan.id}:$day"), day, "Unpaid interest: ${loanName(loan)}",
            listOf(Posting(loanAccount(loan), -cost), Posting(loanInterest(loan), cost))
        )
    }

    private fun loanInterest(loan: Loan) = LedgerAccount(
        AccountKey.LoanInterest(loan.id), if (loan.direction == LoanDirection.BORROWED) AccountKind.EXPENSE else AccountKind.INCOME, loanAccount(loan).currency
    )

    /** Brings the loan to the balance the lender gave on that day; later payments count from there. */
    private fun reconciliation(loan: Loan, history: List<JournalEntry>): JournalEntry? {
        val stated = loan.reconciledBalanceMinor ?: return null
        val day = loan.reconciledEpochDay ?: return null
        val account = loanAccount(loan)
        val before = history.filter { it.record.kind == RecordKind.LOAN || it.epochDay <= day }.flatMap { it.postings }.filter { it.account == account }.sumExact { it.amountMinor }
        val change = (if (loan.direction == LoanDirection.BORROWED) -stated else stated) - before
        if (change == 0L) return null
        return JournalEntry(
            RecordRef(RecordKind.LOAN_RECONCILIATION, loan.id), maxOf(day, loan.startEpochDay), "Lender balance: ${loanName(loan)}",
            listOf(Posting(account, change), startingPosition(account.currency, -change))
        )
    }

    /** Only entries that move the user's own money. What happens inside a business is in its [BusinessBook]. */
    private fun investmentEntry(item: InvestmentEntry): JournalEntry? {
        if (item.investmentId !in investmentIds) return null
        fun result(key: AccountKey, kind: AccountKind, amount: Long) = Posting(LedgerAccount(key, kind, home), amount)
        val holding = holding(item.investmentId)
        val amount = item.amountMinor
        val (moneyIn, other) = when (item.type) {
            InvestmentEntryType.CONTRIBUTION -> -amount to listOf(Posting(holding, amount))
            InvestmentEntryType.INVESTMENT_FEE -> -amount to listOf(result(AccountKey.InvestmentFees(item.investmentId), AccountKind.EXPENSE, amount))
            InvestmentEntryType.DIVIDEND -> amount to listOf(result(AccountKey.Dividends(item.investmentId), AccountKind.INCOME, -amount))
            InvestmentEntryType.OWNER_SALARY -> amount to listOf(result(AccountKey.OwnerSalary(item.investmentId), AccountKind.INCOME, -amount))
            InvestmentEntryType.CAPITAL_RETURN, InvestmentEntryType.INVESTMENT_SALE -> amount to listOf(
                Posting(holding, -item.basisMinor), result(AccountKey.InvestmentGain(item.investmentId), AccountKind.INCOME, item.basisMinor - amount)
            )
            else -> return null
        }
        val money = item.personalAccountId?.let { cash(it, moneyIn, home, item.accountAmountMinor) } ?: listOf(startingPosition(home, moneyIn))
        return JournalEntry(
            RecordRef(RecordKind.INVESTMENT_ENTRY, item.id), item.epochDay,
            "${item.type.label}: ${state.investments.first { it.id == item.investmentId }.name}", (money + other).filter { it.amountMinor != 0L }
        )
    }

    /**
     * The opening balance is the account's balance on its tracking start (M-05, M-06). Records from before that day are
     * already part of it, so the opening entry holds the rest. An account without a start day has always had its opening.
     */
    private fun openings(records: Journal): List<JournalEntry> = state.financialAccounts.mapNotNull { item ->
        val account = own(item.id)
        val start = item.openingEpochDay
        val earlier = if (start == null) 0L else records.balance(account, LocalDate.ofEpochDay(start - 1))
        val opening = (if (item.nature == AccountNature.LIABILITY) -item.openingBalanceMinor else item.openingBalanceMinor) - earlier
        if (opening == 0L) null else JournalEntry(
            RecordRef(RecordKind.OPENING, item.id), start ?: LocalDate.MIN.toEpochDay(), "Opening balance: ${item.name}",
            listOf(Posting(account, opening), startingPosition(account.currency, -opening))
        )
    }

    /**
     * Money into (positive) or out of an own account, for an amount in [currency]. An account in another currency changes by
     * [entered], its real amount. While that is missing the amount waits, and the own account does not change.
     */
    private fun cash(reference: String, amount: Long, currency: String, entered: Long?): List<Posting> {
        val account = own(reference)
        if (account.currency == currency) return listOf(Posting(account, amount))
        val real = accountAmount(state, reference, currency, abs(amount), entered)
            ?: return listOf(Posting(LedgerAccount(AccountKey.AwaitingAmount((account.key as AccountKey.Own).accountId), AccountKind.ASSET, currency), amount))
        val change = if (amount < 0) -real else real
        return listOf(exchange(currency, amount), exchange(account.currency, -change), Posting(account, change))
    }

    fun holding(investmentId: String) = LedgerAccount(AccountKey.Holding(investmentId), AccountKind.ASSET, home)
    private fun member(group: FriendGroup, name: String) = LedgerAccount(AccountKey.Member(group.id, name), AccountKind.ASSET, home)
    private fun exchange(currency: String, amount: Long) = Posting(LedgerAccount(AccountKey.CurrencyExchange, AccountKind.EQUITY, currency), amount)
    private fun startingPosition(currency: String, amount: Long) = Posting(LedgerAccount(AccountKey.StartingPosition, AccountKind.EQUITY, currency), amount)

    private fun loanName(loan: Loan) = if (loan.direction == LoanDirection.BORROWED) "Loan from ${loan.counterparty}" else "Loan to ${loan.counterparty}"
}

/** The account a record names: by ID, then by name ignoring case. */
internal fun FinanceState.accountNamed(reference: String): FinancialAccount? =
    financialAccounts.firstOrNull { it.id == reference } ?: financialAccounts.firstOrNull { it.name.equals(reference, true) }
