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
import kotlinx.coroutines.flow.Flow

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

@Database(
    entities = [
        AccountEntity::class,
        TransactionEntity::class,
        AuditLogEntity::class,
        SyncQueueEntity::class,
        SyncMetadataEntity::class
    ],
    version = SimpbookDatabase.SCHEMA_VERSION,
    exportSchema = true
)
abstract class SimpbookDatabase : RoomDatabase() {
    abstract fun simpbookDao(): SimpbookDao

    companion object {
        const val DATABASE_NAME = "simpbook_bahi_khata.db"
        const val SCHEMA_VERSION = 3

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
