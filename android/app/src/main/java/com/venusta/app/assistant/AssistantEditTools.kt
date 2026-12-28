package com.venusta.app.assistant

import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName
import com.venusta.app.ledger.homeCurrency
import com.venusta.app.ledger.ProposedLoanPayment
import com.venusta.app.ledger.splitLoanPayment
import com.venusta.app.ledger.money
import com.venusta.app.ledger.referenceCurrency
import java.time.LocalDate
import org.json.JSONObject

/** Changes and deletions of saved records. Each becomes a card; the user confirms it, and Undo stays on it until the chat is cleared. */
internal class AssistantEditTools(private val state: FinanceState, private val today: LocalDate) {
    /** Changes chosen fields of one saved record. Fields left out stay as they are. */
    fun editEntry(args: JSONObject): AssistantToolResult {
        args.requireOnly("ref", "amount", "category", "account", "date", "note", "title", "from", "to", "person", "paid_by", "active")
        val ref = requireRef(args)
        val prefix = ref.substringBefore(':')
        val key = ref.substringAfter(':', "")
        val amount = args.optionalAmount("amount")?.also {
            if (it <= 0L || it > MAX_ENTRY_MINOR) throw ToolContractException("INVALID_ARGUMENT", "amount must be more than zero.", "Send the new amount as a positive number.")
        }
        val date = if (args.has("date")) entryDate(args, today) else null
        val note = args.optionalReference("note")?.take(2_000)
        val account = args.optionalReference("account")?.let { resolveAccount(state, it) }
        val category = args.optionalReference("category")?.let { categoryName(state, it) }
        val rows = mutableListOf<AssistantChangeRow>()
        fun <T> row(label: String, before: T, after: T, text: (T) -> String = { it.toString() }) {
            if (before != after) rows += AssistantChangeRow(label, text(before), text(after))
        }
        val money = { minor: Long -> money(minor, recordCurrency(ref)) }
        val (what, subject, command) = when (prefix) {
            "personal" -> {
                val t = state.transactions.firstOrNull { it.id == key } ?: unknownRef(ref)
                if (amount != null && t.lineItems.isNotEmpty() && amount != t.amountMinor) throw ToolContractException(
                    "NOT_ALLOWED", "This entry is split into items, so its amount comes from them.", "Give a final answer: the user changes the items in the app.", retryable = false
                )
                val after = t.copy(
                    amountMinor = amount ?: t.amountMinor, category = category ?: t.category, account = account?.id ?: t.account,
                    epochDay = date?.toEpochDay() ?: t.epochDay, note = note ?: t.note
                )
                row("Amount", t.amountMinor, after.amountMinor, money); row("Category", t.category, after.category)
                row("Account", state.accountName(t.account), state.accountName(after.account)); row("Date", shownDay(t.epochDay), shownDay(after.epochDay))
                row("Note", t.note, after.note)
                Triple(if (t.type == TransactionType.INCOME) "Income" else "Expense", "${t.note.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: t.category} · ${money(t.amountMinor)} · ${shownDay(t.epochDay)}", LedgerCommand.SaveTransaction(after))
            }
            "transfer" -> {
                val t = state.transfers.firstOrNull { it.id == key } ?: unknownRef(ref)
                val from = args.optionalReference("from")?.let { resolveAccount(state, it) }
                val to = args.optionalReference("to")?.let { resolveAccount(state, it) }
                keepBothAmounts(t.receivedMinor, amount, from, to)
                val after = t.copy(amountMinor = amount ?: t.amountMinor, fromAccount = from?.id ?: t.fromAccount, toAccount = to?.id ?: t.toAccount,
                    epochDay = date?.toEpochDay() ?: t.epochDay, note = note ?: t.note)
                if (after.fromAccount == after.toAccount) throw ToolContractException("INVALID_ARGUMENT", "from and to would be the same account.", "Send two different accounts.")
                row("Amount", t.amountMinor, after.amountMinor, money); row("From", state.accountName(t.fromAccount), state.accountName(after.fromAccount))
                row("To", state.accountName(t.toAccount), state.accountName(after.toAccount)); row("Date", shownDay(t.epochDay), shownDay(after.epochDay)); row("Note", t.note, after.note)
                Triple("Transfer", "${state.accountName(t.fromAccount)} → ${state.accountName(t.toAccount)} · ${money(t.amountMinor)}", LedgerCommand.SaveTransfer(after))
            }
            "loan-payment" -> {
                val p = state.loanPayments.firstOrNull { it.id == key } ?: unknownRef(ref)
                val loan = state.loans.firstOrNull { it.id == p.loanId } ?: unknownRef(ref)
                keepBothAmounts(p.accountAmountMinor, amount, account)
                val total = amount ?: p.amountMinor
                val day = date ?: LocalDate.ofEpochDay(p.epochDay)
                // The lender's split stays when neither the amount nor the date changes.
                val parts = if (total == p.amountMinor && day.toEpochDay() == p.epochDay) ProposedLoanPayment(p.principalMinor, p.interestMinor)
                    else splitLoanPayment(loan, state.copy(loanPayments = state.loanPayments - p), total, day)
                val after = p.copy(amountMinor = total, principalMinor = parts.principalMinor, interestMinor = parts.interestMinor, account = account?.id ?: p.account,
                    epochDay = day.toEpochDay(), note = note ?: p.note)
                row("Amount", p.amountMinor, after.amountMinor, money); row("Interest", p.interestMinor, after.interestMinor, money)
                row("Account", state.accountName(p.account), state.accountName(after.account)); row("Date", shownDay(p.epochDay), shownDay(after.epochDay)); row("Note", p.note, after.note)
                Triple("Loan payment", "${loan.counterparty} · ${money(p.amountMinor)} · ${shownDay(p.epochDay)}", LedgerCommand.SaveLoanPayment(after))
            }
            "loan" -> {
                val loan = state.loans.firstOrNull { it.id == key } ?: unknownRef(ref)
                if (amount != null || date != null || account != null) throw ToolContractException(
                    "NOT_ALLOWED", "A loan's amount, account and dates change its whole repayment plan.",
                    "Give a final answer: only the person and note change here; the rest changes under Loans in the app.", retryable = false
                )
                val after = loan.copy(counterparty = args.optionalReference("person")?.take(120) ?: loan.counterparty, note = note ?: loan.note)
                row("Person", loan.counterparty, after.counterparty); row("Note", loan.note, after.note)
                Triple("Loan", "${loan.counterparty} · ${money(loan.principalMinor)}", LedgerCommand.SaveLoanDetails(after))
            }
            "investment" -> {
                val e = state.investmentEntries.firstOrNull { it.id == key } ?: unknownRef(ref)
                val name = state.investments.firstOrNull { it.id == e.investmentId }?.name ?: "Investment"
                keepBothAmounts(e.accountAmountMinor, amount, account)
                val after = e.copy(amountMinor = amount ?: e.amountMinor, epochDay = date?.toEpochDay() ?: e.epochDay, note = note ?: e.note,
                    personalAccountId = if (e.personalAccountId != null && account != null) account.id else e.personalAccountId)
                row("Amount", e.amountMinor, after.amountMinor, money); row("Date", shownDay(e.epochDay), shownDay(after.epochDay)); row("Note", e.note, after.note)
                row("Account", e.personalAccountId?.let { state.accountName(it) }.orEmpty(), after.personalAccountId?.let { state.accountName(it) }.orEmpty())
                Triple("Investment entry", "$name · ${money(e.amountMinor)} · ${shownDay(e.epochDay)}", LedgerCommand.SaveInvestmentEntry(after))
            }
            "group" -> {
                val group = state.groups.firstOrNull { it.id == key.substringBefore(':') } ?: unknownRef(ref)
                val e = group.expenses.firstOrNull { it.id == key.substringAfter(':') } ?: unknownRef(ref)
                val paidBy = args.optionalReference("paid_by")?.let { memberName(group, it, state) } ?: e.paidBy
                keepBothAmounts(e.accountAmountMinor, amount, paidBy.takeIf { it != e.paidBy })
                val after = e.copy(title = args.optionalReference("title")?.take(160) ?: e.title, amountMinor = amount ?: e.amountMinor, category = category ?: e.category,
                    epochDay = date?.toEpochDay() ?: e.epochDay, note = note ?: e.note,
                    paidBy = paidBy)
                row("Title", e.title, after.title); row("Amount", e.amountMinor, after.amountMinor, money); row("Category", e.category, after.category)
                row("Paid by", e.paidBy, after.paidBy); row("Date", shownDay(e.epochDay), shownDay(after.epochDay)); row("Note", e.note, after.note)
                Triple("Shared expense", "${e.title} · ${group.name} · ${money(e.amountMinor)}", LedgerCommand.SaveSharedEntry(group.id, after))
            }
            "settlement" -> {
                val group = state.groups.firstOrNull { it.id == key.substringBefore(':') } ?: unknownRef(ref)
                val s = group.settlements.firstOrNull { it.id == key.substringAfter(':') } ?: unknownRef(ref)
                keepBothAmounts(s.accountAmountMinor, amount)
                val after = s.copy(amountMinor = amount ?: s.amountMinor, epochDay = date?.toEpochDay() ?: s.epochDay)
                row("Amount", s.amountMinor, after.amountMinor, money); row("Date", shownDay(s.epochDay), shownDay(after.epochDay))
                Triple("Settlement", "${s.from} → ${s.to} · ${group.name} · ${money(s.amountMinor)}", LedgerCommand.SaveSettlement(group.id, after))
            }
            "schedule" -> {
                val s = state.scheduledPayments.firstOrNull { it.id == key } ?: unknownRef(ref)
                val active = args.optionalReference("active")?.lowercase()?.let { it in setOf("true", "yes", "on", "active", "resume") }
                val after = s.copy(title = args.optionalReference("title")?.take(160) ?: s.title, amountMinor = amount ?: s.amountMinor, category = category ?: s.category,
                    account = account?.id ?: s.account, note = note ?: s.note, active = active ?: s.active)
                row("Title", s.title, after.title); row("Amount", s.amountMinor, after.amountMinor, money); row("Category", s.category, after.category)
                row("Account", state.accountName(s.account), state.accountName(after.account)); row("Note", s.note, after.note)
                row("Status", s.active, after.active) { if (it) "active" else "paused" }
                Triple("Scheduled payment", "${s.title} · ${money(s.amountMinor)}", LedgerCommand.SaveSchedule(after))
            }
            "budget" -> {
                val b = state.budgets.firstOrNull { it.category.equals(key, true) } ?: unknownRef(ref)
                val after = b.copy(category = category ?: b.category, monthlyLimitMinor = amount ?: b.monthlyLimitMinor)
                row("Category", b.category, after.category); row("Monthly limit", b.monthlyLimitMinor, after.monthlyLimitMinor, money)
                Triple("Budget", "${b.category} · ${money(b.monthlyLimitMinor)} a month", LedgerCommand.SaveBudget(b.category, after))
            }
            else -> unknownRef(ref)
        }
        if (rows.isEmpty()) throw ToolContractException(
            "NO_CHANGE", "Nothing would change.", "Send the ref and only the fields the user wants changed, with their new values."
        )
        return changeResult(today, "edit_entry", AssistantRecordChange(AssistantChangeAction.EDIT, what, subject, rows, command))
    }

