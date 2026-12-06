package com.example.core.data.sync

import com.shivapeddi.simpbook.core.data.sync.AccountOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.CorrectionOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.OutboxPayloadCodec
import com.shivapeddi.simpbook.core.data.sync.SupabaseClassifiedError
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcExecutor
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcOutcome
import com.shivapeddi.simpbook.core.data.sync.TransactionOutboxPayloadV2
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncGateway
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncUploadRequest
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadataStore

/**
 * Production Phase 3B-2 [RemoteSyncGateway] connecting local Room outbox items to Phase 3A
 * authenticated Supabase push RPCs.
 *
 * Security & correctness guarantees:
 * 1. **Ownership Pre-Flight:** Requires [MerchantOwnershipState.VerifiedMatch] with `ACTIVE`
 *    status AND matching persisted `sync_metadata.linkedMerchantId` with `syncBlockedReason == null`.
 *    Otherwise returns [RemoteSyncAckResult.OwnershipBlocked] with zero network RPCs.
 * 2. **HTTP 403 / Generic 42501 Authorization Failure:** Classified as
 *    [SyncFailureReason.AUTHORIZATION_FORBIDDEN]. Never triggers a blind token refresh.
 * 3. **Explicit Auth Failure (HTTP 401 / `PGRST301..303` / `28000 UNAUTHENTICATED`):**
 *    Performs at most ONE single-flight refresh via [CloudAuthManager.getValidAccessToken]
 *    and replays the exact same immutable payload once.
 * 4. **SQLSTATE `28000` Disambiguation:**
 *    - `ACTIVE_MERCHANT_NOT_FOUND` -> re-verifies merchant status without clearing tokens and halts.
 *    - Ambiguous `28000` -> fails closed by re-verifying merchant ownership via
 *      `rpc_bootstrap_merchant` BEFORE deciding whether to refresh auth or block sync.
 */
