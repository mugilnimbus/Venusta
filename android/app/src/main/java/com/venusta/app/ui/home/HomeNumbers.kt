package com.venusta.app.ui.home

import com.venusta.app.data.AccountLiquidity
import com.venusta.app.data.AccountNature
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.ledger.Figures
import com.venusta.app.ledger.PersonalBook
import com.venusta.app.ledger.UpcomingPayment
import com.venusta.app.ledger.UpcomingPaymentKind
import com.venusta.app.ledger.budgetUse
import com.venusta.app.ledger.financeActivity
import com.venusta.app.ledger.money
import com.venusta.app.ledger.moneyInEach
import com.venusta.app.ledger.tomorrowOutgoing
import com.venusta.app.ledger.totalsByCategory
import com.venusta.app.ledger.upcomingPayments
import com.venusta.app.reports.ReportLine
import com.venusta.app.reports.ReportQuery
import com.venusta.app.reports.reportLines
import java.time.LocalDate

/** The numbers of one currency on Home. Money in another currency has numbers of its own (M-12). */
internal class CurrencyNumbers(book: PersonalBook, val currency: String, today: LocalDate, lines: List<ReportLine>, upcoming: List<UpcomingPayment>) {
    val figures = Figures(book, today, currency)
    val allLines = lines.filter { it.currencyCode == currency }
    val cycleLines = allLines.filter { it.date >= figures.cycle.start }

    val spentToday = allLines.filter { it.date == today }.sumOf { it.spendingImpactMinor }
    val spentThisCycle = cycleLines.sumOf { it.spendingImpactMinor }
    val totalIncome = allLines.sumOf { it.incomeImpactMinor }
    val tomorrowOutgoing = tomorrowOutgoing(upcoming, currency, today)
    val categories = allLines.totalsByCategory({ it.category }, { it.spendingImpactMinor })
}

/** Every number on Home for one ledger on one day. */
internal class HomeNumbers(state: FinanceState, private val today: LocalDate) {
    private val book = PersonalBook(state)

    /** Payments due soon, only from the sections that Home shows. */
    val upcoming = upcomingPayments(state, today).filter {
        when (it.kind) {
            UpcomingPaymentKind.LOAN -> state.homePanels.showLoans
            UpcomingPaymentKind.SCHEDULED -> state.homePanels.showSubscriptions
        }
    }
    val recent = financeActivity(book).take(3)

    /** One set of numbers for each currency, the home currency first. */
    val byCurrency: List<CurrencyNumbers> = reportLines(book, ReportQuery(LocalDate.of(1900, 1, 1), today))
        .let { lines -> book.currencies.map { CurrencyNumbers(book, it, today, lines, upcoming) } }
    val home = byCurrency.first()
    val cycle = home.figures.cycle
    val budgets = budgetUse(state.budgets, home.cycleLines.totalsByCategory({ it.category }, { it.spendingImpactMinor }))

    /** The entries between two currencies that still need the real amount of one account. */
    val incomplete = book.incomplete

    /** One figure in every currency that has it, such as "€55.00 and ₹500.00". The home currency always shows. */
    fun inEachCurrency(signed: Boolean = false, figure: (CurrencyNumbers) -> Long): String =
        moneyInEach(byCurrency.map { it.currency to figure(it) }) { minor, currency -> money(minor, currency, signed) }

    /** Each balance in the currency of its account. An archived account still shows while it holds money or debt. */
    private fun balancesOf(accounts: List<FinancialAccount>) =
        accounts.associate { it.id to book.balance(it.id, today) }.filter { (id, balance) -> balance != 0L || accounts.any { it.id == id && it.active } }

    val availableByAccount = balancesOf(state.financialAccounts.filter { it.nature == AccountNature.ASSET && it.liquidity == AccountLiquidity.LIQUID }.sortedBy { it.name.lowercase() })
    val owedByAccount = balancesOf(state.financialAccounts.filter { it.nature == AccountNature.LIABILITY })
}
