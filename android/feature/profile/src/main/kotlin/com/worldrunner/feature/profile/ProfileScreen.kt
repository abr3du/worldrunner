package com.worldrunner.feature.profile

import android.content.Intent
import android.content.res.Resources
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.worldrunner.core.data.RecordedRunAvailability
import com.worldrunner.core.data.RecordedRunSource
import com.worldrunner.core.data.RunRepository
import com.worldrunner.core.data.RunnerRepository
import com.worldrunner.core.model.ConnectedAppStatus
import com.worldrunner.core.model.DistanceUnit
import com.worldrunner.core.model.ImportResult
import com.worldrunner.core.model.RunSourceApp
import com.worldrunner.core.model.Runner
import com.worldrunner.core.model.Week
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject

@Serializable
data object ProfileRoute

fun NavGraphBuilder.profileScreen() {
    composable<ProfileRoute> { ProfileRoute() }
}

enum class HealthConnectionState { Connected, PermissionNeeded, UpdateRequired, Unavailable }

sealed interface ProfileImportMessage {
    data class Done(val result: ImportResult) : ProfileImportMessage
    data object PermissionDenied : ProfileImportMessage
    data object Failed : ProfileImportMessage
}

data class ProfileUiState(
    val runner: Runner,
    val connection: HealthConnectionState,
    val connectedApps: List<ConnectedAppStatus>,
    val busy: Boolean = false,
    val permissionRequest: Set<String>? = null,
    val message: ProfileImportMessage? = null,
)

private data class ConnectionSnapshot(
    val connection: HealthConnectionState = HealthConnectionState.Unavailable,
    val connectedApps: List<ConnectedAppStatus> = emptyList(),
    val busy: Boolean = false,
    val permissionRequest: Set<String>? = null,
    val message: ProfileImportMessage? = null,
)

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val runnerRepository: RunnerRepository,
    private val runRepository: RunRepository,
    private val recordedRuns: RecordedRunSource,
    private val clock: Clock,
) : ViewModel() {
    private val snapshot = MutableStateFlow(ConnectionSnapshot())

    val uiState: StateFlow<ProfileUiState?> = combine(runnerRepository.runner, snapshot) { runner, status ->
        ProfileUiState(
            runner = runner,
            connection = status.connection,
            connectedApps = status.connectedApps,
            busy = status.busy,
            permissionRequest = status.permissionRequest,
            message = status.message,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        refreshConnections()
    }

    fun setUnit(unit: DistanceUnit) {
        viewModelScope.launch { runnerRepository.setUnit(unit) }
    }

    fun setAutoImportRuns(enabled: Boolean) {
        viewModelScope.launch { runnerRepository.setAutoImportRuns(enabled) }
    }

    fun refreshConnections() {
        viewModelScope.launch {
            val availability = recordedRuns.availability()
            val connection = when (availability) {
                RecordedRunAvailability.Unavailable -> HealthConnectionState.Unavailable
                RecordedRunAvailability.NeedsUpdate -> HealthConnectionState.UpdateRequired
                RecordedRunAvailability.Available -> {
                    val granted = runCatching { recordedRuns.hasPermissions() }.getOrDefault(false)
                    if (granted) HealthConnectionState.Connected else HealthConnectionState.PermissionNeeded
                }
            }
            snapshot.update { it.copy(connection = connection, connectedApps = recordedRuns.connectedApps()) }
        }
    }

    fun connectOrImport() {
        if (snapshot.value.busy) return
        if (recordedRuns.availability() != RecordedRunAvailability.Available) {
            refreshConnections()
            return
        }
        snapshot.update { it.copy(busy = true) }
        viewModelScope.launch {
            val granted = try {
                recordedRuns.hasPermissions()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!granted) {
                snapshot.update {
                    it.copy(
                        busy = false,
                        connection = HealthConnectionState.PermissionNeeded,
                        permissionRequest = recordedRuns.requiredPermissions,
                    )
                }
                return@launch
            }
            importNowInternal()
        }
    }

    fun onPermissionRequestLaunched() = snapshot.update { it.copy(permissionRequest = null) }

    fun onPermissionsResult(granted: Set<String>) {
        if (granted.containsAll(recordedRuns.requiredPermissions)) {
            snapshot.update { it.copy(connection = HealthConnectionState.Connected, busy = true) }
            viewModelScope.launch { importNowInternal() }
        } else {
            snapshot.update {
                it.copy(
                    connection = HealthConnectionState.PermissionNeeded,
                    message = ProfileImportMessage.PermissionDenied,
                )
            }
        }
    }

    fun onMessageShown() = snapshot.update { it.copy(message = null) }

    private suspend fun importNowInternal() {
        val week = Week.containing(LocalDate.now(clock))
        val previous = week.previous()
        val earliest = if (previous.isOpenAt(clock.instant())) previous.monday else week.monday
        val since = earliest.atStartOfDay(clock.zone).toInstant()
        val message = try {
            ProfileImportMessage.Done(runRepository.importRuns(recordedRuns.read(since)))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ProfileImportMessage.Failed
        }
        snapshot.update {
            it.copy(
                busy = false,
                connection = HealthConnectionState.Connected,
                connectedApps = recordedRuns.connectedApps(),
                message = message,
            )
        }
    }
}

@Composable
fun ProfileRoute(viewModel: ProfileViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val current = state ?: return
    val snackbar = remember { SnackbarHostState() }
    val permissions = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
        viewModel::onPermissionsResult,
    )
    LaunchedEffect(current.permissionRequest) {
        current.permissionRequest?.let {
            viewModel.onPermissionRequestLaunched()
            permissions.launch(it)
        }
    }
    LifecycleResumeEffect(Unit) {
        viewModel.refreshConnections()
        onPauseOrDispose {}
    }
    ProfileMessageEffect(current.message, snackbar, viewModel::onMessageShown)
    ProfileScreen(
        state = current,
        onUnitSelected = viewModel::setUnit,
        onAutoImportChange = viewModel::setAutoImportRuns,
        onConnectOrImport = viewModel::connectOrImport,
        snackbar = snackbar,
    )
}

