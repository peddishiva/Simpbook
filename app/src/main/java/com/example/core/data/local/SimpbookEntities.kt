package com.example.core.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionPayment
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadata

@Entity(
    tableName = "ledger_accounts",
    indices = [
        Index(value = ["pageNumber"], unique = true),
        Index(value = ["name"]),
        Index(value = ["idempotencyKey"], unique = true)
    ]
)
data class AccountEntity(
    @PrimaryKey val id: String,
    val pageNumber: Int,
    val name: String,
    val phoneNumber: String,
    val accountType: String, // CUSTOMER or SUPPLIER
    val openingBalancePaise: Long,
    val villageOrNotes: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val syncStatus: String,
    @ColumnInfo(defaultValue = "''") val idempotencyKey: String = "",
    val serverSyncSeq: Long? = null
) {
    fun toDomain(): LedgerAccount = LedgerAccount(
        id = id,
        pageNumber = pageNumber,
        name = name,
        phoneNumber = phoneNumber,
        accountType = AccountType.entries.firstOrNull { it.name == accountType } ?: AccountType.CUSTOMER,
        openingBalancePaise = openingBalancePaise,
        villageOrNotes = villageOrNotes,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        syncStatus = SyncStatus.entries.firstOrNull { it.name == syncStatus } ?: SyncStatus.PENDING,
        idempotencyKey = idempotencyKey
    )

    companion object {
        fun fromDomain(account: LedgerAccount): AccountEntity = AccountEntity(
            id = account.id,
            pageNumber = account.pageNumber,
            name = account.name,
            phoneNumber = account.phoneNumber,
            accountType = account.accountType.name,
            openingBalancePaise = account.openingBalancePaise,
            villageOrNotes = account.villageOrNotes,
            createdAtEpochMs = account.createdAtEpochMs,
            updatedAtEpochMs = account.updatedAtEpochMs,
            syncStatus = account.syncStatus.name,
            idempotencyKey = account.idempotencyKey.ifBlank { "acc_create_${account.id}" }
        )
    }
}

@Entity(
    tableName = "ledger_transactions",
    indices = [
        Index(value = ["accountId"]),
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["transactionDateEpochMs"]),
        Index(value = ["accountId", "transactionDateEpochMs", "createdAtEpochMs"])
    ]
)
data class TransactionEntity(
    @PrimaryKey val id: String,
    val idempotencyKey: String,
    val accountId: String,
    val type: String,
    val amountPaise: Long,
    val itemDescription: String,
    val transactionDateEpochMs: Long,
    val createdAtEpochMs: Long,
    val isBackdated: Boolean,
    val correctsTransactionId: String?,
    val correctionReason: String?,
    val isReversedByCorrection: Boolean,
    val voiceTranscript: String?,
    val syncStatus: String,
    val serverSyncSeq: Long? = null
) {
    fun toDomain(): LedgerTransaction = LedgerTransaction(
        id = id,
        idempotencyKey = idempotencyKey,
        accountId = accountId,
        type = TransactionType.entries.firstOrNull { it.name == type } ?: TransactionType.CREDIT_GIVEN,
        amountPaise = amountPaise,
        itemDescription = itemDescription,
        transactionDateEpochMs = transactionDateEpochMs,
        createdAtEpochMs = createdAtEpochMs,
        isBackdated = isBackdated,
        correctsTransactionId = correctsTransactionId,
        correctionReason = correctionReason,
        isReversedByCorrection = isReversedByCorrection,
        voiceTranscript = voiceTranscript,
        syncStatus = SyncStatus.entries.firstOrNull { it.name == syncStatus } ?: SyncStatus.PENDING
    )

    companion object {
        fun fromDomain(tx: LedgerTransaction): TransactionEntity = TransactionEntity(
            id = tx.id,
            idempotencyKey = tx.idempotencyKey,
            accountId = tx.accountId,
            type = tx.type.name,
            amountPaise = tx.amountPaise,
            itemDescription = tx.itemDescription,
            transactionDateEpochMs = tx.transactionDateEpochMs,
            createdAtEpochMs = tx.createdAtEpochMs,
            isBackdated = tx.isBackdated,
            correctsTransactionId = tx.correctsTransactionId,
            correctionReason = tx.correctionReason,
            isReversedByCorrection = tx.isReversedByCorrection,
            voiceTranscript = tx.voiceTranscript,
            syncStatus = tx.syncStatus.name
        )
    }
}

@Entity(
    tableName = "audit_logs",
    indices = [
        Index(value = ["accountId"]),
        Index(value = ["transactionId"]),
        Index(value = ["accountId", "timestampEpochMs"])
    ]
)
data class AuditLogEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val transactionId: String,
    val actionType: String,
    val summary: String,
    val previousAmountPaise: Long?,
    val newAmountPaise: Long,
    val timestampEpochMs: Long,
    val serverSyncSeq: Long? = null
) {
    fun toDomain(): AuditLogEntry = AuditLogEntry(
        id = id,
        accountId = accountId,
        transactionId = transactionId,
        actionType = actionType,
        summary = summary,
        previousAmountPaise = previousAmountPaise,
        newAmountPaise = newAmountPaise,
        timestampEpochMs = timestampEpochMs
    )
}

