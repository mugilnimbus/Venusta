package com.venusta.app

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CREDIT_CARD_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import com.venusta.app.domain.CanonicalId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.random.Random

class LedgerTotalsTest {

    // ---------------------------------------------------------------- full build

    @Test
    fun everyBalanceFromTheTotalsEqualsTheFullConversionOnEveryDay() {
        assertParity(mixedLedgerState())
    }

    @Test
    fun totalsReadBackFromTheirRowsGiveTheSameBalancesAsARebuild() {
        val state = mixedLedgerState()
        val rebuilt = LedgerTotals.rebuild(state)
        val restored = LedgerTotals.restore(state, rebuilt.months())
        assertTrue(restored.sameTotals(rebuilt))
        assertParity(state, restored)
    }

    @Test
    fun movementOfAMonthIsTheSumOfThatMonthsPostingsIncludingOpenings() {
        val state = mixedLedgerState()
        val conversion = ledgerConversion(state)
        val totals = LedgerTotals.rebuild(state)
        val bank = conversion.accountIdForAccount.getValue(DEFAULT_BANK_ACCOUNT_ID)
        for (month in 1..6) {
            val first = LocalDate.of(2026, month, 1)
            val expected = conversion.postedBalance(bank, first.plusMonths(1).toEpochDay() - 1) - conversion.postedBalance(bank, first.toEpochDay() - 1)
            assertEquals("bank movement in month $month", expected, totals.movement(bank, LedgerTotals.monthOf(first.toEpochDay())))
        }
    }

    @Test
    fun anEmptyLedgerHasNoTotalsAndZeroBalances() {
        val totals = LedgerTotals.rebuild(FinanceState(financialAccounts = emptyList()))
        assertTrue(totals.months().isEmpty())
        assertEquals(0L, totals.balance(CanonicalId("00000000-0000-4000-8000-000000000000")))
    }

    // ---------------------------------------------------------------- one edit, few writes

    @Test
    fun editingAnOldEntryWritesAtMostFourAccountMonthsAndMatchesAFullRecalculation() {
        val before = mixedLedgerState()
        val old = before.transactions.first { it.id == "t-food" }
        val edited = old.copy(amountMinor = 2_222, account = "Cash", category = "Transport", epochDay = fixtureDay(1, 20))
        val after = before.copy(transactions = listOf(edited) + before.transactions.filterNot { it.id == "t-food" })
        val update = LedgerTotals.rebuild(before).update(before, after)
        assertFalse("an entry edit must not rebuild every total", update.change.rebuilt)
        assertEquals("bank March, food March, cash January, transport January", 4, update.change.written.size + update.change.deleted.size)
        assertParity(after, update.totals)
    }

    @Test
    fun aNoteOnlyEditWritesNoTotal() {
        val before = mixedLedgerState()
        val after = before.copy(transactions = before.transactions.map { if (it.id == "t-food") it.copy(note = "lunch") else it })
        val update = LedgerTotals.rebuild(before).update(before, after)
        assertTrue(update.change.isEmpty)
        assertParity(after, update.totals)
    }

    @Test
    fun addingAnEntryWritesItsTwoAccountMonthsAndDeletingItRemovesThem() {
        val before = mixedLedgerState()
        val entry = Transaction("t-new", 999, TransactionType.EXPENSE, "Books", "Bank", fixtureDay(9, 9))
        val added = before.copy(transactions = listOf(entry) + before.transactions)
        val first = LedgerTotals.rebuild(before).update(before, added)
        assertEquals(2, first.change.written.size)
        assertParity(added, first.totals)

        val second = first.totals.update(added, before)
        assertEquals("both September months become empty", 2, second.change.deleted.size)
        assertTrue(second.totals.sameTotals(LedgerTotals.rebuild(before)))
    }

