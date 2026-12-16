package com.venusta.app

import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Payment and bank screenshots, German receipts, the photo card's account, and unsaved cards in the turn request. */
class ScreenshotParsingTest {
    private val today = LocalDate.of(2026, 12, 16)
    private val categories = listOf("Food", "Transport", "Other")

    private fun parse(text: String, monthFirst: Boolean = true) =
        InvoiceIntelligence.parse(text, categories, today = today, currencyCode = "EUR", monthFirst = monthFirst)

    @Test
    fun `a payment screenshot takes the lone amount, not the card number`() {
        val result = parse("09:41\nPayment successful\n€45.00\nto City Parking Garage\n14 Dec 2026, 09:12\nPaid with Visa ***** 4821\nReference PK-88213")
        assertEquals(4_500L, result.totalMinor)
        assertEquals("City Parking Garage", result.merchant)
        assertEquals(LocalDate.of(2026, 12, 14), result.date)
        assertEquals("Transport", result.lines.single().category)
        assertTrue(result.warnings.none { "line items" in it })
    }

    @Test
    fun `a minus amount on a bank screen is an expense with the merchant below the headings`() {
        val result = parse("09:41\nBank account\nCard transaction\nUber *Trip\n-€18.20\n13 Dec 2026, 23:05\nCategory: Travel")
        assertEquals(1_820L, result.totalMinor)
        assertEquals("Uber *Trip", result.merchant)
        assertEquals(ScannedRecordType.EXPENSE, result.suggestedRecordType)
    }

    @Test
    fun `a plus amount is income and the year in a date is not a price`() {
        val result = parse("09:41\nPayment received\n+€750.00\nfrom Studio North\nInvoice 2026-114 · Design work\n9 Dec 2026\nTo: Bank account")
        assertEquals(75_000L, result.totalMinor)
        assertEquals("Studio North", result.merchant)
        assertEquals(ScannedRecordType.INCOME, result.suggestedRecordType)
        // The model cannot turn printed income back into an expense.
        val after = InvoiceIntelligence.applyLlmResponse(result, """{"record_type":"EXPENSE","assignments":[]}""", categories)
        assertEquals(ScannedRecordType.INCOME, after.suggestedRecordType)
    }

    @Test
    fun `several amounts on one screen are not taken as one total`() {
        val result = parse("Recent transactions\nSpar -€23.10\nShell -€61.40\n€15.99\n€4.00")
        assertEquals(0L, result.totalMinor)
    }

    @Test
    fun `a German receipt reads Summe, skips cash given and change, and reads a dotted date day first`() {
        val result = parse("BÄCKEREI SONNE\nDatum: 11.12.2026 Zeit: 07:30\nBrezel 1,20\nKaffee 2,80\nSUMME EUR 4,00\nBAR 5,00\nRÜCKGELD 1,00")
        assertEquals(400L, result.totalMinor)
        assertTrue(result.balancesExactly)
        assertEquals(LocalDate.of(2026, 12, 11), result.date)
        assertEquals("BÄCKEREI SONNE", result.merchant)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertEquals("BAR 5,00", result.paymentMethod)
    }

    @Test
    fun `a month name before the day is a date`() {
        assertEquals(LocalDate.of(2026, 12, 10), parse("SUNSET DINER\nDec 10, 2026 7:48 PM\nBurger 14.00\nTOTAL 14.00").date)
    }

    @Test
    fun `a date line is not the merchant`() {
        assertEquals("Scanned invoice", parse("Date: 2026-12-09\nApples 1kg 3.20\nTOTAL EUR 3.20\nMASTERCARD").merchant)
    }

    @Test
    fun `a merchant called Bar is not cash`() {
        assertEquals("", parse("SUSHI BAR\nMiso soup 4.00\nTOTAL 4.00").paymentMethod)
    }

    private val accounts = listOf(
        FinancialAccount("bank", "Bank", FinancialAccountType.BANK),
        FinancialAccount("cash", "Cash", FinancialAccountType.CASH),
        FinancialAccount("visa", "Visa", FinancialAccountType.CREDIT_CARD)
    )

    @Test
    fun `the photo card account follows the payment line`() {
        assertEquals("cash", photoAccount("CASH 10.00", accounts)?.id)
        assertEquals("cash", photoAccount("BAR 5,00", accounts)?.id)
        assertEquals("visa", photoAccount("VISA ***** 4821 11.47", accounts)?.id)
        assertEquals("visa", photoAccount("Credit card", accounts)?.id)
        assertEquals("bank", photoAccount("Card transaction", accounts)?.id)
        assertEquals("bank", photoAccount("", accounts)?.id)
        // No account named for the brand: the first account, not a guess.
        assertEquals("bank", photoAccount("MASTERCARD", accounts)?.id)
    }

    @Test
    fun `an income screenshot becomes an income card`() {
        val analysis = parse("Payment received\n+€750.00\nfrom Studio North\n9 Dec 2026")
        val draft = invoiceDraft(analysis, null, FinanceState(financialAccounts = accounts))
        assertEquals(TransactionType.INCOME, draft.type)
    }

    @Test
    fun `unsaved cards are sent with the turn, and none when there are none`() {
        val state = FinanceState(financialAccounts = accounts)
        val card = AssistantEntryDraft(
            source = AssistantEntrySource.CHAT, type = TransactionType.EXPENSE, amountMinor = 1_200, category = "Food",
            accountId = "cash", accountName = "Cash", date = LocalDate.of(2026, 12, 15), note = "Lunch"
        )
        val request = assistantTurnRequest(state, "HOME", today, 0, null, "no, make it 15", listOf(card))
        assertTrue(request, "expense 12.00 Food, account Cash, 2026-12-15, note Lunch" in request)
        assertFalse(assistantTurnRequest(state, "HOME", today, 0, null, "hi").contains("unsaved_cards"))
    }
}
