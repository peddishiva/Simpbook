package com.shivapeddi.simpbook.core.domain.sync

/**
 * Authenticated cloud session tokens returned by Supabase GoTrue Email OTP verification
 * or refresh-token rotation.
 *
 * Security rule: [toString] redacts [accessToken] and [refreshToken] so sensitive bearer
 * credentials can never accidentally leak into logs, crash reports, or test output.
 */
data class CloudAuthSession(
    val accessToken: String,
    val refreshToken: String,
    val userId: String,
    val email: String,
    val expiresAtEpochMs: Long,
    val tokenType: String = "bearer"
) {
    fun isExpiredOrExpiringSoon(
        nowEpochMs: Long,
        leewayMs: Long = DEFAULT_REFRESH_LEEWAY_MS
    ): Boolean {
        return expiresAtEpochMs <= nowEpochMs + leewayMs.coerceAtLeast(0L)
    }

    override fun toString(): String =
        "CloudAuthSession(userId='$userId', email='$email', expiresAtEpochMs=$expiresAtEpochMs, tokenType='$tokenType', accessToken='[REDACTED]', refreshToken='[REDACTED]')"

    companion object {
        const val DEFAULT_REFRESH_LEEWAY_MS = 60_000L
    }
}

/**
 * Lifecycle status of a merchant record in Supabase `ledger.merchants`.
 * Only [ACTIVE] merchants may synchronize ledger mutations.
 */
enum class MerchantAccountStatus {
    ACTIVE,
    PENDING_DELETION,
    ARCHIVED;

    companion object {
        fun fromWireValue(raw: String): MerchantAccountStatus? =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
    }
}

/**
 * Server-verified merchant profile returned by `public.rpc_bootstrap_merchant`.
 */
data class VerifiedMerchantProfile(
    val merchantId: String,
    val shopName: String,
    val preferredLanguage: String,
    val accountStatus: MerchantAccountStatus,
    val lastSyncSeq: Long
)

/**
 * Persistent local synchronization metadata stored in Room `sync_metadata` (singleton row id = 1).
 * Tracks the bound cloud merchant identity and future pull cursor state without mutating
 * any financial ledger records.
 */
data class SyncMetadata(
    val linkedMerchantId: String? = null,
    val lastPullSyncSeq: Long = 0L,
    val lastPushEpochMs: Long? = null,
    val lastPullEpochMs: Long? = null,
    val lastVerifiedEpochMs: Long? = null,
    val merchantAccountStatus: String? = null,
    val syncBlockedReason: String? = null
)

/**
 * Ownership and authentication state governing whether cloud synchronization is permitted.
 *
 * Security invariants:
 * - [isSyncAllowed] is `true` ONLY in [VerifiedMatch] when the verified merchant is [MerchantAccountStatus.ACTIVE].
 * - First-time binding ALWAYS passes through [RequiresFirstBindConfirmation] and requires explicit
 *   user confirmation before persisting `linkedMerchantId`.
 * - [MerchantMismatch] strictly blocks cloud sync and NEVER modifies, deletes, or mixes local ledger data.
 */
sealed interface MerchantOwnershipState {
    val isSyncAllowed: Boolean

    data object Unauthenticated : MerchantOwnershipState {
        override val isSyncAllowed: Boolean = false
    }

    data class AuthenticatedUnverified(
        val userId: String,
        val email: String
    ) : MerchantOwnershipState {
        override val isSyncAllowed: Boolean = false
    }

    data class RequiresFirstBindConfirmation(
        val verifiedMerchant: VerifiedMerchantProfile,
        val email: String
    ) : MerchantOwnershipState {
        override val isSyncAllowed: Boolean = false
    }

    data class VerifiedMatch(
        val verifiedMerchant: VerifiedMerchantProfile,
        val email: String
    ) : MerchantOwnershipState {
        override val isSyncAllowed: Boolean
            get() = verifiedMerchant.accountStatus == MerchantAccountStatus.ACTIVE
    }

    data class MerchantMismatch(
        val linkedMerchantId: String,
        val authenticatedMerchantId: String,
        val email: String
    ) : MerchantOwnershipState {
        override val isSyncAllowed: Boolean = false
    }
}

/**
 * Typed domain errors for cloud authentication, merchant bootstrap, and ownership verification.
 */
sealed class CloudAuthError {
    data object NotConfigured : CloudAuthError()
    data object InvalidEmail : CloudAuthError()
    data object InvalidOtp : CloudAuthError()
    data object NetworkFailure : CloudAuthError()
    data object SessionExpired : CloudAuthError()
    data object CorruptedSessionCleared : CloudAuthError()
    data object FirstBindConfirmationRequired : CloudAuthError()
    data object BootstrapIdentityMismatch : CloudAuthError()
    data class MerchantNotActive(val status: String) : CloudAuthError()
    data class MerchantMismatch(
        val linkedMerchantId: String,
        val authenticatedMerchantId: String
    ) : CloudAuthError()
    data class ServerError(
        val httpStatus: Int,
        val errorCode: String? = null
    ) : CloudAuthError()
}

class CloudAuthException(
    val error: CloudAuthError,
    override val message: String,
    cause: Throwable? = null
) : Exception(message, cause)

/**
 * Result of reading an encrypted cloud session from local secure storage.
 * Decryption or format failures MUST fail closed and return [CorruptedCleared].
 */
sealed interface CloudSessionReadResult {
    data class Present(val session: CloudAuthSession) : CloudSessionReadResult
    data object Empty : CloudSessionReadResult
    data class CorruptedCleared(val reason: String) : CloudSessionReadResult
}

/**
 * Encrypted at-rest session persistence contract.
 */
interface CloudSessionStore {
    suspend fun readSession(): CloudSessionReadResult
    suspend fun saveSession(session: CloudAuthSession)
    suspend fun clearSession()
}

/**
 * Cloud Email OTP authentication & refresh contract.
 */
interface CloudAuthProvider {
    suspend fun sendEmailOtp(email: String): Result<Unit>
    suspend fun verifyEmailOtp(email: String, otpCode: String): Result<CloudAuthSession>
    suspend fun refreshSession(refreshToken: String): Result<CloudAuthSession>
    suspend fun signOut(accessToken: String): Result<Unit>
}

/**
 * Verified merchant profile bootstrap contract (`public.rpc_bootstrap_merchant`).
 */
interface MerchantBootstrapProvider {
    suspend fun bootstrapMerchant(
        accessToken: String,
        shopName: String,
        preferredLanguage: String
    ): Result<VerifiedMerchantProfile>
}

/**
 * Persistent local store for merchant ownership binding and sync cursor metadata.
 */
interface SyncMetadataStore {
    suspend fun getSyncMetadata(): SyncMetadata
    suspend fun bindFirstMerchant(
        merchantId: String,
        accountStatus: String,
        verifiedEpochMs: Long
    )
    suspend fun updateVerifiedMerchantStatus(
        accountStatus: String,
        verifiedEpochMs: Long
    )
    suspend fun markSyncBlocked(reason: String?)
    suspend fun recordLastPushEpochMs(pushEpochMs: Long) {}
    suspend fun recordLastPullSyncCursor(lastPullSyncSeq: Long, pullEpochMs: Long) {}
}
