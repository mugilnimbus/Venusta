package com.venusta.server.sync

import com.venusta.server.http.asUuid
import com.venusta.server.http.uuidOrNull
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement

/** Refuses a record whose content is not valid on its own. */
internal fun validatePayload(type: RecordType, entityId: UUID, payload: JsonElement) {
    when (type) {
        RecordType.PROFILE -> payload.read<ProfilePayload>().also {
            require(it.ownerName.trim().length in 1..80) { "Profile name must be 1-80 characters" }
            require(it.currencyCode.matches(Regex("[A-Z]{3}"))) { "Currency must be a three-letter uppercase code" }
            require(it.monthStartDay in 1..31) { "Monthly cycle start day must be 1-31" }
        }
        RecordType.FINANCIAL_ACCOUNT -> payload.read<FinancialAccountPayload>().also {
            require(it.id == entityId.toString()) { "Financial account payload ID must match entity ID" }
            require(it.name.trim().length in 1..80) { "Financial account name must be 1-80 characters" }
            require(it.type in setOf("BANK", "CASH", "SAVINGS", "CREDIT_CARD", "DIGITAL_WALLET", "OTHER")) { "Financial account type is invalid" }
            require(it.openingBalanceMinor in 0..MAX_AMOUNT_MINOR) { "Financial account opening balance is outside the supported range" }
            require(it.nature in setOf("ASSET", "LIABILITY")) { "Financial account nature is invalid" }
            require(it.liquidity in setOf("LIQUID", "NON_LIQUID")) { "Financial account liquidity is invalid" }
            require(it.nature != "LIABILITY" || it.liquidity == "NON_LIQUID") { "Liability accounts cannot be available cash" }
            require(it.currencyCode == null || it.currencyCode.matches(CURRENCY_CODE)) { "Financial account currency must be a three-letter uppercase code" }
        }
        RecordType.CATEGORY -> payload.read<CategoryPayload>().also {
            require(it.id == entityId.toString()) { "Category payload ID must match entity ID" }
            require(it.name.trim().length in 2..80 && it.type in setOf("EXPENSE", "INCOME")) { "Category is invalid" }
        }
        RecordType.TRANSACTION -> payload.read<TransactionPayload>().also {
            require(it.id == entityId.toString()) { "Transaction payload ID must match entity ID" }
            require(it.amountMinor in 1..MAX_AMOUNT_MINOR) { "Transaction amount is outside the supported range" }
            require(it.type in setOf("EXPENSE", "INCOME")) { "Transaction type is invalid" }
            require(it.category.trim().length in 1..80 && it.account.trim().length in 1..80 && it.note.length <= 2_000) { "Transaction text is invalid" }
            require(it.lineItems.size <= 200) { "A transaction can contain at most 200 item allocations" }
            require(it.lineItems.all { line -> line.id.asUuid("lineItemId").toString() == line.id && line.description.trim().length in 1..160 && line.category.trim().length in 1..80 && line.amountMinor in 1..MAX_AMOUNT_MINOR }) { "Transaction item allocation is invalid" }
            require(it.lineItems.isEmpty() || it.lineItems.sumOf { line -> line.amountMinor } == it.amountMinor) { "Transaction item allocations must equal the parent amount" }
            require(it.minuteOfDay == null || it.minuteOfDay in 0..1439) { "Transaction time is invalid" }
            require(it.paymentMethod.length <= 80) { "Transaction payment method is invalid" }
            validateAttachments(it.attachments)
        }
        RecordType.BUDGET -> payload.read<BudgetPayload>().also {
            require(it.category.trim().length in 1..80 && it.monthlyLimitMinor in 1..MAX_AMOUNT_MINOR) { "Budget is invalid" }
        }
        RecordType.EXPENSE_SET -> payload.read<ExpenseSetPayload>().also {
            require(it.id == entityId.toString() && it.name.trim().length in 1..120 && it.description.length <= 500) { "Expense set is invalid" }
        }
        RecordType.TRANSFER -> payload.read<TransferPayload>().also {
            require(it.id == entityId.toString() && it.amountMinor in 1..MAX_AMOUNT_MINOR) { "Transfer is invalid" }
            require(it.fromAccount.trim().length in 1..80 && it.toAccount.trim().length in 1..80 && it.fromAccount != it.toAccount && it.note.length <= 2_000) { "Transfer text is invalid" }
            require(it.receivedMinor == null || it.receivedMinor in 1..MAX_AMOUNT_MINOR) { "Transfer received amount is outside the supported range" }
        }
        RecordType.BALANCE_CHECK -> payload.read<BalanceCheckPayload>().also {
            require(it.id == entityId.toString()) { "Balance check payload ID must match entity ID" }
            require(it.accountId.trim().length in 1..80 && it.statedMinor in -MAX_AMOUNT_MINOR..MAX_AMOUNT_MINOR) { "Balance check is invalid" }
            require(it.epochDay in -100_000L..200_000L && it.note.length <= 500) { "Balance check date or note is invalid" }
        }
        RecordType.MONTH_LOCK -> payload.read<MonthLockPayload>().also {
            require(it.id == entityId.toString()) { "Month lock payload ID must match entity ID" }
            require(it.month.matches(Regex("""\d{4}-(0[1-9]|1[0-2])"""))) { "Month lock month must be yyyy-MM" }
        }
        RecordType.EXCHANGE_RATE -> payload.read<ExchangeRatePayload>().also {
            require(it.id == entityId.toString()) { "Exchange rate payload ID must match entity ID" }
            require(it.base.matches(CURRENCY_CODE) && it.quote.matches(CURRENCY_CODE) && it.base != it.quote) { "Exchange rate currencies are invalid" }
            require(it.rate.matches(Regex("""\d{1,12}(\.\d{1,12})?""")) && it.rate.toBigDecimal().signum() > 0) { "Exchange rate must be a positive decimal" }
            require(it.epochDay in -100_000L..200_000L && it.note.length <= 500) { "Exchange rate date or note is invalid" }
        }
        RecordType.LOAN -> payload.read<LoanPayload>().also {
            require(it.id == entityId.toString() && it.counterparty.trim().length in 1..120 && it.principalMinor in 1..MAX_AMOUNT_MINOR) { "Loan is invalid" }
            require(it.direction in setOf("BORROWED", "LENT") && it.planType in LOAN_PLANS) { "Loan direction or repayment plan is invalid" }
            require(it.interestMode in setOf("KNOWN_RATE", "DERIVED_FROM_PAYMENT", "VARIABLE_RATE")) { "Loan interest mode is invalid" }
            require(it.account.trim().length in 1..80 && it.annualInterestBps in 0..1_000_000 && it.termMonths in 1..1_200 && it.dueDay in 1..31) { "Loan schedule is invalid" }
            require(it.monthlyPaymentMinor in 0..MAX_AMOUNT_MINOR && it.note.length <= 2_000) { "Loan payment or note is invalid" }
            require(it.firstDueEpochDay == null || it.firstDueEpochDay >= it.startEpochDay) { "First repayment cannot be before the loan" }
            require(it.reminderDaysBefore in setOf(1, 3) && it.customRepayments.size <= 1_200) { "Loan reminder or custom schedule is invalid" }
            require(it.customRepayments.all { payment -> payment.id.asUuid("plannedPaymentId").toString() == payment.id && payment.amountMinor in 1..MAX_AMOUNT_MINOR && payment.dueEpochDay >= it.startEpochDay }) { "Custom loan payment is invalid" }
            require(it.cashTreatment in setOf("FULL_HISTORY", "LIABILITY_ONLY", "CURRENT_REMAINDER")) { "Loan cash treatment is invalid" }
            require(it.initialCashImpactMinor in 0..it.principalMinor) { "Loan cash impact is invalid" }
            require(it.purpose in setOf("CASH", "VEHICLE", "PROPERTY", "PRODUCT", "EDUCATION", "OTHER")) { "Loan purpose is invalid" }
            require(it.downPaymentMinor in 0..MAX_AMOUNT_MINOR && it.initialAccountChangeMinor in -MAX_AMOUNT_MINOR..MAX_AMOUNT_MINOR) { "Loan initial payment is invalid" }
            require(it.purpose == "CASH" || (it.direction == "BORROWED" && it.cashTreatment != "CURRENT_REMAINDER" && it.initialCashImpactMinor == 0L)) { "Financed purchase cash treatment is invalid" }
            require(it.purpose == "CASH" || it.initialAccountChangeMinor == 0L || it.initialAccountChangeMinor == -it.downPaymentMinor) { "Financed purchase cannot create borrowed cash" }
            require(it.interestBasis in setOf("REDUCING", "FLAT") && it.dayCount in setOf("ACTUAL_365", "ACTUAL_360", "EQUAL_MONTHS") && it.unpaidInterest in setOf("SEPARATE", "ADDED")) { "Loan interest terms are invalid" }
            require(it.balloonMinor in 0 until it.principalMinor && (it.planType != "BALLOON" || it.balloonMinor > 0)) { "Loan last payment is invalid" }
            require(it.rateChanges.size <= 1_200 && it.rateChanges.distinctBy { change -> change.epochDay }.size == it.rateChanges.size) { "Loan rate changes are invalid" }
            require(it.rateChanges.all { change -> change.epochDay >= it.startEpochDay && change.annualInterestBps in 0..1_000_000 && (change.monthlyPaymentMinor == null || change.monthlyPaymentMinor in 1..MAX_AMOUNT_MINOR) }) { "Loan rate change is invalid" }
            require(it.fees.size <= 1_200 && it.fees.all { fee -> fee.id.asUuid("feeId").toString() == fee.id && fee.amountMinor in 1..MAX_AMOUNT_MINOR && fee.epochDay >= it.startEpochDay && (fee.account == null || fee.account.trim().length in 1..80) }) { "Loan fee is invalid" }
            require(it.planType != "OPEN" || (it.annualInterestBps == 0 && it.rateChanges.isEmpty() && it.fees.isEmpty() && it.purpose == "CASH")) { "A running account has no interest and no fees" }
            require((it.reconciledBalanceMinor == null) == (it.reconciledEpochDay == null)) { "Loan reconciliation is incomplete" }
            require(it.reconciledBalanceMinor == null || it.reconciledBalanceMinor in 0..MAX_AMOUNT_MINOR) { "Loan reconciled balance is invalid" }
        }
        RecordType.LOAN_PAYMENT -> payload.read<LoanPaymentPayload>().also {
            require(it.id == entityId.toString()) { "Loan payment payload ID must match entity ID" }
            require(it.loanId.asUuid("loanId").toString() == it.loanId && it.amountMinor in 1..MAX_AMOUNT_MINOR) { "Loan payment is invalid" }
            require(it.principalMinor in 0..it.amountMinor && it.interestMinor in 0..it.amountMinor && it.principalMinor + it.interestMinor == it.amountMinor) { "Loan payment split is invalid" }
            require(it.account.trim().length in 1..80 && it.note.length <= 2_000) { "Loan payment text is invalid" }
            require(it.origin in setOf("MANUAL", "HISTORICAL_RECONCILIATION")) { "Loan payment origin is invalid" }
            require(it.kind == "REPAYMENT" || (it.kind == "ADVANCE" && it.interestMinor == 0L)) { "Loan payment kind is invalid" }
        }
        RecordType.SCHEDULED_PAYMENT -> payload.read<ScheduledPaymentPayload>().also {
            require(it.id == entityId.toString() && it.title.trim().length in 1..160 && it.amountMinor in 1..MAX_AMOUNT_MINOR) { "Scheduled payment is invalid" }
            require(it.category.trim().length in 1..80 && it.account.trim().length in 1..80 && it.note.length <= 2_000) { "Scheduled payment text is invalid" }
            require(it.intervalCount in 1..10_000 && it.intervalUnit in setOf("DAYS", "WEEKS", "MONTHS", "YEARS") && it.reminderDaysBefore in setOf(1, 3)) { "Scheduled payment interval is invalid" }
            require(it.completedDueEpochDays.size <= 20_000 && it.completedDueEpochDays.distinct().size == it.completedDueEpochDays.size) { "Scheduled payment completion history is invalid" }
        }
        RecordType.INVESTMENT -> payload.read<InvestmentPayload>().also {
            require(it.id == entityId.toString() && it.name.trim().length in 1..120) { "Investment is invalid" }
            require(it.kind in setOf("PASSIVE", "STARTUP") && it.ownershipBps in 1..10_000 && it.description.length <= 2_000) { "Investment ownership or text is invalid" }
            require(it.ledgerScope in setOf("WHOLE_COMPANY", "OWNERS_SHARE")) { "Investment ledger scope is invalid" }
        }
        RecordType.INVESTMENT_ACCOUNT -> payload.read<InvestmentAccountPayload>().also {
            require(it.id == entityId.toString() && uuidOrNull(it.investmentId) != null && it.name.trim().length in 1..80) { "Investment account is invalid" }
            require(it.type in setOf("BANK", "CASH", "DIGITAL_WALLET", "OTHER")) { "Investment account type is invalid" }
        }
        RecordType.INVESTMENT_ENTRY -> payload.read<InvestmentEntryPayload>().also {
            require(it.id == entityId.toString() && uuidOrNull(it.investmentId) != null && it.amountMinor in 1..MAX_AMOUNT_MINOR) { "Investment entry is invalid" }
            require(it.type in INVESTMENT_ENTRY_TYPES && it.category.trim().length in 1..80 && it.note.length <= 2_000 && it.counterparty.length <= 120) { "Investment entry text or type is invalid" }
            require(it.basisMinor in 0..MAX_AMOUNT_MINOR && it.principalMinor in 0..it.amountMinor) { "Investment basis or principal is invalid" }
            validateAttachments(it.attachments)
        }
        RecordType.INVESTMENT_VALUATION -> payload.read<InvestmentValuationPayload>().also {
            require(it.id == entityId.toString() && uuidOrNull(it.investmentId) != null && it.valueMinor in 0..MAX_AMOUNT_MINOR && it.note.length <= 500) { "Investment valuation is invalid" }
        }
        RecordType.GROUP -> payload.read<GroupPayload>().also {
            require(it.id == entityId.toString()) { "Group payload ID must match entity ID" }
            require(it.name.trim().length in 1..120 && it.members.size in 1..100 && it.members.all { name -> name.trim().length in 1..80 }) { "Group is invalid" }
        }
        RecordType.GROUP_EXPENSE -> payload.read<GroupExpensePayload>().also {
            require(it.id == entityId.toString()) { "Expense payload ID must match entity ID" }
            require(it.title.trim().length in 1..160 && it.amountMinor in 1..MAX_AMOUNT_MINOR && it.paidBy.trim().length in 1..80) { "Shared expense is invalid" }
            require(it.participants.isNotEmpty() && it.participants.size <= 100 && it.participants.distinct().size == it.participants.size) { "Expense participants are invalid" }
            require(it.note.length <= 2_000) { "Expense note is too long" }
            require(it.type in setOf("EXPENSE", "INCOME") && it.category.trim().length in 1..80 && it.account.trim().length in 1..80) { "Shared entry type, category, or account is invalid" }
            validateAttachments(it.attachments)
        }
        RecordType.SETTLEMENT -> payload.read<SettlementPayload>().also {
            require(it.id == entityId.toString()) { "Settlement payload ID must match entity ID" }
            require(it.from.trim().length in 1..80 && it.to.trim().length in 1..80 && it.from != it.to && it.amountMinor in 1..MAX_AMOUNT_MINOR) { "Settlement is invalid" }
            require(it.account == null || it.account.trim().length in 1..80) { "Settlement account is invalid" }
        }
    }
}

