package com.venusta.app.ui.home

import com.venusta.app.data.AccountLiquidity
import com.venusta.app.data.AccountNature
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.ledger.UpcomingPaymentKind
import com.venusta.app.ledger.accountBalances
import com.venusta.app.ledger.accountOutflowMinor
import com.venusta.app.ledger.amountOwedToUser
import com.venusta.app.ledger.cycleCashRequirement
import com.venusta.app.ledger.financeActivity
import com.venusta.app.ledger.investmentSummaries
import com.venusta.app.ledger.monthlyCycle
import com.venusta.app.ledger.overallBalance
import com.venusta.app.ledger.personalNetWorth
import com.venusta.app.ledger.upcomingPayments
import com.venusta.app.reports.ReportQuery
import com.venusta.app.reports.reportLines
import com.venusta.app.ui.CategorySpend
import java.time.LocalDate

/** Every number on Home for one ledger on one day. */
internal class HomeNumbers(state: FinanceState, today: LocalDate) {
    private val balances = accountBalances(state, today)
    val cycle = monthlyCycle(today, state.monthStartDay)
    val cycleLines = reportLines(state, ReportQuery(cycle.start, today))
    val allLines = reportLines(state, ReportQuery(LocalDate.of(1900, 1, 1), today))

    val available = overallBalance(state)
    val netWorth = personalNetWorth(state, today)
    val owedToYou = amountOwedToUser(state, today)
    val spentToday = allLines.filter { it.date == today }.sumOf { it.spendingImpactMinor }
    val spentThisCycle = cycleLines.sumOf { it.spendingImpactMinor }
    val accountOutThisCycle = accountOutflowMinor(state, cycle.start, today)
    val cashRequirement = cycleCashRequirement(state, today)
    val totalIncome = allLines.sumOf { it.incomeImpactMinor }

    /** Payments due soon, only from the sections that Home shows. */
    val upcoming = upcomingPayments(state, today).filter {
        when (it.kind) {
            UpcomingPaymentKind.LOAN -> state.homePanels.showLoans
            UpcomingPaymentKind.SCHEDULED -> state.homePanels.showSubscriptions
        }
    }
    val tomorrowOutgoing = upcoming.filter { !it.incoming && it.dueDate == today.plusDays(1) }.sumOf { it.amountMinor }
    val recent = financeActivity(state).take(3)
    val investments = investmentSummaries(state, today)

    /** An archived account still shows while it holds money or debt. */
    private fun balancesOf(accounts: List<FinancialAccount>) =
        accounts.filter { it.active || balances.getOrDefault(it.id, 0L) != 0L }.associate { it.id to (balances[it.id] ?: 0L) }

    val availableByAccount = balancesOf(state.financialAccounts.filter { it.nature == AccountNature.ASSET && it.liquidity == AccountLiquidity.LIQUID }.sortedBy { it.name.lowercase() })
    val owedByAccount = balancesOf(state.financialAccounts.filter { it.nature == AccountNature.LIABILITY })

    val categories = allLines.filter { it.spendingImpactMinor > 0 }.groupBy { it.category }
        .map { (category, lines) -> CategorySpend(category, lines.sumOf { it.spendingImpactMinor }) }.sortedByDescending { it.amount }
}