    @Test
    fun movingAnAccountsOnlyEntryToAnotherMonthEmptiesOneMonthAndFillsTheOther() {
        val before = FinanceState(transactions = listOf(Transaction("t-only", 500, TransactionType.EXPENSE, "Food", "Bank", fixtureDay(3, 3))))
        val after = before.copy(transactions = listOf(before.transactions.single().copy(epochDay = fixtureDay(7, 7))))
        val update = LedgerTotals.rebuild(before).update(before, after)
        assertFalse(update.change.rebuilt)
        assertEquals(2, update.change.deleted.size)
        assertEquals(2, update.change.written.size)
        assertTrue(update.totals.sameTotals(LedgerTotals.rebuild(after)))
        assertParity(after, update.totals)
    }

    @Test
    fun aStateChangeThatTouchesNoRecordWritesNothing() {
        val before = mixedLedgerState()
        val after = before.copy(monthStartDay = 15)
        val update = LedgerTotals.rebuild(before).update(before, after)
        assertTrue(update.change.isEmpty)
        assertFalse(update.change.rebuilt)
    }

    @Test
    fun anEditBeforeTheTrackingStartMovesTheOpeningSoTheBalanceFromTheStartStaysTheSame() {
        val before = mixedLedgerState()
        val after = before.copy(transactions = before.transactions.map { if (it.id == "t-before") it.copy(amountMinor = 9_700) else it })
        val oldTotals = LedgerTotals.rebuild(before)
        val update = oldTotals.update(before, after)
        val bank = ledgerConversion(after).accountIdForAccount.getValue(DEFAULT_BANK_ACCOUNT_ID)
        assertEquals("the bank balance from its tracking start does not change",
            oldTotals.balance(bank, fixtureDay(3, 31)), update.totals.balance(bank, fixtureDay(3, 31)))
        assertParity(after, update.totals)
    }

    @Test
    fun movingTheEarliestEntryMovesTheOpeningOfAnAccountWithoutATrackingStart() {
        val before = mixedLedgerState()
        val after = before.copy(transactions = before.transactions.map { if (it.id == "t-before") it.copy(epochDay = fixtureDay(1, 2)) else it })
        assertParity(after, LedgerTotals.rebuild(before).update(before, after).totals)
    }

    // ---------------------------------------------------------------- every record kind

    @Test
    fun editsToEveryRecordKindAreIncrementalAndMatchAFullRecalculation() {
        val base = mixedLedgerState()
        val group = base.groups.single()
        val edits: List<Pair<String, (FinanceState) -> FinanceState>> = listOf(
            "transfer" to { s -> s.copy(transfers = s.transfers.map { if (it.id == "tr-cash") it.copy(amountMinor = 2_500, toAccount = "Wallet X") else it }) },
            "group entry" to { s -> s.copy(groups = listOf(group.copy(expenses = group.expenses.map { if (it.id == "se-taxi") it.copy(amountMinor = 1_200, epochDay = fixtureDay(5, 2)) else it }))) },
            "settlement" to { s -> s.copy(groups = listOf(group.copy(settlements = group.settlements.map { if (it.id == "st-out") it.copy(amountMinor = 700) else it }))) },
            "loan payment" to { s -> s.copy(loanPayments = s.loanPayments.map { if (it.id == "lp-rec-1") it.copy(amountMinor = 11_000, interestMinor = 1_000) else it }) },
            "investment entry" to { s -> s.copy(investmentEntries = s.investmentEntries.map { if (it.id == "ie-in") it.copy(amountMinor = 25_000) else it }) }
        )
        edits.forEach { (name, edit) ->
            val after = edit(base)
            val update = LedgerTotals.rebuild(base).update(base, after)
            assertFalse("$name edit must be incremental", update.change.rebuilt)
            assertFalse("$name edit must write something", update.change.isEmpty)
            assertParity(after, update.totals, name)
        }
    }

    @Test
    fun aRepaymentBeforeTheReconciliationDayChangesTheReconciliationNotTheReconciledBalance() {
        val before = mixedLedgerState()
        val after = before.copy(loanPayments = before.loanPayments.map { if (it.id == "lp-rec-1") it.copy(amountMinor = 20_000, principalMinor = 20_000) else it })
        val update = LedgerTotals.rebuild(before).update(before, after)
        val loan = ledgerConversion(after).accountIdForLoan.getValue("l-rec")
        assertEquals("the loan is exactly the reconciled 850.00 owed on the reconciliation day", -85_000L, update.totals.balance(loan, fixtureDay(4, 1)))
        assertParity(after, update.totals)
    }

