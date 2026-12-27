package com.venusta.app.assistant

import com.venusta.app.data.Budget
import com.venusta.app.data.FinanceState
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.ScheduleIntervalUnit
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.TransactionType
import com.venusta.app.data.expenseCategories
import com.venusta.app.data.incomeCategories
import com.venusta.app.invoice.InvoiceCategories
import com.venusta.app.ledger.accountCurrency
import com.venusta.app.ledger.availableExpenseCategories
import com.venusta.app.ledger.loanBalanceWithAccruedInterest
import com.venusta.app.ledger.money
import com.venusta.app.ledger.referenceCurrency
import java.time.LocalDate
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * New records from the chat. Venusta checks every value and prepares a card; only the user's tap saves it.
 * [asked] remembers a question already sent back to the model, so the same answer is accepted the second time.
 */
internal class AssistantAddTools(private val state: FinanceState, private val today: LocalDate, private val asked: MutableSet<String>) {
    /** Prepares one expense or income.  */
    fun addEntry(args: JSONObject, type: TransactionType): AssistantToolResult {
        args.requireOnly("amount", "category", "account", "date", "note")
        val amount = requiredEntryAmount(args)
        val allowed = if (type == TransactionType.EXPENSE) state.availableExpenseCategories()
        else (incomeCategories + state.categories.filter { it.active && it.type == TransactionType.INCOME }.map { it.name }).distinctBy { it.lowercase() }
        val named = args.optionalReference("category")?.trim() ?: throw ToolContractException(
            "MISSING_ARGUMENT", "category is required.", "Pick the closest of: ${allowed.take(30).joinToString()}."
        )
        // Small models settle for Other, even when the note says enough or the user names a category. Ask once per entry for a real name.
        val fromNote = if (named.equals("Other", true) && type == TransactionType.EXPENSE)
            args.optionalReference("note")?.let { InvoiceCategories.categoryForTitle(it, allowed) }?.takeUnless { it.equals("Other", true) } else null
        if (named.equals("Other", true) && fromNote == null && asked.add("other|$type|$amount")) throw ToolContractException(
            "VAGUE_CATEGORY", "Other says little about this entry.",
            "Call the tool again now, with the category the user named, or a short new name for this kind of entry, such as Music. Do not ask the user. Send Other again only if the user asked for Other."
        )
        val known = try {
            fromNote ?: resolveReference("category", named, allowed.map { it to it }).second
        } catch (error: ToolContractException) {
            // "Groceries" is Food. A name nothing matches becomes a proposal the user accepts or replaces on the card.
            val otherType = if (type == TransactionType.EXPENSE) incomeCategories else expenseCategories
            if (error.code != "NOT_FOUND" || otherType.any { it.equals(named, true) } || !Regex("[\\p{L}\\d &/-]{2,40}").matches(named)) throw error
            if (type == TransactionType.EXPENSE) InvoiceCategories.categoryForTitle(named, allowed) else null
        }
        val category = known ?: "Other"
        val proposed = if (known == null) named.replaceFirstChar(Char::uppercase) else null
        val (account, accountWarning) = entryAccount(args, state)
        val date = entryDate(args, today)
        val note = args.optionalReference("note")?.take(160).orEmpty()
        val warnings = buildList {
            state.transactions.firstOrNull {
                it.type == type && it.amountMinor == amount && it.epochDay == date.toEpochDay() && it.category.equals(category, true)
            }?.let { add("A ${category.lowercase()} entry of the same amount already exists on $date. Check that this is not a duplicate.") }
            accountWarning?.let(::add)
        }
        val draft = AssistantEntryDraft(
            source = AssistantEntrySource.CHAT, type = type, amountMinor = amount, category = category,
            accountId = account.id, accountName = account.name, date = date, note = note, warnings = warnings,
            suggestedNewCategory = proposed
        )
        return cardResult(if (type == TransactionType.INCOME) "add_income" else "add_expense", JSONObject()
            .put("type", type.name).put("amount", toolMoney(amount, referenceCurrency(state, account.id))).put("category", proposed?.let { "$it (new; the user confirms it on the card)" } ?: category)
            .put("account", account.name).put("date", date.toString()).put("note", note), draft)
    }

