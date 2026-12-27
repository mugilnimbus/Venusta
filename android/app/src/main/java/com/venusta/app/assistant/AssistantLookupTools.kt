package com.venusta.app.assistant

import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.accountName
import com.venusta.app.ledger.CycleCashRequirement
import com.venusta.app.ledger.Figures
import com.venusta.app.ledger.GroupBook
import com.venusta.app.ledger.PersonalBook
import com.venusta.app.ledger.UpcomingPayment
import com.venusta.app.ledger.accountCurrency
import com.venusta.app.ledger.expectedLoanPayment
import com.venusta.app.ledger.investmentSummaries
import com.venusta.app.ledger.loanAccruedInterest
import com.venusta.app.ledger.loanBalanceWithAccruedInterest
import com.venusta.app.ledger.loanOutstandingPrincipal
import com.venusta.app.ledger.moneyInEach
import com.venusta.app.ledger.nextLoanDue
import com.venusta.app.ledger.nextScheduledDue
import com.venusta.app.ledger.referenceCurrency
import com.venusta.app.ledger.upcomingPayments
import java.time.LocalDate
import java.time.YearMonth
import org.json.JSONArray
import org.json.JSONObject

/** The two look-up tools. They only read; Venusta works out every amount, and the model copies it. */
internal class AssistantLookupTools(private val state: FinanceState, private val today: LocalDate) {
    private val book = PersonalBook(state)
    /** Past entries and totals. */
    fun findActivity(args: JSONObject): AssistantToolResult {
        args.requireOnly("period", "start", "end", "kind", "category", "account", "text", "group_by", "sort")
        val range = dateRange(args)
        val sort = args.optionalReference("sort")?.lowercase()
        val order: Comparator<LedgerEntry> = when (sort) {
            null, "newest", "latest", "date" -> compareByDescending<LedgerEntry> { it.date }.thenByDescending { it.minuteOfDay ?: -1 }
            "oldest" -> compareBy<LedgerEntry> { it.date }.thenBy { it.minuteOfDay ?: -1 }
            "largest", "biggest", "highest", "amount" -> compareBy<LedgerEntry> { it.currencyCode != book.home }.thenByDescending { it.amountMinor }.thenByDescending { it.date }
            "smallest", "lowest" -> compareBy<LedgerEntry> { it.currencyCode != book.home }.thenBy { it.amountMinor }.thenByDescending { it.date }
            else -> throw ToolContractException("INVALID_ENUM", "sort '$sort' is not valid.", "Use sort=newest, oldest, largest or smallest, or omit it.")
        }
        val kindWord = args.optionalReference("kind")?.lowercase()
        if (kindWord == null && sort in setOf("largest", "biggest", "highest", "amount", "smallest", "lowest")) throw ToolContractException(
            "KIND_MISSING", "The largest or smallest entry of which kind?", "Send the same call with kind: spending for an expense, or income, transfer, loan, investment or all."
        )
        val ofKind: ((LedgerEntry) -> Boolean)? = when (kindWord) {
            null, "all", "any" -> null
            "spending", "spent", "expense", "expenses" -> { entry -> entry.isSpending }
            "income", "earnings" -> { entry -> entry.isIncome }
            "transfer", "transfers", "loan", "loans", "investment", "investments" -> { entry -> entry.type == kindWord.removeSuffix("s") }
            else -> throw ToolContractException("INVALID_ENUM", "kind '$kindWord' is not valid.", "Use kind=spending, income, transfer, loan or investment, or omit it.")
        }
        val group = args.optionalReference("group_by")?.lowercase()
        if (group != null && group !in GROUPS) throw ToolContractException(
            "INVALID_ENUM", "group_by '$group' is not valid.", "Use group_by=category, account, month, day or year, or omit it."
        )
        val account = args.filter("account", state.financialAccounts.map { it.name })?.let { resolveAccount(state, it) }
        val category = args.filter("category", state.categories.map { it.name })?.let { name ->
            resolveReference("category", name, state.categories.filter { it.active }.map { it.id to it.name }).second
        }
        val text = args.optionalReference("text")?.take(160)
        val found = ledgerEntries(book).filter { entry ->
            (range == null || entry.date in range.first..range.second) && (ofKind == null || ofKind(entry)) &&
                (account == null || account.id in entry.accountIds) && (category == null || entry.category.equals(category, ignoreCase = true)) &&
                (text == null || entry.matches(text))
        }
        val shown = found.sortedWith(order.thenBy { it.ref }).take(MAX_ENTRIES)
        // Small results: they stay in the model's context until the user's next question.
        val data = JSONObject()
            // Without this, a small model calls the largest entry of any kind the largest expense.
            .put("covers", if (ofKind == null) "every kind of entry. For expenses only, send kind=spending" else "only the kind you asked for")
            .put("count", found.size)
        if (shown.size < found.size) data.put("entriesShown", shown.size)
        data.put("totals", totals(found))
        if (group != null && found.isNotEmpty()) data.put("groups", JSONArray(
            found.groupBy { it.groupName(group) }.toSortedMap().entries.take(50).map { (name, entries) -> totals(entries).put("name", name).put("count", entries.size) }
        ))
        data.put("entries", JSONArray(shown.map(::entryJson)))
        if (range != null) data.put("range", JSONObject().put("start", range.first.toString()).put("endInclusive", range.second.toString()))
        if (found.isEmpty() && range != null) {
            // Small models often guess the wrong year or month; say so plainly.
            data.put("note", "No records between ${range.first} and ${range.second}. Today is $today. For relative dates use period.")
        }
        return result("find_activity", data)
    }

