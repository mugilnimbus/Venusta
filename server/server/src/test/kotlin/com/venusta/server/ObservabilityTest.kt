package com.venusta.server

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Issues #17 and #18: request IDs, journey metrics and the backup alert. */
class ObservabilityTest {
    @Test
    fun aSafeRequestIdIsKeptAndAnythingElseReplaced() {
        assertEquals("phone-1234abcd", requestIdFor("phone-1234abcd"))
        listOf(null, "", "short", "has space in it 123", "x".repeat(65), "evil\nlevel=ERROR").forEach {
            val id = requestIdFor(it)
            assertNotEquals(it, id)
            assertTrue(id.matches(Regex("[0-9a-f-]{36}")))
        }
    }

    @Test
    fun aLogValueCannotForgeAnotherField() {
        assertEquals("a_level_ERROR_b", logValue("a level=ERROR\"b"))
    }

    @Test
    fun onlyTheFourJourneysAreCounted() {
        assertEquals("sign_in", journeyOf("POST", "/v1/auth/login"))
        assertEquals("sync_push", journeyOf("POST", "/v1/sync/push"))
        assertEquals("sync_pull", journeyOf("GET", "/v1/sync/pull"))
        assertEquals("sync_pull", journeyOf("GET", "/v1/sync/bootstrap"))
        assertEquals("ai_relay", journeyOf("POST", "/v1/responses"))
        assertEquals(null, journeyOf("GET", "/v1/me"))
        assertEquals(null, journeyOf("GET", "/v1/auth/login"))
    }

    @Test
    fun metricsCountRequestsServerErrorsAndLatency() {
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

    @Test
    fun aMissingOrOldBackupIsAnAlertAndARecentOneIsNot() {
        val dir = Files.createTempDirectory("backups")
        assertFalse(backupStatus(dir, 86_400, 1_000_000).ok)
        Files.writeString(dir.resolve(".last-success-epoch"), "1000000\n")
        assertTrue(backupStatus(dir, 86_400, 1_000_000 + 86_400).ok)
        val late = backupStatus(dir, 86_400, 1_000_000 + 2 * 86_400 + 3_601)
        assertFalse(late.ok)
        assertEquals(2 * 86_400L + 3_601, late.ageSeconds)
    }
}