    /** Prepares one loan: money borrowed or lent is debt, never income or spending. The user confirms on a card. */
    fun addLoan(args: JSONObject): AssistantToolResult {
        args.requireOnly("direction", "person", "amount", "account", "date", "due", "months", "note")
        val directionWord = args.optionalReference("direction") ?: throw ToolContractException(
            "MISSING_ARGUMENT", "direction is required.", "Send direction=BORROWED if the user received the money, or LENT if the user gave it."
        )
        val direction = when (directionWord.uppercase()) {
            "BORROWED", "BORROW", "OWE", "I_OWE" -> LoanDirection.BORROWED
            "LENT", "LEND", "LOANED", "OWED_TO_ME" -> LoanDirection.LENT
            else -> throw ToolContractException("INVALID_ENUM", "direction '$directionWord' is not valid.", "Use direction=BORROWED or direction=LENT.")
        }
        val counterparty = args.optionalReference("person")?.take(80) ?: throw ToolContractException(
            "MISSING_ARGUMENT", "person is required.", "Send the person or lender the user named, or ask the user with a clarification.", retryable = false
        )
        val amount = requiredEntryAmount(args)
        val (account, accountWarning) = entryAccount(args, state)
        val date = entryDate(args, today)
        val due = args.optionalDate("due")
        val months = if (args.has("months") && !args.isNull("months")) args.optionalBoundedInt("months", 1, 1, 1_200) else null
        val dueDate = due ?: months?.let { date.plusMonths(it.toLong()) } ?: throw ToolContractException(
            "MISSING_ARGUMENT", "due or months is required.", "If the user said when it will be repaid, send months or due. Otherwise ask the user when the loan will be repaid.", retryable = false
        )
        if (!dueDate.isAfter(date)) throw ToolContractException("INVALID_ARGUMENT", "due $dueDate is not after the loan date $date.", "Send a repayment date after the loan date.")
        val note = args.optionalReference("note")?.take(160).orEmpty()
        val warnings = listOfNotNull(accountWarning) + listOfNotNull(
            state.loans.firstOrNull { it.counterparty.equals(counterparty, true) && it.direction == direction && it.principalMinor == amount && it.startEpochDay == date.toEpochDay() }
                ?.let { "A loan with $counterparty for the same amount already starts on $date. Check that this is not a duplicate." }
        )
        val draft = AssistantEntryDraft(
            source = AssistantEntrySource.CHAT,
            type = if (direction == LoanDirection.BORROWED) TransactionType.INCOME else TransactionType.EXPENSE,
            amountMinor = amount, category = "Loan", accountId = account.id, accountName = account.name, date = date, note = note,
            warnings = warnings, loan = AssistantLoanTerms(direction, counterparty, dueDate)
        )
        return cardResult("add_loan", JSONObject().put("direction", direction.name).put("person", counterparty)
            .put("amount", toolMoney(amount, referenceCurrency(state, account.id))).put("account", account.name)
            .put("date", date.toString()).put("due", dueDate.toString()).put("note", note), draft)
    }

    /** Money moved between two of the user's own accounts: neither income nor spending. */
    fun addTransfer(args: JSONObject): AssistantToolResult {
        args.requireOnly("amount", "from", "to", "received", "date", "note")
        val amount = requiredEntryAmount(args)
        fun account(key: String, meaning: String) = args.optionalReference(key)?.let { resolveAccount(state, it) } ?: throw ToolContractException(
            "MISSING_ARGUMENT", "$key is required.", "Send $key as the account the money $meaning, such as $key=\"${state.financialAccounts.firstOrNull { it.active }?.name ?: "Bank"}\"."
        )
        listOf("from", "to").forEach { key ->
            val name = args.optionalReference(key) ?: return@forEach
            if (state.loans.any { it.counterparty.equals(name, true) } && state.financialAccounts.none { it.name.equals(name, true) }) throw ToolContractException(
                "WRONG_TOOL", "'$name' is a person with a loan, not an account.", "For money paid back on that loan, call add_loan_payment with person=\"$name\"."
            )
        }
        val from = account("from", "left")
        val to = account("to", "went into")
        if (from.id == to.id) throw ToolContractException("INVALID_ARGUMENT", "from and to are the same account.", "Send two different accounts.")
        val sentIn = accountCurrency(state, from)
        val receivedIn = accountCurrency(state, to)
        val received = if (sentIn == receivedIn) null else args.optionalAmount("received")?.takeIf { it in 1L..MAX_ENTRY_MINOR } ?: throw ToolContractException(
            "MISSING_ARGUMENT", "${from.name} holds $sentIn and ${to.name} holds $receivedIn, so received is required.",
            "Ask the user how much $receivedIn arrived in ${to.name}. Never calculate it from a rate you know.", retryable = false
        )
        val date = entryDate(args, today)
        val note = args.optionalReference("note")?.take(160).orEmpty()
        val warnings = listOfNotNull(state.transfers.firstOrNull {
            it.fromAccount == from.id && it.toAccount == to.id && it.amountMinor == amount && it.epochDay == date.toEpochDay()
        }?.let { "The same transfer already exists on $date. Check that this is not a duplicate." })
        val draft = AssistantEntryDraft(
            source = AssistantEntrySource.CHAT, type = TransactionType.EXPENSE, amountMinor = amount, category = "Transfer",
            accountId = from.id, accountName = from.name, date = date, note = note, warnings = warnings,
            toAccountId = to.id, toAccountName = to.name, receivedMinor = received
        )
        return cardResult("add_transfer", JSONObject().put("amount", toolMoney(amount, referenceCurrency(state, from.id)))
            .put("received", received?.let { toolMoney(it, receivedIn) }).put("from", from.name).put("to", to.name).put("date", date.toString()), draft)
    }

