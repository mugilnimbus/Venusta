package com.venusta.app

import com.venusta.app.data.FinanceState
import com.venusta.app.data.LedgerCategory
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.data.expenseCategories
import com.venusta.app.data.expenseCategoryGuide
import com.venusta.app.data.ledgerCategoryId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.format.DateTimeParseException
import java.util.Locale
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

fun FinanceState.availableExpenseCategories(): List<String> {
    val candidates = buildList {
        addAll(expenseCategories)
        addAll(categories.filter { it.active && it.type == TransactionType.EXPENSE }.map { it.name })
        addAll(budgets.map { it.category })
        addAll(transactions.filter { it.type == TransactionType.EXPENSE }.map { it.category })
        addAll(transactions.filter { it.type == TransactionType.EXPENSE }.flatMap { it.lineItems }.map { it.category })
        addAll(groups.flatMap { group -> group.expenses.filter { it.type == TransactionType.EXPENSE }.map { it.category } })
        addAll(scheduledPayments.map { it.category })
    }
    val seen = mutableSetOf<String>()
    return candidates.map(String::trim).filter { it.isNotBlank() && seen.add(it.lowercase()) }
}

/** Categories [item] uses that the ledger does not list yet, so every form, search and budget can offer them. */
fun FinanceState.newCategories(item: Transaction): List<LedgerCategory> =
    (if (item.lineItems.isEmpty()) listOf(item.category) else item.lineItems.map { it.category })
        .map(String::trim).filter { it.isNotBlank() && !it.equals("Mixed", true) }.distinctBy { it.lowercase() }
        .filter { name -> categories.none { it.type == item.type && it.name.equals(name, true) } }
        .map { LedgerCategory(ledgerCategoryId(item.type, it), it, item.type) }

fun FinanceState.categoryHistoryExamples(limit: Int = 24): List<CategoryHistoryExample> =
    (transactions.asSequence()
        .filter { it.type == TransactionType.EXPENSE && it.note.isNotBlank() }
        .sortedByDescending { it.epochDay }
        .flatMap { transaction ->
            if (transaction.lineItems.isEmpty()) sequenceOf(CategoryHistoryExample(transaction.note.take(180), transaction.category))
            else transaction.lineItems.asSequence().map { CategoryHistoryExample("${transaction.note.take(80)} ${it.description}", it.category) }
        })
        .distinctBy { "${it.description.lowercase()}|${it.category.lowercase()}" }
        .take(limit)
        .toList()

object InvoiceIntelligence {
    /** The most items one entry can hold; the server refuses an entry with more. */
    const val MAX_ITEMS = 200

    /** Joins the items past [MAX_ITEMS] into one line per category, so a very long invoice keeps its total and can sync. */
    internal fun fitItems(read: InvoiceAnalysis): InvoiceAnalysis {
        if (read.lines.size <= MAX_ITEMS) return read
        val kept = MAX_ITEMS - read.lines.map { it.category }.distinct().size
        val joined = read.lines.drop(kept).groupBy { it.category }.map { (category, lines) ->
            lines.singleOrNull() ?: lines.first().copy(
                description = "${lines.size} more items · $category", amountMinor = lines.sumOf { it.amountMinor }, suggestedNewCategory = null
            )
        }
        return read.copy(
            lines = read.lines.take(kept) + joined,
            warnings = read.warnings + "The invoice has ${read.lines.size} items. One entry holds $MAX_ITEMS, so the last ${read.lines.size - kept} are joined by category."
        )
    }

