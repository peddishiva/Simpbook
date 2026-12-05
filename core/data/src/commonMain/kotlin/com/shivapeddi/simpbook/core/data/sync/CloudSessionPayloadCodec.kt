package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Versioned JSON codec for serializing [CloudAuthSession] before AES-256-GCM encryption at rest.
 * Never persisted in plaintext.
 */
object CloudSessionPayloadCodec {
    private const val SESSION_PAYLOAD_VERSION = 1

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = false
        prettyPrint = false
    }

    @Serializable
    private data class StoredSessionDto(
        val v: Int = SESSION_PAYLOAD_VERSION,
        val accessToken: String,
        val refreshToken: String,
        val userId: String,
        val email: String,
        val expiresAtEpochMs: Long,
        val tokenType: String = "bearer"
    )

    fun encodeToBytes(session: CloudAuthSession): ByteArray {
        require(session.accessToken.isNotBlank()) { "accessToken cannot be blank." }
        require(session.refreshToken.isNotBlank()) { "refreshToken cannot be blank." }
        require(session.userId.isNotBlank()) { "userId cannot be blank." }
        require(session.email.isNotBlank()) { "email cannot be blank." }
        require(session.expiresAtEpochMs > 0L) { "expiresAtEpochMs must be positive." }

        val dto = StoredSessionDto(
            v = SESSION_PAYLOAD_VERSION,
            accessToken = session.accessToken,
            refreshToken = session.refreshToken,
            userId = session.userId,
            email = session.email,
            expiresAtEpochMs = session.expiresAtEpochMs,
            tokenType = session.tokenType.ifBlank { "bearer" }
        )
        return json.encodeToString(dto).encodeToByteArray()
    }

    fun decodeFromBytesOrNull(bytes: ByteArray): CloudAuthSession? {
        return runCatching {
            val dto = json.decodeFromString<StoredSessionDto>(bytes.decodeToString())
            if (dto.v != SESSION_PAYLOAD_VERSION) return null
            if (dto.accessToken.isBlank() || dto.refreshToken.isBlank()) return null
            if (dto.userId.isBlank() || dto.email.isBlank()) return null
            if (dto.expiresAtEpochMs <= 0L) return null
            CloudAuthSession(
                accessToken = dto.accessToken,
                refreshToken = dto.refreshToken,
                userId = dto.userId,
                email = dto.email,
                expiresAtEpochMs = dto.expiresAtEpochMs,
                tokenType = dto.tokenType.ifBlank { "bearer" }
            )
        }.getOrNull()
    }
}
