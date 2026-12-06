package com.shivapeddi.simpbook.core.domain.sync

import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType

/**
 * Trigger mode controlling whether automatic exponential backoff and the 20-attempt
 * automatic retry cap are enforced ([AUTOMATIC]) or explicitly bypassed by user action ([MANUAL]).
 */
enum class SyncTriggerMode {
    AUTOMATIC,
    MANUAL
}

/**
 * Classification of retryable or blocking failures returned by a remote synchronization backend.
 */
enum class SyncFailureReason {
    OFFLINE_OR_NETWORK,
    TIMEOUT,
    AUTHENTICATION_REQUIRED,
    AUTHORIZATION_FORBIDDEN,
    CLOCK_SKEW,
    DEPENDENCY_MISSING,
    SERVER_ERROR,
    INVALID_ACKNOWLEDGEMENT,
    PERMANENT_CONFLICT,
    MERCHANT_OWNERSHIP_BLOCKED,
    MERCHANT_NOT_ACTIVE,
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
     * @property serverSyncSeq Positive commit-ordered per-merchant `sync_seq` assigned by PostgreSQL.
     * @property resolvedPageNumber Authoritative server `page_number` returned by
     *   `rpc_sync_create_account` (preserved for Phase 3B-3 pull reconciliation; never applied to
     *   local Room `pageNumber` during push).
     */
    data class Acknowledged(
        val entityId: String,
        val idempotencyKey: String,
        val serverReceiptId: String,
        val serverTimestampEpochMs: Long,
        val wasDuplicate: Boolean = false,
        val serverSyncSeq: Long? = null,
        val resolvedPageNumber: Int? = null
    ) : RemoteSyncAckResult {
        fun isValidFor(request: RemoteSyncUploadRequest): Boolean {
            if (entityId != request.entityId) return false
            if (idempotencyKey != request.idempotencyKey) return false
            if (!isValidUuid(serverReceiptId)) return false
            if (serverTimestampEpochMs <= 0L) return false
            if (serverSyncSeq != null && serverSyncSeq <= 0L) return false
            if (request.entityType == "ACCOUNT" && resolvedPageNumber != null && resolvedPageNumber < 1) {
                return false
            }
            return true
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
     * Upload failed transiently or due to auth/authorization/server/clock-skew/dependency error.
     * Local financial records must never be deleted; the queue item transitions to retryable FAILED.
     */
    data class RetryableFailure(
        val reason: SyncFailureReason,
        val message: String
    ) : RemoteSyncAckResult

    /**
     * Server rejected the mutation with a non-retryable conflict (e.g., SQLSTATE 40901/40902/40903).
     * Local financial records are never deleted; the queue item is quarantined in [SyncStatus.CONFLICT].
     *
     * @property detail Optional machine-readable server detail (for SQLSTATE `40901`, the server's
     *   winning correction transaction ID from PostgreSQL `DETAIL`).
     */
    data class PermanentConflict(
        val errorCode: String,
        val message: String,
        val detail: String? = null
    ) : RemoteSyncAckResult

    /**
     * Synchronization is blocked due to unconfirmed first-time binding, merchant identity mismatch,
     * or non-active merchant account status. Local data remains completely untouched.
     */
    data class OwnershipBlocked(
        val reason: String
    ) : RemoteSyncAckResult

    companion object {
        private val UUID_REGEX = Regex(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
        )

        fun isValidUuid(value: String): Boolean = UUID_REGEX.matches(value.trim())
    }
}

/**
 * Structured representation of a quarantined conflict stored in `sync_queue.lastError`
 * without requiring any Room schema change beyond v3.
 */
data class ParsedSyncConflict(
    val errorCode: String,
    val message: String,
    val winningCorrectionId: String? = null
)

/**
 * Deterministic encoder/decoder for `sync_queue.lastError` on permanent conflicts
 * (especially SQLSTATE `40901` carrying `winning_correction_id` for Phase 3B-3 pull reconciliation).
 */
object SyncConflictDetailCodec {
    private const val WINNING_CORRECTION_PREFIX = "winning_correction_id="

    fun encode(
        errorCode: String,
        message: String,
        winningCorrectionId: String? = null
    ): String {
        val cleanCode = sanitizeSegment(errorCode).ifEmpty { "CONFLICT" }
        val cleanMessage = sanitizeSegment(message).ifEmpty { "Permanent sync conflict" }
        val cleanWinner = winningCorrectionId?.let(::sanitizeSegment)?.takeIf { it.isNotEmpty() }
        return if (cleanWinner != null) {
            "$cleanCode|$cleanMessage|$WINNING_CORRECTION_PREFIX$cleanWinner"
        } else {
            "$cleanCode|$cleanMessage"
        }
    }

    fun decode(lastError: String?): ParsedSyncConflict? {
        val raw = lastError?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val parts = raw.split('|')
        if (parts.size < 2) return null
        val code = parts[0].trim()
        val message = parts[1].trim()
        if (code.isEmpty() || message.isEmpty()) return null
        val winner = parts.drop(2)
            .firstOrNull { it.startsWith(WINNING_CORRECTION_PREFIX) }
            ?.removePrefix(WINNING_CORRECTION_PREFIX)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        return ParsedSyncConflict(
            errorCode = code,
            message = message,
            winningCorrectionId = winner
        )
    }

    /**
     * Extracts a winning correction identifier from a PostgreSQL `DETAIL` string (for example
     * `winning_correction_id=tx_corr_99`, `existing_correction_id=tx_corr_99`, or the bare
     * correction ID token emitted directly by Phase 3A `rpc_sync_record_correction`).
     */
    fun extractWinningCorrectionId(rawDetail: String?): String? {
        val text = rawDetail?.trim().orEmpty()
        if (text.isEmpty()) return null
        val regex = Regex("""(?:winning_correction_id|existing_correction_id|correction_id)\s*=\s*([^\s,;|]+)""", RegexOption.IGNORE_CASE)
        val match = regex.find(text)?.groupValues?.getOrNull(1)?.trim()
        if (!match.isNullOrEmpty()) return match
        return if (!text.contains(' ') && !text.contains('=') && !text.contains('|')) text else null
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace('|', '/').replace('\n', ' ').replace('\r', ' ').trim()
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
 * - Never marks records [SyncStatus.SYNCED] when offline, unconfigured, ownership-blocked, or on invalid receipt.
 * - Retains retryable [SyncStatus.FAILED] state with incremented retryCount on transient errors.
 * - Quarantines non-retryable conflicts into [SyncStatus.CONFLICT] without deleting local ledger records.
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
            SyncStatus.CONFLICT -> SyncStatus.CONFLICT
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
                    shouldHaltBatch = result.reason == SyncFailureReason.AUTHENTICATION_REQUIRED ||
                        result.reason == SyncFailureReason.AUTHORIZATION_FORBIDDEN ||
                        result.reason == SyncFailureReason.MERCHANT_NOT_ACTIVE ||
                        result.reason == SyncFailureReason.TIMEOUT,
                    wasAcknowledged = false,
                    wasDuplicateAck = false,
                    failureReason = result.reason
                )
            }

            is RemoteSyncAckResult.PermanentConflict -> {
                SyncTransition(
                    newStatus = SyncStatus.CONFLICT,
                    newRetryCount = safeRetryCount + 1,
                    shouldPersistUpdate = true,
                    shouldHaltBatch = false,
                    wasAcknowledged = false,
                    wasDuplicateAck = false,
                    failureReason = SyncFailureReason.PERMANENT_CONFLICT
                )
            }

            is RemoteSyncAckResult.OwnershipBlocked -> {
                SyncTransition(
                    newStatus = preservedUnconfirmedStatus,
                    newRetryCount = safeRetryCount,
                    shouldPersistUpdate = false,
                    shouldHaltBatch = true,
                    wasAcknowledged = false,
                    wasDuplicateAck = false,
                    failureReason = SyncFailureReason.MERCHANT_OWNERSHIP_BLOCKED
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
    val message: String,
    val conflictCount: Int = 0,
    val ownershipBlocked: Boolean = false,
    val deferredCount: Int = 0,
    val cappedRetryCount: Int = 0
) {
    val isFullySynced: Boolean
        get() = backendConfigured &&
            !isOffline &&
            !ownershipBlocked &&
            failedRetryableCount == 0 &&
            conflictCount == 0 &&
            remainingPendingCount == 0
}

/**
 * Authoritative ledger account delta downloaded via `public.rpc_pull_accounts`.
 * Note: `phoneNumber` is intentionally absent from cloud tables and is never fabricated here.
 */
data class PulledCloudAccount(
    val id: String,
    val idempotencyKey: String,
    val pageNumber: Int,
    val name: String,
    val accountType: AccountType,
    val openingBalancePaise: Long,
    val villageOrNotes: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val syncSeq: Long,
    val serverReceiptId: String,
    val upperBoundSeq: Long,
    val merchantId: String? = null
)

/**
 * Authoritative financial transaction delta downloaded via `public.rpc_pull_transactions`.
 * Note: `voiceTranscript` is intentionally absent from cloud tables and is preserved locally.
 */
data class PulledCloudTransaction(
    val id: String,
    val accountId: String,
    val idempotencyKey: String,
    val type: TransactionType,
    val amountPaise: Long,
    val itemDescription: String,
    val transactionDateEpochMs: Long,
    val createdAtEpochMs: Long,
    val isBackdated: Boolean,
    val correctsTransactionId: String?,
    val correctionReason: String?,
    val isReversedByCorrection: Boolean,
    val syncSeq: Long,
    val serverReceiptId: String,
    val upperBoundSeq: Long,
    val merchantId: String? = null
)

/**
 * Append-only audit log record downloaded via `public.rpc_pull_audit_logs`.
 */
data class PulledCloudAuditLog(
    val id: String,
    val accountId: String,
    val transactionId: String,
    val actionType: String,
    val summary: String,
    val previousAmountPaise: Long?,
    val newAmountPaise: Long,
    val timestampEpochMs: Long,
    val syncSeq: Long,
    val upperBoundSeq: Long,
    val merchantId: String? = null
)

/**
 * Result returned by [RemotePullGateway.pullUpdates] after paginated fetch against the
 * authenticated merchant's Supabase snapshot.
 */
sealed interface RemotePullResult {
    data class Success(
        val expectedMerchantId: String,
        val accounts: List<PulledCloudAccount>,
        val transactions: List<PulledCloudTransaction>,
        val auditLogs: List<PulledCloudAuditLog>,
        val nextCursorSyncSeq: Long,
        val upperBoundSyncSeq: Long,
        val fetchedAtEpochMs: Long
    ) : RemotePullResult

    data class BackendNotConfigured(
        val reason: String = "Cloud pull sync backend is not configured. Ledger records remain safely saved locally."
    ) : RemotePullResult

    data class Offline(
        val reason: String = "Device is offline. Cloud pull will run when connectivity returns."
    ) : RemotePullResult

    data class RetryableFailure(
        val reason: SyncFailureReason,
        val message: String
    ) : RemotePullResult

    data class OwnershipBlocked(
        val reason: String
    ) : RemotePullResult
}

/**
 * Gateway executing authenticated keyset-paginated cloud pull synchronization (`(sync_seq, id)`).
 */
interface RemotePullGateway {
    val isConfigured: Boolean
    suspend fun pullUpdates(afterSyncSeq: Long): RemotePullResult
}

/**
 * Honest default pull gateway when cloud sync is unconfigured.
 */
class UnconfiguredRemotePullGateway(
    private val reason: String = "Cloud pull sync backend is not configured. Ledger records remain safely saved locally on this device."
) : RemotePullGateway {
    override val isConfigured: Boolean = false

    override suspend fun pullUpdates(afterSyncSeq: Long): RemotePullResult =
        RemotePullResult.BackendNotConfigured(reason)
}

/**
 * Structured outcome of pulling cloud deltas and reconciling local conflicts atomically in Room.
 */
data class SyncPullSummary(
    val backendConfigured: Boolean,
    val isOffline: Boolean,
    val ownershipBlocked: Boolean = false,
    val pulledAccountCount: Int = 0,
    val pulledTransactionCount: Int = 0,
    val pulledAuditLogCount: Int = 0,
    val reconciledConflictCount: Int = 0,
    val remainingConflictCount: Int = 0,
    val newPullCursorSyncSeq: Long = 0L,
    val lastFailureReason: SyncFailureReason? = null,
    val message: String
) {
    val isSuccess: Boolean
        get() = backendConfigured &&
            !isOffline &&
            !ownershipBlocked &&
            lastFailureReason == null
}
