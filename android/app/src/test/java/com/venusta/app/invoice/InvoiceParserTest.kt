package com.venusta.app.invoice

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InvoiceParserTest {
    private val today = LocalDate.of(2026, 6, 30)
    private val categories = listOf("Food", "Shopping", "Other")
    private fun parse(text: String, currency: String? = "EUR", monthFirst: Boolean = false) =
        InvoiceParser.parse(text, categories, today = today, currencyCode = currency, monthFirst = monthFirst)
    private val invoiceDay = LocalDate.of(2026, 12, 23)
    private fun readInvoice(text: String, currency: String = "EUR") =
        InvoiceParser.parse(text, categories, today = invoiceDay, currencyCode = currency, monthFirst = false)
    private val savingsReceipt = """
        CORNER MARKET
        ORANGE JUICE €5.49
        REWARDS PRICE -€1.49
        BOTTLE DEPOSIT €0.25
        APPLES LOOSE
        1.120kg @ €1.82/kg €2.04
        SHAMPOO €7.40
        REWARDS PRICE -€3.40
        LEMONADE €4.29
        REWARDS PRICE -€0.29
        Deposit Total: €0.25
        TOTAL (WITHOUT SAVING) €19.47
    """.trimIndent()
    private val screenshotDay = LocalDate.of(2026, 12, 16)
    private val screenshotCategories = listOf("Food", "Transport", "Other")
    private fun readScreenshot(text: String, monthFirst: Boolean = true) =
        InvoiceParser.parse(text, screenshotCategories, today = screenshotDay, currencyCode = "EUR", monthFirst = monthFirst)

    @Test fun `invoice items use only existing categories and reconcile to total`() {
        val result = InvoiceParser.parse(
            rawText = """
                CORNER CAFE
                24/08/2026
                Coffee 3.50
                Bus ticket 2.40
                TOTAL 6.50
            """.trimIndent(),
            categories = listOf("Food", "Transport", "Other"),
            today = LocalDate.of(2026, 8, 24)
        )

        assertEquals("CORNER CAFE", result.merchant)
        assertEquals(LocalDate.of(2026, 8, 24), result.date)
        assertEquals(650, result.totalMinor)
        assertEquals(650, result.allocatedMinor)
        assertTrue(result.balancesExactly)
        assertEquals(listOf("Food", "Transport", "Other"), result.lines.map { it.category }.distinct())
        assertEquals("Tax, tip or unitemised amount", result.lines.last().description)
    }

    @Test fun `amount parser accepts comma decimal and thousands separators`() {
        assertEquals(123_456L, InvoiceParser.parseAmountMinor("€1.234,56"))
        assertEquals(123_456L, InvoiceParser.parseAmountMinor("1,234.56"))
        assertEquals(250L, InvoiceParser.parseAmountMinor("2,50"))
    }

    @Test fun `sample photographed invoice format parses ISO currency and written date`() {
        val result = InvoiceParser.parse(
            rawText = """
                VENUSTA TEST MARKET
                12 ORBIT STREET
                DUBLIN
                Invoice: SJ-2026-0825
                25 Aug 2026 14:32
                Whole Milk EUR 2.40
                Brown Bread EUR 1.80
                Bus Ticket EUR 3.50
                USB-C Cable EUR 8.30
                VAT EUR 1.60
                TOTAL EUR 17.60
                CARD PAYMENT
            """.trimIndent(),
            categories = listOf("Food", "Transport", "Shopping", "Other"),
            today = LocalDate.of(2026, 8, 25)
        )

        assertEquals("VENUSTA TEST MARKET", result.merchant)
        assertEquals(LocalDate.of(2026, 8, 25), result.date)
        assertEquals(1_760L, result.totalMinor)
        assertEquals(1_760L, result.allocatedMinor)
        assertTrue(result.balancesExactly)
        assertEquals(listOf(240L, 180L, 350L, 830L, 160L), result.lines.map { it.amountMinor })
        assertEquals(listOf("Food", "Food", "Transport", "Shopping", "Other"), result.lines.map { it.category })
        assertEquals(14 * 60 + 32, result.transactionMinuteOfDay)
        assertTrue(result.paymentMethod.contains("CARD", true))
    }

    @Test fun `grand total wins over a later loyalty or savings line`() {
        val result = parse("SHOP\n12/03/2026\nMilk 2.50\nBread 1.50\nGRAND TOTAL 4.00\nTotal savings 0.80\nPoints balance total 1234")
        assertEquals(400L, result.totalMinor)
        assertTrue(result.balancesExactly)
    }

    @Test fun `quantity before price is not glued into the amount`() {
        val result = parse("CAFE\n12/03/2026\nCoffee 2 3.50\nTOTAL 3.50")
        assertEquals(listOf(350L), result.lines.map { it.amountMinor })
    }

    @Test fun `identifiers and phone numbers are not items`() {
        val result = parse("SHOP\n12/03/2026\nTel 0123456789\nOrder # 5521\nMilk 2.50\nTOTAL 2.50")
        assertEquals(listOf("Milk"), result.lines.map { it.description })
    }

    @Test fun `three decimal currency reads the third digit as decimals`() {
        assertEquals(125L, InvoiceParser.parseAmountMinor("1.250", fractionDigits = 3))
        assertEquals(125_000L, InvoiceParser.parseAmountMinor("1,250"))
        assertEquals(1_250L, InvoiceParser.parseAmountMinor("12,50"))
    }

    @Test fun `a different printed currency is flagged`() {
        val result = parse("SHOP\n12/03/2026\nMilk GBP 2.50\nTOTAL GBP 2.50", currency = "INR")
        assertTrue(result.warnings.any { "GBP" in it && "not converted" in it })
    }

    @Test fun `cross check marks agreeing totals and flags different ones`() {
        val first = parse("SHOP\n12/03/2026\nMilk 2.50\nTOTAL 2.50")
        val agreed = InvoiceParser.crossCheck(first, parse("SHOP\n12/03/2026\nMilk 2.50\nTOTAL 2.50"))
        assertTrue(agreed.totalCrossChecked)
        val differs = InvoiceParser.crossCheck(first, parse("SHOP\n12/03/2026\nMilk 2.80\nTOTAL 2.80"))
        assertTrue(!differs.totalCrossChecked && differs.warnings.any { "different totals" in it })
    }

    @Test fun `thousands with a space and Indian and Swiss grouping are read whole`() {
        val result = readInvoice("SHARMA\nCeiling fan Rs 34, 500.00\nWire coil Rs 8,990.00\nGRAND TOTAL Rs 43, 490.00", "INR")
        assertEquals(listOf(3_450_000L, 899_000L), result.lines.map { it.amountMinor })
        assertEquals(4_349_000L, result.totalMinor)
        assertEquals(12_345_600L, InvoiceParser.findTotal(listOf("TOTAL 1,23,456.00")))
        assertEquals(123_450L, InvoiceParser.findTotal(listOf("TOTAL CHF 1'234.50")))
    }

    @Test fun `street and card numbers are not items when the invoice prints cents`() {
        val result = readInvoice("BIOMARKT\nHauptstrasse 5\n11.12.2026\nMilch 13,20\nSUMME EUR 13,20\nPage 1")
        assertEquals(listOf("Milch"), result.lines.map { it.description })
        assertTrue(result.balancesExactly)
        val payment = readInvoice("Payment successful\n€45.00\nto City Parking Garage\n14 Dec 2026\nPaid with Visa e 4821")
        assertEquals(4_500L, payment.totalMinor)
        assertTrue(payment.balancesExactly)
    }

    @Test fun `a discount is spread over the items and the invoice balances`() {
        val result = readInvoice("MARKET\nMilk 10.00\nBread 20.00\nLoyalty discount -3.00\nTOTAL 27.00")
        assertEquals(listOf(900L, 1_800L), result.lines.map { it.amountMinor })
        assertTrue(result.balancesExactly)
        assertTrue(result.warnings.any { "discount of 3.00" in it })
        assertEquals(2_697L, readInvoice("MARKET\nA1 item 10.01\nBread 19.99\nRabatt 3,03-\nTOTAL 26.97").allocatedMinor)
    }

    @Test fun `a total before savings is not the amount paid`() {
        val read = readInvoice(savingsReceipt)
        assertEquals(1429, read.totalMinor)
        assertEquals(listOf(400L, 25L, 204L, 400L, 400L), read.lines.map { it.amountMinor })
        assertEquals("APPLES LOOSE", read.lines[2].description)
        assertTrue(read.totalUnconfirmed && read.warnings.any { "before savings (19.47)" in it })
        // A read that lost a price loses against one whose items reach the total before savings.
        val lostPrice = readInvoice(savingsReceipt.replace("kg €2.04", "kg"))
        assertEquals(1225, lostPrice.totalMinor)
        val both = InvoiceParser.crossCheck(lostPrice, read)
        assertTrue(both.totalMinor == 1429L && both.totalUnconfirmed)
        // A read that missed the words in brackets must not prove the wrong total.
        val careless = readInvoice(savingsReceipt.replace(" (WITHOUT SAVING)", ""))
        assertEquals(1947, careless.totalMinor)
        assertTrue(careless.totalUnconfirmed)
        assertTrue(InvoiceParser.crossCheck(read, careless).totalUnconfirmed)
        assertTrue(InvoiceParser.crossCheck(careless, careless).totalUnconfirmed)
    }

    @Test fun `a payment screenshot takes the lone amount, not the card number`() {
        val result = readScreenshot("09:41\nPayment successful\n€45.00\nto City Parking Garage\n14 Dec 2026, 09:12\nPaid with Visa ***** 4821\nReference PK-88213")
        assertEquals(4_500L, result.totalMinor)
        assertEquals("City Parking Garage", result.merchant)
        assertEquals(LocalDate.of(2026, 12, 14), result.date)
        assertEquals("Transport", result.lines.single().category)
        assertTrue(result.warnings.none { "line items" in it })
    }

    @Test fun `a minus amount on a bank screen is an expense with the merchant below the headings`() {
        val result = readScreenshot("09:41\nBank account\nCard transaction\nUber *Trip\n-€18.20\n13 Dec 2026, 23:05\nCategory: Travel")
        assertEquals(1_820L, result.totalMinor)
        assertEquals("Uber *Trip", result.merchant)
        assertEquals(ScannedRecordType.EXPENSE, result.suggestedRecordType)
    }

    @Test fun `a German receipt reads Summe, skips cash given and change, and reads a dotted date day first`() {
        val result = readScreenshot("BÄCKEREI SONNE\nDatum: 11.12.2026 Zeit: 07:30\nBrezel 1,20\nKaffee 2,80\nSUMME EUR 4,00\nBAR 5,00\nRÜCKGELD 1,00")
        assertEquals(400L, result.totalMinor)
        assertTrue(result.balancesExactly)
        assertEquals(LocalDate.of(2026, 12, 11), result.date)
        assertEquals("BÄCKEREI SONNE", result.merchant)
        assertTrue(result.warnings.toString(), result.warnings.isEmpty())
        assertEquals("BAR 5,00", result.paymentMethod)
    }
}
