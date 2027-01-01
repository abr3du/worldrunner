package com.worldrunner.core.data

import com.worldrunner.core.data.api.ApiException
import com.worldrunner.core.data.api.RunRecordingDto
import com.worldrunner.core.data.api.UpsertRunRequestDto
import com.worldrunner.core.data.api.WorldrunnerApiClient
import com.worldrunner.core.data.fake.FakeGameStore
import com.worldrunner.core.data.local.LocalClub
import com.worldrunner.core.data.local.LocalStateStorage
import com.worldrunner.core.data.local.PersistedRun
import com.worldrunner.core.data.local.PersistedState
import com.worldrunner.core.data.local.StoredCredentials
import com.worldrunner.core.data.sync.AutoSyncScheduler
import com.worldrunner.core.model.AuthSession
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
import com.worldrunner.core.model.SeasonHalf
import com.worldrunner.core.model.Standing
import com.worldrunner.core.model.SyncStatus
import com.worldrunner.core.model.Team
import com.worldrunner.core.model.TeamDetail
import com.worldrunner.core.model.TeamTotalsCsv
import com.worldrunner.core.model.TeammateTotal
import com.worldrunner.core.model.Week
import com.worldrunner.core.model.WorldRoute
import com.worldrunner.core.model.Zone
import com.worldrunner.core.model.newRecordings
import com.worldrunner.core.model.sum
import com.worldrunner.core.model.validateRun
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Unified persistent store for Worldrunner:
 * - Persists Runs, Display name, units, and Teams locally so data survives app restarts.
 * - When signed in to a Cloudflare Workers backend, queues Run writes with idempotency keys,
 *   syncs them to the server, caches live Team rosters & League Standings, and exports authoritative
 *   Season CSVs.
 * - When not signed in yet, runs smoothly in persistent local mode with sample Teams plus any
 *   Teams the Runner creates locally.
 */
