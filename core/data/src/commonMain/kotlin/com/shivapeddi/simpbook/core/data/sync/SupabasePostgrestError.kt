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
        override val message: String,
        val detail: String? = null
    ) : SupabaseClassifiedError {
        override val errorCode: String = sqlState
    }

    data class AuthenticationRequired(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    /**
     * SQLSTATE `28000` where the server message does not unambiguously identify either
     * an expired/missing JWT (`UNAUTHENTICATED`) or an inactive merchant (`ACTIVE_MERCHANT_NOT_FOUND`).
     * Callers MUST fail closed and re-verify merchant ownership before deciding next action.
     */
    data class AmbiguousAuthOrMerchant(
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

    /**
     * Authorization failure (HTTP 403 or non-merchant-status SQLSTATE 42501).
     * Never treated as an expired token and MUST NOT trigger blind token refresh.
     */
    data class Forbidden(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    /**
     * SQLSTATE `22023` specifically caused by `INVALID_TRANSACTION_DATE` (future device clock skew).
     * Retryable with backoff while preserving the immutable outbox payload.
     */
    data class ClockSkew(
        override val httpStatus: Int,
        override val errorCode: String?,
        override val message: String
    ) : SupabaseClassifiedError

    /**
     * SQLSTATE `P0002` (`ACCOUNT_NOT_FOUND` or `ORIGINAL_TRANSACTION_NOT_FOUND`).
     * Retryable when parent exists locally; permanent conflict only when parent is genuinely absent locally.
     */
    data class DependencyMissing(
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
        is AmbiguousAuthOrMerchant,
        is PermanentConflict,
        is Forbidden,
        is ClockSkew,
        is DependencyMissing,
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
            message = message,
            detail = detail
        )
        is AuthenticationRequired,
        is AmbiguousAuthOrMerchant -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
            message = message
        )
        is MerchantNotActive -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
            message = message
        )
        is Forbidden -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.AUTHORIZATION_FORBIDDEN,
            message = message
        )
        is ClockSkew -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.CLOCK_SKEW,
            message = message
        )
        is DependencyMissing -> RemoteSyncAckResult.RetryableFailure(
            reason = SyncFailureReason.DEPENDENCY_MISSING,
            message = message
        )
        is ValidationError -> RemoteSyncAckResult.PermanentConflict(
            errorCode = errorCode ?: "VALIDATION_ERROR",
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
    private val EXPLICIT_AUTH_CODES = setOf(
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
    private val TRANSIENT_PG_SQLSTATES = setOf("55P03", "40001", "40P01", "57014")

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(httpStatus: Int, rawBody: String): SupabaseClassifiedError {
        val parsed = runCatching {
            if (rawBody.isBlank()) null else json.decodeFromString<SupabaseErrorPayload>(rawBody)
        }.getOrNull()

        val code = parsed?.primaryCode()?.trim()
        val detail = parsed?.details?.trim()?.takeIf { it.isNotEmpty() }
        val message = parsed?.primaryMessage()
            ?: rawBody.trim().take(200).ifEmpty { "HTTP $httpStatus" }
        val lowerCode = code?.lowercase().orEmpty()
        val lowerMessage = message.lowercase()

        // 1. Permanent financial/idempotency conflicts (40901, 40902, 40903)
        if (code in PERMANENT_CONFLICT_SQLSTATES) {
            return SupabaseClassifiedError.PermanentConflict(
                httpStatus = httpStatus,
                sqlState = code!!,
                message = message,
                detail = detail
            )
        }

        // 2. Disambiguate SQLSTATE 28000 (UNAUTHENTICATED vs ACTIVE_MERCHANT_NOT_FOUND vs ambiguous)
        if (code == "28000") {
            if (lowerMessage.contains("active_merchant_not_found")) {
                return SupabaseClassifiedError.MerchantNotActive(
                    httpStatus = httpStatus,
                    errorCode = code,
                    message = message
                )
            }
            if (lowerMessage.contains("unauthenticated") ||
                lowerMessage.contains("jwt") ||
                lowerMessage.contains("expired") ||
                lowerMessage.contains("invalid token")
            ) {
                return SupabaseClassifiedError.AuthenticationRequired(
                    httpStatus = httpStatus,
                    errorCode = code,
                    message = message
                )
            }
            return SupabaseClassifiedError.AmbiguousAuthOrMerchant(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        // 3. Explicit non-active merchant via RLS / trigger (42501)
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

        // 4. OTP verification failures (GoTrue)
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

        // 5. Explicit authentication failures (HTTP 401 or explicit JWT/session error codes)
        if (httpStatus == 401 || code in EXPLICIT_AUTH_CODES || lowerCode in EXPLICIT_AUTH_CODES) {
            return SupabaseClassifiedError.AuthenticationRequired(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        // 6. Generic HTTP 403 / 42501 authorization failure (never treated as auth token expiry)
        if (httpStatus == 403 || code == "42501") {
            return SupabaseClassifiedError.Forbidden(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        // 7. Missing parent dependency (SQLSTATE P0002)
        if (code == "P0002") {
            return SupabaseClassifiedError.DependencyMissing(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        // 8. Transient PostgreSQL lock/serialization/deadlock/cancellation errors
        if (code in TRANSIENT_PG_SQLSTATES) {
            return SupabaseClassifiedError.TransientServerError(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        // 9. Future device clock skew (22023 INVALID_TRANSACTION_DATE) -> retryable
        if (code == "22023" && lowerMessage.contains("invalid_transaction_date")) {
            return SupabaseClassifiedError.ClockSkew(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        // 10. All other schema/business validation violations -> permanent conflict
        if (code in VALIDATION_SQLSTATES) {
            return SupabaseClassifiedError.ValidationError(
                httpStatus = httpStatus,
                errorCode = code,
                message = message
            )
        }

        // 11. Rate limiting and transient HTTP errors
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
