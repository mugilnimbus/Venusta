package com.venusta.app.sync

import com.venusta.app.data.*
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A ledger with one record of every kind, as the phone uploads it, equals docs/protocol/ledger_upload.json.
 * The server test ServerDatabaseTest sends that same file to a real server, so the two sides cannot drift apart.
 * After an intended change, write the file again: VENUSTA_WRITE_FIXTURES=1 ./gradlew :app:testDebugUnitTest --tests '*LedgerSyncFixtureTest*'
 */
class LedgerSyncFixtureTest {
    private val day = 20_800L
    private fun id(name: String) = FinanceRepository.stableId("fixture:$name")
    private val receipt = EntryAttachment(id("receipt"), "receipt.txt", "image/png", 8, "iVBORw0KGgo=")

    private val ledger = FinanceState(
        ownerName = "Asha", currencyCode = "EUR", monthStartDay = 5,
        financialAccounts = FinanceState.defaultFinancialAccounts +
            FinancialAccount(id("wallet"), "Dollar wallet", FinancialAccountType.DIGITAL_WALLET, openingBalanceMinor = 5_000, openingEpochDay = day - 400, currencyCode = "USD"),
        categories = listOf(LedgerCategory(id("music"), "Music", TransactionType.EXPENSE)),
        expenseSets = listOf(ExpenseSet(id("trip"), "Trip", "Summer")),
        budgets = listOf(Budget("Food", 45_000)),
        transactions = listOf(
            Transaction(id("salary"), 250_000, TransactionType.INCOME, "Salary", DEFAULT_BANK_ACCOUNT_ID, day - 10),
            Transaction(id("shop"), 1_760, TransactionType.EXPENSE, "Mixed", DEFAULT_BANK_ACCOUNT_ID, day, "Milk & Brot für 2 – ₹", id("trip"), listOf(receipt),
                listOf(TransactionLineItem(id("milk"), "Milk", 420, "Food"), TransactionLineItem(id("bus"), "Bus", 1_340, "Transport")), minuteOfDay = 615, paymentMethod = "Card"),
            Transaction(id("phone-paid"), 899, TransactionType.EXPENSE, "Bills", DEFAULT_CREDIT_CARD_ACCOUNT_ID, day - 3, scheduledPaymentId = id("phone"), scheduledDueEpochDay = day - 3)
        ),
        transfers = listOf(AccountTransfer(id("top-up"), 5_000, DEFAULT_BANK_ACCOUNT_ID, id("wallet"), day - 3, "Top up", receivedMinor = 5_400)),
        loans = listOf(
            Loan(id("car"), "Car bank", LoanDirection.BORROWED, 1_000_000, DEFAULT_BANK_ACCOUNT_ID, day - 200, planType = LoanPlanType.EMI, annualInterestBps = 950,
                termMonths = 60, dueDay = 5, monthlyPaymentMinor = 21_000, purpose = LoanPurpose.VEHICLE, cashTreatment = LoanCashTreatment.LIABILITY_ONLY, initialCashImpactMinor = 0),
            Loan(id("ravi"), "Ravi", LoanDirection.LENT, 50_000, DEFAULT_CASH_ACCOUNT_ID, day - 60, planType = LoanPlanType.CUSTOM,
                customRepayments = listOf(PlannedLoanPayment(id("ravi-1"), day + 30, 50_000)))
        ),
        loanPayments = listOf(LoanPayment(id("car-1"), id("car"), 21_000, 13_000, 8_000, DEFAULT_BANK_ACCOUNT_ID, day - 5)),
        scheduledPayments = listOf(ScheduledPayment(id("phone"), "Phone bill", 899, "Bills", DEFAULT_CREDIT_CARD_ACCOUNT_ID, day - 33, completedDueEpochDays = listOf(day - 33, day - 3))),
        investments = listOf(Investment(id("cafe"), "Cafe", InvestmentKind.STARTUP, ownershipBps = 2_500, startEpochDay = day - 200)),
        investmentAccounts = listOf(InvestmentAccount(id("till"), id("cafe"), "Till", InvestmentAccountType.CASH)),
        investmentEntries = listOf(InvestmentEntry(id("capital"), id("cafe"), InvestmentEntryType.CONTRIBUTION, 100_000, "Capital", personalAccountId = DEFAULT_BANK_ACCOUNT_ID,
            investmentAccountId = id("till"), epochDay = day - 200)),
        investmentValuations = listOf(InvestmentValuation(id("value"), id("cafe"), 130_000, day)),
        exchangeRates = listOf(ExchangeRate(id("rate"), day, "EUR", "USD", "1.08", "Card statement")),
        balanceChecks = listOf(BalanceCheck(id("check"), DEFAULT_BANK_ACCOUNT_ID, day, 90_000)),
        monthLocks = listOf(MonthLock(id("lock"), "2026-01", 1_770_000_000_000)),
        groups = listOf(FriendGroup(id("flat"), "Flat", listOf("You", "Meera"),
            expenses = listOf(SharedExpense(id("power"), "Electricity", 3_000, "You", listOf("You", "Meera"), day, category = "Bills")),
            settlements = listOf(Settlement(id("settled"), "Meera", "You", 1_000, day - 1, account = DEFAULT_BANK_ACCOUNT_ID))))
    )

    /** The phone gives each change a random ID and time; the file needs the same ones every time. */
    private val upload = SyncPushRequest(FinanceRepository.allEntityOperations(ledger).map {
        SyncOperation(id("operation:${it.entityType}:${it.entityId}"), it.entityType, it.entityId, it.action, it.scopeType, it.scopeId, it.baseVersion, it.payloadJson?.let(Json::parseToJsonElement))
    })

    @Test
    fun theUploadEqualsTheSharedFile() {
        val json = Json { encodeDefaults = true; prettyPrint = true; prettyPrintIndent = "  " }
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/protocol") }.first { it.isDirectory }.resolve("ledger_upload.json")
        if (System.getenv("VENUSTA_WRITE_FIXTURES") != null) file.writeText(json.encodeToString(SyncPushRequest.serializer(), upload) + "\n")
        val shared = json.decodeFromString(SyncPushRequest.serializer(), file.readText())
        assertEquals(shared.operations.map { it.entityType to it.entityId }, upload.operations.map { it.entityType to it.entityId })
        shared.operations.zip(upload.operations).forEach { (expected, actual) -> assertEquals("${expected.entityType} changed", expected, actual) }
    }

    @Test
    fun aNewKindOfRecordMustJoinTheUpload() {
        val lists = FinanceState::class.java.declaredFields.filter { List::class.java.isAssignableFrom(it.type) && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        lists.forEach { it.isAccessible = true; assertTrue("Add a record to ${it.name} in this test", (it.get(ledger) as List<*>).isNotEmpty()) }
        // Every list is one kind; the profile, group expenses and settlements come on top.
        assertEquals(lists.size + 3, upload.operations.map { it.entityType }.distinct().size)
    }
}
