package com.example.core.data.sync

import com.shivapeddi.simpbook.core.data.sync.AccountOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.CorrectionOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.OutboxPayloadCodec
import com.shivapeddi.simpbook.core.data.sync.SupabaseClassifiedError
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcExecutor
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcOutcome
import com.shivapeddi.simpbook.core.data.sync.TransactionOutboxPayloadV2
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
        return when (
            val check = CloudSyncAuthPreflight.verifyOwnershipPreflight(
                cloudAuthManager = cloudAuthManager,
                syncMetadataStore = syncMetadataStore,
                actionLabel = "cloud push synchronization"
            )
        ) {
            is CloudSyncAuthPreflight.OwnershipCheckResult.Allowed -> null
            is CloudSyncAuthPreflight.OwnershipCheckResult.Blocked ->
                RemoteSyncAckResult.OwnershipBlocked(check.reason)
        }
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
                CloudSyncAuthPreflight.recoverFromAuthenticationRequired(
                    error = error,
                    cloudAuthManager = cloudAuthManager,
                    syncMetadataStore = syncMetadataStore,
                    allowRecoveryRetry = allowRecoveryRetry,
                    onFailure = { it.toPushAckResult() },
                    onReadyToReplay = { refreshedToken ->
                        val replayOutcome = executeDecodedPush(accessToken = refreshedToken, payload = payload)
                        handlePushOutcome(
                            outcome = replayOutcome,
                            payload = payload,
                            allowRecoveryRetry = false
                        )
                    }
                )
            }

            // Explicit inactive merchant -> re-verify merchant status without clearing tokens and halt.
            is SupabaseClassifiedError.MerchantNotActive -> {
                CloudSyncAuthPreflight.handleMerchantNotActive(
                    error = error,
                    cloudAuthManager = cloudAuthManager,
                    syncMetadataStore = syncMetadataStore,
                    allowRecoveryRetry = allowRecoveryRetry
                ).toPushAckResult()
            }

            // Ambiguous SQLSTATE 28000 -> fail closed by re-verifying merchant ownership first.
            is SupabaseClassifiedError.AmbiguousAuthOrMerchant -> {
                CloudSyncAuthPreflight.resolveAmbiguous28000(
                    error = error,
                    cloudAuthManager = cloudAuthManager,
                    syncMetadataStore = syncMetadataStore,
                    allowRecoveryRetry = allowRecoveryRetry,
                    onFailure = { it.toPushAckResult() },
                    onReadyToReplay = { freshToken ->
                        val replayOutcome = executeDecodedPush(accessToken = freshToken, payload = payload)
                        handlePushOutcome(
                            outcome = replayOutcome,
                            payload = payload,
                            allowRecoveryRetry = false
                        )
                    }
                )
            }

            else -> error.toSyncAckResult()
        }
    }

    private fun mapAuthFailureToAckResult(err: Throwable): RemoteSyncAckResult =
        CloudSyncAuthPreflight.mapAuthFailure(err).toPushAckResult()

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