    /** "all" means no filter, unless something has that name. */
    private fun JSONObject.filter(key: String, names: List<String>): String? =
        optionalReference(key)?.takeUnless { word -> word.lowercase() in setOf("all", "any", "*") && names.none { it.equals(word, ignoreCase = true) } }

    private fun LedgerEntry.groupName(group: String): String = when (group) {
        "day" -> date.toString()
        "month" -> YearMonth.from(date).toString()
        "year" -> date.year.toString()
        "account" -> account.ifBlank { "Unassigned" }
        else -> category.ifBlank { "Uncategorized" }
    }

    /**
     * The dates to search. Small models fill in dates next to a named period. When one contains the other, the narrower
     * one is meant. A start of today only repeats today's date, so the period counts. The result states the range that was used.
     */
    private fun dateRange(args: JSONObject): Pair<LocalDate, LocalDate>? {
        val start = args.optionalDate("start")
        val end = args.optionalDate("end")
        if (start != null && end != null && end < start) throw ToolContractException("INVALID_DATE_RANGE", "end is before start.", "Use a start date on or before the end date.")
        val name = args.optionalReference("period")?.uppercase()?.replace(' ', '_')
        if (name == null) {
            if (start == null && end != null) throw ToolContractException("INCOMPLETE_DATE_RANGE", "end was sent without start.", "Send start and end, or a period.")
            return start?.let { it to (end ?: maxOf(it, today)) }
        }
        val period = when (name) {
            "TODAY" -> today to today
            "THIS_MONTH" -> today.withDayOfMonth(1) to today
            "LAST_MONTH" -> today.minusMonths(1).withDayOfMonth(1).let { it to it.withDayOfMonth(it.lengthOfMonth()) }
            "LAST_30_DAYS" -> today.minusDays(29) to today
            "THIS_YEAR" -> today.withDayOfYear(1) to today
            else -> throw ToolContractException("INVALID_ENUM", "period '$name' is not valid.", "Use one of: TODAY, THIS_MONTH, LAST_MONTH, LAST_30_DAYS, THIS_YEAR.")
        }
        if (start == null || start == today) return period
        val sent = start to (end ?: today)
        return when {
            sent.first <= period.first && sent.second >= period.second -> period
            sent.first >= period.first && sent.second <= period.second -> sent
            else -> throw ToolContractException(
                "CONFLICTING_DATES", "period=$name is ${period.first} to ${period.second}, but start and end say ${sent.first} to ${sent.second}.",
                "Send only period, or only start and end."
            )
        }
    }

