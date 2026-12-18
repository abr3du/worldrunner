package com.worldrunner.feature.profile

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.worldrunner.core.data.RecordedRunAvailability
import com.worldrunner.core.data.RecordedRunSource
import com.worldrunner.core.data.fake.FakeAuthRepository
import com.worldrunner.core.data.fake.FakeGameStore
import com.worldrunner.core.data.fake.FakeRunRepository
import com.worldrunner.core.data.fake.FakeRunnerRepository
import com.worldrunner.core.model.ConnectedAppStatus
import com.worldrunner.core.model.Distance
import com.worldrunner.core.model.DistanceUnit
import com.worldrunner.core.model.RecordedRun
import com.worldrunner.core.model.RunSourceApp
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "h2000dp")
class ProfileScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val clock = Clock.fixed(Instant.parse("2026-09-23T10:00:00Z"), ZoneOffset.UTC)
    private val store = FakeGameStore(clock, TestScope(StandardTestDispatcher()))

    private fun createViewModel(source: RecordedRunSource = FakeProfileRunSource()) = ProfileViewModel(
        runnerRepository = FakeRunnerRepository(store),
        runRepository = FakeRunRepository(store),
        authRepository = FakeAuthRepository(),
        recordedRuns = source,
        clock = clock,
    )

    @Test
    fun choosingMilesChangesTheRunnersUnit() {
        compose.setContent { ProfileRoute(createViewModel()) }

        compose.onNodeWithText("Miles").performClick()
        compose.waitForIdle()
        assertEquals(DistanceUnit.Miles, store.runner.value.unit)
    }

    @Test
    fun showsHealthConnectStatusAndAllFourSupportedApps() {
        val source = FakeProfileRunSource(
            apps = listOf(
                ConnectedAppStatus(RunSourceApp.GoogleHealth, "com.google.android.apps.fitness"),
                ConnectedAppStatus(RunSourceApp.GarminConnect, "com.garmin.android.apps.connectmobile"),
                ConnectedAppStatus(RunSourceApp.Strava, null),
                ConnectedAppStatus(RunSourceApp.Wahoo, "com.wahoofitness.fitness"),
            ),
        )
        compose.setContent { ProfileRoute(createViewModel(source)) }

        compose.onNodeWithText("Connected").assertIsDisplayed()
        compose.onNodeWithText("Google Health / Fit").assertIsDisplayed()
        compose.onNodeWithText("Garmin Connect").assertIsDisplayed()
        compose.onNodeWithText("Strava").assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Wahoo"))
        compose.onNodeWithText("Wahoo").assertIsDisplayed()
    }

    @Test
    fun importRunsNowImportsFromConnectedApps() {
        val source = FakeProfileRunSource(
            recordings = listOf(
                RecordedRun(
                    id = "wahoo-1",
                    start = Instant.parse("2026-09-22T06:00:00Z"),
                    end = Instant.parse("2026-09-22T06:30:00Z"),
                    date = LocalDate.parse("2026-09-22"),
                    distance = Distance.kilometres(5.5),
                    sourceApp = RunSourceApp.Wahoo,
                    sourcePackage = "com.wahoofitness.fitness",
                ),
            ),
        )
        compose.setContent { ProfileRoute(createViewModel(source)) }

        compose.onNodeWithText("Import runs now").performClick()
        compose.onNodeWithText("Imported 1 run.").assertIsDisplayed()
        assertTrue(store.runs.value.any { it.recording?.sourceApp == RunSourceApp.Wahoo })
    }

    private class FakeProfileRunSource(
        var availability: RecordedRunAvailability = RecordedRunAvailability.Available,
        var granted: Boolean = true,
        var recordings: List<RecordedRun> = emptyList(),
        var apps: List<ConnectedAppStatus> = RunSourceApp.supportedSources.map { ConnectedAppStatus(it) },
    ) : RecordedRunSource {
        override fun availability() = availability
        override val requiredPermissions = setOf("android.permission.health.READ_EXERCISE", "android.permission.health.READ_DISTANCE")
        override suspend fun hasPermissions() = granted
        override suspend fun read(since: Instant) = recordings.filter { !it.start.isBefore(since) }
        override fun connectedApps() = apps
    }
}
