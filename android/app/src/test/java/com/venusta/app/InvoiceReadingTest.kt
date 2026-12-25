package com.venusta.app

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Faults found by scanning test invoices on a phone; the texts are what the phone read. */
class InvoiceReadingTest {
    private val today = LocalDate.of(2026, 12, 23)
    private val categories = listOf("Food", "Shopping", "Other")

    private fun parse(text: String, currency: String = "EUR") =
        InvoiceIntelligence.parse(text, categories, today = today, currencyCode = currency, monthFirst = false)

    @Test
    fun `spaces inside dates and amounts are closed`() {
        val result = parse("MARKET\n12.12. 2026 14:32\nMilk 16. 09\nBread 1, 20\nTOTAL EUR 17. 29")
        assertEquals(LocalDate.of(2026, 12, 12), result.date)
        assertEquals(listOf(1_609L, 120L), result.lines.map { it.amountMinor })
        assertEquals(1_729L, result.totalMinor)
        assertEquals(LocalDate.of(2026, 12, 9), parse("SHOP\nDate: 2026 -12 -09\nMilk 1.00\nTOTAL 1.00").date)
    }

    @Test
    fun `thousands with a space and Indian and Swiss grouping are read whole`() {
        val result = parse("SHARMA\nCeiling fan Rs 34, 500.00\nWire coil Rs 8,990.00\nGRAND TOTAL Rs 43, 490.00", "INR")
        assertEquals(listOf(3_450_000L, 899_000L), result.lines.map { it.amountMinor })
        assertEquals(4_349_000L, result.totalMinor)
        assertEquals(12_345_600L, InvoiceIntelligence.findTotal(listOf("TOTAL 1,23,456.00")))
        assertEquals(123_450L, InvoiceIntelligence.findTotal(listOf("TOTAL CHF 1'234.50")))
    }

    @Test
    fun `an address and its post code are left alone`() {
        assertEquals("Lindenallee 44, 10115 Berlin", InvoiceIntelligence.closeSpacedNumbers("Lindenallee 44, 10115 Berlin"))
        assertEquals("Milk 2 3.50", InvoiceIntelligence.closeSpacedNumbers("Milk 2 3.50"))
    }

    @Test
    fun `street and card numbers are not items when the invoice prints cents`() {
        val result = parse("BIOMARKT\nHauptstrasse 5\n11.12.2026\nMilch 13,20\nSUMME EUR 13,20\nPage 1")
        assertEquals(listOf("Milch"), result.lines.map { it.description })
        assertTrue(result.balancesExactly)
        val payment = parse("Payment successful\n€45.00\nto City Parking Garage\n14 Dec 2026\nPaid with Visa e 4821")
        assertEquals(4_500L, payment.totalMinor)
        assertTrue(payment.balancesExactly)
    }

    @Test
    fun `whole prices stay when the invoice prints no cents`() {
        val result = parse("NOODLE BAR\nRamen 1,200\nGyoza 480\nTOTAL JPY 1,680", "JPY")
        assertEquals(listOf(120_000L, 48_000L), result.lines.map { it.amountMinor })
        assertEquals(500L, parse("SHOP\nGift card €5\nMilk 1.00\nTOTAL 6.00").lines.first().amountMinor)
    }

    @Test
    fun `the net amount of an invoice is not an item`() {
        val result = parse("NORTHWIND\nDesk lamp 4 126.37 505.48\nNet amount 505.48\nVAT 19% 96.04\nTotal amount 601.52")
        assertEquals(listOf(50_548L, 9_604L), result.lines.map { it.amountMinor })
        assertTrue(result.balancesExactly)
    }

    @Test
    fun `a discount is spread over the items and the invoice balances`() {
        val result = parse("MARKET\nMilk 10.00\nBread 20.00\nLoyalty discount -3.00\nTOTAL 27.00")
        assertEquals(listOf(900L, 1_800L), result.lines.map { it.amountMinor })
        assertTrue(result.balancesExactly)
        assertTrue(result.warnings.any { "discount of 3.00" in it })
        assertEquals(2_697L, parse("MARKET\nA1 item 10.01\nBread 19.99\nRabatt 3,03-\nTOTAL 26.97").allocatedMinor)
    }