@Singleton
class WorldrunnerStore @Inject constructor(
    private val clock: Clock,
    private val storage: LocalStateStorage,
    private val api: WorldrunnerApiClient,
    private val syncScheduler: AutoSyncScheduler,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val demoStore = FakeGameStore(clock, scope, syncDelayMillis = 150)

    private var credentials: StoredCredentials? = storage.loadCredentials()

    private val initialPersisted: PersistedState = storage.loadState() ?: PersistedState(
        displayName = demoStore.runner.value.displayName,
        unit = if (demoStore.runner.value.unit == DistanceUnit.Miles) "mi" else "km",
        runs = demoStore.runs.value.map { PersistedRun.fromModel(it, idempotencyKey = it.id) },
    )

    private val _session = MutableStateFlow(
        AuthSession(
            serverUrl = credentials?.serverUrl ?: storage.loadLastServerUrl(),
            email = credentials?.email,
            isSignedIn = credentials != null,
            autoImportEnabled = initialPersisted.autoImportEnabled,
            lastAutoImportAt = initialPersisted.lastAutoImportAt,
        ),
    )
    val session: StateFlow<AuthSession> = _session

    private val _runner = MutableStateFlow(
        Runner(
            displayName = initialPersisted.displayName,
            unit = if (initialPersisted.unit == "mi") DistanceUnit.Miles else DistanceUnit.Kilometres,
            autoImportRuns = initialPersisted.autoImportEnabled,
        ),
    )
    val runner: StateFlow<Runner> = _runner

    private val _persistedRuns = MutableStateFlow(initialPersisted.runs)
    val persistedRuns: StateFlow<List<PersistedRun>> = _persistedRuns

    private val _localClubs = MutableStateFlow(initialPersisted.localClubs)
    private val _remoteTeams = MutableStateFlow(initialPersisted.cachedRemoteTeams.map { it.toModel() })
    private val _remoteLeagues = MutableStateFlow(initialPersisted.cachedRemoteLeagues.mapValues { it.value.toModel() })

    val remoteTeams: StateFlow<List<TeamDetail>> = _remoteTeams
    val remoteLeagues: StateFlow<Map<String, LeagueView>> = _remoteLeagues
    val localClubs: StateFlow<List<LocalClub>> = _localClubs

    init {
        if (initialPersisted.autoImportEnabled) {
            syncScheduler.setPeriodicSyncEnabled(true)
        }
        if (credentials != null) {
            scope.launch { syncAll() }
        }
    }

    fun setAutoImportEnabled(enabled: Boolean) {
        _runner.update { it.copy(autoImportRuns = enabled) }
        _session.update { it.copy(autoImportEnabled = enabled) }
        syncScheduler.setPeriodicSyncEnabled(enabled)
        persistNow()
    }

    fun markAutoImportCompleted() {
        _session.update { it.copy(lastAutoImportAt = clock.instant().toString()) }
        persistNow()
    }

    /** Whether a signed-in Runner has Runs the server has not answered yet. */
    fun hasRunsToSync(): Boolean =
        credentials != null && _persistedRuns.value.any { it.status == SyncStatus.Pending.name }

    // Synchronized with persistWithRemoteCache: concurrent saves share one temporary file, and an older
    // snapshot must not overwrite a newer one.
    @Synchronized
    private fun persistNow() {
        val state = PersistedState(
            displayName = _runner.value.displayName,
            unit = if (_runner.value.unit == DistanceUnit.Miles) "mi" else "km",
            autoImportEnabled = _session.value.autoImportEnabled,
            lastAutoImportAt = _session.value.lastAutoImportAt,
            runs = _persistedRuns.value,
            localClubs = _localClubs.value,
            cachedRemoteTeams = storage.loadState()?.cachedRemoteTeams.orEmpty(),
            cachedRemoteLeagues = storage.loadState()?.cachedRemoteLeagues.orEmpty(),
        )
        storage.saveState(state)
    }

    @Synchronized
    private fun persistWithRemoteCache(
        teamsDto: List<com.worldrunner.core.data.api.TeamDetailDto>,
        leaguesDto: Map<String, com.worldrunner.core.data.api.LeagueViewDto>,
    ) {
        storage.saveState(
            PersistedState(
                displayName = _runner.value.displayName,
                unit = if (_runner.value.unit == DistanceUnit.Miles) "mi" else "km",
                autoImportEnabled = _session.value.autoImportEnabled,
                lastAutoImportAt = _session.value.lastAutoImportAt,
                runs = _persistedRuns.value,
                localClubs = _localClubs.value,
                cachedRemoteTeams = teamsDto,
                cachedRemoteLeagues = leaguesDto,
            ),
        )
    }

    suspend fun requestSignInCode(serverUrl: String, email: String, displayName: String?): Result<CodeRequestResult> =
        runCatching {
            val cleanUrl = normalizeServerUrl(serverUrl)
            val res = api.requestMagicCode(cleanUrl, email.trim(), displayName?.trim()?.ifBlank { null })
            CodeRequestResult(sent = res.sent, devCode = res.devCode)
        }

    suspend fun verifySignInCode(serverUrl: String, email: String, code: String): Result<Runner> = runCatching {
        val cleanUrl = normalizeServerUrl(serverUrl)
        val res = api.verifyCode(cleanUrl, email.trim(), code.trim())
        val creds = StoredCredentials(cleanUrl, email.trim(), res.accessToken)
        credentials = creds
        storage.saveCredentials(creds)
        val runnerModel = res.runner.toModel().copy(autoImportRuns = _runner.value.autoImportRuns)
        _runner.value = runnerModel
        _persistedRuns.value = emptyList()
        _session.update {
            it.copy(
                serverUrl = cleanUrl,
                email = creds.email,
                isSignedIn = true,
                lastSyncedAt = clock.instant().toString(),
                syncError = null,
            )
        }
        persistNow()
        syncAll()
        runnerModel
    }

    suspend fun signOut(): Result<Unit> = runCatching {
        val creds = credentials
        if (creds != null) {
            runCatching { api.signOut(creds.serverUrl, creds.accessToken) }
        }
        credentials = null
        storage.clearCredentials(keepServerUrl = true)
        _remoteTeams.value = emptyList()
        _remoteLeagues.value = emptyMap()
        _session.update {
            it.copy(
                serverUrl = storage.loadLastServerUrl(),
                email = null,
                isSignedIn = false,
                syncError = null,
            )
        }
        persistWithRemoteCache(emptyList(), emptyMap())
    }

    suspend fun deleteAccount(): Result<Unit> = runCatching {
        val creds = credentials ?: error("Not signed in.")
        api.deleteMe(creds.serverUrl, creds.accessToken)
        credentials = null
        storage.clearCredentials(keepServerUrl = true)
        _persistedRuns.value = emptyList()
        _remoteTeams.value = emptyList()
        _remoteLeagues.value = emptyMap()
        _session.update {
            it.copy(
                serverUrl = storage.loadLastServerUrl(),
                email = null,
                isSignedIn = false,
                syncError = null,
            )
        }
        persistWithRemoteCache(emptyList(), emptyMap())
    }

    suspend fun syncAll(): Result<Unit> {
        val creds = credentials ?: return Result.success(Unit)
        return runCatching {
            // 1. Flush any locally queued Pending runs first
            val pending = _persistedRuns.value.filter { it.status == SyncStatus.Pending.name }
            for (item in pending) {
                pushSingleRun(creds, item)
            }

            // 2. Fetch authoritative Runner, Runs, Teams, and Leagues
            val me = api.getMe(creds.serverUrl, creds.accessToken)
            _runner.value = me.runner.toModel().copy(autoImportRuns = _runner.value.autoImportRuns)

            val remoteRuns = seasonKeysToSync(LocalDate.parse(me.currentWeek.monday))
                .flatMap { api.getRunsForSeason(creds.serverUrl, creds.accessToken, it).runs }
                .map { PersistedRun.fromDto(it) }
            _persistedRuns.update { local -> mergeRemoteRuns(local, remoteRuns) }

            val teamsRes = api.getTeams(creds.serverUrl, creds.accessToken)
            val leagueDtos = mutableMapOf<String, com.worldrunner.core.data.api.LeagueViewDto>()
            for (t in teamsRes.teams) {
                runCatching { api.getLeague(creds.serverUrl, creds.accessToken, t.team.id) }
                    .onSuccess { leagueDtos[t.team.id] = it }
            }
            _remoteTeams.value = teamsRes.teams.map { it.toModel() }
            _remoteLeagues.value = leagueDtos.mapValues { it.value.toModel() }
            _session.update {
                it.copy(
                    isSignedIn = true,
                    lastSyncedAt = clock.instant().toString(),
                    syncError = null,
                )
            }
            persistWithRemoteCache(teamsRes.teams, leagueDtos)
        }.onFailure { err ->
            _session.update { it.copy(syncError = err.message ?: "Sync failed.") }
        }
    }

    suspend fun setUnit(unit: DistanceUnit) {
        _runner.update { it.copy(unit = unit) }
        persistNow()
        val creds = credentials ?: return
        runCatching { api.updateMe(creds.serverUrl, creds.accessToken, unit = unit) }
            .onSuccess { _runner.value = it.runner.toModel().copy(autoImportRuns = _runner.value.autoImportRuns); persistNow() }
    }

    suspend fun setDisplayName(displayName: String) {
        val clean = displayName.trim()
        if (clean.isEmpty()) return
        _runner.update { it.copy(displayName = clean) }
        persistNow()
        val creds = credentials ?: return
        runCatching { api.updateMe(creds.serverUrl, creds.accessToken, displayName = clean) }
            .onSuccess { _runner.value = it.runner.toModel().copy(autoImportRuns = _runner.value.autoImportRuns); persistNow(); syncAll() }
    }

    suspend fun logRun(date: LocalDate, distance: Distance, recording: RecordedRun? = null): RunValidation {
        val currentRuns = _persistedRuns.value.map { it.toModel() }
        val sameDay = currentRuns.filter { it.date == date }.map { it.distance }.sum()
        val validation = validateRun(distance, date, LocalDate.now(clock), clock.instant(), sameDay)
        if (validation != RunValidation.Valid) return validation

        val key = UUID.randomUUID().toString()
        val run = Run(id = key, date = date, distance = distance, status = SyncStatus.Pending, recording = recording)
        val entry = PersistedRun.fromModel(run, idempotencyKey = key)
        _persistedRuns.update { it + entry }
        persistNow()

        val creds = credentials
        if (creds != null) {
            scope.launch {
                pushSingleRun(creds, entry)
                syncAll()
            }
        } else {
            // Local persistent mode: confirm immediately if the Week is open
            val status = if (Week.containing(date).isOpenAt(clock.instant())) SyncStatus.Confirmed else SyncStatus.NeedsAttention
            _persistedRuns.update { list -> list.map { if (it.id == key) it.copy(status = status.name) else it } }
            persistNow()
        }
        return RunValidation.Valid
    }

    suspend fun editRun(runId: String, date: LocalDate, distance: Distance): RunValidation {
        val existing = _persistedRuns.value.firstOrNull { it.id == runId } ?: return RunValidation.WeekClosed
        val existingDate = LocalDate.parse(existing.date)
        if (!Week.containing(existingDate).isOpenAt(clock.instant())) return RunValidation.WeekClosed

        val sameDayOther = _persistedRuns.value
            .filter { it.id != runId && it.date == date.toString() }
            .map { Distance(it.metres) }
            .sum()
        val validation = validateRun(distance, date, LocalDate.now(clock), clock.instant(), sameDayOther)
        if (validation != RunValidation.Valid) return validation

        val updated = existing.copy(
            date = date.toString(),
            metres = distance.metres,
            status = SyncStatus.Pending.name,
        )
        _persistedRuns.update { list -> list.map { if (it.id == runId) updated else it } }
        persistNow()

        val creds = credentials
        if (creds != null) {
            scope.launch {
                pushSingleRun(creds, updated)
                syncAll()
            }
        } else {
            _persistedRuns.update { list -> list.map { if (it.id == runId) it.copy(status = SyncStatus.Confirmed.name) else it } }
            persistNow()
        }
        return RunValidation.Valid
    }

    suspend fun deleteRun(runId: String): Boolean {
        val existing = _persistedRuns.value.firstOrNull { it.id == runId } ?: return false
        val existingDate = LocalDate.parse(existing.date)
        if (!Week.containing(existingDate).isOpenAt(clock.instant())) return false

        val creds = credentials
        // The server also has a Run whose edit is Pending or needs attention: only its id differs from its key.
        val isOnServer = existing.status == SyncStatus.Confirmed.name || existing.id != existing.idempotencyKey
        if (creds != null && isOnServer) {
            val error = runCatching { api.deleteRun(creds.serverUrl, creds.accessToken, runId) }.exceptionOrNull()
            // 404: already deleted, for example in the web companion.
            if (error != null && (error as? ApiException)?.httpStatus != 404) return false
        }
        _persistedRuns.update { list -> list.filterNot { it.id == runId } }
        persistNow()
        if (creds != null) scope.launch { syncAll() }
        return true
    }

    suspend fun importRuns(recorded: List<RecordedRun>): ImportResult {
        val existingRuns = _persistedRuns.value.map { it.toModel() }
        val fresh = newRecordings(recorded, existingRuns)
        var imported = 0
        for (rec in fresh) {
            if (logRun(rec.date, rec.distance, rec) == RunValidation.Valid) {
                imported++
            }
        }
        return ImportResult(imported = imported, rejected = fresh.size - imported)
    }

    suspend fun createTeam(name: String): Result<TeamDetail> {
        val clean = name.trim()
        if (clean.length < 2) return Result.failure(IllegalArgumentException("Team name must be at least 2 characters."))
        val creds = credentials
        if (creds != null) {
            return runCatching {
                val res = api.createTeam(creds.serverUrl, creds.accessToken, clean)
                syncAll()
                res.team.toModel()
            }
        }
        val code = generateLocalInviteCode(clean)
        val club = LocalClub(id = "local-${UUID.randomUUID()}", name = clean, inviteCode = code)
        _localClubs.update { it + club }
        persistNow()
        return Result.success(buildLocalClubDetail(club, _persistedRuns.value.map { it.toModel() }, _runner.value))
    }

    suspend fun joinTeam(inviteCode: String): Result<TeamDetail> {
        val code = inviteCode.trim().uppercase(Locale.ROOT)
        if (code.isBlank()) return Result.failure(IllegalArgumentException("Enter an Invite code."))
        val creds = credentials
        if (creds != null) {
            return runCatching {
                val res = api.joinTeam(creds.serverUrl, creds.accessToken, code)
                syncAll()
                res.team.toModel()
            }
        }
        val existing = _localClubs.value.firstOrNull { it.inviteCode == code }
            ?: return Result.failure(IllegalStateException("Sign in to a Worldrunner server in Profile to join another Runner's Team."))
        return Result.success(buildLocalClubDetail(existing, _persistedRuns.value.map { it.toModel() }, _runner.value))
    }

    suspend fun rotateInviteCode(teamId: String): Result<String> {
        val creds = credentials
        if (creds != null) {
            return runCatching {
                val res = api.rotateInviteCode(creds.serverUrl, creds.accessToken, teamId)
                syncAll()
                res.inviteCode
            }
        }
        val club = _localClubs.value.firstOrNull { it.id == teamId }
            ?: return Result.failure(IllegalStateException("Cannot rotate Invite code for sample Team."))
        val next = generateLocalInviteCode(club.name)
        _localClubs.update { list -> list.map { if (it.id == teamId) it.copy(inviteCode = next) else it } }
        persistNow()
        return Result.success(next)
    }

    suspend fun exportTeamCsv(teamId: String, unit: DistanceUnit): Result<CsvExport> {
        val creds = credentials
        if (creds != null) {
            return runCatching { api.exportTeamCsv(creds.serverUrl, creds.accessToken, teamId, unit) }
        }
        val detail = currentTeamsSnapshot().firstOrNull { it.team.id == teamId }
            ?: return Result.failure(IllegalArgumentException("Team not found."))
        return Result.success(TeamTotalsCsv.build(detail, currentWeek(), unit))
    }

    fun currentTeamsSnapshot(): List<TeamDetail> {
        if (credentials != null) return _remoteTeams.value
        val runs = _persistedRuns.value.map { it.toModel() }
        val runner = _runner.value
        val custom = _localClubs.value.map { buildLocalClubDetail(it, runs, runner) }
        val demo = demoStore.myTeamIds.mapNotNull { demoStore.teamDetailFor(runs, it, runner.displayName) }
        return custom + demo
    }

    fun leagueFor(teamId: String): LeagueView? {
        if (credentials != null) return _remoteLeagues.value[teamId]
        val runs = _persistedRuns.value.map { it.toModel() }
        val localClub = _localClubs.value.firstOrNull { it.id == teamId }
        if (localClub != null) {
            val detail = buildLocalClubDetail(localClub, runs, _runner.value)
            val league = League(
                id = "local-league-${localClub.id}",
                name = detail.leagueName,
                tier = 1,
                standings = listOf(detail.standing),
            )
            return LeagueView(league, routeProgress(detail.standing.totalDistance))
        }
        return demoStore.league(runs, teamId)?.let { league ->
            val mine = league.standings.first { it.team.id == teamId }
            LeagueView(league, routeProgress(mine.totalDistance))
        }
    }

    fun currentWeek(): Week = Week.containing(LocalDate.now(clock))

    private suspend fun pushSingleRun(creds: StoredCredentials, item: PersistedRun) {
        val req = UpsertRunRequestDto(
            date = item.date,
            metres = item.metres,
            recording = item.recording,
        )
        // Only the version that was sent is updated: the Runner may have edited the Run in the meantime.
        runCatching {
            val res = api.upsertRun(creds.serverUrl, creds.accessToken, item.idempotencyKey, req)
            _persistedRuns.update { list ->
                list.map { if (it == item) PersistedRun.fromDto(res.run) else it }
            }
            persistNow()
        }.onFailure { err ->
            if (err is ApiException && (err.httpStatus == 409 || err.httpStatus == 422)) {
                _persistedRuns.update { list ->
                    list.map { if (it == item) it.copy(status = SyncStatus.NeedsAttention.name) else it }
                }
                persistNow()
            } else {
                // Transient network failure: queue WorkManager to flush when back online (AD-4).
                syncScheduler.enqueueOutboxFlush()
            }
        }
    }

    private fun buildLocalClubDetail(club: LocalClub, runs: List<Run>, runner: Runner): TeamDetail {
        val week = currentWeek()
        val season = week.season
        val confirmed = runs.filter { it.status == SyncStatus.Confirmed && it.week.season == season }
        val seasonTotal = confirmed.map { it.distance }.sum()
        val weeklyTotal = confirmed.filter { it.week == week }.map { it.distance }.sum()
        val team = Team(club.id, club.name, isMine = true)
        val standing = Standing(
            rank = 1,
            team = team,
            totalDistance = seasonTotal,
            activeRunners = if (seasonTotal.metres > 0) 1 else 0,
            zone = Zone.Safe,
        )
        return TeamDetail(
            team = team,
            leagueName = "Local Club (offline)",
            standing = standing,
            roster = listOf(TeammateTotal(runner.displayName, weeklyTotal, isMe = true, seasonTotal = seasonTotal)),
            inviteCode = club.inviteCode,
            isCaptain = club.isCaptain,
            memberCount = 1,
            maxMembers = club.maxMembers,
        )
    }

    private fun routeProgress(travelled: Distance): RouteProgress =
        RouteProgress(travelled, WorldRoute.length, WorldRoute.positionAt(travelled).next.name)

    private fun generateLocalInviteCode(name: String): String {
        val prefix = name.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9]"), "").take(4).padEnd(4, 'X')
        val suffix = UUID.randomUUID().toString().replace("-", "").take(6).uppercase(Locale.ROOT)
        return "$prefix-$suffix"
    }

    private fun normalizeServerUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        require(trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            "Server URL must start with https:// or http://"
        }
        return trimmed
    }

    companion object {
        fun seasonKeyOf(week: Week): String =
            "${week.season.year}-${if (week.season.half == SeasonHalf.First) "H1" else "H2"}"

        /**
         * The Seasons that can hold open Weeks when the server's Week starts on [serverMonday]: the previous
         * Week may still be open, and Runners east of UTC may already be in the next one.
         */
        internal fun seasonKeysToSync(serverMonday: LocalDate): Set<String> =
            listOf(-1L, 0L, 1L).map { seasonKeyOf(Week.containing(serverMonday.plusWeeks(it))) }.toSet()

        /** Server Runs win, except over local versions the server has not accepted: those stay visible until resolved. */
        internal fun mergeRemoteRuns(local: List<PersistedRun>, remote: List<PersistedRun>): List<PersistedRun> {
            val unsynced = local.filter { it.status != SyncStatus.Confirmed.name }
            val unsyncedKeys = unsynced.map { it.idempotencyKey }.toSet()
            return remote.filter { it.idempotencyKey !in unsyncedKeys } + unsynced
        }
    }
}
