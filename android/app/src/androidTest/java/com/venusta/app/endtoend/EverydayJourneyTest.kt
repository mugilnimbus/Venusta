package com.venusta.app.endtoend

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.ViewModelProvider
import com.venusta.app.FinanceViewModel
import com.venusta.app.MainActivity
import com.venusta.app.assistant.matches
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.ledger.GroupBook
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Uses the whole app the way a person does: every test opens the real screens, saves through the real forms and
 * checks the ledger. It writes to the installed app's ledger, so it runs only in Venusta Dev. Each test removes
 * what it made; an account it archives.
 */
class EverydayJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val repository by lazy { FinanceRepository.get(context) }
    private val ledger get() = repository.state.value
    /** The app's own edits, so that a deletion also reaches the server. */
    private val edits get() = ViewModelProvider(compose.activity)[FinanceViewModel::class.java].edits
    private val mark = "T" + System.currentTimeMillis() % 1_000_000

    @Before fun onlyInTheDevApp() {
        assumeTrue("Runs only in Venusta Dev", context.packageName.endsWith(".dev"))
        // A test that failed half way leaves its records; they would hide the next failure.
        val left = Regex("T\\d{1,6}")
        compose.runOnUiThread {
            ledger.loans.filter { it.counterparty.matches(left) }.forEach { edits.loans.deleteLoan(it.id) }
            ledger.groups.filter { it.name.matches(left) }.forEach { edits.groups.deleteGroup(it.id) }
            ledger.financialAccounts.filter { it.active && it.name.matches(left) }.forEach { edits.accounts.setFinancialAccountActive(it.id, false) }
        }
    }

    // ---------- what a person does ----------

    private fun named(name: String, part: Boolean = false) = hasText(name, substring = part) or hasContentDescription(name, substring = part)
    private fun shown(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** Lists build only the rows on screen, so a row further down is scrolled to first. */
    private fun reach(matcher: SemanticsMatcher, what: String) {
        compose.waitForIdle()
        if (shown(matcher)) return
        val lists = compose.onAllNodes(hasScrollToNodeAction())
        repeat(lists.fetchSemanticsNodes().size) { index ->
            runCatching { lists[index].performScrollToNode(matcher) }
            if (shown(matcher)) return
        }
        runCatching { compose.waitUntil(3_000) { shown(matcher) } }
        if (!shown(matcher)) throw AssertionError("Not on screen: $what. On screen: ${screen()}")
    }

    private fun screen() = compose.onAllNodes(hasClickAction() or hasSetTextAction() or hasText("", substring = true)).fetchSemanticsNodes()
        .flatMap { node -> node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.map { it.text } +
            node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.ContentDescription) { emptyList() } }
        .distinct().joinToString(" | ").take(1_500)

    private fun tap(name: String, part: Boolean = false, last: Boolean = true) {
        val matcher = named(name, part) and hasClickAction() and isEnabled()
        reach(matcher, name)
        val nodes = compose.onAllNodes(matcher)
        (if (last) nodes.onLast() else nodes.onFirst()).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
    }

    private fun see(text: String, part: Boolean = true) = reach(named(text, part), text)

    private fun type(label: String, value: String) {
        val matcher = hasSetTextAction() and named(label)
        reach(matcher, "box $label")
        compose.onAllNodes(matcher).onLast().performTextReplacement(value)
        compose.waitForIdle()
    }

    private fun amount(value: String) = type("Amount in ${ledger.currencyCode}", value)

    private fun open(page: String) {
        tap("Sections, now", part = true)
        tap(page, last = false)
    }

    private fun openSettings(page: String) {
        tap("Open settings")
        tap("Open $page")
    }

    // ---------- the functions ----------

    @Test fun aBudgetIsAddedChangedAndDeleted() {
        reach(named("Current-cycle budgets"), "budgets on Home")
        tap("Add")
        type("Category", mark); type("Monthly limit", "250"); tap("Save")
        assertEquals(25_000L, ledger.budgets.single { it.category == mark }.monthlyLimitMinor)
        tap("Edit $mark", part = true)
        type("Monthly limit", "300.50"); tap("Save")
        assertEquals(30_050L, ledger.budgets.single { it.category == mark }.monthlyLimitMinor)
        tap("Delete $mark", part = true); tap("Delete")
        assertTrue(ledger.budgets.none { it.category == mark })
    }

    /** Two payments to a friend and one back make one account, and none of it is spending. */
    @Test fun moneyWithAFriendGoesOnOneAccount() {
        fun give(cents: String, direction: LoanDirection) {
            tap("Add entry"); tap("Loan"); tap("Friend or family"); tap(direction.label)
            amount(cents); type(if (direction == LoanDirection.LENT) "To" else "From", mark); tap("Add €", part = true)
        }
        val spending = ledger.transactions.size
        give("50", LoanDirection.LENT); give("30", LoanDirection.LENT); give("60", LoanDirection.BORROWED)
        val friend = ledger.loans.single { it.counterparty == mark }
        assertEquals(2, ledger.loanPayments.count { it.loanId == friend.id })
        see("Owed to you €20.00")
        assertEquals(spending, ledger.transactions.size)
        tap(mark, part = true); see("You paid"); see("You got money")
        compose.runOnUiThread { edits.loans.deleteLoan(friend.id) }
        assertTrue(ledger.loans.none { it.id == friend.id } && ledger.loanPayments.none { it.loanId == friend.id })
    }

    /** The user enters only what the contract says; Venusta calculates the payment and the plan. */
    @Test fun aPersonalLoanShowsItsPaymentPlan() {
        tap("Add entry"); tap("Loan"); tap("Personal loan"); tap(LoanDirection.BORROWED.label)
        amount("10000"); type("From", mark); type("Interest rate", "6"); type("Months", "12")
        see("12 payments"); see("€327.96"); tap("Add €10,000.00")
        val loan = ledger.loans.single { it.counterparty == mark }
        tap(mark, part = true); tap("Payment plan"); see("€860.66")
        compose.runOnUiThread { edits.loans.deleteLoan(loan.id) }
    }

    @Test fun aSharedExpenseIsSplitSettledAndRemoved() {
        open("Groups"); tap("New group")
        type("Group name", mark); type("Friends (optional)", "Maya, Alex"); tap("Create")
        val group = { ledger.groups.single { it.name == mark } }
        assertEquals(3, group().members.size)
        tap(mark, part = true); see("Add entry"); tap("Add entry", last = false)
        amount("100"); type("What", "Dinner"); tap("Add €100.00", part = true)
        val entry = group().expenses.single()
        assertEquals("no cent is lost", 10_000L, entry.amountMinor)
        assertEquals(6_667L, GroupBook(group(), "EUR").balances(LocalDate.MAX)[ledger.ownerName]!!, 1L)
        assertEquals("debts add up to nothing", 0L, GroupBook(group(), "EUR").balances(LocalDate.MAX).values.sum())
        see("Maya owes you")
        repeat(2) { tap("Settle", last = false); tap("Record €", part = true) }
        see("Everyone is settled up")
        assertTrue(GroupBook(group(), "EUR").balances(LocalDate.MAX).values.all { it == 0L })
        tap("Back", last = false); tap("Delete group"); tap("Delete")
        assertTrue(ledger.groups.none { it.name == mark })
    }

    private fun assertEquals(expected: Long, actual: Long, within: Long) = assertTrue("$actual is not about $expected", kotlin.math.abs(expected - actual) <= within)

    @Test fun anAccountHasAnOpeningBalanceAStatementAChecksAndALockedMonth() {
        openSettings("Profile & accounts")
        tap("Add", last = false)
        type("Account name", mark)
        compose.onAllNodes(isToggleable()).onLast().performSemanticsAction(SemanticsActions.OnClick)
        type("Opening balance", "75.25"); tap("Save")
        val account = { ledger.financialAccounts.single { it.name == mark } }
        assertEquals(7_525L, account().openingBalanceMinor)
        tap(mark, part = true, last = false); see("Balance after"); see("€75.25")
        reach(named("Balance checks"), "Balance checks"); tap("Add")
        type("Statement balance (${ledger.currencyCode})", "80"); tap("Save")
        see("difference")
        tap("Delete check")
        tap("Lock ", part = true)
        assertTrue(ledger.monthLocks.isNotEmpty())
        see("This month is locked")
        val count = ledger.transactions.size
        compose.runOnUiThread {
            repository.update { it.copy(transactions = it.transactions + Transaction(mark, 100, TransactionType.EXPENSE, "Food", account().id, LocalDate.now().toEpochDay())) }
        }
        assertEquals("a locked month refuses entries", count, ledger.transactions.size)
        repository.clearRefusedChange()
        tap("Unlock ", part = true)
        assertTrue(ledger.monthLocks.none { it.toString().contains(YearMonth.now().toString()) })
        // An account keeps its history, so the app archives it and never deletes it.
        compose.runOnUiThread { edits.accounts.setFinancialAccountActive(account().id, false) }
    }

    @Test fun aBackupIsMadeOnlyWithAPassword() {
        openSettings("Sync & backup")
        tap("Save encrypted backup", part = true)
        type("Backup password", "short"); 
        assertTrue("a short password is refused", compose.onAllNodes(hasText("Save backup") and hasClickAction() and isEnabled()).fetchSemanticsNodes().isEmpty())
        type("Backup password", "correct horse battery"); type("Confirm password", "correct horse battery")
        tap("Save backup")
        compose.waitUntil(20_000) { shown(hasText("Backup ready")) }
    }
}
