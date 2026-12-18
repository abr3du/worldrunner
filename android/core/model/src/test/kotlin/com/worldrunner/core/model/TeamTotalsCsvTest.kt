package com.worldrunner.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TeamTotalsCsvTest {
    @Test
    fun buildsExcelSafeUtf8BomCsvWithSeasonAndWeeklyTotals() {
        val team = Team("club-1", "LG Albatros Kiel", isMine = true)
        val detail = TeamDetail(
            team = team,
            leagueName = "Tier 1 · League A",
            standing = Standing(1, team, Distance.kilometres(120.5), activeRunners = 2, zone = Zone.Safe),
            roster = listOf(
                TeammateTotal("Mia", Distance.kilometres(32.5), isMe = true, seasonTotal = Distance.kilometres(80.5)),
                TeammateTotal("=FORMULA", Distance.kilometres(10.0), isMe = false, seasonTotal = Distance.kilometres(40.0)),
            ),
            inviteCode = "LGAL-7K3M2P",
            isCaptain = true,
            memberCount = 2,
            maxMembers = 500,
        )
        val week = Week.containing(LocalDate.of(2026, 10, 7))
        val csv = TeamTotalsCsv.build(detail, week, DistanceUnit.Kilometres)

        assertEquals("lg-albatros-kiel-2026-H2.csv", csv.filename)
        assertTrue(csv.content.startsWith("\uFEFF"))
        assertTrue(csv.content.contains("Display name,Season total (km),2026-W41 (km)"))
        assertTrue(csv.content.contains("Mia,80.50,32.50"))
        // Neutralizes leading '=' formula injection for Excel
        assertTrue(csv.content.contains("'=FORMULA,40.00,10.00"))
        assertTrue(csv.content.contains("TOTAL - LG Albatros Kiel (Autumn 2026),120.50,42.50"))
    }
}