    @Test
    fun `table cells written on separate lines form rows`() {
        val result = parse("NORTHWIND\nInvoice date: 07.12.2026\nQty\nAmount EUR\nDesk lamp\n4\n126.37\n505.48\nWebcam\n1\n20.00\n20.00\nTotal amount\n525.48")
        assertEquals(listOf("Desk lamp" to 50_548L, "Webcam" to 2_000L), result.lines.map { it.description to it.amountMinor })
        assertEquals(52_548L, result.totalMinor)
    }

    @Test
    fun `a read without a printed total never beats one with it`() {
        val wrong = parse("NORTHWIND\nPage 1.00")
        val right = parse("NORTHWIND\n07.12.2026\nDesk lamp 505.48\nNote 700.00\nTotal amount 505.48")
        assertTrue(wrong.balancesExactly && !wrong.totalPrinted)
        assertFalse(right.balancesExactly)
        for (result in listOf(InvoiceIntelligence.crossCheck(wrong, right), InvoiceIntelligence.crossCheck(right, wrong))) {
            assertEquals(50_548L, result.totalMinor)
            assertFalse(result.totalCrossChecked)
            assertTrue(result.warnings.any { "Only one of two reads" in it })
        }
    }

    @Test
    fun `the date comes from the other read when the chosen one has none`() {
        val result = InvoiceIntelligence.crossCheck(parse("SHOP\nMilk 2.50\nTOTAL 2.50"), parse("SHOP\n12.12.2026\nTOTAL 2.50"))
        assertEquals(LocalDate.of(2026, 12, 12), result.date)
        assertTrue(result.dateDetected && result.warnings.none { "No reliable" in it })
    }

    @Test
    fun `a long invoice is matched in parts and a failed part keeps the others`() = runBlocking {
        val text = "SHOP\n12.12.2026\n" + (1..45).joinToString("\n") { "Item nr$it x 1.00" } + "\nTOTAL 45.00"
        val sizes = mutableListOf<Int>()
        val result = analyseInvoiceText(text, null, categories, emptyList(), "EUR", "", { _, _, schema ->
            val count = JSONObject(schema).getJSONObject("properties").getJSONObject("assignments").getInt("minItems")
            sizes += count
            if (sizes.size == 2) error("busy")
            JSONObject().put("assignments", JSONArray((0 until count).map { JSONObject().put("index", it).put("category", "Food").put("confidence", .9) })).toString()
        })
        assertEquals(listOf(20, 20, 5), sizes)
        assertEquals(25, result.lines.count { it.source == CategorySuggestionSource.ON_DEVICE_LLM })
        assertEquals(CategorySuggestionSource.ON_DEVICE_LLM, result.lines.last().source)
    }

    @Test
    fun `a tax group after the price is not part of it`() {
        val result = parse("Frischemarkt\n11.12.2026\nVollmilch 1,29 A\nBergkäse 5,99 B*\nPfand 0, 25 AW\nRabatt -1,00\nSUMME EUR 6,53\nBAR 20,00\nMwSt 7% 0, 85")
        assertEquals(listOf("Vollmilch", "Bergkäse", "Pfand"), result.lines.map { it.description })
        assertEquals(653L, result.totalMinor)
        assertTrue(result.balancesExactly)
    }

    @Test
    fun `letters inside a word are not a currency`() {
        val result = parse("TRATTORIA\nTable 7 Covers 2\n12 Dec 2026\nRisotto 16.50\nTip 1.50\nTOTAL EUR 18.00")
        assertEquals(listOf("Risotto", "Tip"), result.lines.map { it.description })
        assertTrue(result.balancesExactly)
    }

