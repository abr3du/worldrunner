package com.worldrunner.core.data.api

import com.worldrunner.core.data.LeagueView
import com.worldrunner.core.model.Distance
import com.worldrunner.core.model.DistanceUnit
import com.worldrunner.core.model.League
import com.worldrunner.core.model.RecordedRun
import com.worldrunner.core.model.RouteProgress
import com.worldrunner.core.model.Run
import com.worldrunner.core.model.RunSourceApp
import com.worldrunner.core.model.Runner
import com.worldrunner.core.model.Standing
import com.worldrunner.core.model.SyncStatus
import com.worldrunner.core.model.Team
import com.worldrunner.core.model.TeamDetail
import com.worldrunner.core.model.TeammateTotal
import com.worldrunner.core.model.Zone
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate

@Serializable
data class RunnerDto(
    val id: String,
    val displayName: String,
    val unit: String,
    val email: String = "",
) {
    fun toModel(): Runner = Runner(
        displayName = displayName,
        unit = if (unit == "mi") DistanceUnit.Miles else DistanceUnit.Kilometres,
    )
}

@Serializable
data class CurrentWeekDto(
    val monday: String,
    val sunday: String,
    val isoLabel: String,
    val numberInSeason: Int,
    val seasonKey: String,
    val seasonLabel: String,
    val closesAt: String,
)

@Serializable
data class MeResponseDto(
    val runner: RunnerDto,
    val serverTime: String,
    val currentWeek: CurrentWeekDto,
)

@Serializable
data class MagicLinkRequestDto(
    val email: String,
    val displayName: String? = null,
)

@Serializable
data class MagicLinkResponseDto(
    val sent: Boolean,
    val expiresAt: String,
    val devCode: String? = null,
)

@Serializable
data class VerifyCodeRequestDto(
    val email: String,
    val code: String,
    val displayName: String? = null,
)

@Serializable
data class VerifyCodeResponseDto(
    val accessToken: String,
    val expiresAt: String,
    val runner: RunnerDto,
)

@Serializable
data class UpdateMeRequestDto(
    val displayName: String? = null,
    val unit: String? = null,
)

@Serializable
data class UpdateMeResponseDto(
    val runner: RunnerDto,
)

@Serializable
data class RunRecordingDto(
    val id: String,
    val start: String,
    val end: String,
    val sourceApp: String? = null,
)

@Serializable
data class RunDto(
    val id: String,
    val idempotencyKey: String,
    val date: String,
    val weekMonday: String,
    val metres: Long,
    val status: String,
    val recording: RunRecordingDto? = null,
) {
    fun toModel(): Run {
        val localDate = LocalDate.parse(date)
        return Run(
            id = id,
            date = localDate,
            distance = Distance(metres),
            status = when (status) {
                "Pending" -> SyncStatus.Pending
                "NeedsAttention" -> SyncStatus.NeedsAttention
                else -> SyncStatus.Confirmed
            },
            recording = recording?.let {
                RecordedRun(
                    id = it.id,
                    start = Instant.parse(it.start),
                    end = Instant.parse(it.end),
                    date = localDate,
                    distance = Distance(metres),
                    sourceApp = RunSourceApp.fromWireLabel(it.sourceApp),
                )
            },
        )
    }
}

@Serializable
data class UpsertRunRequestDto(
    val date: String,
    val metres: Long,
    val recording: RunRecordingDto? = null,
)

@Serializable
data class RunResponseDto(val run: RunDto)

@Serializable
data class RunsResponseDto(val runs: List<RunDto>)

@Serializable
data class TeamDto(
    val id: String,
    val name: String,
    val isMine: Boolean,
) {
    fun toModel(): Team = Team(id = id, name = name, isMine = isMine)
}

@Serializable
data class StandingDto(
    val rank: Int,
    val team: TeamDto,
    val totalMetres: Long,
    val activeRunners: Int,
    val zone: String,
) {
    fun toModel(): Standing = Standing(
        rank = rank,
        team = team.toModel(),
        totalDistance = Distance(totalMetres),
        activeRunners = activeRunners,
        zone = when (zone) {
            "Promotion" -> Zone.Promotion
            "Relegation" -> Zone.Relegation
            else -> Zone.Safe
        },
    )
}

@Serializable
data class TeammateTotalDto(
    val displayName: String,
    val weeklyMetres: Long,
    val seasonMetres: Long = weeklyMetres,
    val isMe: Boolean,
) {
    fun toModel(): TeammateTotal = TeammateTotal(
        displayName = displayName,
        weeklyTotal = Distance(weeklyMetres),
        isMe = isMe,
        seasonTotal = Distance(seasonMetres),
    )
}

@Serializable
data class TeamDetailDto(
    val team: TeamDto,
    val leagueName: String,
    val standing: StandingDto,
    val inviteCode: String = "",
    val isCaptain: Boolean = false,
    val memberCount: Int = 0,
    val maxMembers: Int = 500,
    val roster: List<TeammateTotalDto>,
) {
    fun toModel(): TeamDetail = TeamDetail(
        team = team.toModel(),
        leagueName = leagueName,
        standing = standing.toModel(),
        roster = roster.map { it.toModel() },
        inviteCode = inviteCode,
        isCaptain = isCaptain,
        memberCount = if (memberCount > 0) memberCount else roster.size,
        maxMembers = maxMembers,
    )
}

@Serializable
data class TeamsResponseDto(val teams: List<TeamDetailDto>)

@Serializable
data class TeamResponseDto(val team: TeamDetailDto)

@Serializable
data class CreateTeamRequestDto(val name: String)

@Serializable
data class JoinTeamRequestDto(val inviteCode: String)

@Serializable
data class RotateInviteResponseDto(val inviteCode: String)

@Serializable
data class RouteProgressDto(
    val travelledMetres: Long,
    val routeLengthMetres: Long,
    val nextPlace: String,
) {
    fun toModel(): RouteProgress = RouteProgress(
        travelled = Distance(travelledMetres),
        routeLength = Distance(routeLengthMetres),
        nextPlace = nextPlace,
    )
}

@Serializable
data class LeagueDto(
    val id: String,
    val name: String,
    val tier: Int,
    val standings: List<StandingDto>,
) {
    fun toModel(): League = League(
        id = id,
        name = name,
        tier = tier,
        standings = standings.map { it.toModel() },
    )
}

@Serializable
data class LeagueViewDto(
    val league: LeagueDto,
    val routeProgress: RouteProgressDto,
) {
    fun toModel(): LeagueView = LeagueView(
        league = league.toModel(),
        routeProgress = routeProgress.toModel(),
    )
}

@Serializable
data class ApiErrorDetailDto(
    val code: String,
    val message: String,
    val limitMetres: Long? = null,
)

@Serializable
data class ApiErrorResponseDto(val error: ApiErrorDetailDto)
