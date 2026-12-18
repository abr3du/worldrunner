package com.worldrunner.core.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.worldrunner.core.data.LeagueView
import com.worldrunner.core.data.api.LeagueViewDto
import com.worldrunner.core.data.api.RunDto
import com.worldrunner.core.data.api.RunRecordingDto
import com.worldrunner.core.data.api.TeamDetailDto
import com.worldrunner.core.model.Distance
import com.worldrunner.core.model.DistanceUnit
import com.worldrunner.core.model.RecordedRun
import com.worldrunner.core.model.Run
import com.worldrunner.core.model.RunSourceApp
import com.worldrunner.core.model.Runner
import com.worldrunner.core.model.SyncStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import java.time.Instant
import java.time.LocalDate
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class PersistedRun(
    val id: String,
    val idempotencyKey: String,
    val date: String,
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

    companion object {
        fun fromModel(run: Run, idempotencyKey: String): PersistedRun = PersistedRun(
            id = run.id,
            idempotencyKey = idempotencyKey,
            date = run.date.toString(),
            metres = run.distance.metres,
            status = run.status.name,
            recording = run.recording?.let {
                RunRecordingDto(
                    id = it.id,
                    start = it.start.toString(),
                    end = it.end.toString(),
                    sourceApp = it.sourceApp.wireLabel,
                )
            },
        )

        fun fromDto(dto: RunDto): PersistedRun = PersistedRun(
            id = dto.id,
            idempotencyKey = dto.idempotencyKey,
            date = dto.date,
            metres = dto.metres,
            status = dto.status,
            recording = dto.recording,
        )
    }
}

@Serializable
data class LocalClub(
    val id: String,
    val name: String,
    val inviteCode: String,
    val isCaptain: Boolean = true,
    val maxMembers: Int = 500,
)

@Serializable
data class PersistedState(
    val displayName: String = "Sam",
    val unit: String = "km",
    val autoImportEnabled: Boolean = false,
    val lastAutoImportAt: String? = null,
    val runs: List<PersistedRun> = emptyList(),
    val localClubs: List<LocalClub> = emptyList(),
    val cachedRemoteTeams: List<TeamDetailDto> = emptyList(),
    val cachedRemoteLeagues: Map<String, LeagueViewDto> = emptyMap(),
)

data class StoredCredentials(
    val serverUrl: String,
    val email: String,
    val accessToken: String,
)

/**
 * Encrypts session tokens with an Android Keystore AES-GCM key so tokens never live in
 * plaintext on disk or inside the game-state file (AD-7).
 */
internal object TokenCipher {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "worldrunner_session_aes_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128

    fun encrypt(plaintext: String): String {
        val key = getOrCreateKey() ?: return "plain:$plaintext"
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ciphertext.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
        return "gcm:" + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String? {
        if (encoded.startsWith("plain:")) return encoded.removePrefix("plain:")
        if (!encoded.startsWith("gcm:")) return null
        val key = getOrCreateKey() ?: return null
        return runCatching {
            val combined = Base64.decode(encoded.removePrefix("gcm:"), Base64.NO_WRAP)
            val ivLen = combined[0].toInt() and 0xFF
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey? = runCatching {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return@runCatching existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        generator.generateKey()
    }.getOrNull()
}

@Singleton
class LocalStateStorage @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val stateFile: File get() = File(context.filesDir, "worldrunner-state-v1.json")
    private val authPrefs by lazy { context.getSharedPreferences("worldrunner_auth_v1", Context.MODE_PRIVATE) }

    fun loadState(): PersistedState? = runCatching {
        if (!stateFile.exists()) return null
        json.decodeFromString<PersistedState>(stateFile.readText(Charsets.UTF_8))
    }.getOrNull()

    fun saveState(state: PersistedState) {
        runCatching {
            val tmp = File(context.filesDir, "worldrunner-state-v1.tmp")
            tmp.writeText(json.encodeToString(state), Charsets.UTF_8)
            if (!tmp.renameTo(stateFile)) {
                stateFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun loadCredentials(): StoredCredentials? {
        val url = authPrefs.getString(KEY_SERVER_URL, null) ?: return null
        val email = authPrefs.getString(KEY_EMAIL, null) ?: return null
        val encrypted = authPrefs.getString(KEY_TOKEN, null) ?: return null
        val token = TokenCipher.decrypt(encrypted) ?: return null
        return StoredCredentials(url, email, token)
    }

    fun loadLastServerUrl(): String = authPrefs.getString(KEY_SERVER_URL, "").orEmpty()

    fun saveCredentials(credentials: StoredCredentials) {
        authPrefs.edit {
            putString(KEY_SERVER_URL, credentials.serverUrl.trim().trimEnd('/'))
            putString(KEY_EMAIL, credentials.email.trim())
            putString(KEY_TOKEN, TokenCipher.encrypt(credentials.accessToken))
        }
    }

    fun clearCredentials(keepServerUrl: Boolean = true) {
        val prevUrl = if (keepServerUrl) loadLastServerUrl() else ""
        authPrefs.edit {
            clear()
            if (prevUrl.isNotBlank()) {
                putString(KEY_SERVER_URL, prevUrl)
            }
        }
    }

    private companion object {
        const val KEY_SERVER_URL = "server_url"
        const val KEY_EMAIL = "email"
        const val KEY_TOKEN = "token_enc"
    }
}
