package com.venusta.app

import com.venusta.app.data.*
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Read tools run against a synthetic ledger sized like a real month of use. */
class AssistantToolsTest {
    private val today = LocalDate.now()
    private val bank = DEFAULT_BANK_ACCOUNT_ID

    private fun ledger(groupName: String = "Goa trip"): FinanceState {
        val accounts = listOf(
            FinancialAccount(bank, "Bank", FinancialAccountType.BANK, openingBalanceMinor = 5_000_000),
            FinancialAccount(DEFAULT_CASH_ACCOUNT_ID, "Cash", FinancialAccountType.CASH),
            FinancialAccount("card", "Visa Card", FinancialAccountType.CREDIT_CARD),
            FinancialAccount("upi", "Wallet", FinancialAccountType.DIGITAL_WALLET)
        )
        val transactions = (0 until 60).map { i ->
            Transaction(
                "t$i", 10_000L + i * 137, if (i % 7 == 0) TransactionType.INCOME else TransactionType.EXPENSE,
                listOf("Food", "Transport", "Shopping", "Bills", "Salary")[i % 5], listOf(bank, "card", "upi")[i % 3],
                today.minusDays(i.toLong()).toEpochDay(), note = "Synthetic entry $i"
            )
        }
        val group = FriendGroup(
            "g", groupName, listOf("You", "Asha", "Ben"),
            expenses = (0 until 3).map {
                SharedExpense("e$it", "Dinner $it", 300_000, "You", listOf("You", "Asha", "Ben"), today.minusDays(it.toLong()).toEpochDay())
            }
        )
        return FinanceState(currencyCode = "INR", financialAccounts = accounts, transactions = transactions, groups = listOf(group))
    }

    private fun run(state: FinanceState, name: String, args: String = "{}"): JSONObject =
        JSONObject(FinanceAssistantTools({ state }).execute("c", name, JSONObject(args)).resultJson)

    @Test
    fun defaultResultsFitTheDefaultOnDeviceContext() {
        val limit = assistantToolResultLimit(4_096, 384, FinanceAssistantTools.systemPrompt().length + 200)
        val state = ledger()
        FinanceAssistantTools.TOOL_NAMES.forEach { name ->
            val size = FinanceAssistantTools({ state }).execute("c", name, JSONObject()).resultJson.length
            assertTrue("$name returned $size characters, limit $limit", size <= limit)
        }
    }

    /** A day in the middle of a month, so each range below is known. */
    private fun find(args: String): JSONObject {
        val day = LocalDate.of(2026, 12, 15)
        return JSONObject(FinanceAssistantTools({ com.venusta.app.eval.EvalLedger.state }, { day }).execute("c", "find_activity", JSONObject(args)).resultJson)
    }
    private fun range(args: String) = find(args).getJSONObject("data").getJSONObject("range").let { it.getString("start") to it.getString("endInclusive") }

    @Test
    fun datesNextToAPeriodAreUnderstood() {
        val month = "2026-12-01" to "2026-12-15"
        assertEquals(month, range("""{"period":"THIS_MONTH","start":"2026-12-15"}"""))
        assertEquals(month, range("""{"period":"THIS_MONTH","end":"2026-12-15"}"""))
        assertEquals(month, range("""{"period":"THIS_MONTH","start":"2026-11-15","end":"2026-12-15"}"""))
        assertEquals("2026-12-10" to "2026-12-15", range("""{"period":"THIS_MONTH","start":"2026-12-10"}"""))
        assertEquals("2026-12-15" to "2026-12-15", range("""{"period":"TODAY"}"""))
    }

    @Test
    fun datesOutsideThePeriodAreStillRefused() {
        val error = find("""{"period":"LAST_MONTH","start":"2026-12-05","end":"2026-12-10"}""").getJSONObject("error")
        assertEquals("CONFLICTING_DATES", error.getString("code"))
        assertEquals("Send only period, or only start and end.", error.getString("correction"))
        assertEquals("ERROR", find("""{"end":"2026-12-10"}""").getString("status"))
    }