    /** A payment on an existing loan: paying back what the user borrowed, or getting back what they lent. */
    fun addLoanPayment(args: JSONObject): AssistantToolResult {
        args.requireOnly("person", "amount", "account", "date", "note")
        val person = args.optionalReference("person") ?: throw ToolContractException(
            "MISSING_ARGUMENT", "person is required.", "Send the person on the loan: ${state.loans.take(12).joinToString { it.counterparty }.ifBlank { "there are no loans" }}."
        )
        val loanId = resolveReference("loan", person, state.loans.map { it.id to it.counterparty }).first
        val loan = state.loans.first { it.id == loanId }
        val amount = requiredEntryAmount(args)
        val date = entryDate(args, today)
        val outstanding = loanBalanceWithAccruedInterest(loan, state, date)
        if (outstanding <= 0L) throw ToolContractException(
            "NOTHING_OWED", "The loan with ${loan.counterparty} is already paid off.", "Give a final answer saying so.", retryable = false
        )
        if (amount > outstanding) throw ToolContractException(
            "OUT_OF_RANGE", "${toolMoney(amount, referenceCurrency(state, loan.account))} is more than the ${toolMoney(outstanding, referenceCurrency(state, loan.account))} still owed.",
            "Ask the user to check the amount with a clarification.", retryable = false
        )
        val account = args.optionalReference("account")?.let { resolveAccount(state, it) }
            ?: state.financialAccounts.firstOrNull { it.id == loan.account && it.active }
            ?: entryAccount(args, state).first
        val draft = AssistantEntryDraft(
            source = AssistantEntrySource.CHAT,
            type = if (loan.direction == LoanDirection.BORROWED) TransactionType.EXPENSE else TransactionType.INCOME,
            amountMinor = amount, category = "Loan", accountId = account.id, accountName = account.name, date = date,
            note = args.optionalReference("note")?.take(160).orEmpty(),
            loanPayment = AssistantLoanPaymentTerms(loan.id, loan.counterparty, loan.direction)
        )
        return cardResult("add_loan_payment", JSONObject().put("person", loan.counterparty)
            .put("direction", if (loan.direction == LoanDirection.BORROWED) "you pay back" else "you are paid back")
            .put("amount", toolMoney(amount, referenceCurrency(state, loan.account))).put("account", account.name).put("date", date.toString())
            .put("stillOwedBefore", toolMoney(outstanding, referenceCurrency(state, loan.account))), draft)
    }

