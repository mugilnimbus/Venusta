package com.venusta.server.monitoring

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MetricsTest {
    @Test fun `only the four main journeys are counted`() {
        assertEquals("sign_in", journeyOf("POST", "/v1/auth/login"))
        assertEquals("sync_push", journeyOf("POST", "/v1/sync/push"))
        assertEquals("sync_pull", journeyOf("GET", "/v1/sync/pull"))
        assertEquals("sync_pull", journeyOf("GET", "/v1/sync/bootstrap"))
        assertEquals("ai_relay", journeyOf("POST", "/v1/responses"))
        assertEquals(null, journeyOf("GET", "/v1/me"))
        assertEquals(null, journeyOf("GET", "/v1/auth/login"))
    }

    @Test fun `requests, server errors and times are counted per journey`() {
        val metrics = Metrics()
        repeat(19) { metrics.record("sync_push", 200, 40) }
        metrics.record("sync_push", 500, 4_000)
        metrics.record("sync_push", 409, 20)
        val push = metrics.snapshot().single { it.journey == "sync_push" }
        assertEquals(21, push.requests)
        assertEquals(1, push.errors)
        assertEquals(50, push.p50Millis)
        assertEquals(50, push.p95Millis)
        assertEquals(4_000, push.maxMillis)
        assertEquals(Metrics.JOURNEYS, metrics.snapshot().map { it.journey })
        val text = metrics.prometheus(BackupStatus(true, 10, ""))
        assertTrue("""venusta_requests_total{journey="sync_push"} 21""" in text)
        assertTrue("venusta_backup_ok 1" in text)
    }
}