    @Test
    fun theLargestEntryCanComeFirst() {
        // The newest entries hide an old big one behind the limit of ten.
        val state = ledger().let { it.copy(transactions = it.transactions + Transaction("big", 900_000, TransactionType.EXPENSE, "Bills", bank, today.minusDays(40).toEpochDay(), note = "")) }
        fun first(args: String) = run(state, "find_activity", args).getJSONObject("data").getJSONArray("entries").getJSONObject(0).toString()
        first("""{"kind":"spending","sort":"largest"}""").let { assertTrue(it, it.contains("transaction:big")) }
        assertFalse(first("""{"kind":"spending"}""").contains("transaction:big"))
        assertEquals("ERROR", run(state, "find_activity", """{"sort":"colour"}""").getString("status"))
    }

    @Test
    fun entriesLoansAndBillsShowTheUsersNotes() {
        val entry = find("""{"kind":"spending","period":"THIS_MONTH","sort":"largest"}""").getJSONObject("data").getJSONArray("entries").getJSONObject(0)
        assertEquals("Rent", entry.getString("note"))
        // An entry without a note has no field for it.
        assertFalse(find("""{"kind":"income","period":"THIS_MONTH"}""").getJSONObject("data").getJSONArray("entries").getJSONObject(0).has("note"))
        val base = com.venusta.app.eval.EvalLedger.state
        val state = base.copy(
            loans = base.loans.map { it.copy(note = "For the\n car") },
            loanPayments = listOf(LoanPayment("pay", "loan-a", 1_000, 1_000, 0, bank, LocalDate.of(2026, 12, 3).toEpochDay(), note = "First part")),
            scheduledPayments = base.scheduledPayments.map { it.copy(note = "Family plan") }
        )
        assertEquals("For the car", run(state, "get_details", """{"area":"loans"}""").getJSONObject("data").getJSONArray("loans").getJSONObject(0).getString("note"))
        assertEquals("Family plan", run(state, "get_details", """{"area":"schedules"}""").getJSONObject("data").getJSONArray("schedules").getJSONObject(0).getString("note"))
        // Only the user's words, not the text that Venusta generates for reports.
        val loanNotes = run(state, "find_activity", """{"kind":"loan"}""").getJSONObject("data").getJSONArray("entries")
            .let { list -> (0 until list.length()).map { list.getJSONObject(it).getString("note") }.toSet() }
        assertEquals(setOf("For the car", "First part"), loanNotes)
    }

    @Test
    fun longNotesStillFitTheSmallestContext() {
        val state = ledger().let { it.copy(transactions = it.transactions.map { t -> t.copy(note = "long words ".repeat(100)) }) }
        val limit = assistantToolResultLimit(4_096, 384, FinanceAssistantTools.systemPrompt().length + 200)
        val size = FinanceAssistantTools({ state }).execute("c", "find_activity", JSONObject()).resultJson.length
        assertTrue("$size characters, limit $limit", size <= limit)
    }

    @Test
    fun aPersonWithALoanIsNotAnAccount() {
        fun call(name: String, args: String) = JSONObject(FinanceAssistantTools({ com.venusta.app.eval.EvalLedger.state }).execute("c", name, JSONObject(args)).resultJson)
        val error = call("add_transfer", """{"amount":100,"from":"Bank","to":"A"}""").getJSONObject("error")
        assertEquals("WRONG_TOOL", error.getString("code"))
        assertTrue(error.getString("correction").contains("add_loan_payment"))
        // One letter no longer matches every name that contains it.
        assertEquals("NOT_FOUND", call("find_activity", """{"account":"a"}""").getJSONObject("error").getString("code"))
    }

    @Test
    fun aDetailThatOnlyTheUserKnowsMayBeAskedFor() {
        fun retryable(name: String, args: String) = JSONObject(FinanceAssistantTools({ com.venusta.app.eval.EvalLedger.state }).execute("c", name, JSONObject(args)).resultJson).getBoolean("retryable")
        assertFalse(retryable("add_loan", """{"amount":200,"direction":"BORROWED","person":"Mom","account":"Bank"}"""))
        assertFalse(retryable("add_expense", """{"category":"Food","account":"Cash"}"""))
        assertTrue(retryable("add_expense", """{"amount":5,"account":"Cash"}"""))
    }

