package com.shivapeddi.simpbook.core.domain.sync

import com.shivapeddi.simpbook.core.domain.model.SyncStatus

/**
 * Classification of retryable failures returned by a remote synchronization backend.
 */
enum class SyncFailureReason {
    OFFLINE_OR_NETWORK,
    TIMEOUT,
    AUTHENTICATION_REQUIRED,
    SERVER_ERROR,
    INVALID_ACKNOWLEDGEMENT,
    UNKNOWN_ERROR
}

/**
 * Immutable upload request sent to a remote backend for a single local sync-queue item.
 *
 * Idempotency guarantees:
 * - [entityId] is the stable local/remote entity identifier (e.g. accountId or transactionId).
 * - [idempotencyKey] is stable across all retry attempts so the backend can deduplicate safely.
 */
data class RemoteSyncUploadRequest(
    val queueEntryId: String,
    val entityType: String,
    val entityId: String,
    val idempotencyKey: String,
    val payloadJson: String,
    val attemptNumber: Int,
    val createdAtEpochMs: Long
)

/**
 * Strict result returned by [RemoteSyncGateway.upload].
 *
 * A local record may transition to [SyncStatus.SYNCED] ONLY when [Acknowledged] is returned
 * and passes [Acknowledged.isValidFor].
 */
sealed interface RemoteSyncAckResult {
    /**
     * Backend confirmed durable persistence of the record and returned a verifiable receipt.
     *
     * @property wasDuplicate True when the backend recognized that this [idempotencyKey] / [entityId]
     *   was already persisted by a prior attempt and returned an idempotent acknowledgement without
     *   creating a duplicate record.
     */
    data class Acknowledged(
        val entityId: String,
        val idempotencyKey: String,
        val serverReceiptId: String,
        val serverTimestampEpochMs: Long,
        val wasDuplicate: Boolean = false
    ) : RemoteSyncAckResult {
        fun isValidFor(request: RemoteSyncUploadRequest): Boolean {
            return entityId == request.entityId &&
                idempotencyKey == request.idempotencyKey &&
                serverReceiptId.isNotBlank() &&
                serverTimestampEpochMs > 0L
        }
    }

    /**
     * No remote cloud backend is configured for this build/device.
     * Local records must remain pending and never be marked SYNCED.
     */
    data class BackendNotConfigured(
        val reason: String = "Cloud sync backend is not configured. Ledger records remain safely saved locally."
    ) : RemoteSyncAckResult

    /**
     * Device is currently offline or has no network connectivity.
     * Local records remain safely queued for upload when connectivity returns.
     */
    data class Offline(
        val reason: String = "Device is offline. Ledger records remain safely queued locally."
    ) : RemoteSyncAckResult

    /**
     * Upload failed transiently or due to auth/server/validation error.
     * Local financial records must never be deleted; the queue item transitions to retryable FAILED.
     */
    data class RetryableFailure(
        val reason: SyncFailureReason,
        val message: String
    ) : RemoteSyncAckResult
}

/**
 * Contract for uploading offline-queued ledger mutations to a remote cloud backend.
 * Implementations must honor [RemoteSyncUploadRequest.entityId] and
 * [RemoteSyncUploadRequest.idempotencyKey] for idempotent persistence.
 */
interface RemoteSyncGateway {
    val isConfigured: Boolean
    suspend fun upload(request: RemoteSyncUploadRequest): RemoteSyncAckResult
}

/**
 * Honest default gateway used when no remote cloud sync backend is configured.
 * Never fabricates acknowledgements and never marks local records as SYNCED.
 */
class UnconfiguredRemoteSyncGateway(
    private val reason: String = "Cloud sync backend is not configured. Ledger records remain safely saved locally on this device."
) : RemoteSyncGateway {
    override val isConfigured: Boolean = false

    override suspend fun upload(request: RemoteSyncUploadRequest): RemoteSyncAckResult =
        RemoteSyncAckResult.BackendNotConfigured(reason)
}

/**
 * Evaluated next state for a single sync queue item after a remote upload attempt.
 */
