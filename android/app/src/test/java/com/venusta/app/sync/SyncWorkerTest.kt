package com.venusta.app.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncWorkerTest {
    @Test fun `a new edit does not wait for the retry of an earlier sync`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (!WorkManager.isInitialized()) WorkManager.initialize(context, Configuration.Builder().build())
        val work = WorkManager.getInstance(context)
        fun waiting() = work.getWorkInfosForUniqueWork(SYNC_WORK).get().filter { it.state == WorkInfo.State.ENQUEUED }

        requestSync(work)
        val first = waiting().single()
        requestSync(work)
        assertEquals("only one sync waits", 1, waiting().size)
        assertNotEquals("the new edit has its own request", first.id, waiting().single().id)
        assertEquals("without a delay", 0, waiting().single().runAttemptCount)
    }
}
