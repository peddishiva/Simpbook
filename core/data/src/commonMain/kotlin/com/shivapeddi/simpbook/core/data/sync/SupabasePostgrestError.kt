package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Wire error envelope emitted by Supabase PostgREST or GoTrue Auth endpoints.
 */
@Serializable
data class SupabaseErrorPayload(
    val code: String? = null,
    val message: String? = null,
    val details: String? = null,
    val hint: String? = null,
    val error: String? = null,
    @SerialName("error_code") val errorCode: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
    val msg: String? = null
) {
    fun primaryCode(): String? =
        code?.takeIf { it.isNotBlank() }
            ?: errorCode?.takeIf { it.isNotBlank() }
            ?: error?.takeIf { it.isNotBlank() }

    fun primaryMessage(): String =
        message?.takeIf { it.isNotBlank() }
            ?: msg?.takeIf { it.isNotBlank() }
            ?: errorDescription?.takeIf { it.isNotBlank() }
            ?: details?.takeIf { it.isNotBlank() }
            ?: error?.takeIf { it.isNotBlank() }
            ?: "Supabase request failed."
}

/**
 * Domain classification of Supabase PostgREST and GoTrue HTTP/SQLSTATE errors.
 */
sealed interface SupabaseClassifiedError {
    val httpStatus: Int
    val errorCode: String?
    val message: String

    data class PermanentConflict(
        override val httpStatus: Int,
        val sqlState: String,
        override val message: String
    ) : SupabaseClassifiedError {
        override val errorCode: String = sqlState
    }

    data class AuthenticationRequired(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    data class InvalidOtp(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    data class MerchantNotActive(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    data class Forbidden(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    data class ValidationError(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    data class RateLimited(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    data class TransientServerError(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    data class UnknownServerError(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    fun toCloudAuthError(): CloudAuthError = when (this) {
        is InvalidOtp -> CloudAuthError.InvalidOtp
        is AuthenticationRequired -> CloudAuthError.SessionExpired
        is MerchantNotActive -> CloudAuthError.MerchantNotActive(errorCode ?: "NOT_ACTIVE")
        is PermanentConflict,
        is Forbidden,
        is ValidationError,
        is RateLimited,
        is TransientServerError,
        is UnknownServerError -> CloudAuthError.ServerError(
            httpStatus = httpStatus,
            errorCode = errorCode
        )
    }

    fun toSyncAckResult(): RemoteSyncAckResult = when (this) {
        is PermanentConflict -> RemoteSyncAckResult.PermanentConflict(
            errorCode = sqlState,
            message = message
        )
        is AuthenticationRequired -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
            message = message
        )
        is MerchantNotActive -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
            message = message
        )
        is ValidationError -> RemoteSyncAckResult.PermanentConflict(
            errorCode = errorCode ?: "VALIDATION_ERROR",
            message = message
        )
        is Forbidden -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
            message = message
        )
        is RateLimited,
        is TransientServerError -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.SERVER_ERROR,
            message = message
        )
        is InvalidOtp,
        is UnknownServerError -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.UNKNOWN_ERROR,
            message = message
        )
    }
}

/**
 * Parses PostgREST SQLSTATE errors and GoTrue auth errors into deterministic domain types.
 */
object SupabasePostgrestErrorParser {

    private val PERMANENT_CONFLICT_SQLSTATES = setOf("40901", "40902", "40903")
    private val AUTH_CODES = setOf(
        "28000",
        "PGRST301",
        "PGRST302",
        "PGRST303",
        "invalid_grant",
        "refresh_token_not_found",
        "refresh_token_already_used",
        "session_not_found",
        "bad_jwt"
    )
    private val OTP_CODES = setOf(
        "otp_expired",
        "otp_disabled",
        "invalid_credentials",
        "token_expired"
    )
    private val VALIDATION_SQLSTATES = setOf("22023", "23514", "22P02", "23502")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(httpStatus: Int, rawBody: String): SupabaseClassifiedError {
        val parsed = runCatching {
            if (rawBody.isBlank()) null else json.decodeFromString<SupabaseErrorPayload>(rawBody)
        }.getOrNull()

        val code = parsed?.primaryCode()?.trim()
        val message = parsed?.primaryMessage()
            ?: rawBody.trim().take(200).ifEmpty { "HTTP $httpStatus" }
        val lowerCode = code?.lowercase().orEmpty()
        val lowerMessage = message.lowercase()

        if (code in PERMANENT_CONFLICT_SQLSTATES) {
            return SupabaseClassifiedError.PermanentConflict(
                httpStatus = httpStatus,
                sqlState = code!!,
                message = message
            )
        }

        if (code == "42501" && (
                lowerMessage.contains("merchant_not_active") ||
                    lowerMessage.contains("not active") ||
                    lowerMessage.contains("pending_deletion") ||
                    lowerMessage.contains("archived")
                )
        ) {
            return SupabaseClassifiedError.MerchantNotActive(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        if (lowerCode in OTP_CODES ||
            (httpStatus in 400..403 && (
                lowerMessage.contains("otp") ||
                    lowerMessage.contains("token has expired or is invalid") ||
                    lowerMessage.contains("invalid token")
                ))
        ) {
            return SupabaseClassifiedError.InvalidOtp(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        if (httpStatus == 401 || code in AUTH_CODES || lowerCode in AUTH_CODES) {
            return SupabaseClassifiedError.AuthenticationRequired(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        if (httpStatus == 403 || code == "42501") {
            return SupabaseClassifiedError.Forbidden(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        if (code in VALIDATION_SQLSTATES) {
            return SupabaseClassifiedError.ValidationError(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        if (httpStatus == 429) {
            return SupabaseClassifiedError.RateLimited(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        if (httpStatus == 408 || httpStatus >= 500) {
            return SupabaseClassifiedError.TransientServerError(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        return SupabaseClassifiedError.UnknownServerError(
            httpStatus = httpStatus,
            errorCode = code,
            message = message
        )
    }
}