    /** One read tool for everything that is not a list of entries. */
    fun getDetails(args: JSONObject): AssistantToolResult {
        args.requireOnly("area", "name")
        val area = args.optionalReference("area")?.lowercase()?.replace(' ', '_') ?: "status"
        val name = args.takeIf { it.optString("name").isNotBlank() }?.optionalReference("name")
            // Small models repeat the area as the name: "loans", "loans".
            ?.takeUnless { it.trim().lowercase().replace(' ', '_').removeSuffix("s") == area.removeSuffix("s") }
            // "me" is the user, and every record here is the user's.
            ?.takeUnless { it.trim().lowercase() in setOf("me", "my", "myself", "you", "all") }
        val data = when (area) {
            "status", "balance", "balances", "account", "accounts", "overview", "totals", "net_worth" -> status()
            "loans", "loan", "debts", "debt" -> loans(name)
            "cards", "card", "credit_cards", "credit_card" -> cards(name)
            "schedules", "schedule", "subscriptions", "subscription", "bills", "upcoming" -> schedules(name)
            "investments", "investment" -> investments(name)
            "groups", "group" -> groups(name)
            "budgets", "budget", "limits" -> budgets()
            "settings", "setting", "preferences" -> settings()
            else -> throw ToolContractException("INVALID_ENUM", "area '$area' is not valid.", "Use area=status, loans, cards, schedules, investments, groups, budgets or settings.")
        }
        return result("get_details", data)
    }

    private fun status(): JSONObject {
        val figures = book.currencies.associateWith { Figures(book, today, it) }
        val cycle = figures.getValue(book.home).cycle
        val entries = ledgerEntries(book).filter { it.date <= today }
        val inCycle = entries.filter { it.date >= cycle.start }
        fun total(figure: (Figures) -> Long) = inEach { figure(figures.getValue(it)) }
        fun need(figure: (CycleCashRequirement) -> Long) = total { figure(it.cashRequirement) }
        return JSONObject()
            .put("asOf", today.toString())
            .put("currency", state.currencyCode)
            .put("overallAvailable", total { it.available })
            .put("personalNetWorth", total { it.netWorth })
            .put("owedToYou", total { it.owedToUser })
            .put("owedByYou", total { it.debt })
            .put("groupPayables", total { it.groupDebt })
            .put("loanLiabilities", total { it.loanDebt })
            .put("creditCardLiabilities", total { it.cardDebt })
            .put("earnedIncomeToDate", inEach(entries) { it.earnedMinor })
            .put("cycle", JSONObject()
                .put("start", cycle.start.toString()).put("endInclusive", cycle.endInclusive.toString())
                .put("income", inEach(inCycle) { it.earnedMinor })
                .put("economicSpending", inEach(inCycle) { it.spentMinor })
                .put("cashIn", inEach(inCycle) { it.moneyInMinor })
                .put("cashOut", inEach(inCycle) { it.moneyOutMinor })
                .put("accountOut", total { it.accountOut })
                .put("paidSoFar", need { it.paidSoFarMinor })
                .put("stillDue", need { it.stillDueMinor })
                .put("expectedOutgo", need { it.expectedOutgoMinor })
                .put("availableAfterCommitments", need { it.availableAfterCommitmentsMinor })
                .put("loanPaymentsDue", need { it.loanPaymentsDueMinor })
                .put("scheduledPaymentsDue", need { it.scheduledPaymentsDueMinor })
                .put("groupAmountsOwed", need { it.groupAmountsOwedMinor })
                .put("dueOccurrenceCount", figures.values.sumOf { it.cashRequirement.dueOccurrenceCount }))
            .put("accounts", JSONArray(state.financialAccounts.filter { it.active }.map { account ->
                JSONObject().put("id", account.id).put("name", account.name).put("type", account.type.name)
                    .put("nature", account.nature.name).put("liquidity", account.liquidity.name)
                    .put("balance", toolMoney(book.balance(account.id, today), accountCurrency(state, account)))
            }))
            .put("upcoming", JSONArray(upcomingPayments(state, today).take(50).map(::upcomingJson)))
            .also { if (book.incomplete.isNotEmpty()) it.put("incomplete", "These entries still need the amount in the other currency: ${book.incomplete.take(5).joinToString()}.") }
    }