@Composable
fun ProfileScreen(
    state: ProfileUiState,
    onUnitSelected: (DistanceUnit) -> Unit,
    onAutoImportChange: (Boolean) -> Unit,
    onConnectOrImport: () -> Unit,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    val context = LocalContext.current
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    state.runner.displayName,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                )
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.units), style = MaterialTheme.typography.titleSmall)
                    val units = DistanceUnit.entries
                    SingleChoiceSegmentedButtonRow {
                        units.forEachIndexed { i, unit ->
                            SegmentedButton(
                                selected = state.runner.unit == unit,
                                onClick = { onUnitSelected(unit) },
                                shape = SegmentedButtonDefaults.itemShape(i, units.size),
                                label = {
                                    Text(stringResource(if (unit == DistanceUnit.Kilometres) R.string.kilometres else R.string.miles))
                                },
                            )
                        }
                    }
                }
            }
            item {
                HealthConnectCard(
                    state = state,
                    onConnectOrImport = onConnectOrImport,
                    onAutoImportChange = onAutoImportChange,
                    onOpenHealthConnectSettings = {
                        runCatching { context.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)) }
                    },
                    onOpenPlayStore = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, HEALTH_CONNECT_PLAY_STORE.toUri()))
                        }
                    },
                )
            }
            item {
                Text(
                    stringResource(R.string.connected_apps_heading),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { heading() },
                )
            }
            items(state.connectedApps, key = { it.app.name }) { appStatus ->
                ConnectedAppCard(
                    status = appStatus,
                    onOpenApp = { pkg ->
                        context.packageManager.getLaunchIntentForPackage(pkg)?.let { intent ->
                            runCatching { context.startActivity(intent) }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun HealthConnectCard(
    state: ProfileUiState,
    onConnectOrImport: () -> Unit,
    onAutoImportChange: (Boolean) -> Unit,
    onOpenHealthConnectSettings: () -> Unit,
    onOpenPlayStore: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.health_connect_heading),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                ConnectionStatusLabel(state.connection)
            }
            Text(stringResource(R.string.health_connect_summary), style = MaterialTheme.typography.bodySmall)
            when (state.connection) {
                HealthConnectionState.Connected -> {
                    Button(onClick = onConnectOrImport, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                        if (state.busy) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.importing_runs))
                        } else {
                            Text(stringResource(R.string.import_now))
                        }
                    }
                    OutlinedButton(onClick = onOpenHealthConnectSettings, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.health_connect_settings))
                    }
                }
                HealthConnectionState.PermissionNeeded -> {
                    Button(onClick = onConnectOrImport, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.connect_health_connect))
                    }
                }
                HealthConnectionState.UpdateRequired -> {
                    Button(onClick = onOpenPlayStore, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.open_play_store))
                    }
                }
                HealthConnectionState.Unavailable -> Unit
            }
            if (state.connection == HealthConnectionState.Connected || state.connection == HealthConnectionState.PermissionNeeded) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.auto_import_title), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.auto_import_subtitle), style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = state.runner.autoImportRuns, onCheckedChange = onAutoImportChange)
                }
            }
        }
    }
}

