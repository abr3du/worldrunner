package com.worldrunner.feature.teams

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.worldrunner.core.data.RunnerRepository
import com.worldrunner.core.data.TeamRepository
import com.worldrunner.core.model.CsvExport
import com.worldrunner.core.model.DistanceUnit
import com.worldrunner.core.model.TeamDetail
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class TeamsUiState(
    val unit: DistanceUnit,
    val teams: List<TeamDetail>,
    val busy: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class TeamsViewModel @Inject constructor(
    runnerRepository: RunnerRepository,
    private val teamRepository: TeamRepository,
) : ViewModel() {
    private val actionState = MutableStateFlow(Pair(false, null as String?))

    val uiState: StateFlow<TeamsUiState?> = combine(
        runnerRepository.runner,
        teamRepository.observeMyTeams(),
        actionState,
    ) { runner, teams, (busy, msg) ->
        TeamsUiState(unit = runner.unit, teams = teams, busy = busy, message = msg)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun createTeam(name: String, onCreated: (String) -> Unit = {}) {
        viewModelScope.launch {
            actionState.value = true to null
            teamRepository.createTeam(name)
                .onSuccess { detail ->
                    actionState.value = false to null
                    onCreated(detail.team.id)
                }
                .onFailure { err ->
                    actionState.value = false to (err.message ?: "Could not create team.")
                }
        }
    }

    fun joinTeam(inviteCode: String, onJoined: (String) -> Unit = {}) {
        viewModelScope.launch {
            actionState.value = true to null
            teamRepository.joinTeam(inviteCode)
                .onSuccess { detail ->
                    actionState.value = false to null
                    onJoined(detail.team.id)
                }
                .onFailure { err ->
                    actionState.value = false to (err.message ?: "Could not join team.")
                }
        }
    }

    fun clearMessage() {
        actionState.update { it.first to null }
    }
}

data class TeamDetailUiState(
    val unit: DistanceUnit,
    val detail: TeamDetail?,
    val exporting: Boolean = false,
    val pendingCsv: CsvExport? = null,
    val message: String? = null,
)

@HiltViewModel
class TeamDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    runnerRepository: RunnerRepository,
    private val teamRepository: TeamRepository,
) : ViewModel() {
    private val teamId = savedStateHandle.toRoute<TeamDetailRoute>().teamId
    private val extra = MutableStateFlow(DetailActionState())

    val uiState: StateFlow<TeamDetailUiState?> = combine(
        runnerRepository.runner,
        teamRepository.observeTeam(teamId),
        extra,
    ) { runner, detail, action ->
        TeamDetailUiState(
            unit = runner.unit,
            detail = detail,
            exporting = action.exporting,
            pendingCsv = action.pendingCsv,
            message = action.message,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun requestCsvExport(unit: DistanceUnit) {
        if (extra.value.exporting) return
        viewModelScope.launch {
            extra.update { it.copy(exporting = true, message = null) }
            teamRepository.exportTeamCsv(teamId, unit)
                .onSuccess { csv ->
                    extra.update { it.copy(exporting = false, pendingCsv = csv) }
                }
                .onFailure { err ->
                    extra.update { it.copy(exporting = false, message = err.message ?: "Export failed.") }
                }
        }
    }

    fun onCsvExportConsumed(savedMessage: String? = null) {
        extra.update { it.copy(pendingCsv = null, message = savedMessage ?: it.message) }
    }

    fun rotateInviteCode() {
        viewModelScope.launch {
            teamRepository.rotateInviteCode(teamId)
                .onFailure { err ->
                    extra.update { it.copy(message = err.message ?: "Could not rotate invite code.") }
                }
        }
    }

    fun clearMessage() {
        extra.update { it.copy(message = null) }
    }

    private data class DetailActionState(
        val exporting: Boolean = false,
        val pendingCsv: CsvExport? = null,
        val message: String? = null,
    )
}