    @Test
    fun aLoanSaysInWordsWhoOwesWhom() {
        val day = LocalDate.of(2026, 12, 15)
        val loans = JSONObject(FinanceAssistantTools({ com.venusta.app.eval.EvalLedger.state }, { day }).execute("c", "get_details", JSONObject("""{"area":"loans"}""")).resultJson)
            .getJSONObject("data").getJSONArray("loans")
        val said = (0 until loans.length()).map { loans.getJSONObject(it).getString("summary") }
        assertTrue(said.toString(), "The user borrowed from A. The user owes A EUR 400.00. The user pays next on 2027-05-20." in said)
        assertTrue(said.toString(), "The user lent to Sam. Sam owes the user EUR 50.00. Sam pays next on 2027-01-01." in said)
    }

    @Test
    fun anAccountLookedUpAsACardPointsToItsBalance() {
        val error = run(com.venusta.app.eval.EvalLedger.large, "get_details", """{"area":"cards","name":"Wallet 33"}""").getJSONObject("error")
        assertEquals("WRONG_TOOL", error.getString("code"))
        assertTrue(error.getString("correction").contains("area=status"))
        assertEquals("NOT_FOUND", run(com.venusta.app.eval.EvalLedger.large, "get_details", """{"area":"cards","name":"Nowhere"}""").getJSONObject("error").getString("code"))
    }

    @Test
    fun allMeansNoFilter() {
        val all = find("""{"kind":"spending","period":"THIS_MONTH"}""").getJSONObject("data").toString()
        assertEquals(all, find("""{"kind":"spending","period":"THIS_MONTH","account":"all","category":"All"}""").getJSONObject("data").toString())
        assertEquals("ERROR", find("""{"account":"Nowhere"}""").getString("status"))
    }

    @Test
    fun meIsTheUserAndNotALoanName() {
        assertEquals("OK", JSONObject(FinanceAssistantTools({ com.venusta.app.eval.EvalLedger.state }).execute("c", "get_details", JSONObject("""{"area":"loans","name":"me"}""")).resultJson).getString("status"))
    }

    @Test
    fun aGroupNamedPersonalDoesNotAbsorbPersonalRecords() {
        val entries = run(ledger(groupName = "Personal"), "query_activity", """{"types":["SHARED_EXPENSE"],"limit":25}""")
            .getJSONObject("data")
        assertEquals(3, entries.getInt("count"))
    }

    @Test
    fun sharedExpensesKeepTheirTitle() {
        val entry = run(ledger(), "query_activity", """{"types":["SHARED_EXPENSE"],"limit":1}""")
            .getJSONObject("data").getJSONArray("entries").getJSONObject(0)
        assertTrue(entry.getString("title").startsWith("Dinner"))
    }

    @Test
    fun amountFiltersUseNormalUnits() {
        // Personal entries are below 200.00; each dinner share is 1,000.00.
        val data = run(ledger(), "query_activity", """{"minimumAmount":"500","limit":25}""").getJSONObject("data")
        assertEquals(3, data.getInt("count"))
        val bad = run(ledger(), "query_activity", """{"minimumAmount":"12.345"}""")
        assertEquals("ERROR", bad.getString("status"))
    }