class AuthenticatedSupabasePushGateway(
    private val cloudAuthManager: CloudAuthManager,
    private val syncMetadataStore: SyncMetadataStore,
    private val pushRpcExecutor: SupabasePushRpcExecutor,
    private val connectivityChecker: () -> Boolean = { true }
) : RemoteSyncGateway {

    override val isConfigured: Boolean = true

    override suspend fun upload(request: RemoteSyncUploadRequest): RemoteSyncAckResult {
        // 1. Strict merchant ownership & ACTIVE status pre-flight gate (0 RPCs if blocked)
        val ownershipFailure = verifyOwnershipPreflight()
        if (ownershipFailure != null) {
            return ownershipFailure
        }

        // 2. Connectivity pre-flight gate (0 RPCs if offline)
        if (!connectivityChecker()) {
            return RemoteSyncAckResult.Offline(
                reason = "Device is offline. Local ledger entries remain safely queued."
            )
        }

        // 3. Decode & verify immutable v2 outbox payload integrity before network I/O
        val decodedPayload = decodeAndValidatePayload(request)
            ?: return RemoteSyncAckResult.PermanentConflict(
                errorCode = "LOCAL_PAYLOAD_INTEGRITY_ERROR",
                message = "Outbox payload could not be decoded or did not match queued entity identity."
            )

        // 4. Acquire valid Supabase JWT via single-flight auth manager
        val initialToken = cloudAuthManager.getValidAccessToken(forceRefresh = false).getOrElse { err ->
            return mapAuthFailureToAckResult(err)
        }

        // 5. Execute authenticated push RPC
        val firstOutcome = executeDecodedPush(accessToken = initialToken, payload = decodedPayload)
        return handlePushOutcome(
            outcome = firstOutcome,
            payload = decodedPayload,
            allowRecoveryRetry = true
        )
    }

    private suspend fun verifyOwnershipPreflight(): RemoteSyncAckResult? {
        val state = cloudAuthManager.ownershipState.value
        val matched = state as? MerchantOwnershipState.VerifiedMatch
        if (matched == null) {
            val reason = when (state) {
                MerchantOwnershipState.Unauthenticated ->
                    "Cloud sync requires signing in with an authenticated merchant account."
                is MerchantOwnershipState.AuthenticatedUnverified ->
                    "Merchant ownership must be verified before cloud push synchronization."
                is MerchantOwnershipState.RequiresFirstBindConfirmation ->
                    "First-time ledger linking requires explicit user confirmation before cloud sync."
                is MerchantOwnershipState.MerchantMismatch ->
                    "Merchant identity mismatch detected. Cloud sync is blocked to protect local ledger data."
                is MerchantOwnershipState.VerifiedMatch -> ""
            }
            return RemoteSyncAckResult.OwnershipBlocked(reason)
        }

        if (!matched.isSyncAllowed) {
            return RemoteSyncAckResult.OwnershipBlocked(
                "Merchant account status '${matched.verifiedMerchant.accountStatus.name}' does not allow cloud sync."
            )
        }

        val metadata = syncMetadataStore.getSyncMetadata()
        if (metadata.linkedMerchantId == null) {
            return RemoteSyncAckResult.OwnershipBlocked(
                "Local ledger has not completed confirmed first-time merchant linking."
            )
        }
        if (metadata.linkedMerchantId != matched.verifiedMerchant.merchantId) {
            syncMetadataStore.markSyncBlocked("MERCHANT_MISMATCH")
            return RemoteSyncAckResult.OwnershipBlocked(
                "Local ledger is linked to a different merchant account."
            )
        }
        if (!metadata.syncBlockedReason.isNullOrBlank()) {
            return RemoteSyncAckResult.OwnershipBlocked(
                "Cloud sync is currently blocked (${metadata.syncBlockedReason})."
            )
        }

        return null
    }

    private suspend fun handlePushOutcome(
        outcome: SupabasePushRpcOutcome,
        payload: DecodedPushPayload,
        allowRecoveryRetry: Boolean
    ): RemoteSyncAckResult {
        return when (outcome) {
            is SupabasePushRpcOutcome.Acknowledged -> outcome.ack

            is SupabasePushRpcOutcome.InvalidAcknowledgement -> RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.INVALID_ACKNOWLEDGEMENT,
                message = outcome.message
            )

            is SupabasePushRpcOutcome.TransportFailure -> when {
                outcome.isTimeout -> RemoteSyncAckResult.RetryableFailure(
                    reason = SyncFailureReason.TIMEOUT,
                    message = outcome.message
                )
                outcome.isOffline -> RemoteSyncAckResult.Offline(outcome.message)
                else -> RemoteSyncAckResult.RetryableFailure(
                    reason = SyncFailureReason.OFFLINE_OR_NETWORK,
                    message = outcome.message
                )
            }

            is SupabasePushRpcOutcome.HttpError -> handleHttpError(
                error = outcome.error,
                payload = payload,
                allowRecoveryRetry = allowRecoveryRetry
            )
        }
    }

    private suspend fun handleHttpError(
        error: SupabaseClassifiedError,
        payload: DecodedPushPayload,
        allowRecoveryRetry: Boolean
    ): RemoteSyncAckResult {
        return when (error) {
            // Final Correction #3: Never blindly refresh JWT on HTTP 403 or generic 42501.
            is SupabaseClassifiedError.Forbidden -> RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.AUTHORIZATION_FORBIDDEN,
                message = error.message
            )

            // Explicit authentication failure -> max 1 single-flight refresh + immutable replay.
            is SupabaseClassifiedError.AuthenticationRequired -> {
                if (!allowRecoveryRetry) {
                    return RemoteSyncAckResult.RetryableFailure(
                        reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                        message = error.message
                    )
                }
                val refreshedToken = cloudAuthManager.getValidAccessToken(forceRefresh = true).getOrElse { err ->
                    return mapAuthFailureToAckResult(err)
                }
                val ownershipCheck = verifyOwnershipPreflight()
                if (ownershipCheck != null) {
                    return ownershipCheck
                }
                val replayOutcome = executeDecodedPush(accessToken = refreshedToken, payload = payload)
                handlePushOutcome(
                    outcome = replayOutcome,
                    payload = payload,
                    allowRecoveryRetry = false
                )
            }

            // Explicit inactive merchant -> re-verify merchant status without clearing tokens and halt.
            is SupabaseClassifiedError.MerchantNotActive -> {
                if (allowRecoveryRetry) {
                    val reverify = cloudAuthManager.reverifyMerchantOwnershipForPush(forceTokenRefresh = false)
                    val state = reverify.getOrNull()
                    if (state is MerchantOwnershipState.MerchantMismatch) {
                        return RemoteSyncAckResult.OwnershipBlocked(
                            "Merchant identity mismatch detected during status re-verification."
                        )
                    }
                }
                val currentMeta = syncMetadataStore.getSyncMetadata()
                if (currentMeta.syncBlockedReason.isNullOrBlank()) {
                    syncMetadataStore.markSyncBlocked("MERCHANT_NOT_ACTIVE")
                }
                RemoteSyncAckResult.RetryableFailure(
                    reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                    message = error.message
                )
            }

            // Ambiguous SQLSTATE 28000 -> fail closed by re-verifying merchant ownership first.
            is SupabaseClassifiedError.AmbiguousAuthOrMerchant -> {
                if (!allowRecoveryRetry) {
                    return RemoteSyncAckResult.RetryableFailure(
                        reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                        message = error.message
                    )
                }
                resolveAmbiguous28000(error = error, payload = payload)
            }

            else -> error.toSyncAckResult()
        }
    }

    /**
     * Fail-closed disambiguation for SQLSTATE `28000` when the server message does not clearly
     * distinguish expired authentication from inactive/mismatched merchant state:
     * 1. Re-verify merchant ownership using the existing token (`forceTokenRefresh = false`).
     * 2. If re-verification reveals mismatch or non-ACTIVE merchant -> block sync, no refresh.
     * 3. If re-verification explicitly fails with `SessionExpired` -> perform at most ONE
     *    single-flight refresh + re-verification; ONLY if `VerifiedMatch + ACTIVE`, replay push once.
     * 4. If re-verification says `VerifiedMatch + ACTIVE` yet push returned ambiguous `28000` ->
     *    fail closed without looping.
     */
    private suspend fun resolveAmbiguous28000(
        error: SupabaseClassifiedError.AmbiguousAuthOrMerchant,
        payload: DecodedPushPayload
    ): RemoteSyncAckResult {
        val firstReverify = cloudAuthManager.reverifyMerchantOwnershipForPush(forceTokenRefresh = false)
        return firstReverify.fold(
            onSuccess = { state ->
                when {
                    state is MerchantOwnershipState.MerchantMismatch -> RemoteSyncAckResult.OwnershipBlocked(
                        "Merchant identity mismatch detected during SQLSTATE 28000 disambiguation."
                    )
                    state !is MerchantOwnershipState.VerifiedMatch -> RemoteSyncAckResult.OwnershipBlocked(
                        "Merchant ownership could not be confirmed during SQLSTATE 28000 disambiguation."
                    )
                    !state.isSyncAllowed -> RemoteSyncAckResult.RetryableFailure(
                        reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                        message = "Merchant account status '${state.verifiedMerchant.accountStatus.name}' is not ACTIVE."
                    )
                    else -> {
                        // Bootstrap succeeded with current JWT + ACTIVE merchant, yet push failed with
                        // ambiguous 28000 -> fail closed safely without blind refresh loops.
                        RemoteSyncAckResult.RetryableFailure(
                            reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                            message = error.message
                        )
                    }
                }
            },
            onFailure = { err ->
                val authErr = (err as? CloudAuthException)?.error
                when (authErr) {
                    is CloudAuthError.SessionExpired -> {
                        // Confirmed expired auth -> allow 1 single-flight refresh + ownership re-verify.
                        val refreshedReverify = cloudAuthManager.reverifyMerchantOwnershipForPush(
                            forceTokenRefresh = true
                        )
                        refreshedReverify.fold(
                            onSuccess = { refreshedState ->
                                when {
                                    refreshedState is MerchantOwnershipState.MerchantMismatch ->
                                        RemoteSyncAckResult.OwnershipBlocked(
                                            "Merchant identity mismatch detected after token refresh."
                                        )
                                    refreshedState !is MerchantOwnershipState.VerifiedMatch ->
                                        RemoteSyncAckResult.OwnershipBlocked(
                                            "Merchant ownership could not be confirmed after token refresh."
                                        )
                                    !refreshedState.isSyncAllowed ->
                                        RemoteSyncAckResult.RetryableFailure(
                                            reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                                            message = "Merchant account status '${refreshedState.verifiedMerchant.accountStatus.name}' is not ACTIVE."
                                        )
                                    else -> {
                                        val ownershipCheck = verifyOwnershipPreflight()
                                        if (ownershipCheck != null) {
                                            return@fold ownershipCheck
                                        }
                                        val freshToken = cloudAuthManager.getValidAccessToken(forceRefresh = false)
                                            .getOrElse { tokenErr -> return@fold mapAuthFailureToAckResult(tokenErr) }
                                        val replayOutcome = executeDecodedPush(
                                            accessToken = freshToken,
                                            payload = payload
                                        )
                                        handlePushOutcome(
                                            outcome = replayOutcome,
                                            payload = payload,
                                            allowRecoveryRetry = false
                                        )
                                    }
                                }
                            },
                            onFailure = { refreshErr -> mapAuthFailureToAckResult(refreshErr) }
                        )
                    }
                    is CloudAuthError.MerchantNotActive -> {
                        syncMetadataStore.markSyncBlocked("MERCHANT_${authErr.status}")
                        RemoteSyncAckResult.RetryableFailure(
                            reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                            message = err.message ?: error.message
                        )
                    }
                    is CloudAuthError.NetworkFailure -> RemoteSyncAckResult.RetryableFailure(
                        reason = SyncFailureReason.OFFLINE_OR_NETWORK,
                        message = err.message ?: "Network failure while verifying merchant ownership."
                    )
                    else -> RemoteSyncAckResult.RetryableFailure(
                        reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                        message = err.message ?: error.message
                    )
                }
            }
        )
    }

    private fun mapAuthFailureToAckResult(err: Throwable): RemoteSyncAckResult {
        val authErr = (err as? CloudAuthException)?.error
        return when (authErr) {
            is CloudAuthError.NetworkFailure -> RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.OFFLINE_OR_NETWORK,
                message = err.message ?: "Network failure during token refresh."
            )
            is CloudAuthError.MerchantNotActive -> RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                message = err.message ?: "Merchant account is not active."
            )
            is CloudAuthError.MerchantMismatch -> RemoteSyncAckResult.OwnershipBlocked(
                reason = err.message ?: "Merchant identity mismatch."
            )
            else -> RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                message = err.message ?: "Cloud authentication session expired. Please sign in again."
            )
        }
    }

    private suspend fun executeDecodedPush(
        accessToken: String,
        payload: DecodedPushPayload
    ): SupabasePushRpcOutcome = when (payload) {
        is DecodedPushPayload.Account -> pushRpcExecutor.pushAccount(accessToken, payload.value)
        is DecodedPushPayload.Transaction -> pushRpcExecutor.pushTransaction(accessToken, payload.value)
        is DecodedPushPayload.Correction -> pushRpcExecutor.pushCorrection(accessToken, payload.value)
    }

    private fun decodeAndValidatePayload(request: RemoteSyncUploadRequest): DecodedPushPayload? {
        return when (request.entityType) {
            "ACCOUNT" -> {
                val decoded = OutboxPayloadCodec.decodeAccount(request.payloadJson).getOrNull()
                    ?: return null
                if (decoded.id != request.entityId || decoded.idempotencyKey != request.idempotencyKey) {
                    return null
                }
                DecodedPushPayload.Account(decoded)
            }
            "TRANSACTION" -> {
                val decoded = OutboxPayloadCodec.decodeTransaction(request.payloadJson).getOrNull()
                    ?: return null
                if (decoded.id != request.entityId || decoded.idempotencyKey != request.idempotencyKey) {
                    return null
                }
                DecodedPushPayload.Transaction(decoded)
            }
            "TRANSACTION_CORRECTION" -> {
                val decoded = OutboxPayloadCodec.decodeCorrection(request.payloadJson).getOrNull()
                    ?: return null
                if (decoded.correctionId != request.entityId || decoded.idempotencyKey != request.idempotencyKey) {
                    return null
                }
                DecodedPushPayload.Correction(decoded)
            }
            else -> null
        }
    }

    private sealed interface DecodedPushPayload {
        data class Account(val value: AccountOutboxPayloadV2) : DecodedPushPayload
        data class Transaction(val value: TransactionOutboxPayloadV2) : DecodedPushPayload
        data class Correction(val value: CorrectionOutboxPayloadV2) : DecodedPushPayload
    }
}