    /** An entry between two currencies has two real amounts, so none of [changes] can change one side alone. */
    private fun keepBothAmounts(otherAmount: Long?, vararg changes: Any?) {
        if (otherAmount != null && changes.any { it != null }) throw ToolContractException(
            "NOT_ALLOWED", "This entry is between two currencies, so its amounts and accounts belong together.",
            "Give a final answer: the user changes them in the app, where both amounts show.", retryable = false
        )
    }

    /** Amounts of a record are in the currency of its account. Groups, investments and budgets use the home currency. */
    private fun recordCurrency(ref: String): String {
        val key = ref.substringAfter(':', "")
        val account = when (ref.substringBefore(':')) {
            "personal" -> state.transactions.firstOrNull { it.id == key }?.account
            "transfer" -> state.transfers.firstOrNull { it.id == key }?.fromAccount
            "loan" -> state.loans.firstOrNull { it.id == key }?.account
            "loan-payment" -> state.loanPayments.firstOrNull { it.id == key }?.let { payment -> state.loans.firstOrNull { it.id == payment.loanId }?.account }
            "schedule" -> state.scheduledPayments.firstOrNull { it.id == key }?.account
            else -> null
        }
        return account?.let { referenceCurrency(state, it) } ?: homeCurrency(state)
    }

