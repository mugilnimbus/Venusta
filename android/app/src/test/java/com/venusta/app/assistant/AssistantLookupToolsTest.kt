package com.venusta.app.assistant

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.eval.EvalLedger
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantLookupToolsTest {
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
        JSONObject(FinanceAssistantTools({ state }).execute(name, JSONObject(args)).resultJson)
    /** A day in the middle of a month, so each range below is known. */
    private fun find(args: String): JSONObject {
        val day = LocalDate.of(2026, 12, 15)
        return JSONObject(FinanceAssistantTools({ EvalLedger.state }, { day }).execute("find_activity", JSONObject(args)).resultJson)
    }
    private fun range(args: String) = find(args).getJSONObject("data").getJSONObject("range").let { it.getString("start") to it.getString("endInclusive") }
    private val tools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })
    private fun lookUp(name: String, args: String) = tools.execute(name, JSONObject(args))
    private fun status(result: AssistantToolResult) = JSONObject(result.resultJson).getString("status")

    @Test fun `dates next to a period are understood`() {
        val month = "2026-12-01" to "2026-12-15"
        assertEquals(month, range("""{"period":"THIS_MONTH","start":"2026-12-15"}"""))
        assertEquals(month, range("""{"period":"THIS_MONTH","end":"2026-12-15"}"""))
        assertEquals(month, range("""{"period":"THIS_MONTH","start":"2026-11-15","end":"2026-12-15"}"""))
        assertEquals("2026-12-10" to "2026-12-15", range("""{"period":"THIS_MONTH","start":"2026-12-10"}"""))
        assertEquals("2026-12-15" to "2026-12-15", range("""{"period":"TODAY"}"""))
    }

    @Test fun `dates outside the period are still refused`() {
        val error = find("""{"period":"LAST_MONTH","start":"2026-12-05","end":"2026-12-10"}""").getJSONObject("error")
        assertEquals("CONFLICTING_DATES", error.getString("code"))
        assertEquals("Send only period, or only start and end.", error.getString("correction"))
        assertEquals("ERROR", find("""{"end":"2026-12-10"}""").getString("status"))
    }

    @Test fun `the largest entry can come first`() {
        // The newest entries hide an old big one behind the limit of ten.
        val state = ledger().let { it.copy(transactions = it.transactions + Transaction("big", 900_000, TransactionType.EXPENSE, "Bills", bank, today.minusDays(40).toEpochDay(), note = "")) }
        fun first(args: String) = run(state, "find_activity", args).getJSONObject("data").getJSONArray("entries").getJSONObject(0).toString()
        first("""{"kind":"spending","sort":"largest"}""").let { assertTrue(it, it.contains("transaction:big")) }
        assertFalse(first("""{"kind":"spending"}""").contains("transaction:big"))
        assertEquals("ERROR", run(state, "find_activity", """{"sort":"colour"}""").getString("status"))
    }

    @Test fun `entries loans and bills show the users notes`() {
        val entry = find("""{"kind":"spending","period":"THIS_MONTH","sort":"largest"}""").getJSONObject("data").getJSONArray("entries").getJSONObject(0)
        assertEquals("Rent", entry.getString("note"))
        // An entry without a note has no field for it.
        assertFalse(find("""{"kind":"income","period":"THIS_MONTH"}""").getJSONObject("data").getJSONArray("entries").getJSONObject(0).has("note"))
        val base = EvalLedger.state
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

    @Test fun `a person with a loan is not an account`() {
        fun call(name: String, args: String) = JSONObject(FinanceAssistantTools({ EvalLedger.state }).execute(name, JSONObject(args)).resultJson)
        val error = call("add_transfer", """{"amount":100,"from":"Bank","to":"A"}""").getJSONObject("error")
        assertEquals("WRONG_TOOL", error.getString("code"))
        assertTrue(error.getString("correction").contains("add_loan_payment"))
        // One letter no longer matches every name that contains it.
        assertEquals("NOT_FOUND", call("find_activity", """{"account":"a"}""").getJSONObject("error").getString("code"))
    }

    @Test fun `a detail that only the user knows may be asked for`() {
        fun retryable(name: String, args: String) = JSONObject(FinanceAssistantTools({ EvalLedger.state }).execute(name, JSONObject(args)).resultJson).getBoolean("retryable")
        assertFalse(retryable("add_loan", """{"amount":200,"direction":"BORROWED","person":"Mom","account":"Bank"}"""))
        assertFalse(retryable("add_expense", """{"category":"Food","account":"Cash"}"""))
        assertTrue(retryable("add_expense", """{"amount":5,"account":"Cash"}"""))
    }

    @Test fun `a loan says in words who owes whom`() {
        val day = LocalDate.of(2026, 12, 15)
        val loans = JSONObject(FinanceAssistantTools({ EvalLedger.state }, { day }).execute("get_details", JSONObject("""{"area":"loans"}""")).resultJson)
            .getJSONObject("data").getJSONArray("loans")
        val said = (0 until loans.length()).map { loans.getJSONObject(it).getString("summary") }
        assertTrue(said.toString(), "The user borrowed from A. The user owes A EUR 400.00. The user pays next on 2027-05-20." in said)
        assertTrue(said.toString(), "The user lent to Sam. Sam owes the user EUR 50.00. Sam pays next on 2027-01-01." in said)
    }

    @Test fun `an account looked up as a card points to its balance`() {
        val error = run(EvalLedger.large, "get_details", """{"area":"cards","name":"Wallet 33"}""").getJSONObject("error")
        assertEquals("WRONG_TOOL", error.getString("code"))
        assertTrue(error.getString("correction").contains("area=status"))
        assertEquals("NOT_FOUND", run(EvalLedger.large, "get_details", """{"area":"cards","name":"Nowhere"}""").getJSONObject("error").getString("code"))
    }

    @Test fun `all means no filter`() {
        val all = find("""{"kind":"spending","period":"THIS_MONTH"}""").getJSONObject("data").toString()
        assertEquals(all, find("""{"kind":"spending","period":"THIS_MONTH","account":"all","category":"All"}""").getJSONObject("data").toString())
        assertEquals("ERROR", find("""{"account":"Nowhere"}""").getString("status"))
    }

    @Test fun `me is the user and not a loan name`() {
        assertEquals("OK", JSONObject(FinanceAssistantTools({ EvalLedger.state }).execute("get_details", JSONObject("""{"area":"loans","name":"me"}""")).resultJson).getString("status"))
    }

    @Test fun `a group named personal does not absorb personal records`() {
        val entries = run(ledger(groupName = "Personal"), "find_activity", """{"text":"dinner"}""")
            .getJSONObject("data")
        assertEquals(3, entries.getInt("count"))
    }

    @Test fun `shared expenses keep their title`() {
        val entry = run(ledger(), "find_activity", """{"text":"dinner"}""")
            .getJSONObject("data").getJSONArray("entries").getJSONObject(0)
        assertTrue(entry.getString("title").startsWith("Dinner"))
    }

    /** "Largest expense" once named an investment, because the model had not asked for expenses only. */
    @Test fun `a look up says what it covers and what kind each entry is`() {
        val tools = FinanceAssistantTools({ EvalLedger.state })
        fun data(arguments: String) = JSONObject(tools.execute("find_activity", JSONObject(arguments)).resultJson).getJSONObject("data")
        val all = data("""{"sort":"largest","kind":"all"}""")
        assertTrue(all.getString("covers").contains("kind=spending"))
        val kinds = all.getJSONArray("entries").let { list -> (0 until list.length()).map { list.getJSONObject(it).getString("kind") } }
        assertTrue("$kinds", kinds.any { it != "spending" })
        val missing = tools.execute("find_activity", JSONObject("""{"sort":"largest"}""")).resultJson
        assertTrue(missing, JSONObject(missing).getBoolean("retryable") && missing.contains("kind"))
        val spending = data("""{"sort":"largest","kind":"spending"}""")
        assertFalse(spending.getString("covers").contains("every kind"))
        val entries = spending.getJSONArray("entries")
        assertTrue((0 until entries.length()).all { entries.getJSONObject(it).getString("kind") == "spending" })
    }

    @Test fun `entries leave out zero amounts`() {
        assertFalse(run(ledger(), "find_activity").toString().contains("INR 0.00"))
    }

    @Test fun `named searches match either way and report misses`() {
        val loan = Loan("l", "Friend", LoanDirection.BORROWED, 50_000, bank, today.toEpochDay())
        val state = ledger().copy(loans = listOf(loan))
        // The model copied an upcoming-payment title instead of the counterparty name.
        val found = run(state, "get_details", """{"area":"loans","name":"Payment to Friend"}""")
        assertEquals("OK", found.getString("status"))
        assertEquals(1, found.getJSONObject("data").getInt("count"))
        val missed = run(state, "get_details", """{"area":"loans","name":"Bank of Mars"}""")
        assertEquals("NOT_FOUND", missed.getJSONObject("error").getString("code"))
        assertTrue(missed.getBoolean("retryable"))
        assertTrue(missed.getJSONObject("error").getString("correction").contains("Friend"))
        val noLoans = run(ledger(), "get_details", """{"area":"loans","name":"Friend"}""")
        assertFalse(noLoans.getBoolean("retryable"))
        assertEquals(1, run(state, "get_details", """{"area":"groups","name":"Goa trip expenses"}""").getJSONObject("data").getInt("count"))
    }

    @Test fun `an exact name wins over names that contain it`() {
        fun loansWith(name: String) = JSONObject(FinanceAssistantTools({ EvalLedger.state }).execute("get_details", JSONObject().put("area", "loans").put("name", name)).resultJson)
        fun people(name: String) = loansWith(name).getJSONObject("data").getJSONArray("loans").let { loans -> (0 until loans.length()).map { loans.getJSONObject(it).getString("counterparty") } }
        assertEquals(listOf("A"), people("a"))
        assertEquals(listOf("Sam"), people("Sam"))
        assertEquals("one letter is in almost every name", "NOT_FOUND", loansWith("m").getJSONObject("error").getString("code"))
    }

    @Test fun `periods are worked out by finance and empty ranges say so`() {
        val fixedToday = LocalDate.of(2026, 12, 4)
        val tools = FinanceAssistantTools({ ledger() }, { fixedToday })
        val month = JSONObject(tools.execute("find_activity", JSONObject("""{"period":"THIS_MONTH"}""")).resultJson).getJSONObject("data")
        assertEquals("2026-12-01", month.getJSONObject("range").getString("start"))
        assertEquals("2026-12-04", month.getJSONObject("range").getString("endInclusive"))
        val guessed = JSONObject(tools.execute("find_activity", JSONObject("""{"start":"2024-05-01","end":"2024-05-31"}""")).resultJson).getJSONObject("data")
        assertTrue(guessed.getString("note").contains("Today is 2026-12-04"))
    }

    @Test fun `small model argument habits are accepted`() {
        val state = ledger()
        // JSON nulls mean "not sent", so they do not clash with period.
        assertEquals("OK", run(state, "find_activity", """{"period":"THIS_MONTH","start":null,"account":null}""").getString("status"))
        // Plain words for spending mean the same kind.
        val words = run(state, "find_activity", """{"kind":"EXPENSES"}""")
        val direction = run(state, "find_activity", """{"kind":"spending"}""")
        assertEquals("OK", words.getString("status"))
        assertEquals(direction.getJSONObject("data").toString(), words.getJSONObject("data").toString())
        // A wrong category name is answered with the real names.
        val missing = run(state, "find_activity", """{"category":"Groceries"}""")
        assertTrue(missing.getJSONObject("error").getString("correction").contains("Food"))
    }

    @Test fun `the read tools wrap the full queries`() {
        val food = JSONObject(lookUp("find_activity", """{"period":"this month","kind":"spending","category":"Food"}""").resultJson)
        assertEquals("OK", food.getString("status"))
        assertEquals("EUR 117.40", food.getJSONObject("data").getJSONObject("totals").getString("spent"))
        val loans = JSONObject(lookUp("get_details", """{"area":"loans","name":"A"}""").resultJson)
        assertEquals("OK", loans.getString("status"))
        assertEquals(1, loans.getJSONObject("data").getInt("count"))
        assertEquals("ERROR", status(lookUp("get_details", """{"area":"weather"}""")))
    }

    @Test fun `a spending total stands alone, without the money that left the accounts`() {
        val tools = FinanceAssistantTools({ EvalLedger.twoCurrencies }, { EvalLedger.today })
        fun totals(args: String) = JSONObject(tools.execute("find_activity", JSONObject(args)).resultJson).getJSONObject("data").getJSONObject("totals")
        val spending = totals("""{"kind":"spending","category":"Food","period":"THIS_MONTH"}""")
        assertEquals("EUR 75.00 and INR 500.00", spending.getString("spent"))
        assertFalse(spending.toString(), spending.has("moneyOut"))
        // Without a kind the question can be about the money itself.
        assertEquals("EUR 55.00 and INR 500.00", totals("""{"category":"Food","period":"THIS_MONTH"}""").getString("moneyOut"))
    }

    @Test fun `two currencies are never added together`() {
        val state = FinanceState(
            currencyCode = "EUR",
            financialAccounts = listOf(FinancialAccount(bank, "Bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000), FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR")),
            transactions = listOf(
                Transaction("a", 2_000, TransactionType.EXPENSE, "Food", bank, today.toEpochDay()), Transaction("b", 50_000, TransactionType.EXPENSE, "Food", "inr", today.toEpochDay())
            ),
            transfers = listOf(AccountTransfer("t", 10_000, bank, "inr", today.toEpochDay(), receivedMinor = 900_000))
        )
        val status = run(state, "get_details").getJSONObject("data")
        assertEquals("EUR 880.00 and INR 8500.00", status.getString("overallAvailable"))
        assertEquals("a figure that is zero abroad names the home currency only", "EUR 0.00", status.getString("owedByYou"))
        val totals = run(state, "find_activity", """{"kind":"spending"}""").getJSONObject("data").getJSONObject("totals")
        assertEquals("EUR 20.00 and INR 500.00", totals.getString("spent"))
        val inIndia = run(state, "find_activity", """{"account":"Indian bank","kind":"spending"}""").getJSONObject("data").getJSONObject("totals")
        assertEquals("one currency stands alone", "INR 500.00", inIndia.getString("spent"))
    }
}