private fun validateAttachments(attachments: List<AttachmentPayload>) {
    require(attachments.size <= 3) { "An entry can contain at most three attachments" }
    attachments.forEach { attachment ->
        require(attachment.id.asUuid("attachmentId").toString() == attachment.id) { "Attachment ID is invalid" }
        require(attachment.fileName.trim().length in 1..180 && attachment.mimeType.trim().length in 1..120) { "Attachment metadata is invalid" }
        require(attachment.sizeBytes in 0..MAX_ATTACHMENT_BYTES && attachment.base64Data.length <= MAX_ATTACHMENT_BASE64_CHARS) { "Attachment is larger than 5 MB" }
        val decoded = runCatching { Base64.getDecoder().decode(attachment.base64Data) }.getOrElse { throw IllegalArgumentException("Attachment content is not valid base64") }
        require(decoded.size.toLong() == attachment.sizeBytes) { "Attachment size does not match its content" }
    }
}

internal val recordJson = Json { ignoreUnknownKeys = true }

internal inline fun <reified T> JsonElement.read(): T = recordJson.decodeFromJsonElement(this)

private const val MAX_AMOUNT_MINOR = 100_000_000_000_000L
private const val MAX_ATTACHMENT_BYTES = 5L * 1024L * 1024L
private const val MAX_ATTACHMENT_BASE64_CHARS = 7_000_000
private val CURRENCY_CODE = Regex("[A-Z]{3}")
private val LOAN_PLANS = setOf("ONE_TIME", "CUSTOM", "MONTHLY", "EMI", "EQUAL_PRINCIPAL", "INTEREST_ONLY", "BALLOON", "OPEN")
private val INVESTMENT_ENTRY_TYPES = setOf(
    "CONTRIBUTION", "OPERATING_INCOME", "OPERATING_EXPENSE", "DIVIDEND", "OWNER_SALARY",
    "CAPITAL_RETURN", "INVESTMENT_SALE", "INVESTMENT_FEE", "ASSET_PURCHASE", "ASSET_SALE",
    "BUSINESS_LOAN_RECEIVED", "BUSINESS_LOAN_PAYMENT", "BUSINESS_TRANSFER"
)