    /** Codes recognised next to a price. Only real codes: "tea" in "Green tea 300" is not a currency. */
    private val currencyCodes = listOf("EUR", "USD", "GBP", "INR", "AUD", "CAD", "NZD", "SGD", "AED", "SAR", "JPY", "CNY", "CHF", "KWD", "BHD", "OMR", "QAR", "LKR", "MYR", "HKD")
    private val codeGroup = currencyCodes.joinToString("|", "(?:", ")")
    /** 1,234.50, 1.234,50, 1'234.50 and the Indian 1,23,456.00. */
    private const val AMOUNT = "(?:\\d{1,3}(?:[,.'’]\\d{2,3})*[,.'’]\\d{3}|\\d+)(?:[.,]\\d{1,3})?"
    /** Letters count only as a word of their own: "Covers 2" is not two rupees. */
    private val currencyMark = "(?:[€£$₹¥]|(?<!\\p{L})(?i:$codeGroup)\\b|(?<!\\p{L})(?i:rs)\\b\\.?)"
    private val itemPattern = Regex("^(.+?)\\s+(?:$currencyMark\\s*)?([-+]?$AMOUNT)(?:\\s*(?:[€£$₹¥]|(?i:$codeGroup)))?$")
    /** "Loyalty discount -3.00", "Rabatt 3,00-": money taken off. */
    private val deductionPattern = Regex("^(.*\\p{L}.*?)\\s+(?:$currencyMark\\s*)?(?:[-−]\\s?(?:$currencyMark\\s*)?($AMOUNT)|($AMOUNT)\\s?[-−])(?:\\s*(?:[€£$₹¥]|(?i:$codeGroup)))?$")
    /** Text recognition reads "11:05" as "1l:05" and "10:30" as "1O:30". */
    private val misreadTime = Regex("(?<!\\S)[0-2lI|oO]?[\\dlI|oO]:[0-5oO][\\dlI|oO](?!\\S)")
    /** Text recognition puts spaces inside numbers: "12.12. 2026", "34, 500.00", "122. 73". */
    private val spacedDate = Regex("\\b(\\d{1,4})\\s?([-/.])\\s?(\\d{1,2})\\s?\\2[.,]?\\s?(\\d{2,4})\\b")
    private val spacedThousands = Regex("(?<![\\d.,])(\\d{1,3}(?:[.,]\\d{2,3})*)(?:\\s([.,])\\s?|([.,])\\s)(?=\\d{3}\\s?[.,]\\s?\\d{2,3}\\b)")
    private val spacedDecimals = Regex("(\\d)(?:\\s([.,])\\s?|([.,])\\s)(?=\\d{2}\\s*(?:[€£$₹¥]|(?i:$codeGroup))?$)")
    /** Tills in many countries print the tax group after the price: "1,29 A", "5,99 B*", "2.40 *". */
    private val taxGroup = Regex("(\\d\\s?[.,]\\s?\\d{2})\\s?(?:[A-H]W?|\\*)\\s?\\*?$")
    private val ignoredItemWords = listOf(
        "subtotal", "sub total", "total", "amount due", "balance", "change", "cash", "card",
        "visa", "mastercard", "vat", "tax", "gst", "tender", "payment", "discount", "saving",
        "eur", "usd", "gbp", "aud", "cad", "inr", "points", "tel", "phone", "vat no", "gst no", "gstin",
        "invoice no", "receipt no", "bill no", "qty", "auth", "ref", "terminal",
        "net amount", "net total", "netto", "nettobetrag", "net value",
        "tid", "mid", "approval", "a/c", "round off", "rounding", "you saved",
        "bar", "rückgeld", "wechselgeld", "gegeben", "mwst", "ust", "datum", "zeit"
    )
    /** One amount alone on its line with a currency, as payment and bank apps show it: "€45.00", "-€18.20", "+ 750.00 EUR". */
    private val bareAmountPattern = Regex(
        "^([-+−])?\\s*(?:[€£$₹¥]|(?i:$codeGroup)\\b)\\s*([-+−])?\\s*((?:\\d{1,3}(?:[,.]\\d{3})+|\\d+)(?:[.,]\\d{1,3})?)$|" +
            "^([-+−])?\\s*((?:\\d{1,3}(?:[,.]\\d{3})+|\\d+)(?:[.,]\\d{1,3})?)\\s*(?:[€£$₹¥]|(?i:$codeGroup))$"
    )
    /** Headings of payment and bank screens. They are not the merchant. */
    private val screenHeadings = listOf(
        "payment successful", "payment received", "payment sent", "payment complete", "payment completed",
        "transaction successful", "transaction details", "card transaction", "bank account", "recent transactions",
        "receipt", "invoice", "transfer"
    )
    /** The page heading printed on the same row as the company: "Harbour Supplies Ltd INVOICE". */
    private val pageHeading = Regex("(?i)(?<=\\S)\\s+(?:tax invoice|invoice|receipt|rechnung|quittung)$")
    /** "to City Parking Garage", "from Studio North": the other side of a payment. */
    private val counterpartyPattern = Regex("(?i)^(?:paid to|sent to|received from|to|from)\\s+(?!:)(.{2,100})$")
    private val incomeWords = Regex("(?i)\\b(payment received|money received|received from|you received|incoming payment)\\b")
    /** Strongest label first; a later line wins only within the same label. */
    private val totalLabels = listOf(
        listOf("grand total", "total amount", "net payable", "amount payable", "gesamtbetrag"),
        listOf("amount due", "balance due", "total due", "to pay", "zu zahlen"),
        listOf("total", "summe", "gesamt")
    )
    /** Lines that contain "total" but are not the amount paid. */
    private val notTotalWords = listOf(
        "subtotal", "sub total", "sub-total", "total items", "total qty", "total quantity", "total savings", "total saved",
        "total discount", "total tax", "total vat", "total gst", "points", "before tax", "excl", "excluding", "zwischensumme", "net amount", "net total", "netto",
        "carried forward", "brought forward", "übertrag", "deposit total", "total deposit"
    )
    /** "TOTAL (WITHOUT SAVING)", "Total before discount": the savings still come off this one. */
    private val beforeSavings = Regex("(?i)\\b(?:without|before|w/o|excl\\.?|ohne|vor)\\s+(?:\\p{L}+\\s+)?(?:saving|discount|offer|promotion|reward|rabatt)")
    /** "1.120kg @ €1.82/kg", "2 x 1.50": how much was bought. The name is on the line above. */
    private val quantityLine = Regex("(?i)^\\d+(?:[.,]\\d+)?\\s*(?:kg|g|lb|lbs|oz|l|ml|st|stk|pcs|ea)?\\s*[@x×]\\s*\\S.*$")
    private fun strict(pattern: String) = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
        .toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)
    private val yearFirst = strict("uuuu/M/d")
    private val dayFirst = listOf(strict("d/M/uuuu"), strict("d/M/uu"))
    private val monthFirstFormats = listOf(strict("M/d/uuuu"), strict("M/d/uu"))
    private val namedMonth = listOf(strict("d MMM uuuu"), strict("d MMMM uuuu"), strict("MMM d uuuu"), strict("MMMM d uuuu"))
    /** Countries that write the month first in numeric dates. */
    private val monthFirstCountries = setOf("US", "PH", "FM", "MH", "PW")
    /** "Austin TX", "Dayton, OH 45402": the end of an American address. */
    private val usAddress = Regex(
        "\\p{L}{3,},? (?:AL|AK|AZ|AR|CA|CO|CT|DC|DE|FL|GA|HI|IA|ID|IL|IN|KS|KY|LA|MA|MD|ME|MI|MN|MO|MS|MT|NC|ND|NE|NH|NJ|NM|NV|NY|OH|OK|OR|PA|RI|SC|SD|TN|TX|UT|VA|VT|WA|WI|WV|WY)(?: \\d{5}(?:-\\d{4})?)?$",
        RegexOption.MULTILINE
    )

    /** What the invoice itself says about 12/08/2026: true for month first, false for day first, null when it does not say. */
    internal fun printedMonthFirst(text: String): Boolean? = when {
        Regex("[€£₹]|\\b(?:EUR|GBP|INR|CHF)\\b|\\bRs\\.? ?\\d").containsMatchIn(text) -> false
        Regex("\\bUSD\\b|\\bUS\\$").containsMatchIn(text) || ('$' in text && usAddress.containsMatchIn(text)) -> true
        else -> null
    }

    private val dateRegex = Regex(
        "\\b(?:\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{2,4}|\\d{1,2}\\s+[A-Za-z]{3,9}\\s+\\d{4}|[A-Za-z]{3,9}\\s+\\d{1,2},?\\s+\\d{4})\\b",
        RegexOption.IGNORE_CASE
    )
    private val timeRegex = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)(?::[0-5]\\d)?\\b")
    private val categoryKeywords = linkedMapOf(
        "Household" to listOf("household", "detergent", "bleach", "dish soap", "dishwasher", "laundry", "cleaner", "cleaning", "kitchen roll", "toilet paper", "toilet roll", "paper towel", "bin bag"),
        "Personal care" to listOf("toiletr", "shampoo", "conditioner", "toothpaste", "toothbrush", "deodorant", "shower gel", "razor", "haircut", "barber", "hairdresser", "cosmetic", "makeup"),
        "Alcohol" to listOf("beer", "wine", "lager", "vodka", "whiskey", "whisky", "prosecco"),
        "Pets" to listOf("pet care", "pet food", "dog food", "cat food", "cat litter", "veterinar"),
        "Subscriptions" to listOf("subscription", "netflix", "spotify", "membership"),
        "Education" to listOf("tuition", "textbook", "university", "bookshop"),
        "Kids" to listOf("childcare", "nappies", "diaper", "toys"),
        "Gifts" to listOf("gift", "donation", "charity"),
        "Eating out" to listOf("restaurant", "cafe", "café", "pizza", "burger", "takeaway", "takeout", "dinner", "lunch", "breakfast"),
        "Food" to listOf("food", "grocery", "grocer", "groceries", "restaurant", "cafe", "coffee", "pizza", "burger", "milk", "bread", "fruit", "vegetable", "meal", "dinner", "lunch", "breakfast"),
        "Transport" to listOf("transport", "fuel", "petrol", "diesel", "taxi", "uber", "bus", "train", "rail", "parking", "toll"),
        "Housing" to listOf("housing", "rent", "mortgage", "furniture", "home", "repair"),
        "Bills" to listOf("bill", "electric", "electricity", "gas", "water", "internet", "broadband", "mobile", "phone", "utility"),
        "Shopping" to listOf("shopping", "clothing", "clothes", "shoe", "electronics", "electronic", "usb", "cable", "charger", "adapter", "amazon", "retail"),
        "Health" to listOf("health", "pharmacy", "medicine", "medical", "doctor", "dental", "hospital"),
        "Fun" to listOf("fun", "cinema", "movie", "game", "entertainment", "concert", "theatre"),
        "Travel" to listOf("travel", "hotel", "flight", "airline", "hostel", "booking", "holiday")
    )

    fun parse(
        rawText: String,
        categories: List<String>,
        history: List<CategoryHistoryExample> = emptyList(),
        today: LocalDate = LocalDate.now(),
        currencyCode: String? = null,
        monthFirst: Boolean = Locale.getDefault().country in monthFirstCountries
    ): InvoiceAnalysis {
        val fractionDigits = currencyCode?.let { code -> runCatching { java.util.Currency.getInstance(code).defaultFractionDigits }.getOrNull() } ?: 2
        val allowed = normalizedCategories(categories)
        val cleanLines = rawText.lineSequence().map { closeSpacedNumbers(it.trim().replace(Regex("\\s+"), " ")) }
            .filter { it.isNotBlank() }.toList().let { joinSplitCells(it, fractionDigits) }
        val merchant = (cleanLines.firstNotNullOfOrNull { line ->
            counterpartyPattern.matchEntire(line)?.groupValues?.get(1)?.trim()?.takeIf { parseItemLine(line, fractionDigits) == null }
        }
            ?: cleanLines.firstOrNull { line -> looksLikeMerchant(line, fractionDigits) })?.replace(pageHeading, "")?.take(100) ?: "Scanned invoice"
        val printedOrder = printedMonthFirst(cleanLines.joinToString("\n"))
        val foundDate = findDate(cleanLines, printedOrder ?: monthFirst)?.let { found ->
            val other = found.alternative
            when {
                // An invoice is not from the future, so the other order is the right one.
                other != null && found.date.isAfter(today) && !other.isAfter(today) -> FoundDate(other, null)
                printedOrder != null || other?.isAfter(today) == true -> found.copy(alternative = null)
                else -> found
            }
        }
        val detectedDate = foundDate?.date?.takeUnless { it.isAfter(today) }
        val invoiceDate = detectedDate ?: today
        // A payment or bank screen shows one amount alone, with no label; a list of several is left for the user.
        val bareAmounts = cleanLines.mapNotNull { bareAmount(it, fractionDigits) }
        val bareTotal = bareAmounts.singleOrNull()
        val total = findTotal(cleanLines, fractionDigits) ?: bareTotal?.amountMinor
        val incomePrinted = bareTotal?.sign == '+' || (bareTotal?.sign == null && incomeWords.containsMatchIn(rawText))
        val printedItems = pricedItems(cleanLines, fractionDigits)
        val itemSum = printedItems.sumOf { it.amount }
        val reductions = deductions(cleanLines, fractionDigits, paidTotalKnown = total != null)
        val deduction = reductions.sumOf { it.amount }
        // Items cannot be negative, so a reduction comes off the item above it, or off all items in proportion.
        val discounted = deduction > 0 && if (total == null) deduction < itemSum else itemSum > total && itemSum - deduction in 1..total
        val parsedItems = if (discounted) takeOff(printedItems, reductions) else printedItems.map { it.name to it.amount }
        // The items reach the total only when the printed reductions are left out, so it may not be the amount paid.
        val savingsLeftOut = total != null && deduction in 1 until itemSum && total == itemSum
        val totalBeforeSavings = if (total == null) cleanLines.firstNotNullOfOrNull { line -> totalBeforeSavings(line, fractionDigits) } else null
        val candidates = parsedItems.map { (description, amount) ->
            categorize(description, merchant, allowed, history).let { suggestion ->
                InvoiceLineCandidate(
                    description = description.take(160), amountMinor = amount, category = suggestion.category,
                    confidence = suggestion.confidence, categoryReason = suggestion.reason, source = suggestion.source
                )
            }
        }.toMutableList()
        val warnings = mutableListOf<String>()
        if (discounted) warnings += if (reductions.all { it.item != null }) "Price reductions of ${minorText(deduction)} are taken off their items."
            else "A discount of ${minorText(deduction)} is spread over the items."
        if (savingsLeftOut) warnings += "The invoice prints reductions of ${minorText(deduction)}, but its total does not include them. Check what you paid."
        val parsedSum = candidates.sumOf { it.amountMinor }
        val resolvedTotal = when {
            total != null && total > 0 -> total
            parsedSum > 0 && totalBeforeSavings != null -> parsedSum.also { warnings += "Only the total before savings (${minorText(totalBeforeSavings)}) was found, so Venusta used the sum of the items. Check what you paid." }
            parsedSum > 0 -> parsedSum.also { warnings += "The invoice total was not labelled clearly, so Venusta used the sum of the recognised items. Check it on the invoice, or take a sharper photo." }
            else -> 0L
        }
        when {
            candidates.isEmpty() && resolvedTotal > 0 -> {
                val suggestion = categorize(merchant, merchant, allowed, history)
                candidates += InvoiceLineCandidate(
                    description = merchant, amountMinor = resolvedTotal, category = suggestion.category,
                    confidence = suggestion.confidence, categoryReason = suggestion.reason, source = suggestion.source
                )
                // A payment screen has no items to separate.
                if (bareTotal == null || total != bareTotal.amountMinor) {
                    warnings += "Individual line items were not clear enough to separate. Review this single invoice entry."
                }
            }
            resolvedTotal > parsedSum -> {
                val difference = resolvedTotal - parsedSum
                val fallback = allowed.firstOrNull { it.equals("Other", true) } ?: allowed.first()
                candidates += InvoiceLineCandidate(
                    description = UNITEMISED, amountMinor = difference, category = fallback,
                    confidence = .35f, categoryReason = "Added so recognised items equal the printed total", source = CategorySuggestionSource.LOCAL_RULE
                )
                warnings += "Venusta added an unitemised line for ${minorText(difference)} so the invoice balances."
            }
            resolvedTotal in 1 until parsedSum -> warnings += "Recognised item amounts exceed the printed total. Correct the lines before saving."
        }
        when {
            foundDate != null && detectedDate == null -> warnings += "The printed date ${foundDate.date} is in the future. Today is selected; check the date."
            detectedDate == null -> warnings += NO_DATE_WARNING
            foundDate.alternative != null -> warnings += "The date could be ${foundDate.date} or ${foundDate.alternative}. Check the invoice date."
        }
        printedCurrencies(rawText).takeIf { it.isNotEmpty() && currencyCode != null && currencyCode.uppercase() !in it }?.let { printed ->
            warnings += "The invoice looks like it is in ${printed.sorted().joinToString(" or ")}, not $currencyCode. Amounts are not converted."
        }
        val transactionTime = cleanLines.firstNotNullOfOrNull { line ->
            timeRegex.find(line)?.let { match -> match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt() }
        }
        val paymentMethod = cleanLines.asReversed().firstNotNullOfOrNull { line ->
            when {
                Regex("(?i)\\b(visa|mastercard|amex|debit|credit)\\b").containsMatchIn(line) -> line.take(80)
                Regex("(?i)\\b(card|cash|bank transfer|direct debit|paypal|apple pay|google pay|barzahlung|bar bezahlt)\\b").containsMatchIn(line) -> line.take(80)
                // German receipts print the cash given as "BAR 5,00"; a merchant such as "Sushi Bar" is not payment.
                Regex("(?i)^bar\\b").containsMatchIn(line) -> line.take(80)
                else -> null
            }
        }.orEmpty()
        return InvoiceAnalysis(
            merchant, invoiceDate, resolvedTotal, candidates, rawText, warnings,
            transactionMinuteOfDay = transactionTime, paymentMethod = paymentMethod, dateDetected = detectedDate != null,
            incomePrinted = incomePrinted, totalPrinted = total != null, totalUnconfirmed = (total == null && resolvedTotal > 0) || savingsLeftOut,
            paidTotalMissing = totalBeforeSavings != null,
            itemsReachSavingsTotal = discounted && totalBeforeSavings == itemSum
        ).let { analysis ->
            if (!incomePrinted) analysis
            else analysis.copy(suggestedRecordType = ScannedRecordType.INCOME, recordTypeConfidence = .8f, recordTypeReason = "The document shows money received")
        }
    }

    fun categoryPrompt(
        merchant: String,
        lines: List<InvoiceLineCandidate>,
        allowedCategories: List<String>,
        history: List<CategoryHistoryExample>,
        userGuidance: String = "",
        documentText: String = "",
        /** New names already proposed for this invoice, so a later part uses the same ones. */
        proposed: List<String> = emptyList()
    ): String {
        val categories = normalizedCategories(allowedCategories)
        val safeHistory = history.filter { example -> categories.any { it.equals(example.category, true) } }.take(16)
        return buildString {
            appendLine("You categorise invoice items for a private finance app.")
            appendLine("Prefer exactly one category from ALLOWED_CATEGORIES for every item.")
            appendLine("When no allowed category fits an item, set category=Other and suggested_new_category to a short general name for that kind of item. Use the same name for similar items. The user confirms it. When a category fits, suggested_new_category is null.")
            appendLine("Name the kind, never the product or the shop. A deposit, a fee or an unreadable item is Other with null.")
            appendLine("Also classify the whole document as exactly one of EXPENSE, INCOME, LOAN, SUBSCRIPTION, TRANSFER, OTHER.")
            appendLine("Give every item in ITEMS exactly one assignment, in order. Keep each reason under six words.")
            appendLine("Return JSON only: {\"record_type\":\"EXPENSE\",\"record_type_confidence\":0.9,\"record_type_reason\":\"merchant purchase\",\"transaction_date\":\"YYYY-MM-DD or null\",\"transaction_time\":\"HH:MM or null\",\"payment_method\":\"as printed or null\",\"assignments\":[{\"index\":0,\"category\":\"Food\",\"suggested_new_category\":null,\"confidence\":0.82,\"reason\":\"short explanation\"}]}")
            appendLine("ALLOWED_CATEGORIES=${Json.encodeToString(categories)}")
            expenseCategoryGuide.filterKeys { it in categories }.takeIf { it.isNotEmpty() }?.let { guide ->
                appendLine("CATEGORY_GUIDE=${guide.entries.joinToString("; ") { "${it.key}: ${it.value}" }}")
            }
            if (proposed.isNotEmpty()) appendLine("ALREADY_PROPOSED=${Json.encodeToString(proposed)}")
            appendLine("MERCHANT=${Json.encodeToString(merchant.take(100))}")
            if (documentText.isNotBlank()) appendLine("DOCUMENT_TEXT=${Json.encodeToString(documentText.take(6_000))}")
            if (userGuidance.isNotBlank()) {
                appendLine("USER_CONTEXT=${Json.encodeToString(userGuidance.trim().take(1_500))}")
                appendLine("USER_CONTEXT is context only. Never invent amounts, dates, or items that are not present in the document.")
            }
            if (safeHistory.isNotEmpty()) {
                appendLine("PREVIOUS_USER_CHOICES=${Json.encodeToString(safeHistory.map { mapOf("description" to it.description, "category" to it.category) })}")
            }
            appendLine("ITEMS=${Json.encodeToString(lines.mapIndexed { index, item -> mapOf("index" to index.toString(), "description" to item.description, "amount_minor" to item.amountMinor.toString()) })}")
        }
    }

    /**
     * The reply's exact shape. The engine can only write this, so no item is left out, no category is invented and
     * the reply cannot run on. Only the first part of a long invoice describes the whole [document].
     */
    fun categorySchema(itemCount: Int, allowedCategories: List<String>, document: Boolean): String {
        fun obj(vararg fields: Pair<String, String>) =
            fields.joinToString(",", "{\"type\":\"object\",\"properties\":{", "}") { "\"${it.first}\":${it.second}" } +
                fields.joinToString(",", ",\"required\":[", "],\"additionalProperties\":false}") { "\"${it.first}\"" }
        val text = "{\"type\":\"string\"}"
        val number = "{\"type\":\"number\"}"
        val categories = normalizedCategories(allowedCategories)
        val item = obj(
            "index" to "{\"type\":\"integer\"}", "category" to "{\"type\":\"string\",\"enum\":${Json.encodeToString(categories)}}",
            "suggested_new_category" to "{\"type\":[\"string\",\"null\"]}", "confidence" to number, "reason" to text
        )
        val assignments = "assignments" to "{\"type\":\"array\",\"minItems\":$itemCount,\"maxItems\":$itemCount,\"items\":$item}"
        if (!document) return obj(assignments)
        val nullable = "{\"type\":[\"string\",\"null\"]}"
        return obj(
            "record_type" to "{\"type\":\"string\",\"enum\":${Json.encodeToString(ScannedRecordType.entries.map { it.name })}}",
            "record_type_confidence" to number, "record_type_reason" to text, "transaction_date" to nullable,
            "transaction_time" to nullable, "payment_method" to nullable, assignments
        )
    }

    fun applyLlmResponse(
        analysis: InvoiceAnalysis,
        response: String,
        allowedCategories: List<String>,
        /** The position in the invoice of the reply's item 0, when long invoices are matched in parts. */
        firstIndex: Int = 0
    ): InvoiceAnalysis {
        val allowed = normalizedCategories(allowedCategories)
        val canonical = allowed.associateBy { it.lowercase() }
        val jsonText = response.substringAfter("```json", response).substringAfter("```", response)
            .substringBeforeLast("```", response).let { candidate ->
                val start = candidate.indexOf('{')
                val end = candidate.lastIndexOf('}')
                if (start >= 0 && end > start) candidate.substring(start, end + 1) else candidate
            }
        val root = runCatching { Json.parseToJsonElement(jsonText).jsonObject }.getOrNull()
            ?: return analysis.copy(warnings = analysis.warnings + "The local model response was not usable, so the safe local categories were kept.")
        val assignments = runCatching { root.getValue("assignments").jsonArray }.getOrNull()
            ?: return analysis.copy(warnings = analysis.warnings + "The local model response was not usable, so the safe local categories were kept.")
        val updated = analysis.lines.toMutableList()
        assignments.forEach { element ->
            val value = element.jsonObject
            val index = value["index"]?.jsonPrimitive?.content?.toIntOrNull()?.plus(firstIndex) ?: return@forEach
            if (index !in updated.indices) return@forEach
            val chosen = value["category"]?.jsonPrimitive?.content?.trim()?.lowercase()?.let(canonical::get)
                ?: updated[index].category
            val suggestion = value["suggested_new_category"]?.jsonPrimitive?.content?.trim()
                ?.takeIf { it.lowercase() !in setOf("null", "none", "") && it.length in 2..40 && it.all { char -> char.isLetterOrDigit() || char in " &-/" } }
                ?.takeIf { chosen.equals("Other", true) }
            // The model may "suggest" a category that exists already.
            val category = suggestion?.lowercase()?.let(canonical::get) ?: chosen
            val proposed = suggestion?.takeIf { canonical[it.lowercase()] == null }
                ?.let { name -> updated.firstNotNullOfOrNull { line -> line.suggestedNewCategory?.takeIf { it.equals(name, true) } } ?: name }
            val confidence = value["confidence"]?.jsonPrimitive?.content?.toFloatOrNull()?.coerceIn(0f, 1f) ?: .5f
            val reason = value["reason"]?.jsonPrimitive?.content?.trim()?.take(140).orEmpty().ifBlank { "Matched by the on-device model" }
            updated[index] = updated[index].copy(category = category, confidence = confidence, categoryReason = reason, source = CategorySuggestionSource.ON_DEVICE_LLM, suggestedNewCategory = proposed)
        }
        val modelType = root["record_type"]?.jsonPrimitive?.content?.trim()?.uppercase()
            ?.let { value -> ScannedRecordType.entries.firstOrNull { it.name == value } }
        // Most scanned documents are expenses. Saving one as income would be a silent, costly mistake,
        // so the model may never preselect Income; it can only point it out.
        val recordType = when {
            analysis.incomePrinted -> ScannedRecordType.INCOME
            modelType == ScannedRecordType.INCOME -> analysis.suggestedRecordType
            else -> modelType ?: analysis.suggestedRecordType
        }
        val typeWarning = if (modelType == ScannedRecordType.INCOME && recordType != ScannedRecordType.INCOME)
            "The local model thinks this may be income. Choose Income if that is right." else null
        val typeConfidence = if (analysis.incomePrinted) analysis.recordTypeConfidence else root["record_type_confidence"]?.jsonPrimitive?.content?.toFloatOrNull()?.coerceIn(0f, 1f)
            ?: analysis.recordTypeConfidence
        val typeReason = if (analysis.incomePrinted) analysis.recordTypeReason else root["record_type_reason"]?.jsonPrimitive?.content?.trim()?.take(160)
            ?.ifBlank { null } ?: analysis.recordTypeReason
        // A date printed on the invoice wins. The model's date fills a gap only, and never a future date.
        val modelDate = root["transaction_date"]?.jsonPrimitive?.content?.trim()
            ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?.takeUnless { it.isAfter(LocalDate.now()) }
        val detectedDate = modelDate?.takeIf { !analysis.dateDetected }
        val detectedTime = root["transaction_time"]?.jsonPrimitive?.content?.trim()?.let(::parseTimeMinute)
        val paymentMethod = root["payment_method"]?.jsonPrimitive?.content?.trim()?.take(80)
            ?.takeUnless { it.equals("null", true) || it.equals("unknown", true) || it.contains(" or null") }.orEmpty()
        return analysis.copy(
            warnings = (if (detectedDate == null) analysis.warnings else analysis.warnings.map {
                if (it == NO_DATE_WARNING) "The local model read the date as $detectedDate. Check the invoice date." else it
            }) + listOfNotNull(typeWarning),
            lines = updated,
            suggestedRecordType = recordType,
            recordTypeConfidence = typeConfidence,
            recordTypeReason = typeReason,
            date = detectedDate ?: analysis.date,
            // Like the date: a printed time wins; the model's time fills a gap only.
            transactionMinuteOfDay = analysis.transactionMinuteOfDay ?: detectedTime,
            paymentMethod = analysis.paymentMethod.ifBlank { paymentMethod }
        )
    }

    private data class Suggestion(val category: String, val confidence: Float, val reason: String, val source: CategorySuggestionSource)

    /** The next new category the model proposed that the user has not decided on. */
    fun pendingCategory(lines: List<InvoiceLineCandidate>): String? = lines.firstNotNullOfOrNull { it.suggestedNewCategory }

    /** Puts [chosen], the proposal itself or an existing category, on every item that [proposal] was made for. */
    fun decideCategory(lines: List<InvoiceLineCandidate>, proposal: String, chosen: String): List<InvoiceLineCandidate> = lines.map { line ->
        if (!line.suggestedNewCategory.equals(proposal, true)) line
        else line.copy(
            category = chosen, suggestedNewCategory = null, confidence = 1f, source = CategorySuggestionSource.USER_REVIEW,
            categoryReason = if (chosen.equals(proposal, true)) "New category you accepted" else "Category you chose"
        )
    }

    /** The category a short title such as "Electricity" clearly names, or null when nothing matches well. */
    fun categoryForTitle(title: String, categories: List<String>): String? {
        val allowed = normalizedCategories(categories)
        if (title.isBlank() || allowed.isEmpty()) return null
        return categorize(title, "", allowed, emptyList()).takeIf { it.confidence >= .76f }?.category
    }

    private fun categorize(description: String, merchant: String, allowed: List<String>, history: List<CategoryHistoryExample>): Suggestion {
        val itemText = description.lowercase()
        val combinedText = "$merchant $description".lowercase()
        allowed.firstOrNull { category -> category.length >= 3 && Regex("\\b${Regex.escape(category.lowercase())}\\b").containsMatchIn(itemText) }
            ?.let { return Suggestion(it, .91f, "Matched an existing category name", CategorySuggestionSource.LOCAL_RULE) }
        history.firstOrNull { example ->
            val meaningful = example.description.lowercase().split(Regex("[^a-z0-9]+"))
                .filter { it.length >= 4 }.toSet()
            meaningful.count { it in combinedText } >= 2 && allowed.any { it.equals(example.category, true) }
        }?.let { example ->
            val category = allowed.first { it.equals(example.category, true) }
            return Suggestion(category, .84f, "Matched a previous category choice", CategorySuggestionSource.EXISTING_HISTORY)
        }
        categoryKeywords.forEach { (categoryName, keywords) ->
            val allowedCategory = allowed.firstOrNull { it.equals(categoryName, true) } ?: return@forEach
            val match = keywords.firstOrNull { keyword -> Regex("\\b${Regex.escape(keyword)}\\w*\\b").containsMatchIn(itemText) }
            if (match != null) return Suggestion(allowedCategory, .76f, "Matched '$match' to an existing category", CategorySuggestionSource.LOCAL_RULE)
        }
        categoryKeywords.forEach { (categoryName, keywords) ->
            val allowedCategory = allowed.firstOrNull { it.equals(categoryName, true) } ?: return@forEach
            val merchantText = merchant.lowercase()
            val match = keywords.firstOrNull { keyword -> Regex("\\b${Regex.escape(keyword)}\\w*\\b").containsMatchIn(merchantText) }
            if (match != null) return Suggestion(allowedCategory, .58f, "Matched the merchant to an existing category", CategorySuggestionSource.LOCAL_RULE)
        }
        val fallback = allowed.firstOrNull { it.equals("Other", true) } ?: allowed.first()
        return Suggestion(fallback, .35f, "No reliable match; review this existing category", CategorySuggestionSource.LOCAL_RULE)
    }

    private const val UNITEMISED = "Tax, tip or unitemised amount"
    private const val NO_DATE_WARNING = "No reliable invoice date was found. Today is selected; change it if needed."

    internal fun closeSpacedNumbers(line: String): String = line
        .replace(taxGroup, "$1")
        .replace(misreadTime) { m ->
            if (m.value.count(Char::isDigit) < 2) m.value else m.value.replace(Regex("[lI|]"), "1").replace(Regex("[oO]"), "0")
        }
        .replace(spacedDate) { m -> m.groupValues[1] + m.groupValues[2] + m.groupValues[3] + m.groupValues[2] + m.groupValues[4] }
        .replace(spacedThousands) { m -> m.groupValues[1] + m.groupValues[2] + m.groupValues[3] }
        .replace(spacedDecimals) { m -> m.groupValues[1] + m.groupValues[2] + m.groupValues[3] }

    private val loneAmount = Regex("^(?:$currencyMark\\s*)?[-−]?$AMOUNT(?:\\s*(?:[€£$₹¥]|(?i:$codeGroup)))?$")

    /**
     * A model may write each cell of a table on its own line: "Desk lamp", "4", "126.37", "505.48". When no total
     * is found in the printed rows, a name takes the last number below it, which is the amount column.
     */
    private fun joinSplitCells(lines: List<String>, fractionDigits: Int): List<String> {
        if (findTotal(lines, fractionDigits) != null) return lines
        val joined = mutableListOf<String>()
        var index = 0
        while (index < lines.size) {
            val name = lines[index++]
            if (loneAmount.matches(name) || dateRegex.containsMatchIn(name)) { joined += name; continue }
            val firstCell = index
            while (index < lines.size && loneAmount.matches(lines[index])) index++
            joined += if (index > firstCell) "$name ${lines[index - 1]}" else name
        }
        return if (findTotal(joined, fractionDigits) != null) joined else lines
    }

    private fun hasCents(amount: String, fractionDigits: Int): Boolean =
        Regex("[.,]\\d{${if (fractionDigits >= 3) "1,3" else "1,2"}}$").containsMatchIn(amount)

    /**
     * The lines that name a price. On an invoice that prints cents, a whole number without a currency is something
     * else: a street number, a page, the end of a card number.
     */
    private fun pricedItems(lines: List<String>, fractionDigits: Int): List<PricedLine> {
        val items = lines.mapIndexedNotNull { index, line -> parseItemLine(line, fractionDigits)?.let { PricedLine(index, it.first, it.second) } }
        fun amountText(line: String) = itemPattern.matchEntire(line)?.groupValues?.get(2).orEmpty()
        val centsPrinted = fractionDigits > 0 && (
            lines.any { line -> bareAmount(line, fractionDigits) != null && Regex("[.,]\\d{2}\\D*$").containsMatchIn(line) } ||
                totalLine(lines, fractionDigits)?.let { hasCents(it, fractionDigits) }
                ?: (items.count { hasCents(amountText(lines[it.index]), fractionDigits) } * 2 > items.size)
            )
        return items.filter { item ->
            val line = lines[item.index]
            !centsPrinted || hasCents(amountText(line), fractionDigits) ||
                Regex("$currencyMark\\s*[-+]?$AMOUNT$|$AMOUNT\\s*(?:[€£$₹¥]|(?i:$codeGroup))$").containsMatchIn(line)
        }.map { item ->
            val above = lines.getOrNull(item.index - 1)?.takeIf { quantityLine.matches(item.name) && isItemName(it, fractionDigits) }
            if (above == null) item else item.copy(name = above)
        }
    }

    private data class PricedLine(val index: Int, val name: String, val amount: Long)

    /** A line with only the name of an item; its price is on the next line. */
    private fun isItemName(line: String, fractionDigits: Int): Boolean {
        val lower = line.lowercase()
        return line.count(Char::isLetter) >= 3 && itemPattern.matchEntire(line) == null && deductionPattern.matchEntire(line) == null &&
            dateRegex.find(line) == null && bareAmount(line, fractionDigits) == null && totalLabels.flatten().none(lower::contains) &&
            ignoredItemWords.none { lower == it || lower.startsWith("$it ") || lower.startsWith("$it:") }
    }

    private fun totalBeforeSavings(line: String, fractionDigits: Int): Long? =
        if (!beforeSavings.containsMatchIn(line) || totalLabels.flatten().none(line.lowercase()::contains)) null
        else itemPattern.matchEntire(line)?.groupValues?.get(2)?.let { parseAmountMinor(it, fractionDigits) }?.takeIf { it > 0 }

    /** Money taken off. [item] is the line of the item it belongs to, or null when it belongs to the whole invoice. */
    private data class Reduction(val index: Int, val label: String, val amount: Long, val item: Int? = null)

    private fun deductions(lines: List<String>, fractionDigits: Int, paidTotalKnown: Boolean): List<Reduction> {
        val found = mutableListOf<Reduction>()
        lines.forEachIndexed { index, line ->
            val match = deductionPattern.matchEntire(line) ?: return@forEachIndexed
            val label = match.groupValues[1].lowercase()
            val printed = match.groupValues[2].ifEmpty { match.groupValues[3] }
            if (notTotalWords.any(label::contains) || totalLabels.flatten().any(label::contains) || !hasCents(printed, fractionDigits)) return@forEachIndexed
            // Without a total to check against, "Change -5.00" must not lower the amount.
            if (!paidTotalKnown && ignoredItemWords.any { it != "discount" && it != "saving" && (label == it || label.startsWith("$it ")) }) return@forEachIndexed
            val amount = parseAmountMinor(printed, fractionDigits) ?: return@forEachIndexed
            // "You saved -5.76" repeats the reductions above it.
            val repeats = found.isNotEmpty() && amount == found.sumOf { it.amount } &&
                (found.size > 1 || Regex("\\b(saved|savings|gespart)\\b").containsMatchIn(label))
            if (!repeats) found += Reduction(index, label, amount)
        }
        // Tills print an item's own reduction under it. The last one may also be a discount on everything, unless
        // the same words stand under an earlier item.
        val prices = pricedItems(lines, fractionDigits).associate { it.index to it.amount }
        fun underItem(reduction: Reduction) = (prices[reduction.index - 1] ?: 0) > reduction.amount
        val itemLabels = found.filter { reduction -> underItem(reduction) && prices.keys.any { it > reduction.index } }.map { it.label }.toSet()
        return found.map { if (underItem(it) && it.label in itemLabels) it.copy(item = it.index - 1) else it }
    }

    private fun takeOff(items: List<PricedLine>, reductions: List<Reduction>): List<Pair<String, Long>> {
        val own = reductions.filter { it.item != null }.groupBy { it.item }.mapValues { (_, list) -> list.sumOf { it.amount } }
        val reduced = items.map { it.name to it.amount - (own[it.index] ?: 0) }
        val rest = reductions.filter { it.item == null }.sumOf { it.amount }
        return if (rest == 0L) reduced else spreadDeduction(reduced, rest)
    }

    /** Takes [deduction] off the items in proportion to their price; the cents left over come off the largest. */
    private fun spreadDeduction(items: List<Pair<String, Long>>, deduction: Long): List<Pair<String, Long>> {
        val sum = items.sumOf { it.second }
        val reduced = items.map { (name, amount) -> name to (amount - amount * deduction / sum).coerceAtLeast(1) }.toMutableList()
        val largest = reduced.indices.maxBy { reduced[it].second }
        val rest = reduced.sumOf { it.second } - (sum - deduction)
        reduced[largest] = reduced[largest].let { (name, amount) -> name to (amount - rest) }
        return if (reduced.all { it.second > 0 }) reduced else items
    }

    private fun parseItemLine(line: String, fractionDigits: Int = 2): Pair<String, Long>? {
        val match = itemPattern.matchEntire(line) ?: return null
        val description = match.groupValues[1].trim(' ', '-', ':', '.')
        if (description.length < 2 || description.none(Char::isLetter)) return null
        val lower = description.lowercase()
        if (ignoredItemWords.any { lower == it || lower.startsWith("$it ") || lower.startsWith("$it:") }) return null
        if (notTotalWords.any(lower::contains) || totalLabels.flatten().any(lower::contains)) return null
        // "Order #1234", "Bill No 5521": the number is an identifier.
        if (Regex("(#|\\bno\\.?|\\bnumber|\\bid)$").containsMatchIn(lower)) return null
        // "Visa ***** 4821": the digits after a mask are a card number.
        if (Regex("([*•]{2,}|[xX]{4,})$").containsMatchIn(description)) return null
        // "9 Dec 2026": the number is part of a date.
        val amountStart = match.groups[2]!!.range.first
        if (dateRegex.findAll(line).any { amountStart in it.range }) return null
        // Long digit runs without separators are IDs, phone or card numbers, not prices.
        if (match.groupValues[2].count(Char::isDigit) > 9 && match.groupValues[2].none { it == '.' || it == ',' }) return null
        val amount = parseAmountMinor(match.groupValues[2], fractionDigits) ?: return null
        return if (amount > 0) description to amount else null
    }

    internal data class BareAmount(val amountMinor: Long, val sign: Char?)

    internal fun bareAmount(line: String, fractionDigits: Int = 2): BareAmount? {
        val match = bareAmountPattern.matchEntire(line.trim()) ?: return null
        val g = match.groupValues
        val sign = (g[1].ifEmpty { g[2] }.ifEmpty { g[4] }).firstOrNull()?.let { if (it == '+') '+' else '-' }
        val amount = parseAmountMinor(g[3].ifEmpty { g[5] }, fractionDigits)?.takeIf { it > 0 } ?: return null
        return BareAmount(amount, sign)
    }

    private fun looksLikeMerchant(line: String, fractionDigits: Int): Boolean {
        val lower = line.lowercase().trimEnd('!', '.', ':')
        return line.any(Char::isLetter) && line.length in 2..100 &&
            ignoredItemWords.none { lower == it } && screenHeadings.none { lower == it } &&
            !Regex("(?i)^(date|datum|time|zeit|category|kategorie)\\b").containsMatchIn(line) &&
            dateRegex.find(line)?.value?.length?.let { it < line.length - 3 } != false &&
            parseItemLine(line, fractionDigits) == null && totalLabels.flatten().none(lower::contains)
    }

    internal fun findTotal(lines: List<String>, fractionDigits: Int = 2): Long? =
        totalLine(lines, fractionDigits)?.let { parseAmountMinor(it, fractionDigits) }

    /** The printed total as text, such as "1.234,50". */
    private fun totalLine(lines: List<String>, fractionDigits: Int): String? {
        totalLabels.forEach { labels ->
            lines.asReversed().firstNotNullOfOrNull { line ->
                val lower = line.lowercase()
                if (notTotalWords.any(lower::contains) || beforeSavings.containsMatchIn(line) || labels.none(lower::contains)) null
                else itemPattern.matchEntire(line)?.groupValues?.getOrNull(2)
                    ?.takeIf { (parseAmountMinor(it, fractionDigits) ?: 0) > 0 }
            }?.let { return it }
        }
        return null
    }

    internal data class FoundDate(val date: LocalDate, val alternative: LocalDate?)

    internal fun findDate(lines: List<String>, monthFirst: Boolean = false): FoundDate? = lines.firstNotNullOfOrNull { line ->
        dateRegex.find(line)?.value?.let { token -> readDate(token, monthFirst) }
    }

    private fun readDate(token: String, monthFirst: Boolean): FoundDate? {
        fun tryAll(text: String, formats: List<DateTimeFormatter>) = formats.firstNotNullOfOrNull { format ->
            try { LocalDate.parse(text, format) } catch (_: DateTimeParseException) { null }
        }
        if (token.any(Char::isLetter)) return tryAll(token.replace(",", " ").replace(Regex("\\s+"), " "), namedMonth)?.let { FoundDate(it, null) }
        val normalized = token.replace('.', '/').replace('-', '/')
        if (Regex("^\\d{4}/").containsMatchIn(normalized)) return tryAll(normalized, listOf(yearFirst))?.let { FoundDate(it, null) }
        // "11.12.2026" is day first wherever dots are used, so it is not ambiguous.
        if ('.' in token) return (tryAll(normalized, dayFirst) ?: tryAll(normalized, monthFirstFormats))?.let { FoundDate(it, null) }
        val preferred = tryAll(normalized, if (monthFirst) monthFirstFormats else dayFirst)
        val other = tryAll(normalized, if (monthFirst) dayFirst else monthFirstFormats)
        return when {
            preferred != null -> FoundDate(preferred, other?.takeIf { it != preferred })
            other != null -> FoundDate(other, null)
            else -> null
        }
    }

    /** ISO codes and unambiguous symbols printed on the invoice. "$" matches every dollar currency. */
    internal fun printedCurrencies(text: String): Set<String> = buildSet {
        val upper = text.uppercase()
        currencyCodes.filter { Regex("\\b$it\\b").containsMatchIn(upper) }.forEach(::add)
        if ('€' in text) add("EUR")
        if ('£' in text) add("GBP")
        if ('₹' in text || Regex("\\bRS\\.?\\s?\\d").containsMatchIn(upper)) add("INR")
        if ('$' in text && none { it.endsWith("D") }) addAll(listOf("USD", "AUD", "CAD", "NZD", "SGD", "HKD"))
    }

    /**
     * How well a read explains itself: items and reductions that explain a total before savings, a printed total that
     * its items reach, then any printed total, then none.
     */
    internal fun readRank(read: InvoiceAnalysis): Int = when {
        read.itemsReachSavingsTotal -> 4
        !read.totalPrinted || read.totalMinor <= 0 -> 0
        !read.balancesExactly -> 1
        read.lines.any { it.description == UNITEMISED } -> 2
        else -> 3
    }

    /**
     * Compares two independent reads of one invoice. The read that explains the printed total best wins; a different
     * total or date between the reads becomes a warning, so the user must review before saving.
     */
    fun crossCheck(primary: InvoiceAnalysis, second: InvoiceAnalysis): InvoiceAnalysis {
        val chosen = if (readRank(second) > readRank(primary)) second else primary
        val other = if (chosen === second) primary else second
        val warnings = chosen.warnings.toMutableList()
        var agreed = false
        // A total worked out from the items is not a second reading of the printed one.
        if (chosen.totalMinor > 0 && other.totalMinor > 0 && chosen.totalPrinted == other.totalPrinted) {
            if (chosen.totalMinor == other.totalMinor) agreed = true
            else warnings += "Two reads found different totals (${minorText(chosen.totalMinor)} and ${minorText(other.totalMinor)}). Check the printed total."
        }
        // Text recognition does not invent: several items that add up to the printed total prove its read, also when
        // the model could not follow a very long receipt.
        val proven = chosen === second && readRank(chosen) == 3 && chosen.lines.size > 1 && !other.totalPrinted && !other.paidTotalMissing
        if (!proven && chosen.dateDetected && other.dateDetected && chosen.date != other.date) {
            warnings += "Two reads found different dates (${chosen.date} and ${other.date}). Check the invoice date."
        }
        // A model can invent a plausible total on a photo that is too blurred to read.
        val onlyOne = chosen.totalPrinted && chosen.totalMinor > 0 && !other.totalPrinted && !proven
        if (onlyOne) {
            warnings += "Only one of two reads found the total ${minorText(chosen.totalMinor)}. Check it on the invoice, or take a sharper photo."
        }
        val borrowDate = !chosen.dateDetected && other.dateDetected
        if (borrowDate) warnings -= NO_DATE_WARNING
        return chosen.copy(
            warnings = warnings, totalCrossChecked = agreed && chosen.totalPrinted,
            totalUnconfirmed = chosen.totalUnconfirmed || (!chosen.totalPrinted && chosen.totalMinor > 0) || onlyOne || (chosen.totalMinor > 0 && other.totalPrinted && other.totalMinor > 0 && !agreed),
            date = if (borrowDate) other.date else chosen.date, dateDetected = chosen.dateDetected || other.dateDetected
        )
    }

    /**
     * Reads a printed amount into ledger hundredths. With [fractionDigits] 3 (for example KWD),
     * a separator followed by exactly three digits is a decimal point, not a thousands separator.
     */
    internal fun parseAmountMinor(raw: String, fractionDigits: Int = 2): Long? {
        var clean = raw.replace(Regex("[^0-9,.-]"), "")
        if (clean.isBlank()) return null
        val comma = clean.lastIndexOf(',')
        val dot = clean.lastIndexOf('.')
        val decimals = if (fractionDigits >= 3) 1..3 else 1..2
        val single = if (comma >= 0 && dot < 0) comma else if (dot >= 0 && comma < 0) dot else -1
        clean = when {
            comma >= 0 && dot >= 0 -> {
                val decimal = maxOf(comma, dot)
                clean.substring(0, decimal).replace(".", "").replace(",", "") + "." + clean.substring(decimal + 1)
            }
            single >= 0 && clean.count { it == clean[single] } == 1 && clean.length - single - 1 in decimals ->
                clean.substring(0, single) + "." + clean.substring(single + 1)
            else -> clean.replace(".", "").replace(",", "")
        }
        return runCatching { BigDecimal(clean).setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact() }.getOrNull()
    }

    internal fun parseTimeMinute(raw: String): Int? {
        val match = timeRegex.find(raw.trim()) ?: return null
        return match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt()
    }

    private fun normalizedCategories(categories: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        return categories.map(String::trim).filter { it.isNotBlank() && seen.add(it.lowercase()) }
            .ifEmpty { listOf("Other") }
    }

    private fun minorText(amount: Long): String = "%.2f".format(amount / 100.0)
}