    // ---------------------------------------------------------------- structural changes rebuild

    @Test
    fun aStructuralChangeRebuildsEveryTotalAndStillMatches() {
        val base = mixedLedgerState()
        val changes: List<Pair<String, (FinanceState) -> FinanceState>> = listOf(
            "opening balance" to { s -> s.copy(financialAccounts = s.financialAccounts.map { if (it.id == DEFAULT_BANK_ACCOUNT_ID) it.copy(openingBalanceMinor = 1) else it }) },
            "new account" to { s -> s.copy(financialAccounts = s.financialAccounts + FinancialAccount("acc-wallet", "Wallet X", FinancialAccountType.DIGITAL_WALLET)) },
            "owner name" to { s -> s.copy(ownerName = "Ana") },
            "category rename" to { s -> s.copy(categories = s.categories.map { if (it.name == "Food") it.copy(name = "Groceries") else it }) },
            "loan removed" to { s -> s.copy(loans = s.loans.filterNot { it.id == "l-lent" }) },
            "group member" to { s -> s.copy(groups = s.groups.map { it.copy(members = it.members + "Cy") }) }
        )
        changes.forEach { (name, change) ->
            val after = change(base)
            val update = LedgerTotals.rebuild(base).update(base, after)
            assertTrue("$name must rebuild", update.change.rebuilt)
            assertParity(after, update.totals, name)
            val applied = LedgerTotals.restore(after, applyChange(LedgerTotals.rebuild(base).months(), update.change))
            assertTrue("$name: the written and deleted rows give the rebuilt totals", applied.sameTotals(update.totals))
        }
    }

    @Test
    fun aDuplicateRecordIdRebuildsAndKeepsTheFirstLikeTheConversion() {
        val before = mixedLedgerState()
        val copy = before.transactions.first { it.id == "t-food" }.copy(amountMinor = 77_777)
        val after = before.copy(transactions = before.transactions + copy)
        val update = LedgerTotals.rebuild(before).update(before, after)
        assertTrue(update.change.rebuilt)
        assertParity(after, update.totals)
    }

    @Test
    fun aRepeatedGroupIdRebuildsSoTheSecondGroupsEntriesNeverPost() {
        val base = mixedLedgerState()
        val group = base.groups.single()
        val twin = group.copy(expenses = listOf(SharedExpense("se-twin", "Twin", 3_000, "You", listOf("You", "Ana"), fixtureDay(4, 5), category = "Food", account = "Bank")), settlements = emptyList())
        val before = base.copy(groups = listOf(group, twin))
        val after = before.copy(groups = listOf(group, twin.copy(expenses = twin.expenses.map { it.copy(amountMinor = 4_000) })))
        val update = LedgerTotals.rebuild(before).update(before, after)
        assertTrue(update.change.rebuilt)
        assertParity(after, update.totals)
    }

    // ---------------------------------------------------------------- random sequence

    @Test
    fun fourHundredRandomEditsKeepTheTotalsEqualToAFullRebuildAfterEveryStep() {
        val random = Random(20261207)
        var state = mixedLedgerState()
        var totals = LedgerTotals.rebuild(state)
        var saved = totals.months()
        var incremental = 0
        repeat(400) { step ->
            val next = randomEdit(state, random, step)
            val update = totals.update(state, next)
            if (!update.change.rebuilt) incremental++
            saved = applyChange(saved, update.change)
            state = next
            totals = update.totals
            val rebuilt = LedgerTotals.rebuild(state)
            assertTrue("step $step: totals differ from a rebuild", totals.sameTotals(rebuilt))
            assertTrue("step $step: saved rows differ from the totals", LedgerTotals.restore(state, saved).sameTotals(totals))
            if (step % 20 == 0) assertParity(state, totals, "step $step")
        }
        assertTrue("most random edits must be incremental, was $incremental", incremental > 300)
        assertParity(state, totals)
    }