data class SyncTransition(
    val newStatus: SyncStatus,
    val newRetryCount: Int,
    val shouldPersistUpdate: Boolean,
    val shouldHaltBatch: Boolean,
    val wasAcknowledged: Boolean,
    val wasDuplicateAck: Boolean,
    val failureReason: SyncFailureReason? = null
)

/**
 * Pure, deterministic state transition engine for offline-first synchronization.
 *
 * Guarantees:
 * - Never transitions to [SyncStatus.SYNCED] without a valid [RemoteSyncAckResult.Acknowledged].
 * - Never marks records [SyncStatus.SYNCED] when offline, unconfigured, or on invalid receipt.
 * - Retains retryable [SyncStatus.FAILED] state with incremented retryCount on errors.
 */
object SyncStateMachine {

    fun evaluateOutcome(
        request: RemoteSyncUploadRequest,
        currentStatus: SyncStatus,
        currentRetryCount: Int,
        result: RemoteSyncAckResult
    ): SyncTransition {
        val safeRetryCount = currentRetryCount.coerceAtLeast(0)
        val preservedUnconfirmedStatus = when (currentStatus) {
            SyncStatus.SYNCED -> SyncStatus.PENDING
            SyncStatus.PENDING -> SyncStatus.PENDING
            SyncStatus.FAILED -> SyncStatus.FAILED
        }

        return when (result) {
            is RemoteSyncAckResult.Acknowledged -> {
                if (result.isValidFor(request)) {
                    SyncTransition(
                        newStatus = SyncStatus.SYNCED,
                        newRetryCount = safeRetryCount,
                        shouldPersistUpdate = true,
                        shouldHaltBatch = false,
                        wasAcknowledged = true,
                        wasDuplicateAck = result.wasDuplicate,
                        failureReason = null
                    )
                } else {
                    SyncTransition(
                        newStatus = SyncStatus.FAILED,
                        newRetryCount = safeRetryCount + 1,
                        shouldPersistUpdate = true,
                        shouldHaltBatch = false,
                        wasAcknowledged = false,
                        wasDuplicateAck = false,
                        failureReason = SyncFailureReason.INVALID_ACKNOWLEDGEMENT
                    )
                }
            }

            is RemoteSyncAckResult.BackendNotConfigured -> {
                SyncTransition(
                    newStatus = preservedUnconfirmedStatus,
                    newRetryCount = safeRetryCount,
                    shouldPersistUpdate = false,
                    shouldHaltBatch = true,
                    wasAcknowledged = false,
                    wasDuplicateAck = false,
                    failureReason = null
                )
            }

            is RemoteSyncAckResult.Offline -> {
                SyncTransition(
                    newStatus = preservedUnconfirmedStatus,
                    newRetryCount = safeRetryCount,
                    shouldPersistUpdate = false,
                    shouldHaltBatch = true,
                    wasAcknowledged = false,
                    wasDuplicateAck = false,
                    failureReason = SyncFailureReason.OFFLINE_OR_NETWORK
                )
            }

            is RemoteSyncAckResult.RetryableFailure -> {
                SyncTransition(
                    newStatus = SyncStatus.FAILED,
                    newRetryCount = safeRetryCount + 1,
                    shouldPersistUpdate = true,
                    shouldHaltBatch = result.reason == SyncFailureReason.AUTHENTICATION_REQUIRED,
                    wasAcknowledged = false,
                    wasDuplicateAck = false,
                    failureReason = result.reason
                )
            }
        }
    }
}

/**
 * Structured outcome of processing the local offline sync queue.
 */
data class SyncBatchSummary(
    val backendConfigured: Boolean,
    val isOffline: Boolean,
    val attemptedCount: Int,
    val acknowledgedCount: Int,
    val duplicateAcknowledgedCount: Int,
    val failedRetryableCount: Int,
    val remainingPendingCount: Int,
    val lastFailureReason: SyncFailureReason? = null,
    val message: String
) {
    val isFullySynced: Boolean
        get() = backendConfigured && !isOffline && failedRetryableCount == 0 && remainingPendingCount == 0
}