    /** Money put into an investment: an existing one when the name matches, otherwise a new one. */
    fun addInvestment(args: JSONObject): AssistantToolResult {
        args.requireOnly("name", "amount", "account", "date", "note")
        val name = args.optionalReference("name")?.take(80) ?: throw ToolContractException(
            "MISSING_ARGUMENT", "name is required.", "Send the investment's name, such as name=\"${state.investments.firstOrNull()?.name ?: "Index fund"}\"."
        )
        val open = state.investments.filterNot { it.archived }
        val matches = open.filter { it.name.equals(name, true) }.ifEmpty { open.filter { nameMatches(name, it.id, it.name) } }
        if (matches.size > 1) throw ToolContractException(
            "AMBIGUOUS_REFERENCE", "'$name' matches more than one investment: ${matches.take(8).joinToString { it.name }}.", "Retry with one exact investment name."
        )
        val existing = matches.singleOrNull()
        val amount = requiredEntryAmount(args)
        val (account, accountWarning) = entryAccount(args, state)
        val date = entryDate(args, today)
        val draft = AssistantEntryDraft(
            source = AssistantEntrySource.CHAT, type = TransactionType.EXPENSE, amountMinor = amount, category = "Investment",
            accountId = account.id, accountName = account.name, date = date, note = args.optionalReference("note")?.take(160).orEmpty(),
            warnings = listOfNotNull(accountWarning), investment = AssistantInvestmentTerms(existing?.id, existing?.name ?: name)
        )
        return cardResult("add_investment", JSONObject().put("investment", existing?.name ?: name).put("new", existing == null)
            .put("amount", toolMoney(amount, state.currencyCode)).put("account", account.name).put("date", date.toString()), draft)
    }

    fun addSharedExpense(args: JSONObject): AssistantToolResult {
        args.requireOnly("group", "title", "amount", "paid_by", "split_between", "category", "account", "date", "note")
        val group = findGroup(state, args.optionalReference("group") ?: throw ToolContractException(
            "MISSING_ARGUMENT", "group is required.", "Send the group name: ${state.groups.joinToString { it.name }.ifBlank { "there are no groups yet" }}."
        ))
        val amount = requiredEntryAmount(args)
        val title = args.optionalReference("title")?.take(160) ?: throw ToolContractException("MISSING_ARGUMENT", "title is required.", "Send what it was for, such as title=\"Dinner\".")
        val paidBy = args.optionalReference("paid_by")?.let { memberName(group, it, state) } ?: group.members.firstOrNull { it.equals(state.ownerName, true) || it.equals("you", true) || it.equals("me", true) } ?: group.members.first()
        val split = when (val raw = args.opt("split_between")) {
            is JSONArray -> (0 until raw.length()).map { memberName(group, raw.getString(it), state) }
            is String -> raw.split(',').filter { it.isNotBlank() }.map { memberName(group, it, state) }
            else -> group.members
        }.distinct().ifEmpty { group.members }
        val user = group.members.firstOrNull { it.equals(state.ownerName, true) || it.equals("you", true) || it.equals("me", true) }
        // Small models read "split with Alex" as Alex alone, which would make Alex owe all of it.
        if (user != null && paidBy == user && user !in split && asked.add("split|${group.id}|$amount|${split.sorted()}")) throw ToolContractException(
            "USER_NOT_IN_SPLIT", "split_between leaves out the user, who paid.",
            "\"Split with Alex\" means me and Alex. Call the tool again now with \"me\" in split_between. Send the same list again only if the user said the others pay all of it."
        )
        val date = entryDate(args, today)
        val (account, _) = entryAccount(args, state)
        val item = SharedExpense(
            id = UUID.randomUUID().toString(), title = title, amountMinor = amount, paidBy = paidBy, participants = split,
            epochDay = date.toEpochDay(), note = args.optionalReference("note")?.take(2_000).orEmpty(),
            category = args.optionalReference("category")?.let { categoryName(state, it) } ?: "Other", account = account.id
        )
        val money = { minor: Long -> money(minor, state.currencyCode) }
        val rows = listOf(
            AssistantChangeRow("Amount", null, money(amount)), AssistantChangeRow("Paid by", null, paidBy),
            AssistantChangeRow("Split", null, "${split.joinToString()} · ${money(amount / split.size)} each"),
            AssistantChangeRow("Account", null, account.name), AssistantChangeRow("Date", null, date.toString())
        )
        return changeResult(today, "add_shared_expense", AssistantRecordChange(AssistantChangeAction.ADD, "Shared expense", "$title · ${group.name} · ${money(amount)}", rows,
            LedgerCommand.SaveSharedEntry(group.id, item)))
    }

