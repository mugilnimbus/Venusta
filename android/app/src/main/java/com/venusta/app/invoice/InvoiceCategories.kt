package com.venusta.app.invoice

import com.venusta.app.data.expenseCategoryGuide
import java.time.LocalDate
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Puts items into categories: from earlier choices, plain rules, or the model, which may only propose a new one. */
object InvoiceCategories {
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
        val detectedTime = root["transaction_time"]?.jsonPrimitive?.content?.trim()?.let(InvoiceDates::parseTimeMinute)
        val paymentMethod = root["payment_method"]?.jsonPrimitive?.content?.trim()?.take(80)
            ?.takeUnless { it.equals("null", true) || it.equals("unknown", true) || it.contains(" or null") }.orEmpty()
        return analysis.copy(
            warnings = (if (detectedDate == null) analysis.warnings else analysis.warnings.map {
                if (it == InvoiceDates.NO_DATE_WARNING) "The local model read the date as $detectedDate. Check the invoice date." else it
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

    internal data class Suggestion(val category: String, val confidence: Float, val reason: String, val source: CategorySuggestionSource)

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

    internal fun categorize(description: String, merchant: String, allowed: List<String>, history: List<CategoryHistoryExample>): Suggestion {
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

    internal fun normalizedCategories(categories: List<String>): List<String> {
        val seen = mutableSetOf<String>()
        return categories.map(String::trim).filter { it.isNotBlank() && seen.add(it.lowercase()) }
            .ifEmpty { listOf("Other") }
    }
}