    private fun loans(name: String?): JSONObject {
        val loans = state.loans.filter { loan -> nameMatches(name, loan.id, loan.counterparty) }
            .requireFound(name, "loan", state.loans.map { it.counterparty })
        val items = loans.take(20).map { loan ->
            val payments = state.loanPayments.filter { it.loanId == loan.id && it.epochDay <= today.toEpochDay() }.sortedByDescending { it.epochDay }
            val next = nextLoanDue(loan, state)
            val currency = referenceCurrency(state, loan.account)
            // Small models turn BORROWED around, so the direction is also a sentence that they can copy.
            val owed = toolMoney(loanBalanceWithAccruedInterest(loan, state, today), currency)
            val summary = (if (loan.direction == LoanDirection.BORROWED) "The user borrowed from ${loan.counterparty}. The user owes ${loan.counterparty} $owed."
                else "The user lent to ${loan.counterparty}. ${loan.counterparty} owes the user $owed.") +
                next?.let { " ${if (loan.direction == LoanDirection.BORROWED) "The user" else loan.counterparty} pays next on $it." }.orEmpty()
            JSONObject().put("ref", "loan:${loan.id}").put("summary", summary).put("counterparty", loan.counterparty).put("direction", loan.direction.name)
                .putNote(loan.note)
                .put("purpose", loan.purpose.name).put("planType", loan.planType.name).put("account", state.accountName(loan.account))
                .put("principal", toolMoney(loan.principalMinor, currency))
                .put("outstandingPrincipal", toolMoney(loanOutstandingPrincipal(loan, state, today), currency))
                .put("accruedInterest", toolMoney(loanAccruedInterest(loan, state, today), currency))
                .put("totalOutstanding", toolMoney(loanBalanceWithAccruedInterest(loan, state, today), currency))
                .put("annualInterestBps", loan.annualInterestBps).put("start", LocalDate.ofEpochDay(loan.startEpochDay).toString())
                .put("nextDue", next?.toString()).put("nextExpectedAmount", next?.let { toolMoney(expectedLoanPayment(loan, state, it), currency) })
                .put("payments", JSONArray(payments.take(10).map { payment ->
                    JSONObject().put("ref", "loan-payment:${payment.id}").put("date", LocalDate.ofEpochDay(payment.epochDay).toString())
                        .put("total", toolMoney(payment.amountMinor, currency))
                        .put("principal", toolMoney(payment.principalMinor, currency))
                        .put("interest", toolMoney(payment.interestMinor, currency)).put("affectsCash", payment.affectsCashBalance)
                }))
        }
        return JSONObject().put("asOf", today.toString()).put("currency", state.currencyCode).put("count", loans.size).put("returnedCount", items.size).put("loans", JSONArray(items))
    }

    private fun cards(name: String?): JSONObject {
        val cards = state.financialAccounts.filter { it.active && it.type == FinancialAccountType.CREDIT_CARD }
            .filter { nameMatches(name, it.id, it.name) }
            .also { found ->
                // The name can be an account of another kind, which has its balance under status.
                if (name != null && found.isEmpty()) state.financialAccounts.firstOrNull { it.active && it.name.equals(name, ignoreCase = true) }?.let {
                    throw ToolContractException("WRONG_TOOL", "${it.name} is an account, not a credit card.", "Use get_details with area=status; it lists the balance of ${it.name}.")
                }
            }
            .requireFound(name, "credit card", state.financialAccounts.filter { it.active && it.type == FinancialAccountType.CREDIT_CARD }.map { it.name })
        val entries = ledgerEntries(book)
        val items = cards.take(10).map { card ->
            val onCard = entries.filter { card.id in it.accountIds }
            JSONObject().put("id", card.id).put("name", card.name)
                .put("balanceOwed", toolMoney(book.balance(card.id, today), accountCurrency(state, card)))
                .put("activity", JSONObject().put("count", onCard.size).put("totals", totals(onCard))
                    .put("entries", JSONArray(onCard.sortedByDescending { it.date }.take(MAX_ENTRIES).map(::entryJson))))
                .put("unavailableFields", JSONArray(listOf("creditLimit", "statementDay", "paymentDueDay", "minimumPayment")))
        }
        return JSONObject().put("asOf", today.toString()).put("currency", state.currencyCode).put("count", cards.size).put("returnedCount", items.size).put("cards", JSONArray(items))
    }

