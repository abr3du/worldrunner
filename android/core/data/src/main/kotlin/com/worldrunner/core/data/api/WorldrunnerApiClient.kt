package com.worldrunner.core.data.api

import com.worldrunner.core.model.CsvExport
import com.worldrunner.core.model.DistanceUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

class ApiException(
    val httpStatus: Int,
    val code: String,
    override val message: String,
    val limitMetres: Long? = null,
) : IOException(message)

/**
 * HTTPS JSON client for the Cloudflare Workers Worldrunner API.
 * Never logs Authorization headers or HTTP bodies (AD-7).
 */
@Singleton
class WorldrunnerApiClient @Inject constructor() {
    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun requestMagicCode(
        baseUrl: String,
        email: String,
        displayName: String?,
    ): MagicLinkResponseDto = executeJson(
        baseUrl = baseUrl,
        path = "/v1/auth/magic-link",
        method = "POST",
        token = null,
        body = json.encodeToString(MagicLinkRequestDto(email = email, displayName = displayName)),
    )

    suspend fun verifyCode(
        baseUrl: String,
        email: String,
        code: String,
    ): VerifyCodeResponseDto = executeJson(
        baseUrl = baseUrl,
        path = "/v1/auth/verify",
        method = "POST",
        token = null,
        body = json.encodeToString(VerifyCodeRequestDto(email = email, code = code)),
    )

    suspend fun signOut(baseUrl: String, token: String) {
        executeRaw(baseUrl, "/v1/auth/sign-out", "POST", token, "{}")
    }

    suspend fun getMe(baseUrl: String, token: String): MeResponseDto =
        executeJson(baseUrl, "/v1/me", "GET", token, null)

    suspend fun updateMe(
        baseUrl: String,
        token: String,
        displayName: String? = null,
        unit: DistanceUnit? = null,
    ): UpdateMeResponseDto = executeJson(
        baseUrl = baseUrl,
        path = "/v1/me",
        method = "PATCH",
        token = token,
        body = json.encodeToString(
            UpdateMeRequestDto(
                displayName = displayName,
                unit = unit?.let { if (it == DistanceUnit.Miles) "mi" else "km" },
            ),
        ),
    )

    suspend fun deleteMe(baseUrl: String, token: String) {
        executeRaw(baseUrl, "/v1/me", "DELETE", token, null)
    }

    suspend fun getRunsForSeason(baseUrl: String, token: String, seasonKey: String): RunsResponseDto =
        executeJson(baseUrl, "/v1/runs?season=${encode(seasonKey)}", "GET", token, null)

    suspend fun upsertRun(
        baseUrl: String,
        token: String,
        idempotencyKey: String,
        request: UpsertRunRequestDto,
    ): RunResponseDto = executeJson(
        baseUrl = baseUrl,
        path = "/v1/runs/${encode(idempotencyKey)}",
        method = "PUT",
        token = token,
        body = json.encodeToString(request),
    )

    suspend fun deleteRun(baseUrl: String, token: String, runId: String) {
        executeRaw(baseUrl, "/v1/runs/${encode(runId)}", "DELETE", token, null)
    }

    suspend fun getTeams(baseUrl: String, token: String): TeamsResponseDto =
        executeJson(baseUrl, "/v1/teams", "GET", token, null)

    suspend fun createTeam(baseUrl: String, token: String, name: String): TeamResponseDto = executeJson(
        baseUrl = baseUrl,
        path = "/v1/teams",
        method = "POST",
        token = token,
        body = json.encodeToString(CreateTeamRequestDto(name)),
    )

    suspend fun joinTeam(baseUrl: String, token: String, inviteCode: String): TeamResponseDto = executeJson(
        baseUrl = baseUrl,
        path = "/v1/teams/join",
        method = "POST",
        token = token,
        body = json.encodeToString(JoinTeamRequestDto(inviteCode)),
    )

    suspend fun rotateInviteCode(baseUrl: String, token: String, teamId: String): RotateInviteResponseDto =
        executeJson(baseUrl, "/v1/teams/${encode(teamId)}/rotate-invite", "POST", token, "{}")

    suspend fun getLeague(baseUrl: String, token: String, teamId: String): LeagueViewDto =
        executeJson(baseUrl, "/v1/leagues/${encode(teamId)}", "GET", token, null)

    suspend fun exportTeamCsv(
        baseUrl: String,
        token: String,
        teamId: String,
        unit: DistanceUnit,
    ): CsvExport = withContext(Dispatchers.IO) {
        val unitCode = if (unit == DistanceUnit.Miles) "mi" else "km"
        val request = buildRequest(baseUrl, "/v1/teams/${encode(teamId)}/export.csv?unit=$unitCode", "GET", token, null)
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw parseError(response.code, raw)
            val disposition = response.header("Content-Disposition").orEmpty()
            val filename = Regex("""filename="([^"]+)"""").find(disposition)?.groupValues?.get(1)
                ?: "worldrunner-team.csv"
            // OkHttp's string() strips the UTF-8 BOM that Excel needs to read umlauts and accents.
            CsvExport(filename = filename, content = "\uFEFF" + raw.removePrefix("\uFEFF"))
        }
    }

    private suspend inline fun <reified T> executeJson(
        baseUrl: String,
        path: String,
        method: String,
        token: String?,
        body: String?,
    ): T {
        val raw = executeRaw(baseUrl, path, method, token, body)
        return json.decodeFromString(raw)
    }

    private suspend fun executeRaw(
        baseUrl: String,
        path: String,
        method: String,
        token: String?,
        body: String?,
    ): String = withContext(Dispatchers.IO) {
        val request = buildRequest(baseUrl, path, method, token, body)
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw parseError(response.code, raw)
            raw
        }
    }

    private fun buildRequest(
        baseUrl: String,
        path: String,
        method: String,
        token: String?,
        body: String?,
    ): Request {
        val normalizedBase = baseUrl.trim().trimEnd('/')
        val builder = Request.Builder().url("$normalizedBase$path")
        if (!token.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $token")
        }
        val requestBody = body?.toRequestBody(JSON_MEDIA)
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> if (requestBody != null) builder.delete(requestBody) else builder.delete()
            "POST" -> builder.post(requestBody ?: "{}".toRequestBody(JSON_MEDIA))
            "PUT" -> builder.put(requestBody ?: "{}".toRequestBody(JSON_MEDIA))
            "PATCH" -> builder.patch(requestBody ?: "{}".toRequestBody(JSON_MEDIA))
            else -> builder.method(method, requestBody)
        }
        return builder.build()
    }

    private fun parseError(status: Int, raw: String): ApiException {
        val parsed = runCatching { json.decodeFromString<ApiErrorResponseDto>(raw) }.getOrNull()
        val detail = parsed?.error
        return ApiException(
            httpStatus = status,
            code = detail?.code ?: "HTTP_$status",
            message = detail?.message ?: "Request failed ($status).",
            limitMetres = detail?.limitMetres,
        )
    }

    private fun encode(segment: String): String = URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    private companion object {
        val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
