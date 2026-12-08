package com.example.core.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import com.shivapeddi.simpbook.core.domain.sync.RemotePullResult
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadata
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@Dao
interface SimpbookDao {

    @Query("SELECT * FROM ledger_accounts ORDER BY pageNumber ASC")
    fun observeAllAccounts(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM ledger_accounts ORDER BY pageNumber ASC")
    suspend fun getAllAccountsList(): List<AccountEntity>

    @Query("SELECT * FROM ledger_accounts WHERE id = :accountId LIMIT 1")
    suspend fun getAccountById(accountId: String): AccountEntity?

    @Query("SELECT COALESCE(MAX(pageNumber), 0) FROM ledger_accounts")
    suspend fun getMaxPageNumber(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAccount(account: AccountEntity)

    @Query("UPDATE ledger_accounts SET updatedAtEpochMs = :updatedAt, syncStatus = :syncStatus WHERE id = :accountId")
    suspend fun updateAccountTimestamp(accountId: String, updatedAt: Long, syncStatus: String)

    @Query("UPDATE ledger_accounts SET updatedAtEpochMs = :updatedAt WHERE id = :accountId")
    suspend fun updateAccountTimestampOnly(accountId: String, updatedAt: Long)

    @Query("SELECT * FROM ledger_transactions WHERE accountId = :accountId ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC")
    fun observeTransactionsForAccount(accountId: String): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM ledger_transactions ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC")
    fun observeAllTransactions(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM ledger_transactions WHERE id = :transactionId LIMIT 1")
    suspend fun getTransactionById(transactionId: String): TransactionEntity?

    @Query("SELECT * FROM ledger_transactions WHERE idempotencyKey = :idempotencyKey LIMIT 1")
    suspend fun getTransactionByIdempotencyKey(idempotencyKey: String): TransactionEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransaction(transaction: TransactionEntity)

    @Query("UPDATE ledger_transactions SET isReversedByCorrection = 1, syncStatus = :syncStatus WHERE id = :transactionId")
    suspend fun markTransactionReversed(transactionId: String, syncStatus: String)

    @Query("SELECT * FROM audit_logs WHERE accountId = :accountId ORDER BY timestampEpochMs DESC")
    fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE transactionId = :transactionId ORDER BY timestampEpochMs ASC LIMIT 1")
    suspend fun getAuditLogForTransaction(transactionId: String): AuditLogEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAuditLog(auditLog: AuditLogEntity)

    @Query("SELECT * FROM sync_queue ORDER BY createdAtEpochMs DESC")
    fun observeSyncQueue(): Flow<List<SyncQueueEntity>>

    @Query(
        """
        SELECT * FROM sync_queue
        WHERE status IN ('PENDING', 'FAILED')
        ORDER BY
            CASE entityType
                WHEN 'ACCOUNT' THEN 0
                WHEN 'TRANSACTION' THEN 1
                ELSE 2
            END ASC,
            createdAtEpochMs ASC
        """
    )
    suspend fun getPendingSyncQueue(): List<SyncQueueEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSyncQueueEntry(entry: SyncQueueEntity)

    @Query("UPDATE sync_queue SET payloadJson = :payloadJson WHERE id = :id")
    suspend fun updateSyncQueuePayload(id: String, payloadJson: String)

    @Query("UPDATE sync_queue SET status = :status, retryCount = :retryCount, lastAttemptEpochMs = :lastAttempt WHERE id = :id")
    suspend fun updateSyncQueueStatus(id: String, status: String, retryCount: Int, lastAttempt: Long)

    @Query(
        """
        UPDATE sync_queue
        SET status = :status,
            retryCount = :retryCount,
            lastAttemptEpochMs = :lastAttempt,
            lastError = :lastError,
            serverReceiptId = COALESCE(:serverReceiptId, serverReceiptId)
        WHERE id = :id
        """
    )
    suspend fun updateSyncQueueOutcome(
        id: String,
        status: String,
        retryCount: Int,
        lastAttempt: Long,
        lastError: String?,
        serverReceiptId: String?
    )

    @Query("UPDATE ledger_accounts SET syncStatus = :syncStatus WHERE id = :entityId")
    suspend fun updateAccountSyncStatus(entityId: String, syncStatus: String)

    @Query("UPDATE ledger_transactions SET syncStatus = :syncStatus WHERE id = :entityId")
    suspend fun updateTransactionSyncStatus(entityId: String, syncStatus: String)

    @Query("UPDATE ledger_accounts SET syncStatus = 'SYNCED' WHERE id = :entityId")
    suspend fun markAccountSynced(entityId: String)

    @Query("UPDATE ledger_transactions SET syncStatus = 'SYNCED' WHERE id = :entityId")
    suspend fun markTransactionSynced(entityId: String)

    @Query("SELECT * FROM sync_metadata WHERE id = 1 LIMIT 1")
    suspend fun getSyncMetadata(): SyncMetadataEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSyncMetadataIfAbsent(metadata: SyncMetadataEntity)

    @Query(
        """
        UPDATE sync_metadata
        SET linkedMerchantId = :merchantId,
            merchantAccountStatus = :accountStatus,
            lastVerifiedEpochMs = :verifiedEpochMs,
            syncBlockedReason = NULL
        WHERE id = 1 AND linkedMerchantId IS NULL
        """
    )
    suspend fun bindFirstMerchantOnce(
        merchantId: String,
        accountStatus: String,
        verifiedEpochMs: Long
    ): Int

    @Query(
        """
        UPDATE sync_metadata
        SET merchantAccountStatus = :accountStatus,
            lastVerifiedEpochMs = :verifiedEpochMs,
            syncBlockedReason = NULL
        WHERE id = 1
        """
    )
    suspend fun updateVerifiedMerchantStatus(
        accountStatus: String,
        verifiedEpochMs: Long
    )

    @Query("UPDATE sync_metadata SET syncBlockedReason = :reason WHERE id = 1")
    suspend fun updateSyncBlockedReason(reason: String?)

    /**
     * Atomically updates a sync queue entry and its corresponding local ledger entity status.
     * Never deletes local financial records on failure, conflict, or acknowledgement.
     */
    @Transaction
    suspend fun applySyncOutcomeTransactional(
        queueEntryId: String,
        entityType: String,
        entityId: String,
        relatedTransactionId: String?,
        newStatus: String,
        retryCount: Int,
        lastAttemptEpochMs: Long,
        lastError: String? = null,
        serverReceiptId: String? = null
    ) {
        updateSyncQueueOutcome(
            id = queueEntryId,
            status = newStatus,
            retryCount = retryCount,
            lastAttempt = lastAttemptEpochMs,
            lastError = lastError,
            serverReceiptId = serverReceiptId
        )
        if (entityType == "ACCOUNT") {
            updateAccountSyncStatus(entityId = entityId, syncStatus = newStatus)
        } else {
            updateTransactionSyncStatus(entityId = entityId, syncStatus = newStatus)
            if (relatedTransactionId != null && newStatus == "SYNCED") {
                updateTransactionSyncStatus(entityId = relatedTransactionId, syncStatus = newStatus)
            }
        }
    }

    /**
     * Atomic database transaction for creating a new account + enqueueing sync record.
     */
    @Transaction
    suspend fun createAccountTransactional(
        account: AccountEntity,
        syncEntry: SyncQueueEntity
    ) {
        insertAccount(account)
        insertSyncQueueEntry(syncEntry)
    }

    /**
     * Atomic database transaction for recording a confirmed financial entry + audit log + sync queue entry.
     * Prevents partial writes or duplicate idempotency keys.
     */
    @Transaction
    suspend fun insertConfirmedTransactionTransactional(
        transaction: TransactionEntity,
        auditLog: AuditLogEntity,
        syncEntry: SyncQueueEntity
    ) {
        val existing = getTransactionByIdempotencyKey(transaction.idempotencyKey)
        if (existing != null) {
            return
        }
        insertTransaction(transaction)
        insertAuditLog(auditLog)
        insertSyncQueueEntry(syncEntry)
        updateAccountTimestampOnly(
            accountId = transaction.accountId,
            updatedAt = transaction.createdAtEpochMs
        )
    }

    /**
     * Atomic database transaction for correcting a financial entry without losing audit history.
     */
    @Transaction
    suspend fun correctTransactionTransactional(
        originalTransactionId: String,
        correctionTransaction: TransactionEntity,
        auditLog: AuditLogEntity,
        syncEntry: SyncQueueEntity
    ) {
        markTransactionReversed(originalTransactionId, "PENDING")
        insertTransaction(correctionTransaction)
        insertAuditLog(auditLog)
        insertSyncQueueEntry(syncEntry)
        updateAccountTimestampOnly(
            accountId = correctionTransaction.accountId,
            updatedAt = correctionTransaction.createdAtEpochMs
        )
    }
}

/**
 * Dedicated Room DAO for Phase 3B-2 atomic push-sync persistence and parent sync-evidence lookups.
 *
 * Kept separate from [SimpbookDao] so existing DAO consumers remain untouched while preserving
 * Room Schema Version 3 with zero migrations.
 *
 * Critical financial invariants:
 * - Never alters `ledger_accounts.pageNumber` during push ACK (Option B: deferred to Phase 3B-3).
 * - When a `TRANSACTION_CORRECTION` is acknowledged, restores the original transaction's
 *   `syncStatus = 'SYNCED'` only if it is `PENDING` with no unsynced `TRANSACTION` queue entry,
 *   while strictly preserving the original transaction's existing `serverSyncSeq`.
 * - Assigns the correction's `serverSyncSeq` ONLY to the correction transaction row and its
 *   corresponding `CORRECTED` audit log row.
 */
@Dao
interface SimpbookSyncPersistenceDao {

    @Query(
        """
        SELECT * FROM sync_queue
        WHERE entityType = :entityType AND entityId = :entityId
        ORDER BY createdAtEpochMs DESC
        LIMIT 1
        """
    )
    suspend fun getSyncQueueEntryForEntity(entityType: String, entityId: String): SyncQueueEntity?

    @Query(
        """
        UPDATE sync_queue
        SET status = :status,
            retryCount = :retryCount,
            lastAttemptEpochMs = :lastAttempt,
            lastError = :lastError,
            serverReceiptId = COALESCE(:serverReceiptId, serverReceiptId)
        WHERE id = :id
        """
    )
    suspend fun updateSyncQueueOutcome(
        id: String,
        status: String,
        retryCount: Int,
        lastAttempt: Long,
        lastError: String?,
        serverReceiptId: String?
    )

    @Query(
        """
        UPDATE ledger_accounts
        SET syncStatus = :syncStatus,
            serverSyncSeq = COALESCE(:serverSyncSeq, serverSyncSeq)
        WHERE id = :entityId
        """
    )
    suspend fun updateAccountSyncOutcome(
        entityId: String,
        syncStatus: String,
        serverSyncSeq: Long?
    )

    @Query(
        """
        UPDATE ledger_transactions
        SET syncStatus = :syncStatus,
            serverSyncSeq = COALESCE(:serverSyncSeq, serverSyncSeq)
        WHERE id = :entityId
        """
    )
    suspend fun updateTransactionSyncOutcome(
        entityId: String,
        syncStatus: String,
        serverSyncSeq: Long?
    )

    /**
     * Restores an original transaction's `syncStatus` to `'SYNCED'` after its correction is
     * acknowledged, ONLY when the original row is currently `'PENDING'` and has no unsynced
     * `TRANSACTION` queue entry remaining. Explicitly leaves `serverSyncSeq` untouched.
     */
    @Query(
        """
        UPDATE ledger_transactions
        SET syncStatus = 'SYNCED'
        WHERE id = :transactionId
          AND syncStatus = 'PENDING'
          AND NOT EXISTS (
              SELECT 1 FROM sync_queue
              WHERE entityType = 'TRANSACTION'
                AND entityId = :transactionId
                AND status IN ('PENDING', 'FAILED', 'CONFLICT')
          )
        """
    )
    suspend fun restoreOriginalTransactionSyncedIfPending(transactionId: String)

    @Query("UPDATE audit_logs SET serverSyncSeq = :serverSyncSeq WHERE transactionId = :transactionId")
    suspend fun updateAuditLogServerSyncSeq(transactionId: String, serverSyncSeq: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSyncMetadataIfAbsent(metadata: SyncMetadataEntity)

    @Query("UPDATE sync_metadata SET lastPushEpochMs = :pushEpochMs WHERE id = 1")
    suspend fun updateLastPushEpochMs(pushEpochMs: Long)

    /**
     * Atomically persists a Phase 3B-2 push outcome across `sync_queue`, the entity table,
     * `audit_logs`, and `sync_metadata.lastPushEpochMs`.
     */
    @Transaction
    suspend fun applyPushOutcomeTransactional(
        queueEntryId: String,
        entityType: String,
        entityId: String,
        relatedTransactionId: String?,
        newStatus: String,
        retryCount: Int,
        lastAttemptEpochMs: Long,
        lastError: String? = null,
        serverReceiptId: String? = null,
        serverSyncSeq: Long? = null
    ) {
        updateSyncQueueOutcome(
            id = queueEntryId,
            status = newStatus,
            retryCount = retryCount,
            lastAttempt = lastAttemptEpochMs,
            lastError = lastError,
            serverReceiptId = serverReceiptId
        )
        val validSeq = serverSyncSeq?.takeIf { newStatus == "SYNCED" && it > 0L }
        if (entityType == "ACCOUNT") {
            updateAccountSyncOutcome(
                entityId = entityId,
                syncStatus = newStatus,
                serverSyncSeq = validSeq
            )
        } else {
            updateTransactionSyncOutcome(
                entityId = entityId,
                syncStatus = newStatus,
                serverSyncSeq = validSeq
            )
            if (validSeq != null) {
                updateAuditLogServerSyncSeq(
                    transactionId = entityId,
                    serverSyncSeq = validSeq
                )
            }
            if (entityType == "TRANSACTION_CORRECTION" &&
                relatedTransactionId != null &&
                newStatus == "SYNCED"
            ) {
                restoreOriginalTransactionSyncedIfPending(relatedTransactionId)
            }
        }
        if (newStatus == "SYNCED") {
            insertSyncMetadataIfAbsent(SyncMetadataEntity(id = SyncMetadataEntity.SINGLETON_ID))
            updateLastPushEpochMs(lastAttemptEpochMs)
        }
    }
}

/**
 * Outcome summary returned after atomically persisting a cloud pull snapshot into Room v3.
 */
data class PullApplyOutcome(
    val appliedAccountCount: Int,
    val appliedTransactionCount: Int,
    val appliedAuditLogCount: Int,
    val reconciledConflictCount: Int,
    val remainingConflictCount: Int,
    val newPullCursorSyncSeq: Long
)

/**
 * Contract for atomic Room pull-snapshot persistence & `40901` correction reconciliation.
 * Implemented by Room [SimpbookPullPersistenceDao] with `@Transaction` rollback protection.
 */
interface PullPersistenceCoordinator {
    fun observeSyncMetadata(): Flow<SyncMetadata> = flowOf(SyncMetadata())
    suspend fun getLastPullSyncSeq(): Long
    suspend fun applyPullSnapshotTransactional(snapshot: RemotePullResult.Success): PullApplyOutcome
}

/**
 * Dedicated Room DAO for Phase 3B-3 atomic pull synchronization and conflict reconciliation.
 *
 * Preserves Room Schema Version 3 cleanly with zero migrations and strict rollback atomicity:
 * if any parent check, ownership check, or constraint fails inside [applyPullSnapshotTransactional],
 * all inserts, updates, reconciliations, and `sync_metadata.lastPullSyncSeq` roll back together.
 */
@Dao
interface SimpbookPullPersistenceDao : PullPersistenceCoordinator {

    @Query("SELECT * FROM sync_metadata WHERE id = 1 LIMIT 1")
    suspend fun getSyncMetadata(): SyncMetadataEntity?

    @Query("SELECT * FROM sync_metadata WHERE id = 1 LIMIT 1")
    fun observeSyncMetadataEntity(): Flow<SyncMetadataEntity?>

    override fun observeSyncMetadata(): Flow<SyncMetadata> =
        observeSyncMetadataEntity().map { it?.toDomain() ?: SyncMetadata() }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSyncMetadataIfAbsent(metadata: SyncMetadataEntity)

    @Query(
        """
        UPDATE sync_metadata
        SET lastPullSyncSeq = CASE
                WHEN :lastPullSyncSeq > lastPullSyncSeq THEN :lastPullSyncSeq
                ELSE lastPullSyncSeq
            END,
            lastPullEpochMs = :pullEpochMs
        WHERE id = 1
        """
    )
    suspend fun updatePullSyncCursor(lastPullSyncSeq: Long, pullEpochMs: Long)

    @Query("SELECT * FROM ledger_accounts ORDER BY pageNumber ASC")
    suspend fun getAllAccounts(): List<AccountEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAccount(account: AccountEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAccount(account: AccountEntity)

    @Query("UPDATE ledger_accounts SET pageNumber = :pageNumber WHERE id = :accountId")
    suspend fun updateAccountPageNumber(accountId: String, pageNumber: Int)

    @Query("SELECT * FROM ledger_transactions ORDER BY createdAtEpochMs ASC, id ASC")
    suspend fun getAllTransactions(): List<TransactionEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransaction(transaction: TransactionEntity)

    @Upsert
    suspend fun upsertTransaction(transaction: TransactionEntity)

    @Query("UPDATE ledger_transactions SET syncStatus = :syncStatus WHERE id = :transactionId")
    suspend fun updateTransactionSyncStatus(transactionId: String, syncStatus: String)

    @Query("DELETE FROM ledger_transactions WHERE id = :transactionId")
    suspend fun deleteSupersededConflictTransaction(transactionId: String)

    @Query("SELECT COUNT(*) FROM transaction_payments WHERE udhaarTransactionId = :transactionId")
    suspend fun countPaymentsForTransaction(transactionId: String): Int

    @Query("SELECT * FROM audit_logs")
    suspend fun getAllAuditLogs(): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAuditLogIfAbsent(auditLog: AuditLogEntity)

    @Query("UPDATE audit_logs SET serverSyncSeq = :serverSyncSeq WHERE id = :auditLogId")
    suspend fun updateAuditLogSyncSeq(auditLogId: String, serverSyncSeq: Long)

    @Query("SELECT * FROM sync_queue")
    suspend fun getAllSyncQueueEntries(): List<SyncQueueEntity>

    @Query(
        """
        UPDATE sync_queue
        SET status = :status,
            lastAttemptEpochMs = :lastAttemptEpochMs,
            lastError = :lastError,
            serverReceiptId = COALESCE(:serverReceiptId, serverReceiptId)
        WHERE id = :id
        """
    )
    suspend fun updateSyncQueueReconciliation(
        id: String,
        status: String,
        lastAttemptEpochMs: Long,
        lastError: String?,
        serverReceiptId: String?
    )

    override suspend fun getLastPullSyncSeq(): Long {
        insertSyncMetadataIfAbsent(SyncMetadataEntity(id = SyncMetadataEntity.SINGLETON_ID))
        return getSyncMetadata()?.lastPullSyncSeq ?: 0L
    }

    @Transaction
    override suspend fun applyPullSnapshotTransactional(
        snapshot: RemotePullResult.Success
    ): PullApplyOutcome = PullSnapshotApplier.apply(this, snapshot)
}

/**
 * Dedicated Room DAO for Room v4 transaction editing (`EDITED` audit trail) and customer Udhaar
 * full/partial/undo payments (`transaction_payments`).
 *
 * Kept separate from [SimpbookDao] so existing DAO consumers remain untouched while guaranteeing
 * full SQLite `@Transaction` atomicity for edits, payments, and undo reversals.
 */
@Dao
interface SimpbookTransactionMutationDao {

    @Query("SELECT * FROM transaction_payments ORDER BY paidAtEpochMs DESC, createdAtEpochMs DESC, id DESC")
    fun observeAllTransactionPayments(): Flow<List<TransactionPaymentEntity>>

    @Query(
        """
        SELECT * FROM transaction_payments
        WHERE udhaarTransactionId = :udhaarTransactionId
        ORDER BY paidAtEpochMs DESC, createdAtEpochMs DESC, id DESC
        """
    )
    fun observePaymentsForTransaction(udhaarTransactionId: String): Flow<List<TransactionPaymentEntity>>

    @Query(
        """
        SELECT COALESCE(SUM(amountPaise), 0)
        FROM transaction_payments
        WHERE udhaarTransactionId = :udhaarTransactionId AND isUndone = 0
        """
    )
    suspend fun getActivePaidAmountForTransaction(udhaarTransactionId: String): Long

    @Query("SELECT * FROM transaction_payments WHERE id = :paymentId LIMIT 1")
    suspend fun getPaymentById(paymentId: String): TransactionPaymentEntity?

    @Query("SELECT * FROM transaction_payments WHERE idempotencyKey = :idempotencyKey LIMIT 1")
    suspend fun getPaymentByIdempotencyKey(idempotencyKey: String): TransactionPaymentEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransactionPayment(payment: TransactionPaymentEntity)

    @Query(
        """
        UPDATE transaction_payments
        SET isUndone = 1,
            undoneAtEpochMs = :undoneAtEpochMs,
            undoReason = :undoReason
        WHERE id = :paymentId AND isUndone = 0
        """
    )
    suspend fun markPaymentUndone(paymentId: String, undoneAtEpochMs: Long, undoReason: String): Int

    @Query("SELECT * FROM ledger_transactions WHERE id = :transactionId LIMIT 1")
    suspend fun getTransactionById(transactionId: String): TransactionEntity?

    @Query(
        """
        UPDATE ledger_transactions
        SET type = :type,
            amountPaise = :amountPaise,
            itemDescription = :itemDescription,
            transactionDateEpochMs = :transactionDateEpochMs,
            isBackdated = :isBackdated
        WHERE id = :transactionId
        """
    )
    suspend fun updateTransactionInPlace(
        transactionId: String,
        type: String,
        amountPaise: Long,
        itemDescription: String,
        transactionDateEpochMs: Long,
        isBackdated: Boolean
    )

    @Query(
        """
        SELECT * FROM sync_queue
        WHERE entityType = 'TRANSACTION' AND entityId = :transactionId AND status = 'PENDING'
        ORDER BY createdAtEpochMs DESC
        LIMIT 1
        """
    )
    suspend fun getPendingTransactionSyncEntry(transactionId: String): SyncQueueEntity?

    @Query("UPDATE sync_queue SET payloadJson = :payloadJson WHERE id = :queueEntryId AND status = 'PENDING'")
    suspend fun updatePendingSyncPayload(queueEntryId: String, payloadJson: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuditLogAppendOnly(auditLog: AuditLogEntity)

    @Query("UPDATE ledger_accounts SET updatedAtEpochMs = :updatedAt WHERE id = :accountId")
    suspend fun touchAccountUpdatedAt(accountId: String, updatedAt: Long)

    /**
     * Atomically updates an existing transaction in place, preserves all existing payments,
     * appends a new `EDITED` audit log record, and refreshes an unsynced `PENDING` outbox payload
     * if one exists.
     */
    @Transaction
    suspend fun editTransactionTransactional(
        transactionId: String,
        newType: String,
        newAmountPaise: Long,
        newItemDescription: String,
        newTransactionDateEpochMs: Long,
        newIsBackdated: Boolean,
        auditLog: AuditLogEntity,
        updatedPendingPayloadJson: String?,
        updatedAtEpochMs: Long
    ): TransactionEntity {
        val existing = getTransactionById(transactionId)
            ?: throw IllegalArgumentException("Transaction not found.")
        if (existing.isReversedByCorrection) {
            throw IllegalStateException("Reversed historical entries cannot be edited.")
        }
        val activePaidPaise = getActivePaidAmountForTransaction(transactionId)
        if (activePaidPaise > 0L) {
            if (newType != "CREDIT_GIVEN") {
                throw IllegalStateException("Cannot change type of an Udhaar that already has recorded payments.")
            }
            if (newAmountPaise < activePaidPaise) {
                throw IllegalArgumentException(
                    "Edited amount cannot be less than already paid amount."
                )
            }
        }
        updateTransactionInPlace(
            transactionId = transactionId,
            type = newType,
            amountPaise = newAmountPaise,
            itemDescription = newItemDescription,
            transactionDateEpochMs = newTransactionDateEpochMs,
            isBackdated = newIsBackdated
        )
        insertAuditLogAppendOnly(auditLog)
        if (updatedPendingPayloadJson != null) {
            val pendingQueue = getPendingTransactionSyncEntry(transactionId)
            if (pendingQueue != null) {
                updatePendingSyncPayload(pendingQueue.id, updatedPendingPayloadJson)
            }
        }
        touchAccountUpdatedAt(existing.accountId, updatedAtEpochMs)
        return existing.copy(
            type = newType,
            amountPaise = newAmountPaise,
            itemDescription = newItemDescription,
            transactionDateEpochMs = newTransactionDateEpochMs,
            isBackdated = newIsBackdated
        )
    }

    /**
     * Atomically records a full or partial payment against an active customer Udhaar with
     * idempotency and remaining-balance protection inside a single SQLite transaction.
     */
    @Transaction
    suspend fun recordUdhaarPaymentTransactional(
        payment: TransactionPaymentEntity,
        auditLog: AuditLogEntity
    ): TransactionPaymentEntity {
        val existingByKey = getPaymentByIdempotencyKey(payment.idempotencyKey)
        if (existingByKey != null) {
            return existingByKey
        }
        val tx = getTransactionById(payment.udhaarTransactionId)
            ?: throw IllegalArgumentException("Udhaar transaction not found.")
        if (tx.isReversedByCorrection) {
            throw IllegalStateException("Cannot record payment for a reversed transaction.")
        }
        if (tx.type != "CREDIT_GIVEN") {
            throw IllegalArgumentException("Payments can only be applied to customer Udhaar entries.")
        }
        val alreadyPaid = getActivePaidAmountForTransaction(payment.udhaarTransactionId)
        val remaining = tx.amountPaise - alreadyPaid
        if (remaining <= 0L) {
            throw IllegalStateException("This Udhaar entry is already fully paid.")
        }
        if (payment.amountPaise <= 0L || payment.amountPaise > remaining) {
            throw IllegalArgumentException("Payment amount exceeds remaining balance.")
        }
        insertTransactionPayment(payment)
        insertAuditLogAppendOnly(auditLog)
        touchAccountUpdatedAt(payment.accountId, payment.createdAtEpochMs)
        return payment
    }

    /**
     * Atomically marks a previously recorded Udhaar payment as undone (`isUndone = 1`) without
     * deleting the payment row, preserving full payment history and appending a `PAYMENT_UNDONE`
     * audit log record.
     */
    @Transaction
    suspend fun undoUdhaarPaymentTransactional(
        paymentId: String,
        undoneAtEpochMs: Long,
        undoReason: String,
        auditLog: AuditLogEntity
    ): TransactionPaymentEntity {
        val existing = getPaymentById(paymentId)
            ?: throw IllegalArgumentException("Payment record not found.")
        if (existing.isUndone) {
            throw IllegalStateException("This payment has already been undone.")
        }
        val updatedRows = markPaymentUndone(
            paymentId = paymentId,
            undoneAtEpochMs = undoneAtEpochMs,
            undoReason = undoReason
        )
        if (updatedRows == 0) {
            throw IllegalStateException("This payment has already been undone.")
        }
        insertAuditLogAppendOnly(auditLog)
        touchAccountUpdatedAt(existing.accountId, undoneAtEpochMs)
        return existing.copy(
            isUndone = true,
            undoneAtEpochMs = undoneAtEpochMs,
            undoReason = undoReason
        )
    }
}

@Database(
    entities = [
        AccountEntity::class,
        TransactionEntity::class,
        AuditLogEntity::class,
        SyncQueueEntity::class,
        SyncMetadataEntity::class,
        TransactionPaymentEntity::class
    ],
    version = SimpbookDatabase.SCHEMA_VERSION,
    exportSchema = true
)
abstract class SimpbookDatabase : RoomDatabase() {
    abstract fun simpbookDao(): SimpbookDao
    abstract fun syncPersistenceDao(): SimpbookSyncPersistenceDao
    abstract fun pullPersistenceDao(): SimpbookPullPersistenceDao
    abstract fun transactionMutationDao(): SimpbookTransactionMutationDao

    companion object {
        const val DATABASE_NAME = "simpbook_bahi_khata.db"
        const val SCHEMA_VERSION = 4

        @Volatile
        private var INSTANCE: SimpbookDatabase? = null

        fun getInstance(context: Context): SimpbookDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    SimpbookDatabase::class.java,
                    DATABASE_NAME
                )
                    .addMigrations(*SimpbookMigrations.ALL_MIGRATIONS)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
