package com.worldrunner.core.data.fake

import com.worldrunner.core.data.AuthRepository
import com.worldrunner.core.data.CodeRequestResult
import com.worldrunner.core.data.LeagueState
import com.worldrunner.core.data.LeagueView
import com.worldrunner.core.data.RunRepository
import com.worldrunner.core.data.RunnerRepository
import com.worldrunner.core.data.StandingsRepository
import com.worldrunner.core.data.TeamRepository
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
import com.worldrunner.core.model.TeamTotalsCsv
import com.worldrunner.core.model.Week
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.LocalDate
import javax.inject.Inject

class FakeAuthRepository @Inject constructor() : AuthRepository {
    private val _session = MutableStateFlow(AuthSession())
    override val session: Flow<AuthSession> = _session

    override suspend fun requestSignInCode(serverUrl: String, email: String, displayName: String?): Result<CodeRequestResult> =
        Result.success(CodeRequestResult(sent = true, devCode = "123456"))

    override suspend fun verifySignInCode(serverUrl: String, email: String, code: String): Result<Runner> {
        _session.value = AuthSession(serverUrl = serverUrl, email = email, isSignedIn = true)
        return Result.success(Runner(displayName = "Sam", unit = DistanceUnit.Kilometres))
    }

    override suspend fun signOut(): Result<Unit> {
        _session.value = AuthSession()
        return Result.success(Unit)
    }

    override suspend fun deleteAccount(): Result<Unit> {
        _session.value = AuthSession()
        return Result.success(Unit)
    }

    override suspend fun syncNow(): Result<Unit> = Result.success(Unit)

    override suspend fun setAutoImportEnabled(enabled: Boolean) {
        _session.value = _session.value.copy(autoImportEnabled = enabled)
    }
}

class FakeRunnerRepository @Inject constructor(private val store: FakeGameStore) : RunnerRepository {
    override val runner: Flow<Runner> = store.runner

    override suspend fun setUnit(unit: DistanceUnit) = store.setUnit(unit)

    override suspend fun setAutoImportRuns(enabled: Boolean) = store.setAutoImportRuns(enabled)

    override suspend fun setDisplayName(displayName: String) = store.setDisplayName(displayName)
}

class FakeRunRepository @Inject constructor(private val store: FakeGameStore) : RunRepository {
    override fun observeRuns(week: Week): Flow<List<Run>> =
        store.runs.map { runs -> runs.filter { it.week == week }.sortedByDescending { it.date } }

    override suspend fun logRun(date: LocalDate, distance: Distance): RunValidation = store.logRun(date, distance)

    override suspend fun editRun(runId: String, date: LocalDate, distance: Distance): RunValidation =
        store.editRun(runId, date, distance)

    override suspend fun deleteRun(runId: String): Boolean = store.deleteRun(runId)

    override suspend fun importRuns(recorded: List<RecordedRun>): ImportResult = store.importRuns(recorded)
}

class FakeTeamRepository @Inject constructor(private val store: FakeGameStore) : TeamRepository {
    override fun observeMyTeams(): Flow<List<TeamDetail>> =
        combine(store.runs, store.runner) { runs, _ -> store.myTeamIds.mapNotNull { store.teamDetail(runs, it) } }

    override fun observeTeam(teamId: String): Flow<TeamDetail?> =
        combine(store.runs, store.runner) { runs, _ -> store.teamDetail(runs, teamId) }

    override suspend fun exportTeamCsv(teamId: String, unit: DistanceUnit): Result<CsvExport> {
        val detail = store.teamDetail(store.runs.value, teamId)
            ?: return Result.failure(IllegalArgumentException("Team not found."))
        return Result.success(TeamTotalsCsv.build(detail, store.currentWeek(), unit))
    }
}

class FakeStandingsRepository @Inject constructor(private val store: FakeGameStore) : StandingsRepository {
    override fun observeLeague(teamId: String): Flow<LeagueView?> = store.runs.map { runs ->
        store.league(runs, teamId)?.let { league ->
            val mine = league.standings.first { it.team.id == teamId }
            LeagueView(league, store.routeProgress(mine.totalDistance))
        }
    }

    override fun observeImportedLeague(): Flow<LeagueState> = flow {
        emit(LeagueState.Loading)
        val result = runCatching { withContext(Dispatchers.IO) { StandingsSnapshot.readBundled() } }
        emit(result.fold({ LeagueState.Loaded(it) }, { LeagueState.Failed(it.message ?: it.toString()) }))
    }
}
