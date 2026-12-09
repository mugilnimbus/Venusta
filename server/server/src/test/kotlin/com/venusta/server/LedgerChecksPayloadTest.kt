package com.venusta.server

import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** Balance checks and month locks: accepted when well formed, refused otherwise. */
class LedgerChecksPayloadTest {
    private val id = UUID.fromString("5b1e2d3c-4a5f-4e6d-8c7b-9a0f1e2d3c4b")

    @Test
    fun aBalanceCheckIsAcceptedAndAMalformedOneRefused() {
        fun check(stated: Long = 4_120_000, note: String = "") =
            Json.parseToJsonElement("""{"id":"$id","accountId":"acc-1","epochDay":20500,"statedMinor":$stated,"note":"$note"}""")
        validatePayload("BALANCE_CHECK", id, check())
        validatePayload("BALANCE_CHECK", id, check(stated = -500))
        assertFailsWith<IllegalArgumentException> { validatePayload("BALANCE_CHECK", id, check(note = "x".repeat(501))) }
        assertFailsWith<IllegalArgumentException> { validatePayload("BALANCE_CHECK", UUID.randomUUID(), check()) }
    }

    @Test
    fun aMonthLockNeedsAYearAndMonth() {
        fun lock(month: String) = Json.parseToJsonElement("""{"id":"$id","month":"$month"}""")
        validatePayload("MONTH_LOCK", id, lock("2026-03"))
        listOf("2026-13", "2026-3", "March", "").forEach { assertFailsWith<IllegalArgumentException> { validatePayload("MONTH_LOCK", id, lock(it)) } }
    }
}