    private fun schedules(name: String?): JSONObject {
        val until = today.plusYears(1)
        val schedules = state.scheduledPayments.filter { payment ->
            nameMatches(name, payment.id, payment.title, payment.category)
        }.requireFound(name, "schedule", state.scheduledPayments.map { it.title })
        val scheduleItems = schedules.take(50).map { payment ->
            val next = nextScheduledDue(payment)
            JSONObject().put("ref", "schedule:${payment.id}").put("title", payment.title).put("active", payment.active)
                .putNote(payment.note)
                .put("amount", toolMoney(payment.amountMinor, referenceCurrency(state, payment.account))).put("category", payment.category)
                .put("account", state.accountName(payment.account)).put("intervalCount", payment.intervalCount)
                .put("intervalUnit", payment.intervalUnit.name).put("nextDue", next?.toString())
                .put("nextDueInRange", next?.takeIf { it in today..until }?.toString())
                .put("completedOccurrenceCount", payment.completedDueEpochDays.distinct().size)
                .put("completedDueDates", JSONArray(payment.completedDueEpochDays.distinct().sortedDescending().take(20).map {
                    LocalDate.ofEpochDay(it).toString()
                }))
        }
        val upcoming = upcomingPayments(state, today).filter { it.dueDate <= until }.take(50)
        return JSONObject()
            .put("from", today.toString()).put("to", until.toString()).put("currency", state.currencyCode)
            .put("count", schedules.size).put("returnedCount", scheduleItems.size).put("schedules", JSONArray(scheduleItems))
            .put("upcomingObligations", JSONArray(upcoming.map(::upcomingJson)))
    }

    private fun investments(name: String?): JSONObject {
        val matches = investmentSummaries(book, today).filter { summary ->
            nameMatches(name, summary.investment.id, summary.investment.name)
        }.requireFound(name, "investment", state.investments.map { it.name })
        val items = matches.take(50).map { summary ->
            JSONObject().put("id", summary.investment.id).put("name", summary.investment.name)
                .put("kind", summary.investment.kind.name).put("archived", summary.investment.archived)
                .put("ownershipBps", summary.investment.ownershipBps).put("costBasis", toolMoney(summary.costBasisMinor, state.currencyCode))
                .put("currentValue", toolMoney(summary.currentValueMinor, state.currencyCode))
                .put("unrealizedGain", toolMoney(summary.unrealizedGainMinor, state.currencyCode))
                .put("realizedGain", toolMoney(summary.realizedGainMinor, state.currencyCode))
                .put("distributions", toolMoney(summary.distributionsMinor, state.currencyCode))
                .put("ownerSalary", toolMoney(summary.ownerSalaryMinor, state.currencyCode))
                .put("businessCash", toolMoney(summary.businessCashMinor, state.currencyCode))
                .put("businessProfit", toolMoney(summary.businessProfitMinor, state.currencyCode))
                .put("businessAssets", toolMoney(summary.businessAssetsMinor, state.currencyCode))
                .put("businessLiabilities", toolMoney(summary.businessLiabilitiesMinor, state.currencyCode))
        }
        return JSONObject().put("asOf", today.toString()).put("currency", state.currencyCode).put("count", matches.size).put("returnedCount", items.size).put("investments", JSONArray(items))
    }

    private fun groups(name: String?): JSONObject {
        val matches = state.groups.filter { group -> nameMatches(name, group.id, group.name) }
            .requireFound(name, "group", state.groups.map { it.name })
        val items = matches.take(50).map { group ->
            val balances = GroupBook(group, book.home).balances(today)
            JSONObject().put("id", group.id).put("name", group.name).put("members", JSONArray(group.members))
                .put("entryCount", group.expenses.size).put("settlementCount", group.settlements.size)
                .put("yourBalance", toolMoney(balances[state.ownerName] ?: 0L, state.currencyCode))
                .put("balances", JSONArray(balances.entries.sortedBy { it.key }.map { (member, amount) ->
                    JSONObject().put("member", member).put("balance", toolMoney(amount, state.currencyCode))
                }))
        }
        return JSONObject().put("currency", state.currencyCode).put("count", matches.size).put("returnedCount", items.size).put("groups", JSONArray(items))
    }

    private fun budgets(): JSONObject = JSONObject().put("count", state.budgets.size).put("budgets", JSONArray(state.budgets.map {
        JSONObject().put("ref", "budget:${it.category}").put("category", it.category).put("monthlyLimit", toolMoney(it.monthlyLimitMinor, state.currencyCode))
    }))

