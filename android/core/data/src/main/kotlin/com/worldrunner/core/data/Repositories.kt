package com.worldrunner.core.data

import com.worldrunner.core.model.AuthSession
import com.worldrunner.core.model.ConnectedAppStatus
import com.worldrunner.core.model.CsvExport
import com.worldrunner.core.model.Distance
import com.worldrunner.core.model.DistanceUnit
import com.worldrunner.core.model.ImportResult
import com.worldrunner.core.model.League
import com.worldrunner.core.model.RecordedRun
import com.worldrunner.core.model.RouteProgress
import com.worldrunner.core.model.Run
import com.worldrunner.core.model.RunValidation
import com.worldrunner.core.model.Runner
import com.worldrunner.core.model.StandingsSource
import com.worldrunner.core.model.TeamDetail
import com.worldrunner.core.model.Week
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.LocalDate

data class CodeRequestResult(
    val sent: Boolean,
    val devCode: String? = null,
)

interface AuthRepository {
    val session: Flow<AuthSession>

    suspend fun requestSignInCode(serverUrl: String, email: String, displayName: String?): Result<CodeRequestResult>

    suspend fun verifySignInCode(serverUrl: String, email: String, code: String): Result<Runner>

    suspend fun signOut(): Result<Unit>

    suspend fun deleteAccount(): Result<Unit>

    suspend fun syncNow(): Result<Unit>

    suspend fun setAutoImportEnabled(enabled: Boolean) {}
}

interface RunnerRepository {
    val runner: Flow<Runner>

    suspend fun setUnit(unit: DistanceUnit)

    suspend fun setAutoImportRuns(enabled: Boolean)

    suspend fun setDisplayName(displayName: String) {}
}

interface RunRepository {
    fun observeRuns(week: Week): Flow<List<Run>>

    /** Validates and queues a Run. It starts as Pending; the server result replaces that state. */
    suspend fun logRun(date: LocalDate, distance: Distance): RunValidation

    /** Updates an existing Run while its Week is still open. */
    suspend fun editRun(runId: String, date: LocalDate, distance: Distance): RunValidation = RunValidation.WeekClosed

    /** Deletes an existing Run while its Week is still open. Returns true if deleted. */
    suspend fun deleteRun(runId: String): Boolean = false

    /** Logs each of [recorded] not imported before as a Run, under the same rules as [logRun]. */
    suspend fun importRuns(recorded: List<RecordedRun>): ImportResult
}

enum class RecordedRunAvailability { Available, NeedsUpdate, Unavailable }

/**
 * Runs other apps recorded (Google Health, Garmin Connect, Strava, Wahoo, ...), read from Health Connect on this phone.
 * See docs/adr/0004-import-runs-from-health-connect.md.
 */
interface RecordedRunSource {
    fun availability(): RecordedRunAvailability

    /** The Health Connect permissions [read] needs; request them with PermissionController's contract. */
    val requiredPermissions: Set<String>

    /** Permissions needed to also read Health Connect while the app is in the background. */
    val backgroundPermissions: Set<String> get() = requiredPermissions

    suspend fun hasPermissions(): Boolean

    suspend fun hasBackgroundPermissions(): Boolean = hasPermissions()

    /** On-foot recordings that started at or after [since]. */
    suspend fun read(since: Instant): List<RecordedRun>

    /** Supported run-recording apps and whether each is installed on this phone. */
    fun connectedApps(): List<ConnectedAppStatus> = emptyList()
}

interface TeamRepository {
    /** The signed-in Runner's Teams this Season, with their current Standing. */
    fun observeMyTeams(): Flow<List<TeamDetail>>

    fun observeTeam(teamId: String): Flow<TeamDetail?>

    suspend fun createTeam(name: String): Result<TeamDetail> = Result.failure(UnsupportedOperationException())

    suspend fun joinTeam(inviteCode: String): Result<TeamDetail> = Result.failure(UnsupportedOperationException())

    suspend fun rotateInviteCode(teamId: String): Result<String> = Result.failure(UnsupportedOperationException())

    suspend fun exportTeamCsv(teamId: String, unit: DistanceUnit): Result<CsvExport> =
        Result.failure(UnsupportedOperationException())
}

/** A League with the highlighted Team's Route progress. [source] is set when the Standings were imported. */
data class LeagueView(val league: League, val routeProgress: RouteProgress, val source: StandingsSource? = null)

/** A League that may still be loading or may have failed to load. */
sealed interface LeagueState {
    data object Loading : LeagueState
    data class Loaded(val view: LeagueView) : LeagueState
    data class Failed(val reason: String) : LeagueState
}

interface StandingsRepository {
    /** The League that [teamId] competes in this Season. */
    fun observeLeague(teamId: String): Flow<LeagueView?>

    /** The imported kmspiel League snapshot; see docs/adr/0003-kmspiel-standings-prototype.md. */
    fun observeImportedLeague(): Flow<LeagueState>
}
