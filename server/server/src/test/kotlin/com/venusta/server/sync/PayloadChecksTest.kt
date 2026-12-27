package com.venusta.server.sync

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Each record type: a good record is accepted, and each field that would damage a ledger is refused. */
class PayloadChecksTest {
    private val id = UUID.fromString("7a9d2c1e-0b5f-4c3a-9e8d-1f2a3b4c5d6e")

    /** The good record as JSON, and changes to it (field to JSON value) that must each be refused. */
    private fun check(type: RecordType, good: String, vararg refused: Pair<String, String>, ownId: Boolean = true) {
        val record = Json.parseToJsonElement(good).jsonObject
        validatePayload(type, id, record)
        refused.forEach { (field, value) ->
            assertFailsWith<IllegalArgumentException>("$type with $field $value") { validatePayload(type, id, JsonObject(record + (field to Json.parseToJsonElement(value)))) }
        }
        if (ownId) assertFailsWith<IllegalArgumentException>("$type under another ID") { validatePayload(type, UUID.randomUUID(), record) }
    }

    @Test fun `an account needs a name, a known type and a currency code`() = check(
        RecordType.FINANCIAL_ACCOUNT, """{"id":"$id","name":"Indian bank","type":"BANK","currencyCode":"INR"}""",
        "name" to "\" \"", "type" to "\"SHOEBOX\"", "currencyCode" to "\"rupee\"", "openingBalanceMinor" to "-1"
    )

    @Test fun `a category needs a name and a direction`() = check(
        RecordType.CATEGORY, """{"id":"$id","name":"Food","type":"EXPENSE"}""", "name" to "\"F\"", "type" to "\"LOAN\""
    )

    @Test fun `an expense needs a positive amount`() = check(
        RecordType.TRANSACTION, """{"id":"$id","amountMinor":1200,"type":"EXPENSE","category":"Food","account":"a","epochDay":20800}""",
        "amountMinor" to "0", "amountMinor" to "-5", "type" to "\"GIFT\""
    )

    @Test fun `a transfer needs positive amounts on both sides`() = check(
        RecordType.TRANSFER, """{"id":"$id","amountMinor":100000,"fromAccount":"a","toAccount":"b","epochDay":20500,"receivedMinor":9025000}""",
        "amountMinor" to "0", "receivedMinor" to "0", "toAccount" to "\"a\""
    )

    @Test fun `an exchange rate needs two currencies, a positive rate and a real day`() = check(
        RecordType.EXCHANGE_RATE, """{"id":"$id","epochDay":20500,"base":"EUR","quote":"INR","rate":"90.25"}""",
        "base" to "\"eur\"", "quote" to "\"EUR\"", "rate" to "\"0\"", "rate" to "\"-1\"", "rate" to "\"1,5\"", "rate" to "\"abc\"", "epochDay" to "9000000"
    )

    @Test fun `a balance check takes a negative balance but no endless note`() {
        check(RecordType.BALANCE_CHECK, """{"id":"$id","accountId":"acc-1","epochDay":20500,"statedMinor":4120000,"note":""}""", "note" to "\"${"x".repeat(501)}\"")
        check(RecordType.BALANCE_CHECK, """{"id":"$id","accountId":"acc-1","epochDay":20500,"statedMinor":-500,"note":""}""")
    }

    @Test fun `a month lock names one month`() = check(
        RecordType.MONTH_LOCK, """{"id":"$id","month":"2026-03"}""", "month" to "\"2026-13\"", "month" to "\"2026-3\"", "month" to "\"March\"", "month" to "\"\""
    )

    @Test fun `a profile needs a name, a currency and a day of the month`() = check(
        RecordType.PROFILE, """{"ownerName":"Asha","currencyCode":"EUR","monthStartDay":1}""",
        "ownerName" to "\"\"", "currencyCode" to "\"euro\"", "monthStartDay" to "0", "monthStartDay" to "32", ownId = false
    )
}