    private fun settings(): JSONObject = JSONObject().put("note", "change_setting can change these; security settings stay with the user.")
        .also { data -> AssistantSettings.keys.forEach { data.put(it, AssistantSettings.current(state, it)) } }

    // ---------------------------------------------------------------- the words of a result

    private fun result(tool: String, data: JSONObject) =
        AssistantToolResult(JSONObject().put("status", "OK").put("tool", tool).put("readOnly", true).put("data", data).toString())

    private fun total(minor: Long, currency: String) = if (minor == 0L) "0.00" else toolMoney(minor, currency)

    /** One figure in every currency, such as "EUR 55.00 and INR 500.00". Currencies are never added. */
    private fun inEach(figure: (String) -> Long): String = moneyInEach(book.currencies.map { it to figure(it) }, ::toolMoney)

    /** One part of [entries] in every currency that has it, or "0.00". */
    private fun inEach(entries: List<LedgerEntry>, part: (LedgerEntry) -> Long): String {
        val byCurrency = entries.groupBy { it.currencyCode }
        return book.currencies.map { it to byCurrency[it].orEmpty().sumOf(part) }.filter { it.second != 0L }
            .let { if (it.isEmpty()) "0.00" else moneyInEach(it, ::toolMoney) }
    }

    /** Spent and earned are always there, because "0.00" answers a question too; the movements only when they add something. */
    private fun totals(entries: List<LedgerEntry>): JSONObject {
        val spent = inEach(entries) { it.spentMinor }
        val earned = inEach(entries) { it.earnedMinor }
        return JSONObject().put("spent", spent).put("earned", earned).also { json ->
            listOf("moneyIn" to inEach(entries) { it.moneyInMinor }, "moneyOut" to inEach(entries) { it.moneyOutMinor }).forEach { (key, amount) ->
                if (amount != "0.00" && amount != spent && amount != earned) json.put(key, amount)
            }
        }
    }

    /** Zero amounts, the personal scope and repeated labels are left out to fit a small context. */
    private fun entryJson(entry: LedgerEntry): JSONObject = with(entry) {
        JSONObject().put("date", date.toString()).put("kind", kind).put("title", title).put("amount", toolMoney(amountMinor, currencyCode)).also { json ->
            json.put("ref", ref)
            if (scope != null) json.put("scope", scope)
            if (!note.trim().equals(title, ignoreCase = true)) json.putNote(note)
            if (category != title) json.put("category", category)
            if (account.isNotBlank()) json.put("account", account)
            if (counterparty.isNotBlank() && (account.isBlank() || !counterparty.startsWith(account))) json.put("counterparty", counterparty)
            // Part of the amount, such as the user's share of a group expense or the interest of a loan payment.
            listOf("spent" to spentMinor, "earned" to earnedMinor).forEach { (key, minor) -> if (minor != 0L && minor != amountMinor) json.put(key, total(minor, currencyCode)) }
            if (spentMinor == 0L && earnedMinor == 0L)
                listOf("moneyIn" to moneyInMinor, "moneyOut" to moneyOutMinor).forEach { (key, minor) -> if (minor != 0L) json.put(key, total(minor, currencyCode)) }
        }
    }

    private fun upcomingJson(payment: UpcomingPayment): JSONObject = with(payment) {
        JSONObject()
            .put("kind", kind.name).put("referenceId", referenceId).put("title", title)
            .put("amount", toolMoney(amountMinor, currencyCode))
            .put("account", state.accountName(account)).put("dueDate", dueDate.toString())
            .put("incoming", incoming).put("reminderDaysBefore", reminderDaysBefore)
    }

    private companion object {
        const val MAX_ENTRIES = 10
        val GROUPS = setOf("category", "account", "month", "day", "year")
    }
}

/** A note is shown on one line and cut, because ten entries must fit a small context. */
private fun JSONObject.putNote(note: String): JSONObject = apply {
    val line = note.replace(Regex("""[\s\p{Cntrl}]+"""), " ").trim()
    if (line.isNotEmpty()) put("note", if (line.length <= MAX_NOTE_CHARACTERS) line else line.take(MAX_NOTE_CHARACTERS - 1) + "…")
}

private const val MAX_NOTE_CHARACTERS = 100
