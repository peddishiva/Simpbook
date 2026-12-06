package com.example.core.data.sync

import com.shivapeddi.simpbook.core.data.sync.SupabaseClassifiedError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.RemotePullResult
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadataStore

/**
 * Shared Phase 3B fail-closed preflight and single-flight auth recovery helper used by both
 * [AuthenticatedSupabasePushGateway] and [AuthenticatedSupabasePullGateway].
 */
internal object CloudSyncAuthPreflight {

    sealed interface OwnershipCheckResult {
        data class Allowed(val matched: MerchantOwnershipState.VerifiedMatch) : OwnershipCheckResult
        data class Blocked(val reason: String) : OwnershipCheckResult
    }

    sealed interface AuthFailureOutcome {
        data class OwnershipBlocked(val reason: String) : AuthFailureOutcome
        data class RetryableFailure(val reason: SyncFailureReason, val message: String) : AuthFailureOutcome

        fun toPushAckResult(): RemoteSyncAckResult = when (this) {
            is OwnershipBlocked -> RemoteSyncAckResult.OwnershipBlocked(reason)
            is RetryableFailure -> RemoteSyncAckResult.RetryableFailure(reason, message)
        }

        fun toPullResult(): RemotePullResult = when (this) {
            is OwnershipBlocked -> RemotePullResult.OwnershipBlocked(reason)
            is RetryableFailure -> RemotePullResult.RetryableFailure(reason, message)
        }
    }

    suspend fun verifyOwnershipPreflight(
        cloudAuthManager: CloudAuthManager,
        syncMetadataStore: SyncMetadataStore,
        actionLabel: String = "cloud sync"
    ): OwnershipCheckResult {
        val state = cloudAuthManager.ownershipState.value
        val matched = state as? MerchantOwnershipState.VerifiedMatch
        if (matched == null) {
            val reason = when (state) {
                MerchantOwnershipState.Unauthenticated ->
                    "Cloud sync requires signing in with an authenticated merchant account."
                is MerchantOwnershipState.AuthenticatedUnverified ->
                    "Merchant ownership must be verified before $actionLabel."
                is MerchantOwnershipState.RequiresFirstBindConfirmation ->
                    "First-time ledger linking requires explicit user confirmation before $actionLabel."
                is MerchantOwnershipState.MerchantMismatch ->
                    "Merchant identity mismatch detected. Cloud sync is blocked to protect local ledger data."
                is MerchantOwnershipState.VerifiedMatch -> ""
            }
            return OwnershipCheckResult.Blocked(reason)
        }

        if (!matched.isSyncAllowed) {
            return OwnershipCheckResult.Blocked(
                "Merchant account status '${matched.verifiedMerchant.accountStatus.name}' does not allow cloud sync."
            )
        }

        val metadata = syncMetadataStore.getSyncMetadata()
        if (metadata.linkedMerchantId == null) {
            return OwnershipCheckResult.Blocked(
                "Local ledger has not completed confirmed first-time merchant linking."
            )
        }
        if (metadata.linkedMerchantId != matched.verifiedMerchant.merchantId) {
            syncMetadataStore.markSyncBlocked("MERCHANT_MISMATCH")
            return OwnershipCheckResult.Blocked(
                "Local ledger is linked to a different merchant account."
            )
        }
        if (!metadata.syncBlockedReason.isNullOrBlank()) {
            return OwnershipCheckResult.Blocked(
                "Cloud sync is currently blocked (${metadata.syncBlockedReason})."
            )
        }

        return OwnershipCheckResult.Allowed(matched)
    }

    fun mapAuthFailure(err: Throwable): AuthFailureOutcome {
        val authEx = err as? CloudAuthException
        return when (authEx?.error) {
            is CloudAuthError.NetworkFailure -> AuthFailureOutcome.RetryableFailure(
                reason = SyncFailureReason.OFFLINE_OR_NETWORK,
                message = authEx.message
            )
            is CloudAuthError.MerchantNotActive -> AuthFailureOutcome.RetryableFailure(
                reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                message = authEx.message
            )
            is CloudAuthError.MerchantMismatch -> AuthFailureOutcome.OwnershipBlocked(
                reason = authEx.message
            )
            else -> AuthFailureOutcome.RetryableFailure(
                reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                message = err.message ?: "Cloud authentication session expired. Please sign in again."
            )
        }
    }

    /**
     * Handles HTTP 401 / explicit `28000 UNAUTHENTICATED`: performs at most ONE single-flight
     * refresh + ownership re-check before calling [onReadyToReplay].
     */
    suspend fun <T> recoverFromAuthenticationRequired(
        error: SupabaseClassifiedError.AuthenticationRequired,
        cloudAuthManager: CloudAuthManager,
        syncMetadataStore: SyncMetadataStore,
        allowRecoveryRetry: Boolean,
        onFailure: (AuthFailureOutcome) -> T,
        onReadyToReplay: suspend (freshAccessToken: String) -> T
    ): T {
        if (!allowRecoveryRetry) {
            return onFailure(
                AuthFailureOutcome.RetryableFailure(
                    reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                    message = error.message
                )
            )
        }
        val refreshedToken = cloudAuthManager.getValidAccessToken(forceRefresh = true).getOrElse { err ->
            return onFailure(mapAuthFailure(err))
        }
        when (val ownership = verifyOwnershipPreflight(cloudAuthManager, syncMetadataStore)) {
            is OwnershipCheckResult.Blocked -> return onFailure(AuthFailureOutcome.OwnershipBlocked(ownership.reason))
            is OwnershipCheckResult.Allowed -> return onReadyToReplay(refreshedToken)
        }
    }