    /** Prepares the removal of one saved record. The user confirms it on the card, and Undo brings it back. */
    fun deleteEntry(args: JSONObject): AssistantToolResult {
        args.requireOnly("ref")
        val ref = requireRef(args)
        val key = ref.substringAfter(':', "")
        val money = { minor: Long -> money(minor, recordCurrency(ref)) }
        fun rows(vararg pairs: Pair<String, String>) = pairs.filter { it.second.isNotBlank() }.map { AssistantChangeRow(it.first, it.second, null) }
        val warnings = mutableListOf<String>()
        val change = when (ref.substringBefore(':')) {
            "personal" -> state.transactions.firstOrNull { it.id == key }?.let { t ->
                if (t.scheduledPaymentId != null) warnings += "This payment was marked paid on a schedule; deleting it makes that due date unpaid again."
                AssistantRecordChange(AssistantChangeAction.DELETE, if (t.type == TransactionType.INCOME) "Income" else "Expense",
                    "${t.note.lineSequence().firstOrNull()?.takeIf { it.isNotBlank() } ?: t.category} · ${money(t.amountMinor)} · ${shownDay(t.epochDay)}",
                    rows("Amount" to money(t.amountMinor), "Category" to t.category, "Account" to state.accountName(t.account), "Date" to shownDay(t.epochDay)), LedgerCommand.Delete(ref))
            }
            "transfer" -> state.transfers.firstOrNull { it.id == key }?.let { t ->
                AssistantRecordChange(AssistantChangeAction.DELETE, "Transfer", "${state.accountName(t.fromAccount)} → ${state.accountName(t.toAccount)} · ${money(t.amountMinor)}",
                    rows("Amount" to money(t.amountMinor), "Date" to shownDay(t.epochDay)), LedgerCommand.Delete(ref))
            }
            "loan" -> state.loans.firstOrNull { it.id == key }?.let { loan ->
                val payments = state.loanPayments.count { it.loanId == loan.id }
                if (payments > 0) warnings += "This also removes its $payments payment${if (payments == 1) "" else "s"}."
                AssistantRecordChange(AssistantChangeAction.DELETE, "Loan", "${loan.counterparty} · ${money(loan.principalMinor)}",
                    rows("Amount" to money(loan.principalMinor), "Started" to shownDay(loan.startEpochDay)), LedgerCommand.Delete(ref))
            }
            "loan-payment" -> state.loanPayments.firstOrNull { it.id == key }?.let { p ->
                val loan = state.loans.firstOrNull { it.id == p.loanId }
                AssistantRecordChange(AssistantChangeAction.DELETE, "Loan payment", "${loan?.counterparty ?: "Loan"} · ${money(p.amountMinor)} · ${shownDay(p.epochDay)}",
                    rows("Amount" to money(p.amountMinor), "Date" to shownDay(p.epochDay)), LedgerCommand.Delete(ref))
            }
            "investment" -> state.investmentEntries.firstOrNull { it.id == key }?.let { e ->
                val name = state.investments.firstOrNull { it.id == e.investmentId }?.name ?: "Investment"
                AssistantRecordChange(AssistantChangeAction.DELETE, "Investment entry", "$name · ${money(e.amountMinor)} · ${shownDay(e.epochDay)}",
                    rows("Type" to e.type.label, "Amount" to money(e.amountMinor), "Date" to shownDay(e.epochDay)), LedgerCommand.Delete(ref))
            }
            "group" -> state.groups.firstOrNull { it.id == key.substringBefore(':') }?.let { group ->
                group.expenses.firstOrNull { it.id == key.substringAfter(':') }?.let { e ->
                    AssistantRecordChange(AssistantChangeAction.DELETE, "Shared expense", "${e.title} · ${group.name} · ${money(e.amountMinor)}",
                        rows("Amount" to money(e.amountMinor), "Paid by" to e.paidBy, "Date" to shownDay(e.epochDay)), LedgerCommand.Delete(ref))
                }
            }
            "settlement" -> state.groups.firstOrNull { it.id == key.substringBefore(':') }?.let { group ->
                group.settlements.firstOrNull { it.id == key.substringAfter(':') }?.let { s ->
                    AssistantRecordChange(AssistantChangeAction.DELETE, "Settlement", "${s.from} → ${s.to} · ${group.name} · ${money(s.amountMinor)}",
                        rows("Amount" to money(s.amountMinor), "Date" to shownDay(s.epochDay)), LedgerCommand.Delete(ref))
                }
            }
            "schedule" -> state.scheduledPayments.firstOrNull { it.id == key }?.let { s ->
                AssistantRecordChange(AssistantChangeAction.DELETE, "Scheduled payment", "${s.title} · ${money(s.amountMinor)}",
                    rows("Amount" to money(s.amountMinor), "Category" to s.category), LedgerCommand.Delete(ref))
            }
            "budget" -> state.budgets.firstOrNull { it.category.equals(key, true) }?.let { b ->
                AssistantRecordChange(AssistantChangeAction.DELETE, "Budget", "${b.category} · ${money(b.monthlyLimitMinor)} a month",
                    rows("Monthly limit" to money(b.monthlyLimitMinor)), LedgerCommand.Delete("budget:${b.category}"))
            }
            else -> null
        } ?: unknownRef(ref)
        return changeResult(today, "delete_entry", change, warnings)
    }

    private fun requireRef(args: JSONObject): String = (args.optionalReference("ref") ?: throw ToolContractException(
        "MISSING_ARGUMENT", "ref is required.",
        "This tool changes entries saved in the ledger: send the ref from find_activity or get_details, such as ref=\"transfer:...\". " +
            "A proposed card is not saved yet; to change it, call its add tool again with every value."
    )).let { ref -> if (ref.startsWith("transaction:")) "personal:" + ref.removePrefix("transaction:") else ref }

    private fun unknownRef(ref: String): Nothing = throw ToolContractException(
        "NOT_FOUND", "No entry has ref '$ref'.", "If the user means a card that is not saved yet, call its add tool again with the corrected values. Otherwise call find_activity and copy the ref; never invent one."
    )

    private fun shownDay(epochDay: Long) = LocalDate.ofEpochDay(epochDay).toString()
}
