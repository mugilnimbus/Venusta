package com.venusta.app.invoice

import com.venusta.app.assistant.matches
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.Locale

object InvoiceParser {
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

    fun parse(
        rawText: String,
        categories: List<String>,
        history: List<CategoryHistoryExample> = emptyList(),
        today: LocalDate = LocalDate.now(),
        currencyCode: String? = null,
        monthFirst: Boolean = Locale.getDefault().country in InvoiceDates.monthFirstCountries
    ): InvoiceAnalysis {
        val fractionDigits = currencyCode?.let { code -> runCatching { java.util.Currency.getInstance(code).defaultFractionDigits }.getOrNull() } ?: 2
        val allowed = InvoiceCategories.normalizedCategories(categories)
        val cleanLines = rawText.lineSequence().map { closeSpacedNumbers(it.trim().replace(Regex("\\s+"), " ")) }
            .filter { it.isNotBlank() }.toList().let { joinSplitCells(it, fractionDigits) }
        val merchant = (cleanLines.firstNotNullOfOrNull { line ->
            counterpartyPattern.matchEntire(line)?.groupValues?.get(1)?.trim()?.takeIf { parseItemLine(line, fractionDigits) == null }
        }
            ?: cleanLines.firstOrNull { line -> looksLikeMerchant(line, fractionDigits) })?.replace(pageHeading, "")?.take(100) ?: "Scanned invoice"
        val printedOrder = InvoiceDates.printedMonthFirst(cleanLines.joinToString("\n"))
        val foundDate = InvoiceDates.findDate(cleanLines, printedOrder ?: monthFirst)?.let { found ->
            val other = found.alternative
            when {
                // An invoice is not from the future, so the other order is the right one.
                other != null && found.date.isAfter(today) && !other.isAfter(today) -> InvoiceDates.FoundDate(other, null)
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
            InvoiceCategories.categorize(description, merchant, allowed, history).let { suggestion ->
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
                val suggestion = InvoiceCategories.categorize(merchant, merchant, allowed, history)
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
            detectedDate == null -> warnings += InvoiceDates.NO_DATE_WARNING
            foundDate.alternative != null -> warnings += "The date could be ${foundDate.date} or ${foundDate.alternative}. Check the invoice date."
        }
        printedCurrencies(rawText).takeIf { it.isNotEmpty() && currencyCode != null && currencyCode.uppercase() !in it }?.let { printed ->
            warnings += "The invoice looks like it is in ${printed.sorted().joinToString(" or ")}, not $currencyCode. Amounts are not converted."
        }
        val transactionTime = cleanLines.firstNotNullOfOrNull { line ->
            InvoiceDates.timeRegex.find(line)?.let { match -> match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt() }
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

    private const val UNITEMISED = "Tax, tip or unitemised amount"

    internal fun closeSpacedNumbers(line: String): String = line
        .replace(taxGroup, "$1")
        .replace(InvoiceDates.misreadTime) { m ->
            if (m.value.count(Char::isDigit) < 2) m.value else m.value.replace(Regex("[lI|]"), "1").replace(Regex("[oO]"), "0")
        }
        .replace(InvoiceDates.spacedDate) { m -> m.groupValues[1] + m.groupValues[2] + m.groupValues[3] + m.groupValues[2] + m.groupValues[4] }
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
            if (loneAmount.matches(name) || InvoiceDates.dateRegex.containsMatchIn(name)) { joined += name; continue }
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
            InvoiceDates.dateRegex.find(line) == null && bareAmount(line, fractionDigits) == null && totalLabels.flatten().none(lower::contains) &&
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
        if (InvoiceDates.dateRegex.findAll(line).any { amountStart in it.range }) return null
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
            InvoiceDates.dateRegex.find(line)?.value?.length?.let { it < line.length - 3 } != false &&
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
        if (borrowDate) warnings -= InvoiceDates.NO_DATE_WARNING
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

    private fun minorText(amount: Long): String = "%.2f".format(amount / 100.0)
}
