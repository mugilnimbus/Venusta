package com.venusta.app.invoice

import java.time.LocalDate
import java.util.UUID

enum class CategorySuggestionSource { EXISTING_HISTORY, LOCAL_RULE, ON_DEVICE_LLM, USER_REVIEW }

enum class ScannedRecordType(val label: String) {
    EXPENSE("Expense"), INCOME("Income"), LOAN("Loan or lending"), SUBSCRIPTION("Subscription / scheduled payment"),
    TRANSFER("Transfer between accounts"), OTHER("Other")
}

data class InvoiceLineCandidate(
    val id: String = UUID.randomUUID().toString(),
    val description: String,
    val amountMinor: Long,
    val category: String,
    val confidence: Float,
    val categoryReason: String,
    val source: CategorySuggestionSource,
    val suggestedNewCategory: String? = null
)

data class InvoiceAnalysis(
    val merchant: String,
    val date: LocalDate,
    val totalMinor: Long,
    val lines: List<InvoiceLineCandidate>,
    val rawText: String,
    val warnings: List<String> = emptyList(),
    val suggestedRecordType: ScannedRecordType = ScannedRecordType.EXPENSE,
    val recordTypeConfidence: Float = .65f,
    val recordTypeReason: String = "A merchant invoice is normally an expense",
    val transactionMinuteOfDay: Int? = null,
    val paymentMethod: String = "",
    /** The document itself shows money coming in: a "+" amount or "payment received". The model cannot overrule it. */
    val incomePrinted: Boolean = false,
    /** The vision model and OCR read the photo independently and found the same total. */
    val totalCrossChecked: Boolean = false,
    val dateDetected: Boolean = true,
    /** The total is printed on the invoice, not worked out from the items. A worked-out total always balances, so it proves nothing. */
    val totalPrinted: Boolean = true,
    /** No total could be read, two reads disagree on it, or only one could read it. The user confirms it before the invoice is saved. */
    val totalUnconfirmed: Boolean = false,
    /** The invoice prints a total before savings, but the amount paid was not found. */
    val paidTotalMissing: Boolean = false,
    /** The items reach that total before savings exactly, so every item was read. */
    val itemsReachSavingsTotal: Boolean = false
) {
    val allocatedMinor: Long get() = lines.sumOf { it.amountMinor }
    val balancesExactly: Boolean get() = totalMinor > 0 && allocatedMinor == totalMinor
}

data class CategoryHistoryExample(val description: String, val category: String)