    /**
     * Handles explicit `MerchantNotActive` (`ACTIVE_MERCHANT_NOT_FOUND`): re-verifies status
     * without clearing tokens, marks metadata blocked, and never retries blindly.
     */
    suspend fun handleMerchantNotActive(
        error: SupabaseClassifiedError.MerchantNotActive,
        cloudAuthManager: CloudAuthManager,
        syncMetadataStore: SyncMetadataStore,
        allowRecoveryRetry: Boolean
    ): AuthFailureOutcome {
        if (allowRecoveryRetry) {
            val reverify = cloudAuthManager.reverifyMerchantOwnershipForPush(forceTokenRefresh = false)
            val state = reverify.getOrNull()
            if (state is MerchantOwnershipState.MerchantMismatch) {
                return AuthFailureOutcome.OwnershipBlocked(
                    "Merchant identity mismatch detected during status re-verification."
                )
            }
        }
        val currentMeta = syncMetadataStore.getSyncMetadata()
        if (currentMeta.syncBlockedReason.isNullOrBlank()) {
            syncMetadataStore.markSyncBlocked("MERCHANT_NOT_ACTIVE")
        }
        return AuthFailureOutcome.RetryableFailure(
            reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
            message = error.message
        )
    }

    /**
     * Fail-closed SQLSTATE `28000` disambiguation: re-verifies merchant ownership BEFORE deciding
     * whether to refresh an expired token or block sync.
     */
    suspend fun <T> resolveAmbiguous28000(
        error: SupabaseClassifiedError.AmbiguousAuthOrMerchant,
        cloudAuthManager: CloudAuthManager,
        syncMetadataStore: SyncMetadataStore,
        allowRecoveryRetry: Boolean,
        onFailure: (AuthFailureOutcome) -> T,
        onReadyToReplay: suspend (freshAccessToken: String) -> T
    ): T {
        if (!allowRecoveryRetry) {
            return onFailure(
                AuthFailureOutcome.RetryableFailure(
                    reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                    message = error.message
                )
            )
        }

        val firstReverify = cloudAuthManager.reverifyMerchantOwnershipForPush(forceTokenRefresh = false)
        return firstReverify.fold(
            onSuccess = { state ->
                when {
                    state is MerchantOwnershipState.MerchantMismatch -> onFailure(
                        AuthFailureOutcome.OwnershipBlocked(
                            "Merchant identity mismatch detected during SQLSTATE 28000 disambiguation."
                        )
                    )
                    state !is MerchantOwnershipState.VerifiedMatch -> onFailure(
                        AuthFailureOutcome.OwnershipBlocked(
                            "Merchant ownership could not be confirmed during SQLSTATE 28000 disambiguation."
                        )
                    )
                    !state.isSyncAllowed -> onFailure(
                        AuthFailureOutcome.RetryableFailure(
                            reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                            message = "Merchant account status '${state.verifiedMerchant.accountStatus.name}' is not ACTIVE."
                        )
                    )
                    else -> onFailure(
                        AuthFailureOutcome.RetryableFailure(
                            reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                            message = error.message
                        )
                    )
                }
            },
            onFailure = { err ->
                val authErr = (err as? CloudAuthException)?.error
                when (authErr) {
                    is CloudAuthError.SessionExpired -> {
                        val refreshedReverify = cloudAuthManager.reverifyMerchantOwnershipForPush(
                            forceTokenRefresh = true
                        )
                        refreshedReverify.fold(
                            onSuccess = { refreshedState ->
                                when {
                                    refreshedState is MerchantOwnershipState.MerchantMismatch -> onFailure(
                                        AuthFailureOutcome.OwnershipBlocked(
                                            "Merchant identity mismatch detected after token refresh."
                                        )
                                    )
                                    refreshedState !is MerchantOwnershipState.VerifiedMatch -> onFailure(
                                        AuthFailureOutcome.OwnershipBlocked(
                                            "Merchant ownership could not be confirmed after token refresh."
                                        )
                                    )
                                    !refreshedState.isSyncAllowed -> onFailure(
                                        AuthFailureOutcome.RetryableFailure(
                                            reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                                            message = "Merchant account status '${refreshedState.verifiedMerchant.accountStatus.name}' is not ACTIVE."
                                        )
                                    )
                                    else -> {
                                        when (val ownership = verifyOwnershipPreflight(cloudAuthManager, syncMetadataStore)) {
                                            is OwnershipCheckResult.Blocked -> onFailure(
                                                AuthFailureOutcome.OwnershipBlocked(ownership.reason)
                                            )
                                            is OwnershipCheckResult.Allowed -> {
                                                val freshToken = cloudAuthManager.getValidAccessToken(forceRefresh = false)
                                                    .getOrElse { tokenErr -> return@fold onFailure(mapAuthFailure(tokenErr)) }
                                                onReadyToReplay(freshToken)
                                            }
                                        }
                                    }
                                }
                            },
                            onFailure = { refreshErr -> onFailure(mapAuthFailure(refreshErr)) }
                        )
                    }
                    is CloudAuthError.MerchantNotActive -> {
                        syncMetadataStore.markSyncBlocked("MERCHANT_${authErr.status}")
                        onFailure(
                            AuthFailureOutcome.RetryableFailure(
                                reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                                message = err.message
                            )
                        )
                    }
                    is CloudAuthError.NetworkFailure -> onFailure(
                        AuthFailureOutcome.RetryableFailure(
                            reason = SyncFailureReason.OFFLINE_OR_NETWORK,
                            message = err.message
                        )
                    )
                    else -> onFailure(
                        AuthFailureOutcome.RetryableFailure(
                            reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                            message = err.message ?: error.message
                        )
                    )
                }
            }
        )
    }
}