@Entity(
    tableName = "sync_queue",
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["status"]),
        Index(value = ["status", "createdAtEpochMs"])
    ]
)
data class SyncQueueEntity(
    @PrimaryKey val id: String,
    val entityType: String,
    val entityId: String,
    val idempotencyKey: String,
    val payloadJson: String,
    val status: String,
    val retryCount: Int,
    val lastAttemptEpochMs: Long?,
    val createdAtEpochMs: Long,
    val lastError: String? = null,
    val serverReceiptId: String? = null
) {
    fun toDomain(): SyncQueueEntry = SyncQueueEntry(
        id = id,
        entityType = entityType,
        entityId = entityId,
        idempotencyKey = idempotencyKey,
        payloadJson = payloadJson,
        status = SyncStatus.entries.firstOrNull { it.name == status } ?: SyncStatus.PENDING,
        retryCount = retryCount,
        lastAttemptEpochMs = lastAttemptEpochMs,
        createdAtEpochMs = createdAtEpochMs,
        lastError = lastError,
        serverReceiptId = serverReceiptId
    )
}

/**
 * Singleton metadata row (`id = 1`) storing bound cloud merchant identity, verification status,
 * and future incremental pull cursor state without altering any financial ledger tables.
 */
@Entity(tableName = "sync_metadata")
data class SyncMetadataEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val linkedMerchantId: String? = null,
    @ColumnInfo(defaultValue = "0") val lastPullSyncSeq: Long = 0L,
    val lastPushEpochMs: Long? = null,
    val lastPullEpochMs: Long? = null,
    val lastVerifiedEpochMs: Long? = null,
    val merchantAccountStatus: String? = null,
    val syncBlockedReason: String? = null
) {
    fun toDomain(): SyncMetadata = SyncMetadata(
        linkedMerchantId = linkedMerchantId,
        lastPullSyncSeq = lastPullSyncSeq,
        lastPushEpochMs = lastPushEpochMs,
        lastPullEpochMs = lastPullEpochMs,
        lastVerifiedEpochMs = lastVerifiedEpochMs,
        merchantAccountStatus = merchantAccountStatus,
        syncBlockedReason = syncBlockedReason
    )

    companion object {
        const val SINGLETON_ID = 1
    }
}

/**
 * Room v4 additive entity storing full and partial payments applied to customer Udhaar
 * (`CREDIT_GIVEN`) transactions. Rows are never silently deleted; reversing a payment marks
 * `isUndone = true` with audit timestamp and reason.
 */
@Entity(
    tableName = "transaction_payments",
    foreignKeys = [
        ForeignKey(
            entity = TransactionEntity::class,
            parentColumns = ["id"],
            childColumns = ["udhaarTransactionId"],
            onDelete = ForeignKey.RESTRICT,
            onUpdate = ForeignKey.NO_ACTION
        ),
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT,
            onUpdate = ForeignKey.NO_ACTION
        )
    ],
    indices = [
        Index(value = ["idempotencyKey"], unique = true),
        Index(value = ["udhaarTransactionId"]),
        Index(value = ["accountId"])
    ]
)
data class TransactionPaymentEntity(
    @PrimaryKey val id: String,
    val udhaarTransactionId: String,
    val accountId: String,
    val idempotencyKey: String,
    val amountPaise: Long,
    val paidAtEpochMs: Long,
    val createdAtEpochMs: Long,
    val note: String,
    @ColumnInfo(defaultValue = "0") val isUndone: Boolean = false,
    val undoneAtEpochMs: Long? = null,
    val undoReason: String? = null
) {
    fun toDomain(): TransactionPayment = TransactionPayment(
        id = id,
        udhaarTransactionId = udhaarTransactionId,
        accountId = accountId,
        idempotencyKey = idempotencyKey,
        amountPaise = amountPaise,
        paidAtEpochMs = paidAtEpochMs,
        createdAtEpochMs = createdAtEpochMs,
        note = note,
        isUndone = isUndone,
        undoneAtEpochMs = undoneAtEpochMs,
        undoReason = undoReason
    )

    companion object {
        fun fromDomain(payment: TransactionPayment): TransactionPaymentEntity = TransactionPaymentEntity(
            id = payment.id,
            udhaarTransactionId = payment.udhaarTransactionId,
            accountId = payment.accountId,
            idempotencyKey = payment.idempotencyKey,
            amountPaise = payment.amountPaise,
            paidAtEpochMs = payment.paidAtEpochMs,
            createdAtEpochMs = payment.createdAtEpochMs,
            note = payment.note,
            isUndone = payment.isUndone,
            undoneAtEpochMs = payment.undoneAtEpochMs,
            undoReason = payment.undoReason
        )
    }
}