    @Test
    fun `a date with a stray comma is read`() =
        assertEquals(LocalDate.of(2026, 12, 13), parse("KIOSK\n13.12.,2026 22:10\nMilk 1.00\nTOTAL 1.00").date)

    @Test
    fun `a long PDF keeps its last page`() {
        assertEquals(listOf(0, 1, 2), invoicePages(3))
        assertEquals((0..99).toList(), invoicePages(100))
        assertEquals((0..98).toList() + 149, invoicePages(150))
    }

    @Test
    fun `matching stops when the model is gone`() = runBlocking {
        var calls = 0
        val text = "SHOP\n12.12.2026\n" + (1..200).joinToString("\n") { "Item nr$it x 1.00" } + "\nTOTAL 200.00"
        val result = analyseInvoiceText(text, null, categories, emptyList(), "EUR", "", { _, _, _ -> calls++; error("gone") })
        assertEquals(2, calls)
        assertEquals(200, result.lines.size)
        assertTrue(result.balancesExactly)
    }

    @Test
    fun `the page heading is not part of the shop`() {
        assertEquals("Harbour Supplies Ltd", parse("Harbour Supplies Ltd INVOICE\n12.12.2026\nMilk 1.00\nTOTAL 1.00").merchant)
        assertEquals("Receipt Bank", parse("Receipt Bank\n12.12.2026\nMilk 1.00\nTOTAL 1.00").merchant)
    }

    @Test
    fun `the invoice itself decides the order of day and month`() {
        val american = "BLUE OAK DINER\nAustin TX\n12/08/2026 7:45 PM\nPie \$9.00\nTOTAL \$9.00"
        assertEquals(LocalDate.of(2026, 12, 8), parse(american, "USD").date)
        assertTrue(parse(american, "USD").warnings.none { "could be" in it })
        val european = InvoiceIntelligence.parse("SHOP\n12/08/2026\nMilk €1.00\nTOTAL €1.00", categories, today = today, currencyCode = "EUR", monthFirst = true)
        assertEquals(LocalDate.of(2026, 8, 12), european.date)
        // Nothing says which: the usual order is used, with a warning.
        assertTrue(parse("SHOP\n12/08/2026\nMilk 1.00\nTOTAL 1.00").warnings.any { "could be" in it })
        assertEquals(null, InvoiceIntelligence.printedMonthFirst("SYDNEY CAFE\nTOTAL \$9.00"))
    }

    @Test
    fun `a date that would be in the future is read the other way`() {
        val result = InvoiceIntelligence.parse("SHOP\n05/11/2026\nMilk 1.00\nTOTAL 1.00", categories, today = LocalDate.of(2026, 6, 1), currencyCode = "EUR", monthFirst = false)
        assertEquals(LocalDate.of(2026, 5, 11), result.date)
        assertTrue(result.warnings.none { "future" in it || "could be" in it })
    }

    @Test
    fun `an invoice with more items than an entry holds keeps its total`() {
        val text = "SHOP\n12.12.2026\n" + (1..260).joinToString("\n") { if (it % 2 == 0) "Milk nr$it x 1.00" else "Thing nr$it x 2.00" } + "\nTOTAL 390.00"
        val result = InvoiceIntelligence.fitItems(parse(text))
        assertEquals(InvoiceIntelligence.MAX_ITEMS, result.lines.size)
        assertTrue(result.balancesExactly)
        assertTrue(result.lines.last().description, "more items" in result.lines.last().description)
        assertTrue(result.warnings.any { "260 items" in it })
    }

