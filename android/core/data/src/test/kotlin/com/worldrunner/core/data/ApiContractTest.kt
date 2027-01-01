package com.worldrunner.core.data

import com.worldrunner.core.data.api.ApiErrorResponseDto
import com.worldrunner.core.data.api.LeagueViewDto
import com.worldrunner.core.data.api.MeResponseDto
import com.worldrunner.core.data.api.RunsResponseDto
import com.worldrunner.core.data.api.TeamsResponseDto
import com.worldrunner.core.data.api.WorldrunnerApiClient
import com.worldrunner.core.data.health.HealthConnectRunSource
import com.worldrunner.core.model.DistanceUnit
import com.worldrunner.core.model.RunSourceApp
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract test verifying Kotlin DTOs parse the exact shared fixtures in contracts/v1-fixtures.json
 * that the TypeScript Cloudflare Worker tests against, plus HTTP client round-trips.
 */
class ApiContractTest {
    @Serializable
    private data class Fixtures(
        val meResponse: MeResponseDto,
        val runsResponse: RunsResponseDto,
        val teamsResponse: TeamsResponseDto,
        val leagueViewResponse: LeagueViewDto,
        val errorResponse: ApiErrorResponseDto,
    )

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesSharedV1ContractFixtures() {
        // Gradle runs core:data tests with working dir android/core/data
        val candidates = listOf(
            File("../../../contracts/v1-fixtures.json"),
            File("contracts/v1-fixtures.json"),
        )
        val fixtureFile = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate contracts/v1-fixtures.json from ${File(".").absolutePath}")

        val fixtures = json.decodeFromString<Fixtures>(fixtureFile.readText(Charsets.UTF_8))

        val runner = fixtures.meResponse.runner.toModel()
        assertEquals("Alex", runner.displayName)
        assertEquals(DistanceUnit.Kilometres, runner.unit)

        val run = fixtures.runsResponse.runs.single().toModel()
        assertEquals(10_500L, run.distance.metres)
        assertEquals(RunSourceApp.GarminConnect, run.recording?.sourceApp)

        val team = fixtures.teamsResponse.teams.single().toModel()
        assertEquals("LG Albatros Kiel", team.team.name)
        assertEquals(120, team.memberCount)
        assertEquals(500, team.maxMembers)
        assertEquals("LGAL-7K3M2P", team.inviteCode)
        assertTrue(team.isCaptain)

        val league = fixtures.leagueViewResponse.toModel()
        assertEquals("Madrid", league.routeProgress.nextPlace)
        assertEquals("OVER_RUN_LIMIT", fixtures.errorResponse.error.code)
        assertEquals(100_000L, fixtures.errorResponse.error.limitMetres)
    }

    @Test
    fun mapsCommonRunningAppPackageNames() {
        assertEquals("Garmin Connect", HealthConnectRunSource.sourceAppLabel("com.garmin.android.apps.connectmobile"))
        assertEquals("Strava", HealthConnectRunSource.sourceAppLabel("com.strava"))
        assertEquals("Wahoo", HealthConnectRunSource.sourceAppLabel("com.wahoofitness.fitness"))
        assertEquals("Samsung Health", HealthConnectRunSource.sourceAppLabel("com.sec.android.app.shealth"))
        assertEquals("Google Fit", HealthConnectRunSource.sourceAppLabel("com.google.android.apps.fitness"))
    }

    @Test
    fun apiClientExportsTeamCsvWithFilename() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/csv; charset=utf-8")
                .addHeader("Content-Disposition", """attachment; filename="lg-albatros-2026-H2.csv"""")
                .setBody("\uFEFFDisplay name,Season total (km)\r\nAlex,42.00\r\n"),
        )
        server.start()
        try {
            val client = WorldrunnerApiClient()
            val export = client.exportTeamCsv(server.url("/").toString(), "secret-token", "team-1", DistanceUnit.Kilometres)
            assertEquals("lg-albatros-2026-H2.csv", export.filename)
            assertEquals("\uFEFFDisplay name,Season total (km)\r\nAlex,42.00\r\n", export.content)
            val recorded = server.takeRequest()
            assertEquals("Bearer secret-token", recorded.getHeader("Authorization"))
            assertEquals("/v1/teams/team-1/export.csv?unit=km", recorded.path)
        } finally {
            server.shutdown()
        }
    }
}
