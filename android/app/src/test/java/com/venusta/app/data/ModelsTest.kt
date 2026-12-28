package com.venusta.app.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelsTest {
    @Test fun `older backup gets monthly cycle and schedule defaults`() {
        val restored = Json.decodeFromString<FinanceState>("""{"schemaVersion":1,"ownerName":"You","currencyCode":"EUR"}""")
        assertEquals(1, restored.monthStartDay)
        assertEquals(emptyList<ScheduledPayment>(), restored.scheduledPayments)
    }
}
