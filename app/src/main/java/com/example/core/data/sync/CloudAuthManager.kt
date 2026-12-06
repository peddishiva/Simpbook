package com.example.core.data.sync

import com.example.core.data.local.SimpbookDao
import com.example.core.data.local.SimpbookPullPersistenceDao
import com.example.core.data.local.SimpbookSyncPersistenceDao
import com.example.core.data.local.SyncMetadataEntity
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionReadResult
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionStore
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadata
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Room-backed persistence for singleton `sync_metadata` (`id = 1`).
 *
 * Enforces SQL-level write-once binding (`WHERE id = 1 AND linkedMerchantId IS NULL`)
 * so an already-linked local ledger can NEVER be silently re-bound to a different merchant.
 */
class RoomSyncMetadataStore(
    private val dao: SimpbookDao,
    private val syncPersistenceDao: SimpbookSyncPersistenceDao? = null,
    private val pullPersistenceDao: SimpbookPullPersistenceDao? = null
) : SyncMetadataStore {

    private suspend fun ensureRowExists() {
        dao.insertSyncMetadataIfAbsent(SyncMetadataEntity(id = SyncMetadataEntity.SINGLETON_ID))
    }

    override suspend fun getSyncMetadata(): SyncMetadata {
        ensureRowExists()
        return dao.getSyncMetadata()?.toDomain() ?: SyncMetadata()
    }

    override suspend fun bindFirstMerchant(
        merchantId: String,
        accountStatus: String,
        verifiedEpochMs: Long
    ) {
        val cleanMerchantId = merchantId.trim()
        require(cleanMerchantId.isNotEmpty()) { "merchantId cannot be blank." }
        ensureRowExists()
        val rowsUpdated = dao.bindFirstMerchantOnce(
            merchantId = cleanMerchantId,
            accountStatus = accountStatus,
            verifiedEpochMs = verifiedEpochMs
        )
        if (rowsUpdated == 0) {
            val current = dao.getSyncMetadata()
            val existingLinked = current?.linkedMerchantId
            if (existingLinked != null && existingLinked != cleanMerchantId) {
                throw CloudAuthException(
                    error = CloudAuthError.MerchantMismatch(
                        linkedMerchantId = existingLinked,
                        authenticatedMerchantId = cleanMerchantId
                    ),
                    message = "Local ledger is already linked to a different merchant account."
                )
            }
        }
    }

    override suspend fun updateVerifiedMerchantStatus(
        accountStatus: String,
        verifiedEpochMs: Long
    ) {
        ensureRowExists()
        dao.updateVerifiedMerchantStatus(
            accountStatus = accountStatus,
            verifiedEpochMs = verifiedEpochMs
        )
    }

    override suspend fun markSyncBlocked(reason: String?) {
        ensureRowExists()
        dao.updateSyncBlockedReason(reason)
    }

    override suspend fun recordLastPushEpochMs(pushEpochMs: Long) {
        ensureRowExists()
        syncPersistenceDao?.updateLastPushEpochMs(pushEpochMs)
    }

    override suspend fun recordLastPullSyncCursor(lastPullSyncSeq: Long, pullEpochMs: Long) {
        ensureRowExists()
        pullPersistenceDao?.updatePullSyncCursor(
            lastPullSyncSeq = lastPullSyncSeq,
            pullEpochMs = pullEpochMs
        )
    }
}

/**
 * Orchestrates Phase 3B-1 cloud authentication, merchant bootstrap verification,
 * merchant ownership protection, single-flight token refresh, and secure sign-out.
 *
 * Strict security guarantees:
 * 1. Authentication -> Merchant Bootstrap (`rpc_bootstrap_merchant`) -> Ownership Verification
 *    MUST complete before [MerchantOwnershipState.isSyncAllowed] becomes `true`.
 * 2. First-time local ledger linking NEVER happens automatically; it enters
 *    [MerchantOwnershipState.RequiresFirstBindConfirmation] and requires an explicit
 *    [confirmFirstTimeLedgerBinding] call with `userConfirmed = true`.
 * 3. If `sync_metadata.linkedMerchantId` differs from the authenticated merchant id,
 *    cloud sync is strictly blocked ([MerchantOwnershipState.MerchantMismatch]) and local
 *    Room ledger data is NEVER modified, deleted, or mixed.
 * 4. Concurrent token refreshes are serialized through a single-flight [Mutex] so only one
 *    refresh-token rotation request hits Supabase at a time.
 * 5. [signOut] clears the encrypted cloud session while keeping `linkedMerchantId` and all
 *    local offline ledger records intact.
 */