    // ---------------------------------------------------------------- 100,000 entries

    @Test
    fun editingOneEntryInALedgerOf100000IsFarFasterThanAFullRebuild() {
        val accounts = listOf("Bank", "Cash", DEFAULT_CREDIT_CARD_ACCOUNT_ID)
        val categories = listOf("Food", "Transport", "Shopping", "Bills", "Health")
        val start = LocalDate.of(2016, 1, 1).toEpochDay()
        val transactions = List(100_000) { i ->
            Transaction("t-$i", 100L + i % 5_000, if (i % 20 == 0) TransactionType.INCOME else TransactionType.EXPENSE,
                if (i % 20 == 0) "Salary" else categories[i % categories.size], accounts[i % accounts.size], start + i / 30)
        }.reversed()
        val before = FinanceState(transactions = transactions)
        val rebuildStarted = System.nanoTime()
        val totals = LedgerTotals.rebuild(before)
        val rebuildMs = (System.nanoTime() - rebuildStarted) / 1_000_000

        val old = before.transactions.last()
        val after = before.copy(transactions = listOf(old.copy(amountMinor = 123_456)) + before.transactions.dropLast(1))
        val timesMs = List(5) {
            val started = System.nanoTime()
            val update = totals.update(before, after)
            val ms = (System.nanoTime() - started) / 1_000_000.0
            assertFalse(update.change.rebuilt)
            assertEquals(2, update.change.written.size)
            ms
        }.sorted()
        val median = timesMs[2]
        println("PERF ledger_totals rebuild_ms=$rebuildMs update_median_ms=$median update_all_ms=$timesMs")
        assertTrue("one edit took $median ms, rebuild $rebuildMs ms", median < 200.0 && median * 5 < rebuildMs)
        assertTrue(totals.update(before, after).totals.sameTotals(LedgerTotals.rebuild(after)))
    }

    // ---------------------------------------------------------------- helpers

    /** Every account of the full conversion has the same balance from the totals on the first and last day of each month. */
    private fun assertParity(state: FinanceState, totals: LedgerTotals = LedgerTotals.rebuild(state), label: String = "") {
        val conversion = ledgerConversion(state)
        val days = buildList {
            add(Long.MAX_VALUE)
            conversion.transactions.forEach { add(it.moment.epochDay); add(it.moment.epochDay - 1) }
        }.distinct()
        conversion.accounts.forEach { account ->
            days.forEach { day ->
                assertEquals("$label ${account.name} through $day", conversion.postedBalance(account.id, day), totals.balance(account.id, day))
            }
        }
    }

    private fun applyChange(rows: List<MonthTotals>, change: TotalsChange): List<MonthTotals> {
        val byKey = rows.associateBy { it.key }.toMutableMap()
        change.deleted.forEach { byKey.remove(it) }
        change.written.forEach { byKey[it.key] = it }
        return byKey.values.toList()
    }

