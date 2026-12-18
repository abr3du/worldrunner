package com.worldrunner.core.model

import java.time.Instant
import java.time.LocalDate

/**
 * Recording apps supported through Health Connect, plus [Other] for any other app sharing runs.
 */
enum class RunSourceApp(val knownPackages: List<String>, val wireLabel: String) {
    GoogleHealth(
        listOf(
            "com.google.android.apps.fitness",
            "com.fitbit.FitbitMobile",
            "com.google.android.apps.healthdata",
            "com.worldrunner.testsource.googlehealth",
        ),
        "Google Health",
    ),
    GarminConnect(
        listOf(
            "com.garmin.android.apps.connectmobile",
            "com.worldrunner.testsource.garmin",
        ),
        "Garmin Connect",
    ),
    Strava(
        listOf(
            "com.strava",
            "com.worldrunner.testsource.strava",
        ),
        "Strava",
    ),
    Wahoo(
        listOf(
            "com.wahoofitness.fitness",
            "com.wahoofitness.systm",
            "com.worldrunner.testsource.wahoo",
        ),
        "Wahoo",
    ),
    Other(emptyList(), "Health Connect"),
    ;

    companion object {
        val supportedSources: List<RunSourceApp> = listOf(GoogleHealth, GarminConnect, Strava, Wahoo)

        fun fromPackage(packageName: String?): RunSourceApp =
            if (packageName.isNullOrBlank()) Other
            else supportedSources.firstOrNull { packageName in it.knownPackages } ?: Other

        fun fromWireLabel(label: String?): RunSourceApp {
            if (label.isNullOrBlank()) return Other
            return entries.firstOrNull { it.wireLabel.equals(label, ignoreCase = true) || it.name.equals(label, ignoreCase = true) }
                ?: fromPackage(label)
        }
    }
}

/** Whether a supported run-recording app is installed on this device. */
data class ConnectedAppStatus(
    val app: RunSourceApp,
    val installedPackage: String? = null,
) {
    val isInstalled: Boolean get() = installedPackage != null
}

/**
 * An on-foot session another app recorded (Google Health, Garmin Connect, Strava, Wahoo, ...),
 * read from Health Connect. Importing it logs a Run that remembers this recording.
 *
 * @param id the recording's Health Connect id, stable across reads.
 * @param date the local date the recording started, which decides its Week.
 */
data class RecordedRun(
    val id: String,
    val start: Instant,
    val end: Instant,
    val date: LocalDate,
    val distance: Distance,
    val sourceApp: RunSourceApp = RunSourceApp.Other,
    val sourcePackage: String? = null,
) {
    fun overlaps(other: RecordedRun) = start < other.end && other.start < end
}

/** How an import went: Runs logged, and new recordings that failed validation (see [validateRun]). */
data class ImportResult(val imported: Int, val rejected: Int)

/**
 * The [recorded] runs still to import. A recording already imported as one of [runs] is skipped, and
 * recordings that overlap in time are one run recorded by two apps (say Garmin Connect, and Strava
 * copying it), so only the earliest-starting one is kept. Runs logged by hand carry no time of day,
 * so they cannot be matched and are never treated as duplicates.
 */
fun newRecordings(recorded: List<RecordedRun>, runs: List<Run>): List<RecordedRun> {
    val taken = runs.mapNotNull { it.recording }.toMutableList()
    return recorded.sortedWith(compareBy({ it.start }, { it.id })).filter { candidate ->
        val isNew = taken.none { it.id == candidate.id || it.overlaps(candidate) }
        if (isNew) taken += candidate
        isNew
    }
}
