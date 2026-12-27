package com.venusta.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelsTest {
    @Test fun `older backup gets system and venus defaults`() {
        val restored = Json.decodeFromString<FinanceState>("""{"schemaVersion":1,"ownerName":"You","currencyCode":"EUR"}""")
        assertEquals(AppBaseTheme.SYSTEM, restored.baseTheme)
        assertEquals(AppColorTheme.VENUS, restored.colorTheme)
    }

    @Test fun `selected theme survives backup round trip`() {
        val original = FinanceState(baseTheme = AppBaseTheme.DARK, colorTheme = AppColorTheme.OCEAN)
        val restored = Json.decodeFromString<FinanceState>(Json.encodeToString(original))
        assertEquals(AppBaseTheme.DARK, restored.baseTheme)
        assertEquals(AppColorTheme.OCEAN, restored.colorTheme)
    }

    @Test fun `older backup gets monthly cycle and schedule defaults`() {
        val restored = Json.decodeFromString<FinanceState>("""{"schemaVersion":1,"ownerName":"You","currencyCode":"EUR"}""")
        assertEquals(1, restored.monthStartDay)
        assertEquals(emptyList<ScheduledPayment>(), restored.scheduledPayments)
    }
}
