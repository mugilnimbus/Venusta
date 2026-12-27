package com.venusta.app.ledger

import com.venusta.app.data.AccountLiquidity
import com.venusta.app.data.AccountNature
import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CREDIT_CARD_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.GroupMemberAccount
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountBalancesTest {
    private val bank = DEFAULT_BANK_ACCOUNT_ID
    private val card = DEFAULT_CREDIT_CARD_ACCOUNT_ID
    private fun day(month: Int, day: Int) = LocalDate.of(2026, month, day).toEpochDay()
    private fun changes(state: FinanceState) = accountMovements(state).map { it.accountId to it.changeMinor }
    private val bankId = "11111111-1111-4111-8111-111111111111"
    private val cashId = "22222222-2222-4222-8222-222222222222"
    private val sentOn = LocalDate.of(2026, 3, 10)
    private val eurBank = FinancialAccount("acc-ie", "Irish bank", FinancialAccountType.BANK, openingBalanceMinor = 200_000, openingEpochDay = LocalDate.of(2026, 1, 1).toEpochDay())
    private val inrBank = FinancialAccount("acc-in", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR", openingEpochDay = LocalDate.of(2026, 1, 1).toEpochDay())
    private val transfer = AccountTransfer("tr-fx", 100_000, "acc-ie", "acc-in", sentOn.toEpochDay(), receivedMinor = 9_025_000)
    private fun twoCountries(vararg more: (FinanceState) -> FinanceState): FinanceState =
        more.fold(FinanceState(currencyCode = "EUR", financialAccounts = listOf(eurBank, inrBank), transfers = listOf(transfer))) { state, change -> change(state) }
    private val start = LocalDate.of(2026, 3, 1)
    private val statementAccount = FinancialAccount("acc-b", "Bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000, openingEpochDay = start.toEpochDay())
    private fun spend(id: String, day: LocalDate, minor: Long) = Transaction(id, minor, TransactionType.EXPENSE, "Food", "acc-b", day.toEpochDay())
    private val statementLedger = FinanceState(financialAccounts = listOf(statementAccount), transactions = listOf(spend("t1", start.plusDays(4), 15_000)))

    @Test fun `every months statement ends on the balance the app shows and starts where the last one ended`() {
        val state = mixedLedgerState()
        state.financialAccounts.forEach { account ->
            var before: Long? = null
            (1..12).map { YearMonth.of(2026, it) }.forEach { month ->
                val statement = accountStatement(state, account.id, month)!!
                before?.let { assertEquals("${account.name} $month", it, statement.openingMinor) }
                if (month.atEndOfMonth().toEpochDay() >= (account.openingEpochDay ?: firstRecordDay(state)!!))
                    assertEquals("${account.name} $month", accountBalances(state, month.atEndOfMonth())[account.id], statement.closingMinor)
                before = statement.closingMinor
            }
        }
    }

    @Test fun `a card owes more after a purchase and less after it is paid`() {
        val state = FinanceState(
            transactions = listOf(Transaction("t", 4_000, TransactionType.EXPENSE, "Food", card, day(3, 1))),
            transfers = listOf(AccountTransfer("tr", 3_000, bank, card, day(3, 5)))
        )
        assertEquals(listOf(card to 4_000L, bank to -3_000L, card to -3_000L), changes(state))
    }

    @Test fun `only the owners part of a group moves their accounts`() {
        val group = FriendGroup("g", "Trip", listOf("You", "Ana", "Ben"),
            expenses = listOf(
                SharedExpense("mine", "Dinner", 1_000, "You", listOf("You", "Ana"), day(4, 1), account = bank),
                SharedExpense("hers", "Taxi", 900, "Ana", listOf("You", "Ana"), day(4, 2), account = bank)
            ),
            settlements = listOf(
                Settlement("out", "You", "Ana", 500, day(4, 3)), Settlement("in", "Ana", "You", 200, day(4, 4)), Settlement("others", "Ana", "Ben", 100, day(4, 5))
            ))
        assertEquals(listOf(bank to -1_000L, bank to -500L, bank to 200L), changes(FinanceState(groups = listOf(group))))
    }

    @Test fun `the owner is known by user id when an entry still has an old name`() {
        val group = FriendGroup("g", "Trip", listOf("You", "Ana"), memberAccounts = listOf(GroupMemberAccount("u1", "you", "You"), GroupMemberAccount("u2", "ana", "Ana")),
            expenses = listOf(SharedExpense("e", "Dinner", 1_000, "Old name", listOf("You", "Ana"), day(4, 1), account = bank, paidByUserId = "u1")))
        assertEquals(listOf(bank to -1_000L), changes(FinanceState(groups = listOf(group))))
    }

    @Test fun `loans move cash when they start and when they are paid`() {
        val state = FinanceState(
            loans = listOf(Loan("b", "Sam", LoanDirection.BORROWED, 10_000, bank, day(5, 1)), Loan("l", "Kim", LoanDirection.LENT, 2_000, bank, day(5, 2))),
            loanPayments = listOf(
                LoanPayment("p1", "b", 1_100, 1_000, 100, bank, day(5, 3)), LoanPayment("p2", "l", 500, 500, 0, bank, day(5, 4)),
                LoanPayment("old", "b", 700, 700, 0, bank, day(5, 5), affectsCashBalance = false), LoanPayment("gone", "missing", 9, 9, 0, bank, day(5, 6))
            )
        )
        assertEquals(listOf(bank to 10_000L, bank to -2_000L, bank to -1_100L, bank to 500L), changes(state))
    }

    @Test fun `records before the tracking start do not change the balance`() {
        val state = FinanceState().let { base -> base.copy(
            financialAccounts = base.financialAccounts.map { if (it.id == bank) it.copy(openingBalanceMinor = 50_000, openingEpochDay = day(2, 1)) else it },
            transactions = listOf(Transaction("old", 700, TransactionType.EXPENSE, "Food", "bank", day(1, 15)), Transaction("new", 300, TransactionType.EXPENSE, "Food", "bank", day(2, 15)))
        ) }
        assertEquals(49_700L, accountBalances(state, LocalDate.of(2026, 2, 28))[bank])
        val february = accountStatement(state, bank, YearMonth.of(2026, 2))!!
        assertEquals(-700L, february.openingMinor)
        assertEquals(listOf(50_700L, -300L), february.lines.map { it.changeMinor })
    }

    @Test fun `multiple accounts keep independent balances`() {
        val state = FinanceState(
            financialAccounts = listOf(
                FinancialAccount(bankId, "AIB current", FinancialAccountType.BANK),
                FinancialAccount(cashId, "Wallet cash", FinancialAccountType.CASH)
            ),
            transactions = listOf(
                Transaction("income", 10_000, TransactionType.INCOME, "Salary", bankId, 1),
                Transaction("expense", 1_000, TransactionType.EXPENSE, "Food", cashId, 2)
            ),
            transfers = listOf(AccountTransfer("move", 3_000, bankId, cashId, 2))
        )

        assertEquals(7_000L, accountBalances(state)[bankId])
        assertEquals(2_000L, accountBalances(state)[cashId])
        assertEquals(9_000L, overallBalance(state))
    }

    @Test fun `opening balances and credit cards produce cash and net worth separately`() {
        val day = LocalDate.of(2026, 8, 24).toEpochDay()
        val cardId = "33333333-3333-4333-8333-333333333333"
        val state = FinanceState(
            financialAccounts = listOf(
                FinancialAccount(bankId, "Current", FinancialAccountType.BANK, openingBalanceMinor = 100_000, openingEpochDay = day),
                FinancialAccount(cardId, "Card", FinancialAccountType.CREDIT_CARD, openingBalanceMinor = 20_000, openingEpochDay = day, nature = AccountNature.LIABILITY, liquidity = AccountLiquidity.NON_LIQUID)
            ),
            transactions = listOf(
                Transaction("bank-spend", 10_000, TransactionType.EXPENSE, "Food", bankId, day),
                Transaction("card-spend", 5_000, TransactionType.EXPENSE, "Travel", cardId, day),
                Transaction("old", 50_000, TransactionType.INCOME, "Old history", bankId, day - 1)
            ),
            transfers = listOf(AccountTransfer("card-payment", 5_000, bankId, cardId, day))
        )

        assertEquals(85_000L, accountBalances(state, LocalDate.ofEpochDay(day))[bankId])
        assertEquals(20_000L, accountBalances(state, LocalDate.ofEpochDay(day))[cardId])
        assertEquals(85_000L, overallBalance(state))
        assertEquals(65_000L, personalNetWorth(state, LocalDate.ofEpochDay(day)))
        assertEquals(65_000L, netPosition(state, LocalDate.ofEpochDay(day)))
    }

    @Test fun `financed purchase adds debt but never principal cash`() {
        val start = LocalDate.of(2026, 8, 1)
        val loan = Loan(
            id = "loan", counterparty = "Car lender", direction = LoanDirection.BORROWED,
            principalMinor = 1_000_000, account = bankId, startEpochDay = start.toEpochDay(),
            cashTreatment = LoanCashTreatment.FULL_HISTORY, initialCashImpactMinor = 0,
            purpose = LoanPurpose.VEHICLE, downPaymentMinor = 200_000,
            initialAccountChangeMinor = -200_000
        )
        val state = FinanceState(
            financialAccounts = listOf(FinancialAccount(bankId, "AIB current", FinancialAccountType.BANK)),
            loans = listOf(loan)
        )

        assertEquals(-200_000L, accountBalances(state)[bankId])
        assertEquals(-200_000L, overallBalance(state))
        assertEquals(1_000_000L, totalLoanLiabilities(state, start))
        assertEquals(-1_200_000L, personalNetWorth(state, start))
    }

    @Test fun `sending 1000 eur and receiving 90250 inr keeps both balances exact`() {
        val state = twoCountries()
        val balances = accountBalances(state, sentOn)
        assertEquals(100_000L, balances["acc-ie"])
        assertEquals(9_025_000L, balances["acc-in"])
        assertEquals(BigDecimal("90.25"), transferRate(state, transfer))
    }

    @Test fun `a transfer between currencies without the amount received moves nothing`() {
        val state = twoCountries({ it.copy(transfers = listOf(transfer.copy(receivedMinor = null))) })
        assertEquals(200_000L, accountBalances(state, sentOn)["acc-ie"])
        assertEquals(0L, accountBalances(state, sentOn)["acc-in"] ?: 0L)
    }

    @Test fun `a transfer in one currency ignores any received amount`() {
        val cash = FinancialAccount("acc-cash", "Cash", FinancialAccountType.CASH)
        val state = FinanceState(financialAccounts = listOf(eurBank, cash), transfers = listOf(AccountTransfer("tr", 5_000, "acc-ie", "acc-cash", sentOn.toEpochDay(), receivedMinor = 1)))
        assertEquals(5_000L, accountBalances(state, sentOn)["acc-cash"])
    }

    @Test fun `a statement goes from the balance before through the entries to the balance after`() {
        val april = statementLedger.copy(transactions = statementLedger.transactions + spend("t-apr", start.plusMonths(1).plusDays(2), 5_000))
        val march = accountStatement(april, "acc-b", java.time.YearMonth.of(2026, 3))!!
        assertEquals(0L, march.openingMinor)
        assertEquals(listOf(100_000L, -15_000L), march.lines.map { it.changeMinor })
        assertEquals(85_000L, march.closingMinor)
        val next = accountStatement(april, "acc-b", java.time.YearMonth.of(2026, 4))!!
        assertEquals(march.closingMinor, next.openingMinor)
        assertEquals(80_000L, next.closingMinor)
        assertEquals(accountBalances(april, start.plusMonths(1).plusDays(29))["acc-b"], next.closingMinor)
        assertNull(accountStatement(april, "missing", java.time.YearMonth.of(2026, 4)))
    }

    /** A settlement posts to the account the owner chose. */
    @Test fun `settlement posts to the chosen owned account`() {
        val day = LocalDate.of(2026, 1, 1).toEpochDay()
        fun state(account: String?) = FinanceState(groups = listOf(FriendGroup(
            id = "g", name = "Trip", members = listOf("You", "Asha"),
            settlements = listOf(Settlement("s", "Asha", "You", 10_000, day, account = account))
        )))
        val toCash = accountBalances(state(DEFAULT_CASH_ACCOUNT_ID), LocalDate.ofEpochDay(day))
        assertEquals(10_000L, toCash[DEFAULT_CASH_ACCOUNT_ID])
        assertEquals(0L, toCash[DEFAULT_BANK_ACCOUNT_ID])
        // Old records and accounts that belong to another member fall back to Bank.
        assertEquals(10_000L, accountBalances(state(null), LocalDate.ofEpochDay(day))[DEFAULT_BANK_ACCOUNT_ID])
        assertEquals(10_000L, accountBalances(state("someone-elses-account"), LocalDate.ofEpochDay(day))[DEFAULT_BANK_ACCOUNT_ID])
    }
}