    private fun randomEdit(state: FinanceState, random: Random, step: Int): FinanceState {
        val accounts = listOf("Bank", "Cash", DEFAULT_CREDIT_CARD_ACCOUNT_ID, "Wallet X", "bank")
        val categories = listOf("Food", "Transport", "Shopping", "Gifts", "Refund")
        fun day() = LocalDate.of(2025, 11, 1).toEpochDay() + random.nextLong(0, 300)
        fun amount() = random.nextLong(0, 50_000)
        fun <T> List<T>.pick() = this[random.nextInt(size)]
        val id = "r$step"
        val group = state.groups.single()
        return when (random.nextInt(16)) {
            0, 1, 2 -> {
                val lineItems = if (random.nextInt(4) == 0) listOf(
                    TransactionLineItem("$id-a", "A", 300, categories.pick()), TransactionLineItem("$id-b", "B", 200, categories.pick())
                ) else emptyList()
                val tx = Transaction(id, if (lineItems.isEmpty()) amount() else 500, TransactionType.entries.pick(), categories.pick(), accounts.pick(), day(), lineItems = lineItems)
                state.copy(transactions = listOf(tx) + state.transactions)
            }
            3, 4 -> if (state.transactions.isEmpty()) state else {
                val old = state.transactions.pick()
                val edited = old.copy(amountMinor = amount(), epochDay = if (random.nextBoolean()) day() else old.epochDay,
                    account = if (random.nextBoolean()) accounts.pick() else old.account, lineItems = emptyList())
                state.copy(transactions = listOf(edited) + state.transactions.filterNot { it.id == old.id })
            }
            5 -> if (state.transactions.isEmpty()) state else state.copy(transactions = state.transactions - state.transactions.pick())
            6 -> state.copy(transfers = listOf(AccountTransfer(id, amount(), accounts.pick(), accounts.pick(), day())) + state.transfers)
            7 -> if (state.transfers.isEmpty()) state else state.copy(transfers = state.transfers - state.transfers.pick())
            8 -> {
                val payer = listOf("You", "Ana", "Ben").pick()
                val participants = listOf("You", "Ana", "Ben").filter { random.nextBoolean() || it == payer }
                val entry = SharedExpense(id, "E", amount(), payer, participants, day(), category = categories.pick(), account = accounts.pick(),
                    type = if (random.nextInt(5) == 0) TransactionType.INCOME else TransactionType.EXPENSE)
                state.copy(groups = listOf(group.copy(expenses = listOf(entry) + group.expenses)))
            }
            9 -> if (group.expenses.isEmpty()) state else {
                val old = group.expenses.pick()
                state.copy(groups = listOf(group.copy(expenses = listOf(old.copy(amountMinor = amount(), epochDay = day())) + (group.expenses - old))))
            }
            10 -> {
                val (from, to) = if (random.nextBoolean()) "You" to listOf("Ana", "Ben").pick() else listOf("Ana", "Ben").pick() to "You"
                val settlement = Settlement(id, from, to, amount(), day(), account = listOf(null, DEFAULT_CASH_ACCOUNT_ID).pick())
                state.copy(groups = listOf(group.copy(settlements = listOf(settlement) + group.settlements)))
            }
            11 -> if (group.settlements.isEmpty()) state else state.copy(groups = listOf(group.copy(settlements = group.settlements - group.settlements.pick())))
            12 -> {
                val principal = amount()
                val payment = LoanPayment(id, state.loans.map { it.id }.plus("l-gone").pick(), principal + 100, principal, 100, accounts.pick(), day(),
                    affectsCashBalance = random.nextInt(4) != 0)
                state.copy(loanPayments = listOf(payment) + state.loanPayments)
            }
            13 -> if (state.loanPayments.isEmpty()) state else state.copy(loanPayments = state.loanPayments - state.loanPayments.pick())
            14 -> {
                val type = listOf(InvestmentEntryType.CONTRIBUTION, InvestmentEntryType.DIVIDEND, InvestmentEntryType.INVESTMENT_FEE, InvestmentEntryType.INVESTMENT_SALE).pick()
                val entry = InvestmentEntry(id, listOf("inv-index", "inv-cafe", "inv-gone").pick(), type, amount(), "x",
                    personalAccountId = listOf(DEFAULT_BANK_ACCOUNT_ID, DEFAULT_CASH_ACCOUNT_ID, null).pick(), basisMinor = random.nextLong(0, 10_000), epochDay = day())
                state.copy(investmentEntries = listOf(entry) + state.investmentEntries)
            }
            else -> if (random.nextInt(4) == 0) {
                // A rare structural change: the bank's opening balance.
                state.copy(financialAccounts = state.financialAccounts.map { if (it.id == DEFAULT_BANK_ACCOUNT_ID) it.copy(openingBalanceMinor = amount()) else it })
            } else if (state.investmentEntries.isEmpty()) state else state.copy(investmentEntries = state.investmentEntries - state.investmentEntries.pick())
        }
    }
}