    /** "Largest expense" once named an investment, because the model had not asked for expenses only. */
    @Test
    fun aLookUpSaysWhatItCoversAndWhatKindEachEntryIs() {
        val tools = FinanceAssistantTools({ com.venusta.app.eval.EvalLedger.state })
        fun data(arguments: String) = JSONObject(tools.execute("c", "find_activity", JSONObject(arguments)).resultJson).getJSONObject("data")
        val all = data("""{"sort":"largest","kind":"all"}""")
        assertTrue(all.getString("covers").contains("kind=spending"))
        val kinds = all.getJSONArray("entries").let { list -> (0 until list.length()).map { list.getJSONObject(it).getString("kind") } }
        assertTrue("$kinds", kinds.any { it != "spending" })
        val missing = tools.execute("c", "find_activity", JSONObject("""{"sort":"largest"}""")).resultJson
        assertTrue(missing, JSONObject(missing).getBoolean("retryable") && missing.contains("kind"))
        val spending = data("""{"sort":"largest","kind":"spending"}""")
        assertFalse(spending.getString("covers").contains("every kind"))
        val entries = spending.getJSONArray("entries")
        assertTrue((0 until entries.length()).all { entries.getJSONObject(it).getString("kind") == "spending" })
    }

    @Test
    fun entriesLeaveOutZeroAmounts() {
        assertFalse(run(ledger(), "query_activity").toString().contains("INR 0.00"))
    }

    @Test
    fun namedSearchesMatchEitherWayAndReportMisses() {
        val loan = Loan("l", "Friend", LoanDirection.BORROWED, 50_000, bank, today.toEpochDay())
        val state = ledger().copy(loans = listOf(loan))
        // The model copied an upcoming-payment title instead of the counterparty name.
        val found = run(state, "query_loans", """{"query":"Payment to Friend"}""")
        assertEquals("OK", found.getString("status"))
        assertEquals(1, found.getJSONObject("data").getInt("count"))
        val missed = run(state, "query_loans", """{"query":"Bank of Mars"}""")
        assertEquals("NOT_FOUND", missed.getJSONObject("error").getString("code"))
        assertTrue(missed.getBoolean("retryable"))
        assertTrue(missed.getJSONObject("error").getString("correction").contains("Friend"))
        val noLoans = run(ledger(), "query_loans", """{"query":"Friend"}""")
        assertFalse(noLoans.getBoolean("retryable"))
        assertEquals(1, run(state, "query_groups", """{"query":"Goa trip expenses"}""").getJSONObject("data").getInt("count"))
    }

    @Test
    fun periodsAreWorkedOutByFinanceAndEmptyRangesSaySo() {
        val fixedToday = LocalDate.of(2026, 12, 4)
        val tools = FinanceAssistantTools({ ledger() }, { fixedToday })
        val month = JSONObject(tools.execute("c", "query_activity", JSONObject("""{"period":"THIS_MONTH"}""")).resultJson).getJSONObject("data")
        assertEquals("2026-12-01", month.getJSONObject("range").getString("start"))
        assertEquals("2026-12-04", month.getJSONObject("range").getString("endInclusive"))
        val guessed = JSONObject(tools.execute("c", "query_activity", JSONObject("""{"start":"2024-05-01","endInclusive":"2024-05-31"}""")).resultJson).getJSONObject("data")
        assertTrue(guessed.getString("note").contains("Today is 2026-12-04"))
        val both = JSONObject(tools.execute("c", "query_activity", JSONObject("""{"period":"THIS_MONTH","start":"2026-12-01","endInclusive":"2026-12-04"}""")).resultJson)
        assertEquals("CONFLICTING_DATES", both.getJSONObject("error").getString("code"))
    }

    @Test
    fun smallModelArgumentHabitsAreAccepted() {
        val state = ledger()
        // JSON nulls mean "not sent", so they do not clash with period.
        assertEquals("OK", run(state, "query_activity", """{"period":"THIS_MONTH","start":null,"account":null}""").getString("status"))
        // Plain words for spending map to the expense direction, and one string works like a list.
        val words = run(state, "query_activity", """{"types":"EXPENSES"}""")
        val direction = run(state, "query_activity", """{"directions":["ECONOMIC_EXPENSE"]}""")
        assertEquals("OK", words.getString("status"))
        assertEquals(direction.getJSONObject("data").toString(), words.getJSONObject("data").toString())
        // A wrong category name is answered with the real names.
        val missing = run(state, "query_activity", """{"category":"Groceries"}""")
        assertTrue(missing.getJSONObject("error").getString("correction").contains("Food"))
    }
}