    @Test
    fun `a total that only the model could read waits for the user`() {
        val model = parse("SHOP\n12.12.2026\nMilk 1.00\nBread 2.00\nTOTAL 3.00")
        val unreadable = parse("Thak y")
        assertTrue(InvoiceIntelligence.crossCheck(model, unreadable).totalUnconfirmed)
        // Text recognition that adds up is proof when the model lost its way in a long receipt.
        assertFalse(InvoiceIntelligence.crossCheck(unreadable, model).totalUnconfirmed)
        assertFalse(InvoiceIntelligence.crossCheck(model, model).totalUnconfirmed)
        // The sum of the items that could be read is not the total of the invoice.
        val partly = parse("2 street\nChettar 36.63\nPaste 12.00")
        assertTrue(partly.balancesExactly && partly.totalUnconfirmed)
        assertTrue(InvoiceIntelligence.crossCheck(partly, partly).totalUnconfirmed)
        assertTrue(InvoiceIntelligence.crossCheck(model, parse("SHOP\nMilk 1.00\nBread 3.00\nTOTAL 4.00")).totalUnconfirmed)
    }

    private fun line(degrees: Float, length: Float = 100f) = ReadLine(PositionedInvoiceText("x", 0, 0, 1, 1), degrees, length)

    @Test
    fun `the text direction is found for tilted, sideways and upside down photos`() {
        assertEquals(0f, textDirection(emptyList()), .01f)
        assertEquals(15f, textDirection(listOf(line(14f), line(16f), line(-80f, 40f))), .1f)
        assertEquals(90f, textDirection(listOf(line(89f), line(91f))), .1f)
        assertEquals(180f, kotlin.math.abs(textDirection(listOf(line(179f), line(-179f)))), .1f)
    }

    @Test
    fun `tiles cover a tall receipt and overlap`() {
        assertEquals(listOf(0), tileTops(900, 1260, 210))
        val tops = tileTops(7_987, 1_260, 210)
        assertEquals(7_987 - 1_260, tops.last())
        tops.zipWithNext().forEach { (a, b) -> assertTrue(b > a && a + 1_260 - b >= 210) }
    }

    @Test
    fun aLetterInTheTimeIsReadAsADigit() {
        fun minutes(time: String) = parse("SHOP\n20.12.2026 $time\nBread 2.40\nTOTAL EUR 2.40").transactionMinuteOfDay
        assertEquals(665, minutes("1l:05"))
        assertEquals(630, minutes("1O:30"))
        assertEquals(665, minutes("11:05"))
    }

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

    @Test
    fun aTotalBeforeSavingsIsNotTheAmountPaid() {
        val read = parse(savingsReceipt)
        assertEquals(1429, read.totalMinor)
        assertEquals(listOf(400L, 25L, 204L, 400L, 400L), read.lines.map { it.amountMinor })
        assertEquals("APPLES LOOSE", read.lines[2].description)
        assertTrue(read.totalUnconfirmed && read.warnings.any { "before savings (19.47)" in it })
        // A read that lost a price loses against one whose items reach the total before savings.
        val lostPrice = parse(savingsReceipt.replace("kg €2.04", "kg"))
        assertEquals(1225, lostPrice.totalMinor)
        val both = InvoiceIntelligence.crossCheck(lostPrice, read)
        assertTrue(both.totalMinor == 1429L && both.totalUnconfirmed)
        // A read that missed the words in brackets must not prove the wrong total.
        val careless = parse(savingsReceipt.replace(" (WITHOUT SAVING)", ""))
        assertEquals(1947, careless.totalMinor)
        assertTrue(careless.totalUnconfirmed)
        assertTrue(InvoiceIntelligence.crossCheck(read, careless).totalUnconfirmed)
        assertTrue(InvoiceIntelligence.crossCheck(careless, careless).totalUnconfirmed)
    }

    @Test
    fun theAmountPaidAfterSavingsNeedsNoConfirmation() {
        val read = parse("$savingsReceipt\nYOU SAVED -€5.18\nTOTAL €14.29")
        assertEquals(1429, read.totalMinor)
        assertEquals(1429, read.lines.sumOf { it.amountMinor })
        assertEquals(5, read.lines.size)
        assertFalse(read.totalUnconfirmed)
        assertTrue(InvoiceIntelligence.crossCheck(read, read).totalCrossChecked)
    }
}
