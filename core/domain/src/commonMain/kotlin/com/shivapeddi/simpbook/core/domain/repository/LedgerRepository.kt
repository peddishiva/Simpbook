package com.shivapeddi.simpbook.core.domain.repository

import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.TransactionPayment
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import kotlinx.coroutines.flow.Flow

/**
 * Clean Architecture shared KMP domain repository contract for Simpbook ledger operations.
 * All financial writes execute atomically inside database transactions and enqueue sync records.
 */
interface LedgerRepository {

    fun observeAllAccounts(): Flow<List<LedgerAccount>>

    fun observeTransactionsForAccount(accountId: String): Flow<List<LedgerTransaction>>

    fun observeAllTransactions(): Flow<List<LedgerTransaction>>

    fun observeAllTransactionPayments(): Flow<List<TransactionPayment>> =
        kotlinx.coroutines.flow.flowOf(emptyList())

    fun observePaymentsForTransaction(udhaarTransactionId: String): Flow<List<TransactionPayment>> =
        kotlinx.coroutines.flow.flowOf(emptyList())

    fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntry>>

    fun observeSyncQueue(): Flow<List<SyncQueueEntry>>

    fun observeSyncMetadata(): Flow<com.shivapeddi.simpbook.core.domain.sync.SyncMetadata> =
        kotlinx.coroutines.flow.flowOf(com.shivapeddi.simpbook.core.domain.sync.SyncMetadata())

    suspend fun getAccountById(accountId: String): LedgerAccount?

    suspend fun findAccountByNameFuzzy(query: String): LedgerAccount?

    /**
     * Creates a new Customer or Supplier account with an auto-assigned permanent page number.
     */
    suspend fun createAccount(
        name: String,
        phoneNumber: String,
        accountType: AccountType,
        openingBalancePaise: Long,
        villageOrNotes: String
    ): Result<LedgerAccount>

    /**
     * Atomically records a confirmed financial transaction, writes an immutable audit log entry,
     * and enqueues an idempotent synchronization record.
     *
     * Mandatory rule: Never invoke without explicit user confirmation in the UI.
     */
    suspend fun recordConfirmedTransaction(
        accountId: String,
        idempotencyKey: String,
        type: TransactionType,
        amountPaise: Long,
        itemDescription: String,
        transactionDateEpochMs: Long,
        isBackdated: Boolean,
        voiceTranscript: String?
    ): Result<LedgerTransaction>

    /**
     * Atomically updates an existing transaction in place without creating a duplicate row or
     * striking through the entry, preserves any linked Udhaar payments, and appends an immutable
     * `EDITED` audit log record capturing original and updated values.
     */
    suspend fun editTransaction(
        transactionId: String,
        newAmountPaise: Long,
        newItemDescription: String,
        newTransactionDateEpochMs: Long,
        editReason: String,
        newType: TransactionType? = null
    ): Result<LedgerTransaction> =
        Result.failure(UnsupportedOperationException("Transaction editing is not implemented."))

    /**
     * Atomically records a full or partial payment against an active customer Udhaar (`CREDIT_GIVEN`)
     * transaction with idempotency protection and an immutable `PAYMENT_APPLIED` audit log entry.
     */
    suspend fun recordUdhaarPayment(
        udhaarTransactionId: String,
        idempotencyKey: String,
        amountPaise: Long,
        paidAtEpochMs: Long,
        note: String
    ): Result<TransactionPayment> =
        Result.failure(UnsupportedOperationException("Udhaar payment recording is not implemented."))

    /**
     * Atomically reverses a previously recorded Udhaar payment without deleting the payment row,
     * restoring remaining and customer balances while appending a `PAYMENT_UNDONE` audit entry.
     */
    suspend fun undoUdhaarPayment(
        paymentId: String,
        undoReason: String
    ): Result<TransactionPayment> =
        Result.failure(UnsupportedOperationException("Undo Udhaar payment is not implemented."))

    /**
     * Atomically corrects an existing transaction without deleting history:
     * 1. Marks the original transaction as reversed by correction.
     * 2. Inserts a new linked correction transaction with the updated amount/details.
     * 3. Records an AuditLogEntry documenting the previous amount, new amount, and reason.
     */
    suspend fun recordTransactionCorrection(
        originalTransactionId: String,
        newType: TransactionType,
        newAmountPaise: Long,
        newItemDescription: String,
        correctionReason: String
    ): Result<LedgerTransaction>

    /**
     * Attempts to upload pending/retryable sync-queue items through the configured remote backend.
     * Records are marked SYNCED only after a valid backend acknowledgement; otherwise they remain
     * safely stored locally as PENDING or retryable FAILED.
     */
    suspend fun syncPendingQueue(): Result<com.shivapeddi.simpbook.core.domain.sync.SyncBatchSummary>

    /**
     * Executes pending push synchronization under an explicit [triggerMode]:
     * - [com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode.AUTOMATIC] enforces exponential
     *   backoff and the 20-attempt automatic retry cap.
     * - [com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode.MANUAL] explicitly bypasses
     *   backoff and the automatic retry cap for user-initiated retries.
     */
    suspend fun syncPendingQueue(
        triggerMode: com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode
    ): Result<com.shivapeddi.simpbook.core.domain.sync.SyncBatchSummary> = syncPendingQueue()

    /**
     * Legacy convenience wrapper over [syncPendingQueue] returning the number of backend-confirmed
     * records only when sync succeeds without unconfigured/offline/retryable failures.
     */
    suspend fun processPendingSyncQueue(): Result<Int>

    /**
     * `true` when authenticated cloud pull synchronization is configured and wired.
     */
    val isPullSyncConfigured: Boolean
        get() = false

    /**
     * Downloads authenticated cloud deltas via `(sync_seq, id)` keyset pagination, validates merchant
     * ownership and parent dependencies, reconciles `40901` conflicts without discarding pending
     * local entries or audit history, and advances `lastPullSyncSeq` atomically.
     */
    suspend fun pullCloudUpdates(): Result<com.shivapeddi.simpbook.core.domain.sync.SyncPullSummary> =
        Result.success(
            com.shivapeddi.simpbook.core.domain.sync.SyncPullSummary(
                backendConfigured = false,
                isOffline = false,
                message = "Cloud pull sync backend is not configured. Ledger records remain safely saved locally."
            )
        )

    /**
     * Explicit, development-only manual action to populate sample ledger records into an empty ledger.
     * Must NEVER be invoked automatically during startup or in production/release builds.
     */
    suspend fun seedDevelopmentDemoData(isDebugBuild: Boolean): Result<Int>
}
