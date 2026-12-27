package com.venusta.app.assistant

import android.net.Uri
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.TransactionType
import com.venusta.app.invoice.InvoiceAnalysis
import com.venusta.app.invoice.ScannedRecordType

/** Turns a scanned invoice into a draft. Only a clean, balanced scan can be saved with one tap. */
/**
 * The account a scanned document was paid from, read from its payment line: "CASH" picks the cash
 * account, "VISA ***** 4821" an account named Visa. With no clear match, the first active account.
 */
internal fun photoAccount(paymentMethod: String, accounts: List<FinancialAccount>): FinancialAccount? {
    val active = accounts.filter { it.active }
    val method = paymentMethod.lowercase()
    fun named(word: String) = active.firstOrNull { Regex("\\b${Regex.escape(word)}\\b").containsMatchIn(it.name.lowercase()) }
    val brand = Regex("\\b(visa|mastercard|amex|maestro|rupay|paypal)\\b").find(method)?.value
    val match = when {
        Regex("\\b(cash|barzahlung|bar bezahlt)\\b|^bar\\b").containsMatchIn(method) ->
            active.firstOrNull { it.type == FinancialAccountType.CASH }
        brand != null -> named(brand)
            ?: active.filter { it.type == FinancialAccountType.CREDIT_CARD }.singleOrNull()?.takeIf { "credit" in method }
        "credit" in method -> active.filter { it.type == FinancialAccountType.CREDIT_CARD }.singleOrNull()
        else -> null
    }
    return match ?: active.firstOrNull()
}

internal fun invoiceDraft(analysis: InvoiceAnalysis, uri: Uri?, state: FinanceState): AssistantEntryDraft {
    val account = photoAccount(analysis.paymentMethod, state.financialAccounts)
    val type = if (analysis.suggestedRecordType == ScannedRecordType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
    val warnings = buildList {
        addAll(analysis.warnings)
        if (!analysis.balancesExactly) add("The items do not add up to the printed total.")
        if (analysis.suggestedRecordType !in setOf(ScannedRecordType.EXPENSE, ScannedRecordType.INCOME)) {
            add("This looks like a ${analysis.suggestedRecordType.label.lowercase()}, not a plain expense or income.")
        }
        if (account == null) add("There is no active account.")
    }.distinct()
    val categories = analysis.lines.map { it.category }.distinctBy { it.lowercase() }
    return AssistantEntryDraft(
        source = AssistantEntrySource.PHOTO, type = type, amountMinor = analysis.totalMinor,
        category = categories.singleOrNull() ?: "Mixed", accountId = account?.id.orEmpty(), accountName = account?.name.orEmpty(),
        date = analysis.date, note = analysis.merchant, paymentMethod = analysis.paymentMethod,
        minuteOfDay = analysis.transactionMinuteOfDay, lines = analysis.lines, imageUri = uri,
        warnings = warnings, totalCrossChecked = analysis.totalCrossChecked, analysis = analysis
    )
}
