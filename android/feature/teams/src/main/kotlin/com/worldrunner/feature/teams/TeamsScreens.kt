package com.worldrunner.feature.teams

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.worldrunner.core.designsystem.ZoneLabel
import com.worldrunner.core.model.CsvExport

@Composable
fun TeamsRoute(onTeamClick: (String) -> Unit, viewModel: TeamsViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val current = state ?: return
    val snackbar = remember { SnackbarHostState() }
    var showCreate by remember { mutableStateOf(false) }
    var showJoin by remember { mutableStateOf(false) }

    LaunchedEffect(current.message) {
        current.message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            item {
                Text(
                    stringResource(R.string.your_teams),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() },
                )
            }
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { showCreate = true },
                        enabled = !current.busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.create_team))
                    }
                    OutlinedButton(
                        onClick = { showJoin = true },
                        enabled = !current.busy,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.join_team))
                    }
                }
            }
            if (current.teams.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.no_teams_yet),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(current.teams, key = { it.team.id }) { detail ->
                ListItem(
                    headlineContent = { Text(detail.team.name) },
                    supportingContent = {
                        Column {
                            Text(stringResource(R.string.rank_in_league, detail.standing.rank, detail.leagueName))
                            Text(
                                pluralStringResource(R.plurals.members_count, detail.memberCount, detail.memberCount, detail.maxMembers),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    },
                    trailingContent = { Text(detail.standing.totalDistance.format(current.unit)) },
                    modifier = Modifier.clickable { onTeamClick(detail.team.id) },
                )
            }
        }
    }

    if (showCreate) {
        TextInputDialog(
            title = stringResource(R.string.create_team),
            label = stringResource(R.string.team_name_label),
            onDismiss = { showCreate = false },
            onConfirm = { name ->
                showCreate = false
                viewModel.createTeam(name, onCreated = onTeamClick)
            },
        )
    }

    if (showJoin) {
        TextInputDialog(
            title = stringResource(R.string.join_team),
            label = stringResource(R.string.invite_code_label),
            onDismiss = { showJoin = false },
            onConfirm = { code ->
                showJoin = false
                viewModel.joinTeam(code, onJoined = onTeamClick)
            },
        )
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    label: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value) }, enabled = value.trim().isNotEmpty()) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TeamDetailRoute(onBack: () -> Unit, viewModel: TeamDetailViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val detail = state?.detail
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val resources = LocalResources.current

    var activeCsv by remember { mutableStateOf<CsvExport?>(null) }
    val saveCsvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri ->
        val export = activeCsv
        activeCsv = null
        if (uri != null && export != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(export.content.toByteArray(Charsets.UTF_8))
                }
            }.onSuccess {
                viewModel.onCsvExportConsumed(resources.getString(R.string.csv_saved, export.filename))
            }.onFailure { err ->
                viewModel.onCsvExportConsumed(
                    resources.getString(R.string.csv_export_failed, err.message ?: "write error"),
                )
            }
        } else {
            viewModel.onCsvExportConsumed()
        }
    }

    LaunchedEffect(state?.pendingCsv) {
        val pending = state?.pendingCsv ?: return@LaunchedEffect
        activeCsv = pending
        saveCsvLauncher.launch(pending.filename)
    }

    LaunchedEffect(state?.message) {
        state?.message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(detail?.team?.name.orEmpty()) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        if (detail == null) return@Scaffold
        val currentState = state ?: return@Scaffold
        val unit = currentState.unit
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(R.string.rank_in_league, detail.standing.rank, detail.leagueName),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(stringResource(R.string.season_total, detail.standing.totalDistance.format(unit)))
                    Text(
                        pluralStringResource(R.plurals.members_count, detail.memberCount, detail.memberCount, detail.maxMembers),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    ZoneLabel(detail.standing.zone)
                }
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (detail.inviteCode.isNotBlank()) {
                            Text(
                                stringResource(R.string.invite_code_value, detail.inviteCode),
                                style = MaterialTheme.typography.titleSmall,
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { viewModel.requestCsvExport(unit) },
                                enabled = !currentState.exporting,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (currentState.exporting) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.exporting_csv))
                                } else {
                                    Text(stringResource(R.string.export_csv))
                                }
                            }
                            if (detail.inviteCode.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        val text = resources.getString(
                                            R.string.share_invite_message,
                                            detail.team.name,
                                            detail.inviteCode,
                                        )
                                        val share = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, text)
                                        }
                                        runCatching { context.startActivity(Intent.createChooser(share, null)) }
                                    },
                                ) {
                                    Text(stringResource(R.string.share_invite))
                                }
                            }
                        }
                        if (detail.isCaptain && detail.inviteCode.isNotBlank()) {
                            TextButton(onClick = viewModel::rotateInviteCode) {
                                Text(stringResource(R.string.rotate_invite))
                            }
                        }
                    }
                }
            }
            item {
                Text(
                    stringResource(R.string.weekly_totals),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).semantics { heading() },
                )
                HorizontalDivider()
            }
            items(detail.roster, key = { "${it.displayName}-${it.isMe}" }) { mate ->
                ListItem(
                    headlineContent = {
                        Text(if (mate.isMe) stringResource(R.string.you, mate.displayName) else mate.displayName)
                    },
                    supportingContent = {
                        Text(stringResource(R.string.season_sub, mate.seasonTotal.format(unit)))
                    },
                    trailingContent = { Text(mate.weeklyTotal.format(unit)) },
                )
            }
        }
    }
}
