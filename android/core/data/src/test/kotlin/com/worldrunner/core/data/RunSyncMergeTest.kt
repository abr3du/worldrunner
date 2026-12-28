package com.worldrunner.core.data

import com.worldrunner.core.data.local.PersistedRun
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class RunSyncMergeTest {
    private fun run(key: String, status: String, metres: Long = 5_000) =
        PersistedRun(id = "id-$key", idempotencyKey = key, date = "2026-10-07", metres = metres, status = status)

    @Test
    fun `an edit the server has not accepted is not overwritten by the server's older version`() {
        for (status in listOf("Pending", "NeedsAttention")) {
            val edited = run("k1", status, metres = 8_000)
            val merged = WorldrunnerStore.mergeRemoteRuns(listOf(edited), listOf(run("k1", "Confirmed"), run("k2", "Confirmed")))
            assertEquals(listOf(run("k2", "Confirmed"), edited), merged)
        }
    }

    @Test
    fun `confirmed runs follow the server`() {
        val merged = WorldrunnerStore.mergeRemoteRuns(
            local = listOf(run("deleted-elsewhere", "Confirmed"), run("k1", "Confirmed")),
            remote = listOf(run("k1", "Confirmed", metres = 6_000)),
        )
        assertEquals(listOf(run("k1", "Confirmed", metres = 6_000)), merged)
    }

    @Test
    fun `runs of every season with an open week are fetched`() {
        // Monday 2027-01-04 starts Spring 2027, while the last Week of Autumn 2026 is open until Tuesday.
        assertEquals(setOf("2026-H2", "2027-H1"), WorldrunnerStore.seasonKeysToSync(LocalDate.of(2027, 1, 4)))
        assertEquals(setOf("2026-H2"), WorldrunnerStore.seasonKeysToSync(LocalDate.of(2026, 10, 5)))
    }
}