    fun addSettlement(args: JSONObject): AssistantToolResult {
        args.requireOnly("group", "from", "to", "amount", "date")
        val group = findGroup(state, args.optionalReference("group") ?: throw ToolContractException("MISSING_ARGUMENT", "group is required.", "Send the group name."))
        val from = memberName(group, args.optionalReference("from") ?: throw ToolContractException("MISSING_ARGUMENT", "from is required.", "Send who paid."), state)
        val to = memberName(group, args.optionalReference("to") ?: throw ToolContractException("MISSING_ARGUMENT", "to is required.", "Send who received it."), state)
        if (from == to) throw ToolContractException("INVALID_ARGUMENT", "from and to are the same person.", "Send two different members.")
        val amount = requiredEntryAmount(args)
        val date = entryDate(args, today)
        val item = Settlement(UUID.randomUUID().toString(), from, to, amount, date.toEpochDay())
        val money = money(amount, state.currencyCode)
        return changeResult(today, "add_settlement", AssistantRecordChange(AssistantChangeAction.ADD, "Settlement", "$from → $to · ${group.name} · $money",
            listOf(AssistantChangeRow("Amount", null, money), AssistantChangeRow("Date", null, date.toString())), LedgerCommand.SaveSettlement(group.id, item)))
    }

    fun addSchedule(args: JSONObject): AssistantToolResult {
        args.requireOnly("title", "amount", "category", "account", "repeats", "first_due", "note")
        val title = args.optionalReference("title")?.take(160) ?: throw ToolContractException("MISSING_ARGUMENT", "title is required.", "Send the bill's name, such as title=\"Internet\".")
        val amount = requiredEntryAmount(args)
        val (count, unit) = when (args.optionalReference("repeats")?.lowercase() ?: "monthly") {
            "monthly", "month", "every month" -> 1 to ScheduleIntervalUnit.MONTHS
            "quarterly", "quarter" -> 3 to ScheduleIntervalUnit.MONTHS
            "yearly", "annual", "annually", "year" -> 1 to ScheduleIntervalUnit.YEARS
            "weekly", "week" -> 1 to ScheduleIntervalUnit.WEEKS
            else -> throw ToolContractException("INVALID_ENUM", "repeats is not valid.", "Send repeats=monthly, quarterly, yearly or weekly.")
        }
        val firstDue = args.optionalDate("first_due") ?: today.plusMonths(1)
        val (account, _) = entryAccount(args, state)
        val item = ScheduledPayment(
            id = UUID.randomUUID().toString(), title = title, amountMinor = amount,
            category = args.optionalReference("category")?.let { categoryName(state, it) } ?: "Bills", account = account.id,
            startEpochDay = firstDue.toEpochDay(), intervalCount = count, intervalUnit = unit, note = args.optionalReference("note")?.take(2_000).orEmpty()
        )
        val money = money(amount, referenceCurrency(state, account.id))
        return changeResult(today, "add_schedule", AssistantRecordChange(AssistantChangeAction.ADD, "Scheduled payment", "$title · $money", listOf(
            AssistantChangeRow("Amount", null, money), AssistantChangeRow("Repeats", null, args.optionalReference("repeats")?.lowercase() ?: "monthly"),
            AssistantChangeRow("First due", null, firstDue.toString()), AssistantChangeRow("Account", null, account.name)
        ), LedgerCommand.SaveSchedule(item)))
    }

    fun setBudget(args: JSONObject): AssistantToolResult {
        args.requireOnly("category", "amount")
        val category = args.optionalReference("category")?.let { categoryName(state, it) }
            ?: throw ToolContractException("MISSING_ARGUMENT", "category is required.", "Send the category, such as category=\"Food\".")
        val amount = requiredEntryAmount(args)
        val old = state.budgets.firstOrNull { it.category.equals(category, true) }
        val item = Budget(old?.category ?: category, amount)
        val money = { minor: Long -> money(minor, state.currencyCode) }
        val change = if (old == null) AssistantRecordChange(AssistantChangeAction.ADD, "Budget", "$category · ${money(amount)} a month",
            listOf(AssistantChangeRow("Monthly limit", null, money(amount))), LedgerCommand.SaveBudget(null, item))
        else {
            if (old.monthlyLimitMinor == amount) throw ToolContractException("NO_CHANGE", "The ${old.category} budget is already ${money(amount)}.", "Reply final; nothing needs to change.", retryable = false)
            AssistantRecordChange(AssistantChangeAction.EDIT, "Budget", "${old.category} budget",
                listOf(AssistantChangeRow("Monthly limit", money(old.monthlyLimitMinor), money(amount))), LedgerCommand.SaveBudget(old.category, item))
        }
        return changeResult(today, "set_budget", change)
    }

}
