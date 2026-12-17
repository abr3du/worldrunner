package com.worldrunner.testsource

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Length
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

data class SampleSession(
    val id: String,
    val title: String,
    val daysBeforeToday: Long,
    val startHour: Int,
    val startMinute: Int,
    val durationMinutes: Long,
    val distanceMetres: Double,
    val exerciseType: Int,
)

class SeedActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val autoSeed = intent?.getBooleanExtra("auto_seed", false) == true
        setContent {
            MaterialTheme {
                SeedScreen(
                    context = this,
                    autoSeed = autoSeed,
                )
            }
        }
    }
}

private fun sampleSessions(sourceKey: String, today: LocalDate): List<SampleSession> {
    // Keep all seeded sessions in the current ISO week (Monday..today) and strictly in the past.
    val daysSinceMonday = (today.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong()
    val recentDay = if (LocalTime.now().hour >= 10 || daysSinceMonday == 0L) 0L else 1L
    val earlierDay = when {
        daysSinceMonday >= 2L -> 2L
        daysSinceMonday >= 1L -> 1L
        else -> 0L
    }
    return when (sourceKey) {
        "googlehealth" -> listOf(
            SampleSession("gh-run-1", "Google Health Outdoor Run", earlierDay, 8, 0, 30, 5200.0, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING),
            SampleSession("gh-walk-1", "Google Health Lunch Walk", earlierDay, 12, 30, 35, 3100.0, ExerciseSessionRecord.EXERCISE_TYPE_WALKING),
        )
        "garmin" -> listOf(
            SampleSession("garmin-run-1", "Garmin Morning Run", recentDay, 7, 0, 45, 8400.0, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING),
            SampleSession("garmin-bike-1", "Garmin Evening Ride (ignored)", earlierDay, 17, 0, 45, 15000.0, ExerciseSessionRecord.EXERCISE_TYPE_BIKING),
        )
        "strava" -> listOf(
            // Overlaps Garmin's 07:00-07:45 run by 44 minutes: Worldrunner deduplicates it.
            SampleSession("strava-dup-1", "Strava Morning Run (copy)", recentDay, 7, 1, 45, 8400.0, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING),
            SampleSession("strava-run-2", "Strava Tempo Run", earlierDay, 18, 0, 35, 6300.0, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING),
        )
        "wahoo" -> listOf(
            SampleSession("wahoo-treadmill-1", "Wahoo Treadmill Run", recentDay, 9, 0, 28, 4500.0, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL),
        )
        else -> emptyList()
    }
}

@Composable
private fun SeedScreen(context: ComponentActivity, autoSeed: Boolean) {
    val scope = rememberCoroutineScope()
    val client = remember { HealthConnectClient.getOrCreate(context) }
    val permissions = remember {
        setOf(
            HealthPermission.getWritePermission(ExerciseSessionRecord::class),
            HealthPermission.getWritePermission(DistanceRecord::class),
        )
    }
    val today = remember { LocalDate.now() }
    val sessions = remember { sampleSessions(BuildConfig.SOURCE_KEY, today) }
    var status by remember { mutableStateOf("Ready to write ${sessions.size} sample sessions.") }

    suspend fun writeSessions() {
        val zone = ZoneId.systemDefault()
        val records = sessions.flatMap { sample ->
            val date = today.minusDays(sample.daysBeforeToday)
            val startZdt = date.atTime(LocalTime.of(sample.startHour, sample.startMinute)).atZone(zone)
            val endZdt = startZdt.plusMinutes(sample.durationMinutes)
            listOf(
                ExerciseSessionRecord(
                    startTime = startZdt.toInstant(),
                    startZoneOffset = startZdt.offset,
                    endTime = endZdt.toInstant(),
                    endZoneOffset = endZdt.offset,
                    exerciseType = sample.exerciseType,
                    title = sample.title,
                    metadata = Metadata.manualEntry(clientRecordId = sample.id),
                ),
                DistanceRecord(
                    startTime = startZdt.toInstant(),
                    startZoneOffset = startZdt.offset,
                    endTime = endZdt.toInstant(),
                    endZoneOffset = endZdt.offset,
                    distance = Length.meters(sample.distanceMetres),
                    metadata = Metadata.manualEntry(clientRecordId = "${sample.id}-dist"),
                ),
            )
        }
        client.insertRecords(records)
        status = "Wrote ${sessions.size} sessions to Health Connect."
    }

    val launcher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
    ) { granted ->
        if (granted.containsAll(permissions)) {
            scope.launch {
                status = runCatching { writeSessions(); status }.getOrElse { "Write failed: ${it.message}" }
            }
        } else {
            status = "Health Connect write permission denied."
        }
    }

    fun seedOrRequest() {
        scope.launch {
            runCatching {
                val granted = client.permissionController.getGrantedPermissions()
                if (granted.containsAll(permissions)) {
                    writeSessions()
                } else {
                    launcher.launch(permissions)
                }
            }.onFailure { status = "Error: ${it.message}" }
        }
    }

    LaunchedEffect(autoSeed) {
        if (autoSeed) seedOrRequest()
    }

    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(BuildConfig.SOURCE_LABEL, style = MaterialTheme.typography.headlineSmall)
            Text(status, style = MaterialTheme.typography.bodyMedium)
            sessions.forEach { sample ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(sample.title, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${sample.distanceMetres / 1000.0} km · ${today.minusDays(sample.daysBeforeToday)}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            Button(onClick = ::seedOrRequest, modifier = Modifier.fillMaxWidth()) {
                Text("Write test runs to Health Connect")
            }
        }
    }
}
