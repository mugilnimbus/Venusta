package com.venusta.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.test.assertFailsWith
import kotlin.test.Test
import java.util.UUID

/** Accounts in any currency: the server accepts exchange rates and the new account and transfer fields, and refuses malformed ones. */
class CurrencyPayloadTest {
    private val id = UUID.fromString("7a9d2c1e-0b5f-4c3a-9e8d-1f2a3b4c5d6e")

    private fun json(raw: String): JsonElement = Json.parseToJsonElement(raw)

    private fun rate(base: String = "EUR", quote: String = "INR", rate: String = "90.25", epochDay: Long = 20_500) =
        json("""{"id":"$id","epochDay":$epochDay,"base":"$base","quote":"$quote","rate":"$rate"}""")

    @Test
    fun aWellFormedExchangeRateIsAccepted() {
        validatePayload("EXCHANGE_RATE", id, rate())
    }

    @Test
    fun aMalformedExchangeRateIsRefused() {
        listOf(rate(base = "eur"), rate(quote = "EUR"), rate(rate = "0"), rate(rate = "-1"), rate(rate = "1,5"), rate(rate = "abc"), rate(epochDay = 9_000_000))
            .forEach { payload -> assertFailsWith<IllegalArgumentException> { validatePayload("EXCHANGE_RATE", id, payload) } }
        assertFailsWith<IllegalArgumentException> {
            validatePayload("EXCHANGE_RATE", UUID.randomUUID(), rate())
        }
    }

    @Test
    fun anAccountCurrencyMustBeAThreeLetterCode() {
        fun account(currency: String?) = json(
            """{"id":"$id","name":"Indian bank","type":"BANK"${currency?.let { ",\"currencyCode\":\"$it\"" } ?: ""}}"""
        )
        validatePayload("FINANCIAL_ACCOUNT", id, account(null))
        validatePayload("FINANCIAL_ACCOUNT", id, account("INR"))
        assertFailsWith<IllegalArgumentException> { validatePayload("FINANCIAL_ACCOUNT", id, account("rupee")) }
    }

    @Test
    fun aTransferReceivedAmountMustBePositive() {
        fun transfer(received: Long?) = json(
            """{"id":"$id","amountMinor":100000,"fromAccount":"a","toAccount":"b","epochDay":20500${received?.let { ",\"receivedMinor\":$it" } ?: ""}}"""
        )
        validatePayload("TRANSFER", id, transfer(null))
        validatePayload("TRANSFER", id, transfer(9_025_000))
        assertFailsWith<IllegalArgumentException> { validatePayload("TRANSFER", id, transfer(0)) }
    }
}