class CloudAuthManager(
    private val sessionStore: CloudSessionStore,
    private val authProvider: CloudAuthProvider,
    private val bootstrapProvider: MerchantBootstrapProvider,
    private val syncMetadataStore: SyncMetadataStore,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val refreshLeewayMs: Long = CloudAuthSession.DEFAULT_REFRESH_LEEWAY_MS
) {
    private val refreshMutex = Mutex()
    private val stateMutex = Mutex()
    @Volatile
    private var lastBootstrapShopName: String = DEFAULT_BOOTSTRAP_SHOP_NAME
    @Volatile
    private var lastBootstrapLanguage: String = DEFAULT_BOOTSTRAP_LANGUAGE

    private val _ownershipState = MutableStateFlow<MerchantOwnershipState>(
        MerchantOwnershipState.Unauthenticated
    )
    val ownershipState: StateFlow<MerchantOwnershipState> = _ownershipState.asStateFlow()

    /**
     * Restores an encrypted session from local storage on startup.
     * Always begins in [MerchantOwnershipState.AuthenticatedUnverified] until
     * [verifyAndEvaluateMerchantOwnership] confirms identity with Supabase.
     * Corrupted sessions fail closed and are cleared without touching Room ledger data.
     */
    suspend fun restoreSession(): CloudSessionReadResult = stateMutex.withLock {
        when (val read = sessionStore.readSession()) {
            is CloudSessionReadResult.Present -> {
                _ownershipState.value = MerchantOwnershipState.AuthenticatedUnverified(
                    userId = read.session.userId,
                    email = read.session.email
                )
                read
            }
            CloudSessionReadResult.Empty -> {
                _ownershipState.value = MerchantOwnershipState.Unauthenticated
                read
            }
            is CloudSessionReadResult.CorruptedCleared -> {
                _ownershipState.value = MerchantOwnershipState.Unauthenticated
                read
            }
        }
    }

    /**
     * Requests a Supabase Email OTP login code for [email].
     */
    suspend fun requestEmailOtp(email: String): Result<Unit> =
        authProvider.sendEmailOtp(email)

    /**
     * Verifies the Email OTP, encrypts and persists the session, and verifies merchant
     * ownership via `public.rpc_bootstrap_merchant`.
     *
     * Does NOT auto-bind a first-time local ledger; callers must present the returned
     * [MerchantOwnershipState.RequiresFirstBindConfirmation] to the user and invoke
     * [confirmFirstTimeLedgerBinding] with `userConfirmed = true`.
     */
    suspend fun verifyEmailOtpAndBootstrap(
        email: String,
        otpCode: String,
        shopName: String,
        preferredLanguage: String
    ): Result<MerchantOwnershipState> {
        val sessionResult = authProvider.verifyEmailOtp(email = email, otpCode = otpCode)
        val session = sessionResult.getOrElse { return Result.failure(it) }

        return try {
            sessionStore.saveSession(session)
            stateMutex.withLock {
                _ownershipState.value = MerchantOwnershipState.AuthenticatedUnverified(
                    userId = session.userId,
                    email = session.email
                )
            }
            verifyAndEvaluateMerchantOwnership(
                shopName = shopName,
                preferredLanguage = preferredLanguage
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Verifies the authenticated merchant via `public.rpc_bootstrap_merchant` and compares
     * the server-returned `merchant_id` against `sync_metadata.linkedMerchantId`.
     */
    suspend fun verifyAndEvaluateMerchantOwnership(
        shopName: String,
        preferredLanguage: String,
        forceTokenRefresh: Boolean = false
    ): Result<MerchantOwnershipState> {
        if (shopName.isNotBlank()) {
            lastBootstrapShopName = shopName.trim()
        }
        if (preferredLanguage.isNotBlank()) {
            lastBootstrapLanguage = preferredLanguage.trim()
        }
        val accessToken = getValidAccessToken(forceRefresh = forceTokenRefresh)
            .getOrElse { return Result.failure(it) }
        val session = when (val read = sessionStore.readSession()) {
            is CloudSessionReadResult.Present -> read.session
            CloudSessionReadResult.Empty -> {
                stateMutex.withLock { _ownershipState.value = MerchantOwnershipState.Unauthenticated }
                return Result.failure(
                    CloudAuthException(
                        error = CloudAuthError.SessionExpired,
                        message = "No active cloud session found."
                    )
                )
            }
            is CloudSessionReadResult.CorruptedCleared -> {
                stateMutex.withLock { _ownershipState.value = MerchantOwnershipState.Unauthenticated }
                return Result.failure(
                    CloudAuthException(
                        error = CloudAuthError.CorruptedSessionCleared,
                        message = read.reason
                    )
                )
            }
        }

        val profileResult = bootstrapProvider.bootstrapMerchant(
            accessToken = accessToken,
            shopName = shopName,
            preferredLanguage = preferredLanguage
        )
        val profile = profileResult.getOrElse { return Result.failure(it) }

        if (profile.merchantId != session.userId) {
            stateMutex.withLock {
                _ownershipState.value = MerchantOwnershipState.AuthenticatedUnverified(
                    userId = session.userId,
                    email = session.email
                )
            }
            return Result.failure(
                CloudAuthException(
                    error = CloudAuthError.BootstrapIdentityMismatch,
                    message = "Server merchant identity did not match authenticated session user."
                )
            )
        }

        val now = clockEpochMs()
        val metadata = syncMetadataStore.getSyncMetadata()
        val linkedMerchantId = metadata.linkedMerchantId

        val evaluatedState: MerchantOwnershipState = when {
            linkedMerchantId == null -> {
                if (profile.accountStatus != MerchantAccountStatus.ACTIVE) {
                    syncMetadataStore.markSyncBlocked("MERCHANT_${profile.accountStatus.name}")
                }
                MerchantOwnershipState.RequiresFirstBindConfirmation(
                    verifiedMerchant = profile,
                    email = session.email
                )
            }

            linkedMerchantId != profile.merchantId -> {
                // Strictly block sync without modifying, deleting, or mixing local Room records.
                syncMetadataStore.markSyncBlocked("MERCHANT_MISMATCH")
                MerchantOwnershipState.MerchantMismatch(
                    linkedMerchantId = linkedMerchantId,
                    authenticatedMerchantId = profile.merchantId,
                    email = session.email
                )
            }

            else -> {
                syncMetadataStore.updateVerifiedMerchantStatus(
                    accountStatus = profile.accountStatus.name,
                    verifiedEpochMs = now
                )
                if (profile.accountStatus != MerchantAccountStatus.ACTIVE) {
                    syncMetadataStore.markSyncBlocked("MERCHANT_${profile.accountStatus.name}")
                }
                MerchantOwnershipState.VerifiedMatch(
                    verifiedMerchant = profile,
                    email = session.email
                )
            }
        }

        stateMutex.withLock {
            _ownershipState.value = evaluatedState
        }
        return Result.success(evaluatedState)
    }

    /**
     * Re-verifies merchant ownership and server account status during push synchronization
     * (for example, when disambiguating SQLSTATE `28000` or handling `ACTIVE_MERCHANT_NOT_FOUND`).
     * Never silently re-binds a ledger or mutates local financial data.
     */
    suspend fun reverifyMerchantOwnershipForPush(
        forceTokenRefresh: Boolean = false
    ): Result<MerchantOwnershipState> {
        val current = _ownershipState.value
        val shopName = when (current) {
            is MerchantOwnershipState.VerifiedMatch -> current.verifiedMerchant.shopName
            is MerchantOwnershipState.RequiresFirstBindConfirmation -> current.verifiedMerchant.shopName
            else -> lastBootstrapShopName
        }.ifBlank { DEFAULT_BOOTSTRAP_SHOP_NAME }
        val preferredLanguage = when (current) {
            is MerchantOwnershipState.VerifiedMatch -> current.verifiedMerchant.preferredLanguage
            is MerchantOwnershipState.RequiresFirstBindConfirmation -> current.verifiedMerchant.preferredLanguage
            else -> lastBootstrapLanguage
        }.ifBlank { DEFAULT_BOOTSTRAP_LANGUAGE }

        return verifyAndEvaluateMerchantOwnership(
            shopName = shopName,
            preferredLanguage = preferredLanguage,
            forceTokenRefresh = forceTokenRefresh
        )
    }

    /**
     * Completes first-time local ledger binding ONLY when the user explicitly confirms
     * (`userConfirmed = true`) and the verified merchant account is [MerchantAccountStatus.ACTIVE].
     */
    suspend fun confirmFirstTimeLedgerBinding(
        userConfirmed: Boolean
    ): Result<MerchantOwnershipState> = stateMutex.withLock {
        if (!userConfirmed) {
            return@withLock Result.failure(
                CloudAuthException(
                    error = CloudAuthError.FirstBindConfirmationRequired,
                    message = "Explicit user confirmation is required before linking this ledger to a cloud merchant."
                )
            )
        }

        val current = _ownershipState.value
        if (current !is MerchantOwnershipState.RequiresFirstBindConfirmation) {
            return@withLock Result.failure(
                CloudAuthException(
                    error = CloudAuthError.FirstBindConfirmationRequired,
                    message = "No pending verified first-time merchant binding awaits confirmation."
                )
            )
        }

        val profile = current.verifiedMerchant
        if (profile.accountStatus != MerchantAccountStatus.ACTIVE) {
            syncMetadataStore.markSyncBlocked("MERCHANT_${profile.accountStatus.name}")
            return@withLock Result.failure(
                CloudAuthException(
                    error = CloudAuthError.MerchantNotActive(profile.accountStatus.name),
                    message = "Merchant account status '${profile.accountStatus.name}' is not ACTIVE."
                )
            )
        }

        // Re-verify persisted metadata before write-once binding to defend against races.
        val existingLinked = syncMetadataStore.getSyncMetadata().linkedMerchantId
        if (existingLinked != null && existingLinked != profile.merchantId) {
            syncMetadataStore.markSyncBlocked("MERCHANT_MISMATCH")
            val mismatch = MerchantOwnershipState.MerchantMismatch(
                linkedMerchantId = existingLinked,
                authenticatedMerchantId = profile.merchantId,
                email = current.email
            )
            _ownershipState.value = mismatch
            return@withLock Result.failure(
                CloudAuthException(
                    error = CloudAuthError.MerchantMismatch(
                        linkedMerchantId = existingLinked,
                        authenticatedMerchantId = profile.merchantId
                    ),
                    message = "Local ledger is already linked to a different merchant account."
                )
            )
        }

        try {
            syncMetadataStore.bindFirstMerchant(
                merchantId = profile.merchantId,
                accountStatus = profile.accountStatus.name,
                verifiedEpochMs = clockEpochMs()
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: CloudAuthException) {
            val mismatchError = e.error as? CloudAuthError.MerchantMismatch
            if (mismatchError != null) {
                syncMetadataStore.markSyncBlocked("MERCHANT_MISMATCH")
                _ownershipState.value = MerchantOwnershipState.MerchantMismatch(
                    linkedMerchantId = mismatchError.linkedMerchantId,
                    authenticatedMerchantId = mismatchError.authenticatedMerchantId,
                    email = current.email
                )
            }
            return@withLock Result.failure(e)
        }

        val matched = MerchantOwnershipState.VerifiedMatch(
            verifiedMerchant = profile,
            email = current.email
        )
        _ownershipState.value = matched
        Result.success(matched)
    }

    /**
     * Returns a fresh access token, serializing refresh-token rotation across concurrent callers
     * through [refreshMutex] (single-flight refresh).
     */
    suspend fun getValidAccessToken(forceRefresh: Boolean = false): Result<String> {
        return refreshMutex.withLock {
            val read = sessionStore.readSession()
            val session = when (read) {
                is CloudSessionReadResult.Present -> read.session
                CloudSessionReadResult.Empty -> {
                    stateMutex.withLock { _ownershipState.value = MerchantOwnershipState.Unauthenticated }
                    return@withLock Result.failure(
                        CloudAuthException(
                            error = CloudAuthError.SessionExpired,
                            message = "Not signed in to cloud sync."
                        )
                    )
                }
                is CloudSessionReadResult.CorruptedCleared -> {
                    stateMutex.withLock { _ownershipState.value = MerchantOwnershipState.Unauthenticated }
                    return@withLock Result.failure(
                        CloudAuthException(
                            error = CloudAuthError.CorruptedSessionCleared,
                            message = read.reason
                        )
                    )
                }
            }

            if (!forceRefresh && !session.isExpiredOrExpiringSoon(clockEpochMs(), refreshLeewayMs)) {
                return@withLock Result.success(session.accessToken)
            }

            val refreshResult = authProvider.refreshSession(session.refreshToken)
            refreshResult.fold(
                onSuccess = { rotated ->
                    sessionStore.saveSession(rotated)
                    Result.success(rotated.accessToken)
                },
                onFailure = { err ->
                    val authErr = (err as? CloudAuthException)?.error
                    if (authErr is CloudAuthError.SessionExpired || authErr is CloudAuthError.InvalidOtp) {
                        sessionStore.clearSession()
                        stateMutex.withLock {
                            _ownershipState.value = MerchantOwnershipState.Unauthenticated
                        }
                    }
                    Result.failure(err)
                }
            )
        }
    }

    /**
     * Signs out cleanly: attempts remote session revocation (best-effort), always wipes local
     * encrypted tokens, transitions to [MerchantOwnershipState.Unauthenticated], and preserves
     * `sync_metadata.linkedMerchantId` and all offline Room ledger records untouched.
     */
    suspend fun signOut(): Result<Unit> {
        val tokenToRevoke = (sessionStore.readSession() as? CloudSessionReadResult.Present)
            ?.session
            ?.accessToken
        // Always wipe local encrypted tokens and transition state FIRST (fail-closed)
        // so concurrent sync triggers cannot reuse the revoked session while remote logout runs.
        sessionStore.clearSession()
        stateMutex.withLock {
            _ownershipState.value = MerchantOwnershipState.Unauthenticated
        }
        if (!tokenToRevoke.isNullOrBlank()) {
            try {
                authProvider.signOut(tokenToRevoke)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // Best-effort remote revoke; local encrypted token wipe already completed.
            }
        }
        return Result.success(Unit)
    }

    companion object {
        private const val DEFAULT_BOOTSTRAP_SHOP_NAME = "My Kirana Store"
        private const val DEFAULT_BOOTSTRAP_LANGUAGE = "ENGLISH"
    }
}
