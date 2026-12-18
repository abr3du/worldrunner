package com.worldrunner.core.data

import com.worldrunner.core.data.snapshot.StandingsSnapshot
import com.worldrunner.core.model.AuthSession
import com.worldrunner.core.model.CsvExport
import com.worldrunner.core.model.Distance
import com.worldrunner.core.model.DistanceUnit
import com.worldrunner.core.model.ImportResult
import com.worldrunner.core.model.RecordedRun
import com.worldrunner.core.model.Run
import com.worldrunner.core.model.RunValidation
import com.worldrunner.core.model.Runner
import com.worldrunner.core.model.TeamDetail
import com.worldrunner.core.model.Week
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.LocalDate
import javax.inject.Inject

class WorldrunnerAuthRepository @Inject constructor(private val store: WorldrunnerStore) : AuthRepository {
    override val session: Flow<AuthSession> = store.session

    override suspend fun requestSignInCode(serverUrl: String, email: String, displayName: String?): Result<CodeRequestResult> =
        store.requestSignInCode(serverUrl, email, displayName)

    override suspend fun verifySignInCode(serverUrl: String, email: String, code: String): Result<Runner> =
        store.verifySignInCode(serverUrl, email, code)

    override suspend fun signOut(): Result<Unit> = store.signOut()

    override suspend fun deleteAccount(): Result<Unit> = store.deleteAccount()

    override suspend fun syncNow(): Result<Unit> = store.syncAll()

    override suspend fun setAutoImportEnabled(enabled: Boolean) = store.setAutoImportEnabled(enabled)
}

class WorldrunnerRunnerRepository @Inject constructor(private val store: WorldrunnerStore) : RunnerRepository {
    override val runner: Flow<Runner> = store.runner

    override suspend fun setUnit(unit: DistanceUnit) = store.setUnit(unit)

    override suspend fun setAutoImportRuns(enabled: Boolean) = store.setAutoImportEnabled(enabled)

    override suspend fun setDisplayName(displayName: String) = store.setDisplayName(displayName)
}

class WorldrunnerRunRepository @Inject constructor(private val store: WorldrunnerStore) : RunRepository {
    override fun observeRuns(week: Week): Flow<List<Run>> = store.persistedRuns.map { list ->
        list.map { it.toModel() }
            .filter { it.week == week }
            .sortedByDescending { it.date }
    }

    override suspend fun logRun(date: LocalDate, distance: Distance): RunValidation = store.logRun(date, distance)

    override suspend fun editRun(runId: String, date: LocalDate, distance: Distance): RunValidation =
        store.editRun(runId, date, distance)

    override suspend fun deleteRun(runId: String): Boolean = store.deleteRun(runId)

    override suspend fun importRuns(recorded: List<RecordedRun>): ImportResult = store.importRuns(recorded)
}

class WorldrunnerTeamRepository @Inject constructor(private val store: WorldrunnerStore) : TeamRepository {
    override fun observeMyTeams(): Flow<List<TeamDetail>> = combine(
        store.session,
        store.persistedRuns,
        store.runner,
        store.localClubs,
        store.remoteTeams,
    ) { _, _, _, _, _ -> store.currentTeamsSnapshot() }

    override fun observeTeam(teamId: String): Flow<TeamDetail?> =
        observeMyTeams().map { teams -> teams.firstOrNull { it.team.id == teamId } }

    override suspend fun createTeam(name: String): Result<TeamDetail> = store.createTeam(name)

    override suspend fun joinTeam(inviteCode: String): Result<TeamDetail> = store.joinTeam(inviteCode)

    override suspend fun rotateInviteCode(teamId: String): Result<String> = store.rotateInviteCode(teamId)

    override suspend fun exportTeamCsv(teamId: String, unit: DistanceUnit): Result<CsvExport> =
        store.exportTeamCsv(teamId, unit)
}

class WorldrunnerStandingsRepository @Inject constructor(private val store: WorldrunnerStore) : StandingsRepository {
    override fun observeLeague(teamId: String): Flow<LeagueView?> = combine(
        store.session,
        store.persistedRuns,
        store.localClubs,
        store.remoteLeagues,
    ) { _, _, _, _ -> store.leagueFor(teamId) }

    override fun observeImportedLeague(): Flow<LeagueState> = flow {
        emit(LeagueState.Loading)
        val result = runCatching { withContext(Dispatchers.IO) { StandingsSnapshot.readBundled() } }
        emit(result.fold({ LeagueState.Loaded(it) }, { LeagueState.Failed(it.message ?: it.toString()) }))
    }
}