@Composable
private fun ConnectionStatusLabel(status: HealthConnectionState) {
    val (icon, label, tint) = when (status) {
        HealthConnectionState.Connected -> Triple(
            Icons.Filled.CheckCircle,
            stringResource(R.string.status_connected),
            MaterialTheme.colorScheme.primary,
        )
        HealthConnectionState.PermissionNeeded -> Triple(
            Icons.Filled.Info,
            stringResource(R.string.status_permission_needed),
            MaterialTheme.colorScheme.secondary,
        )
        HealthConnectionState.UpdateRequired -> Triple(
            Icons.Filled.Warning,
            stringResource(R.string.status_update_required),
            MaterialTheme.colorScheme.error,
        )
        HealthConnectionState.Unavailable -> Triple(
            Icons.Filled.Warning,
            stringResource(R.string.status_unavailable),
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = tint)
        Text(label, style = MaterialTheme.typography.labelMedium, color = tint)
    }
}

@Composable
private fun ConnectedAppCard(status: ConnectedAppStatus, onOpenApp: (String) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(sourceAppLabel(status.app), style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (status.isInstalled) Icons.Filled.CheckCircle else Icons.Filled.Info,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = if (status.isInstalled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(if (status.isInstalled) R.string.app_installed else R.string.app_not_installed),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Text(sourceSetupHint(status.app), style = MaterialTheme.typography.bodySmall)
            status.installedPackage?.let { pkg ->
                TextButton(onClick = { onOpenApp(pkg) }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(R.string.open_app))
                }
            }
        }
    }
}

@Composable
private fun sourceAppLabel(app: RunSourceApp): String = stringResource(
    when (app) {
        RunSourceApp.GoogleHealth -> R.string.source_google_health
        RunSourceApp.GarminConnect -> R.string.source_garmin_connect
        RunSourceApp.Strava -> R.string.source_strava
        RunSourceApp.Wahoo -> R.string.source_wahoo
        RunSourceApp.Other -> R.string.source_other
    },
)

@Composable
private fun sourceSetupHint(app: RunSourceApp): String = stringResource(
    when (app) {
        RunSourceApp.GoogleHealth -> R.string.setup_google_health
        RunSourceApp.GarminConnect -> R.string.setup_garmin_connect
        RunSourceApp.Strava -> R.string.setup_strava
        RunSourceApp.Wahoo -> R.string.setup_wahoo
        RunSourceApp.Other -> R.string.setup_other
    },
)

@Composable
private fun ProfileMessageEffect(
    message: ProfileImportMessage?,
    snackbar: SnackbarHostState,
    onShown: () -> Unit,
) {
    val resources = LocalResources.current
    LaunchedEffect(message) {
        message ?: return@LaunchedEffect
        val text = when (message) {
            is ProfileImportMessage.Done -> importResultText(resources, message.result)
            ProfileImportMessage.PermissionDenied -> resources.getString(R.string.import_permission_denied)
            ProfileImportMessage.Failed -> resources.getString(R.string.import_failed)
        }
        snackbar.showSnackbar(text)
        onShown()
    }
}

private fun importResultText(resources: Resources, result: ImportResult): String {
    val imported = if (result.imported == 0) {
        resources.getString(R.string.import_none_new)
    } else {
        resources.getQuantityString(R.plurals.import_done, result.imported, result.imported)
    }
    if (result.rejected == 0) return imported
    return imported + " " + resources.getQuantityString(R.plurals.import_rejected, result.rejected, result.rejected)
}

private const val HEALTH_CONNECT_PLAY_STORE =
    "market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding"
