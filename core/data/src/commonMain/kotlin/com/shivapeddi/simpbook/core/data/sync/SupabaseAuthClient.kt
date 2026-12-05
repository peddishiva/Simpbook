package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Ktor-based Supabase GoTrue Email OTP authentication and session refresh client.
 *
 * Security invariants:
 * - Strictly validates email & OTP code before transmitting network requests.
 * - Uses only the publishable/anon `apikey` header on client requests.
 * - Never logs access tokens, refresh tokens, or OTP codes.
 */
class SupabaseAuthClient(
    private val config: SupabaseConfig,
    private val httpClient: HttpClient,
    private val clockEpochMs: () -> Long = { currentTimeEpochMs() }
) : CloudAuthProvider {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    override suspend fun sendEmailOtp(email: String): Result<Unit> {
        val normalizedEmail = email.trim().lowercase()
        if (!isValidEmail(normalizedEmail)) {
            return Result.failure(
                CloudAuthException(
                    error = CloudAuthError.InvalidEmail,
                    message = "Please enter a valid email address."
                )
            )
        }

        return executeNetworkCall {
            val response = httpClient.post(config.otpUrl()) {
                header("apikey", config.publishableKey)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                setBody(json.encodeToString(SendOtpRequestDto(email = normalizedEmail, createUser = true)))
            }
            val bodyText = response.bodyAsText()
            if (!response.status.isSuccess()) {
                val classified = SupabasePostgrestErrorParser.parse(response.status.value, bodyText)
                throw CloudAuthException(
                    error = classified.toCloudAuthError(),
                    message = classified.message
                )
            }
        }
    }

    override suspend fun verifyEmailOtp(email: String, otpCode: String): Result<CloudAuthSession> {
        val normalizedEmail = email.trim().lowercase()
        if (!isValidEmail(normalizedEmail)) {
            return Result.failure(
                CloudAuthException(
                    error = CloudAuthError.InvalidEmail,
                    message = "Please enter a valid email address."
                )
            )
        }
        val cleanOtp = otpCode.trim()
        if (!isValidOtpCode(cleanOtp)) {
            return Result.failure(
                CloudAuthException(
                    error = CloudAuthError.InvalidOtp,
                    message = "OTP code must be 6 to 8 numeric digits."
                )
            )
        }

        return executeNetworkCall {
            val response = httpClient.post(config.verifyUrl()) {
                header("apikey", config.publishableKey)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                setBody(
                    json.encodeToString(
                        VerifyOtpRequestDto(
                            email = normalizedEmail,
                            token = cleanOtp,
                            type = "email"
                        )
                    )
                )
            }
            val bodyText = response.bodyAsText()
            if (!response.status.isSuccess()) {
                val classified = SupabasePostgrestErrorParser.parse(response.status.value, bodyText)
                throw CloudAuthException(
                    error = classified.toCloudAuthError(),
                    message = classified.message
                )
            }
            parseSessionResponse(bodyText = bodyText, fallbackEmail = normalizedEmail)
        }
    }

    override suspend fun refreshSession(refreshToken: String): Result<CloudAuthSession> {
        val cleanRefresh = refreshToken.trim()
        if (cleanRefresh.isEmpty()) {
            return Result.failure(
                CloudAuthException(
                    error = CloudAuthError.SessionExpired,
                    message = "Refresh token is missing."
                )
            )
        }

        return executeNetworkCall {
            val response = httpClient.post(config.tokenRefreshUrl()) {
                header("apikey", config.publishableKey)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                setBody(json.encodeToString(RefreshTokenRequestDto(refreshToken = cleanRefresh)))
            }
            val bodyText = response.bodyAsText()
            if (!response.status.isSuccess()) {
                val classified = SupabasePostgrestErrorParser.parse(response.status.value, bodyText)
                throw CloudAuthException(
                    error = classified.toCloudAuthError(),
                    message = classified.message
                )
            }
            parseSessionResponse(bodyText = bodyText, fallbackEmail = null)
        }
    }

    override suspend fun signOut(accessToken: String): Result<Unit> {
        val cleanAccess = accessToken.trim()
        if (cleanAccess.isEmpty()) {
            return Result.success(Unit)
        }

        return executeNetworkCall {
            val response = httpClient.post(config.logoutUrl()) {
                header("apikey", config.publishableKey)
                header(HttpHeaders.Authorization, "Bearer $cleanAccess")
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
            }
            val bodyText = response.bodyAsText()
            if (!response.status.isSuccess()) {
                val classified = SupabasePostgrestErrorParser.parse(response.status.value, bodyText)
                throw CloudAuthException(
                    error = classified.toCloudAuthError(),
                    message = classified.message
                )
            }
        }
    }

    private fun parseSessionResponse(
        bodyText: String,
        fallbackEmail: String?
    ): CloudAuthSession {
        val dto = try {
            json.decodeFromString<AuthSessionResponseDto>(bodyText)
        } catch (e: Exception) {
            throw CloudAuthException(
                error = CloudAuthError.ServerError(httpStatus = 200, errorCode = "INVALID_AUTH_PAYLOAD"),
                message = "Authentication response could not be parsed.",
                cause = e
            )
        }

        val accessToken = dto.accessToken?.trim().orEmpty()
        val refreshToken = dto.refreshToken?.trim().orEmpty()
        val userId = dto.user?.id?.trim().orEmpty()
        val email = dto.user?.email?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackEmail.orEmpty()

        if (accessToken.isEmpty() || refreshToken.isEmpty() || userId.isEmpty() || email.isEmpty()) {
            throw CloudAuthException(
                error = CloudAuthError.ServerError(httpStatus = 200, errorCode = "INCOMPLETE_AUTH_SESSION"),
                message = "Authentication response was missing required session fields."
            )
        }

        val nowMs = clockEpochMs()
        val expiresAtEpochMs = when {
            dto.expiresAt != null && dto.expiresAt > 0L -> dto.expiresAt * 1000L
            dto.expiresIn != null && dto.expiresIn > 0L -> nowMs + (dto.expiresIn * 1000L)
            else -> nowMs + DEFAULT_FALLBACK_SESSION_TTL_MS
        }

        return CloudAuthSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            userId = userId,
            email = email,
            expiresAtEpochMs = expiresAtEpochMs,
            tokenType = dto.tokenType?.trim()?.takeIf { it.isNotEmpty() } ?: "bearer"
        )
    }

    private suspend inline fun <T> executeNetworkCall(block: () -> T): Result<T> {
        return try {
            Result.success(block())
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: CloudAuthException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(
                CloudAuthException(
                    error = CloudAuthError.NetworkFailure,
                    message = e.message ?: "Network failure during cloud authentication.",
                    cause = e
                )
            )
        }
    }

    @Serializable
    private data class SendOtpRequestDto(
        val email: String,
        @SerialName("create_user") val createUser: Boolean = true
    )

    @Serializable
    private data class VerifyOtpRequestDto(
        val email: String,
        val token: String,
        val type: String
    )

    @Serializable
    private data class RefreshTokenRequestDto(
        @SerialName("refresh_token") val refreshToken: String
    )

    @Serializable
    private data class AuthUserDto(
        val id: String? = null,
        val email: String? = null
    )

    @Serializable
    private data class AuthSessionResponseDto(
        @SerialName("access_token") val accessToken: String? = null,
        @SerialName("refresh_token") val refreshToken: String? = null,
        @SerialName("expires_in") val expiresIn: Long? = null,
        @SerialName("expires_at") val expiresAt: Long? = null,
        @SerialName("token_type") val tokenType: String? = null,
        val user: AuthUserDto? = null
    )

    companion object {
        private const val DEFAULT_FALLBACK_SESSION_TTL_MS = 3_600_000L
        private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

        fun isValidEmail(email: String): Boolean {
            val trimmed = email.trim()
            return trimmed.length in 5..254 && EMAIL_REGEX.matches(trimmed)
        }

        fun isValidOtpCode(otpCode: String): Boolean {
            val trimmed = otpCode.trim()
            return trimmed.length in 6..8 && trimmed.all { it.isDigit() }
        }
    }
}

private fun currentTimeEpochMs(): Long =
    kotlin.time.Clock.System.now().toEpochMilliseconds()
