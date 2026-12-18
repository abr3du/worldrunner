package com.worldrunner.core.model

import java.util.Locale

data class AuthSession(
    val serverUrl: String = "",
    val email: String? = null,
    val isSignedIn: Boolean = false,
    val lastSyncedAt: String? = null,
    val syncError: String? = null,
    val autoImportEnabled: Boolean = false,
    val lastAutoImportAt: String? = null,
)

data class CsvExport(
    val filename: String,
    val content: String,
)

/**
 * Generates an Excel-ready UTF-8 (with BOM) CSV of Team totals for offline/local exports.
 * Mirrors backend/src/domain/csv.ts, including formula-injection neutralization.
 */
object TeamTotalsCsv {
    private const val METRES_PER_MILE = 1609.344

    fun build(detail: TeamDetail, week: Week, unit: DistanceUnit): CsvExport {
        val unitLabel = if (unit == DistanceUnit.Miles) "mi" else "km"
        val header = listOf(
            "Display name",
            "Season total ($unitLabel)",
            "${week.toString()} ($unitLabel)",
        )
        val sorted = detail.roster.sortedWith(
            compareByDescending<TeammateTotal> { it.seasonTotal }.thenBy { it.displayName },
        )
        val lines = mutableListOf(header.joinToString(",") { escape(it) })
        var seasonSum = 0L
        var weekSum = 0L
        for (mate in sorted) {
            seasonSum += mate.seasonTotal.metres
            weekSum += mate.weeklyTotal.metres
            lines += listOf(
                mate.displayName,
                formatValue(mate.seasonTotal.metres, unit),
                formatValue(mate.weeklyTotal.metres, unit),
            ).joinToString(",") { escape(it) }
        }
        lines += listOf(
            "TOTAL - ${detail.team.name} (${week.season})",
            formatValue(seasonSum, unit),
            formatValue(weekSum, unit),
        ).joinToString(",") { escape(it) }

        val slug = detail.team.name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "team" }
        val seasonKey = "${week.season.year}-${if (week.season.half == SeasonHalf.First) "H1" else "H2"}"
        return CsvExport(
            filename = "$slug-$seasonKey.csv",
            content = "\uFEFF" + lines.joinToString("\r\n") + "\r\n",
        )
    }

    private fun formatValue(metres: Long, unit: DistanceUnit): String {
        val v = if (unit == DistanceUnit.Miles) metres / METRES_PER_MILE else metres / 1000.0
        return String.format(Locale.US, "%.2f", v)
    }

    private fun escape(raw: String): String {
        val safe = if (raw.isNotEmpty() && raw[0] in charArrayOf('=', '+', '-', '@', '\t', '\r')) "'$raw" else raw
        return if (safe.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
            "\"${safe.replace("\"", "\"\"")}\""
        } else {
            safe
        }
    }
}
