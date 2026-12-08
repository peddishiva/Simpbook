package com.example.core.data.repository

import com.example.core.data.local.AccountEntity
import com.example.core.data.local.AuditLogEntity
import com.example.core.data.local.PullPersistenceCoordinator
import com.example.core.data.local.SimpbookDao
import com.example.core.data.local.SimpbookSyncPersistenceDao
import com.example.core.data.local.SimpbookTransactionMutationDao
import com.example.core.data.local.SyncQueueEntity
import com.example.core.data.local.TransactionEntity
import com.example.core.data.local.TransactionPaymentEntity
import com.shivapeddi.simpbook.core.data.sync.AccountOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.CorrectionOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.OutboxPayloadCodec
import com.shivapeddi.simpbook.core.data.sync.RetryEligibility
import com.shivapeddi.simpbook.core.data.sync.SyncBackoffPolicy
import com.shivapeddi.simpbook.core.data.sync.TransactionOutboxPayloadV2
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionPayment
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.repository.LedgerRepository
import com.shivapeddi.simpbook.core.domain.sync.RemotePullGateway
import com.shivapeddi.simpbook.core.domain.sync.RemotePullResult
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncGateway
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncUploadRequest
import com.shivapeddi.simpbook.core.domain.sync.SyncBatchSummary
import com.shivapeddi.simpbook.core.domain.sync.SyncConflictDetailCodec
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadata
import com.shivapeddi.simpbook.core.domain.sync.SyncPullSummary
import com.shivapeddi.simpbook.core.domain.sync.SyncStateMachine
import com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode
import com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemotePullGateway
import com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemoteSyncGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Production implementation of [LedgerRepository] backed by Room SQLite with atomic `@Transaction`
 * guarantees, idempotency protection, audit trail logging, immutable v2 outbox payloads, and
 * truthful offline-first sync.
 */
class LedgerRepositoryImpl(
    private val dao: SimpbookDao,
    private val remoteSyncGateway: RemoteSyncGateway = UnconfiguredRemoteSyncGateway(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val syncPersistenceDao: SimpbookSyncPersistenceDao? = null,
    private val remotePullGateway: RemotePullGateway = UnconfiguredRemotePullGateway(),
    private val pullPersistenceCoordinator: PullPersistenceCoordinator? = null,
    private val transactionMutationDao: SimpbookTransactionMutationDao? = null
) : LedgerRepository {

    override val isPullSyncConfigured: Boolean
        get() = remotePullGateway.isConfigured && pullPersistenceCoordinator != null

    private val syncMutex = Mutex()

    override fun observeAllAccounts(): Flow<List<LedgerAccount>> =
        dao.observeAllAccounts().map { list -> list.map { it.toDomain() } }

    override fun observeTransactionsForAccount(accountId: String): Flow<List<LedgerTransaction>> =
        dao.observeTransactionsForAccount(accountId).map { list -> list.map { it.toDomain() } }

    override fun observeAllTransactions(): Flow<List<LedgerTransaction>> =
        dao.observeAllTransactions().map { list -> list.map { it.toDomain() } }

    override fun observeAllTransactionPayments(): Flow<List<TransactionPayment>> =
        transactionMutationDao?.observeAllTransactionPayments()?.map { list -> list.map { it.toDomain() } }
            ?: flowOf(emptyList())

    override fun observePaymentsForTransaction(udhaarTransactionId: String): Flow<List<TransactionPayment>> =
        transactionMutationDao?.observePaymentsForTransaction(udhaarTransactionId)
            ?.map { list -> list.map { it.toDomain() } }
            ?: flowOf(emptyList())

    override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntry>> =
        dao.observeAuditLogsForAccount(accountId).map { list -> list.map { it.toDomain() } }

    override fun observeSyncQueue(): Flow<List<SyncQueueEntry>> =
        dao.observeSyncQueue().map { list -> list.map { it.toDomain() } }

    override fun observeSyncMetadata(): Flow<SyncMetadata> =
        pullPersistenceCoordinator?.observeSyncMetadata() ?: flowOf(SyncMetadata())

    override suspend fun getAccountById(accountId: String): LedgerAccount? =
        dao.getAccountById(accountId)?.toDomain()

    override suspend fun findAccountByNameFuzzy(query: String): LedgerAccount? {
        val normalizedQuery = query.trim().lowercase()
        if (normalizedQuery.isEmpty()) return null
        val accounts = dao.getAllAccountsList().map { it.toDomain() }

        // 1. Exact case-insensitive match
        accounts.firstOrNull { it.name.lowercase() == normalizedQuery }?.let { return it }

        // 2. Starts-with or contains match
        accounts.firstOrNull {
            it.name.lowercase().contains(normalizedQuery) ||
                normalizedQuery.contains(it.name.lowercase())
        }?.let { return it }

        // 3. First token match (e.g. "Ravi" matches "Ravi Kumar" or "Ravi Traders")
        val queryFirstToken = normalizedQuery.split(" ").firstOrNull().orEmpty()
        if (queryFirstToken.length >= 3) {
            accounts.firstOrNull {
                it.name.lowercase().split(" ").any { token -> token == queryFirstToken }
            }?.let { return it }
        }
        return null
    }

    override suspend fun createAccount(
        name: String,
        phoneNumber: String,
        accountType: AccountType,
        openingBalancePaise: Long,
        villageOrNotes: String
    ): Result<LedgerAccount> {
        return try {
            val trimmedName = name.trim()
            if (trimmedName.isEmpty()) {
                return Result.failure(IllegalArgumentException("Account name cannot be empty."))
            }
            if (openingBalancePaise < 0L) {
                return Result.failure(IllegalArgumentException("Opening balance cannot be negative."))
            }
            if (openingBalancePaise > OutboxPayloadCodec.MAX_OPENING_BALANCE_PAISE) {
                return Result.failure(
                    IllegalArgumentException("Opening balance exceeds maximum allowed ledger limit.")
                )
            }

            val now = clock()
            val nextPageNumber = dao.getMaxPageNumber() + 1
            val accountId = "acc_${UUID.randomUUID()}"
            val idempotencyKey = "acc_create_$accountId"
            val cleanNotes = villageOrNotes.trim()

            val account = LedgerAccount(
                id = accountId,
                pageNumber = nextPageNumber,
                name = trimmedName,
                phoneNumber = phoneNumber.trim(),
                accountType = accountType,
                openingBalancePaise = openingBalancePaise,
                villageOrNotes = cleanNotes,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
                syncStatus = SyncStatus.PENDING,
                idempotencyKey = idempotencyKey
            )

            // Immutable creation snapshot: strictly excludes phoneNumber and freezes updatedAtEpochMs == now.
            val payloadJson = OutboxPayloadCodec.encodeAccount(
                AccountOutboxPayloadV2(
                    id = account.id,
                    idempotencyKey = idempotencyKey,
                    pageNumber = account.pageNumber,
                    name = account.name,
                    accountType = account.accountType.name,
                    openingBalancePaise = account.openingBalancePaise,
                    villageOrNotes = account.villageOrNotes,
                    createdAtEpochMs = account.createdAtEpochMs,
                    updatedAtEpochMs = account.createdAtEpochMs
                )
            )

            val syncEntry = SyncQueueEntity(
                id = "sync_${UUID.randomUUID()}",
                entityType = "ACCOUNT",
                entityId = account.id,
                idempotencyKey = idempotencyKey,
                payloadJson = payloadJson,
                status = SyncStatus.PENDING.name,
                retryCount = 0,
                lastAttemptEpochMs = null,
                createdAtEpochMs = now
            )

            dao.createAccountTransactional(
                account = AccountEntity.fromDomain(account),
                syncEntry = syncEntry
            )

            Result.success(account)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun recordConfirmedTransaction(
        accountId: String,
        idempotencyKey: String,
        type: TransactionType,
        amountPaise: Long,
        itemDescription: String,
        transactionDateEpochMs: Long,
        isBackdated: Boolean,
        voiceTranscript: String?
    ): Result<LedgerTransaction> {
        return try {
            val account = dao.getAccountById(accountId)?.toDomain()
                ?: return Result.failure(IllegalArgumentException("Ledger account not found."))

            // Prevent duplicate transactions if idempotencyKey already exists
            val existing = dao.getTransactionByIdempotencyKey(idempotencyKey)
            if (existing != null) {
                return Result.success(existing.toDomain())
            }

            val now = clock()
            val validation = FinancialCalculator.validateTransaction(
                account = account,
                type = type,
                amountPaise = amountPaise,
                transactionDateEpochMs = transactionDateEpochMs,
                nowEpochMs = now
            )
            if (validation is FinancialCalculator.ValidationResult.Invalid) {
                return Result.failure(IllegalArgumentException(validation.reason))
            }

            val txId = "tx_${UUID.randomUUID()}"
            val cleanDescription = itemDescription.trim().ifEmpty {
                type.traditionalTerm
            }

            val transaction = LedgerTransaction(
                id = txId,
                idempotencyKey = idempotencyKey,
                accountId = accountId,
                type = type,
                amountPaise = amountPaise,
                itemDescription = cleanDescription,
                transactionDateEpochMs = transactionDateEpochMs,
                createdAtEpochMs = now,
                isBackdated = isBackdated,
                correctsTransactionId = null,
                correctionReason = null,
                isReversedByCorrection = false,
                voiceTranscript = voiceTranscript,
                syncStatus = SyncStatus.PENDING
            )

            val formattedAmount = FinancialCalculator.formatPaiseToInr(amountPaise)
            val auditLog = AuditLogEntity(
                id = "audit_${UUID.randomUUID()}",
                accountId = accountId,
                transactionId = txId,
                actionType = "CREATED",
                summary = "Recorded ${type.traditionalTerm} of $formattedAmount ($cleanDescription)" +
                    if (isBackdated) " [Backdated Entry]" else "",
                previousAmountPaise = null,
                newAmountPaise = amountPaise,
                timestampEpochMs = now
            )

            // Immutable v2 payload aligned with public.rpc_sync_record_transaction (excludes voiceTranscript).
            val payloadJson = OutboxPayloadCodec.encodeTransaction(
                TransactionOutboxPayloadV2(
                    id = transaction.id,
                    accountId = transaction.accountId,
                    idempotencyKey = transaction.idempotencyKey,
                    type = transaction.type.name,
                    amountPaise = transaction.amountPaise,
                    itemDescription = transaction.itemDescription,
                    transactionDateEpochMs = transaction.transactionDateEpochMs,
                    createdAtEpochMs = transaction.createdAtEpochMs,
                    isBackdated = transaction.isBackdated,
                    auditLogId = auditLog.id,
                    auditSummary = auditLog.summary
                )
            )

            val syncEntry = SyncQueueEntity(
                id = "sync_${UUID.randomUUID()}",
                entityType = "TRANSACTION",
                entityId = txId,
                idempotencyKey = idempotencyKey,
                payloadJson = payloadJson,
                status = SyncStatus.PENDING.name,
                retryCount = 0,
                lastAttemptEpochMs = null,
                createdAtEpochMs = now
            )

            dao.insertConfirmedTransactionTransactional(
                transaction = TransactionEntity.fromDomain(transaction),
                auditLog = auditLog,
                syncEntry = syncEntry
            )

            Result.success(transaction)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun editTransaction(
        transactionId: String,
        newAmountPaise: Long,
        newItemDescription: String,
        newTransactionDateEpochMs: Long,
        editReason: String,
        newType: TransactionType?
    ): Result<LedgerTransaction> {
        return try {
            val mutationDao = transactionMutationDao
                ?: return Result.failure(IllegalStateException("Transaction editing DAO is unavailable."))

            val existing = dao.getTransactionById(transactionId)
                ?: return Result.failure(IllegalArgumentException("Transaction not found."))

            if (existing.isReversedByCorrection) {
                return Result.failure(
                    IllegalStateException("Historical reversed entries cannot be edited.")
                )
            }

            val account = dao.getAccountById(existing.accountId)?.toDomain()
                ?: return Result.failure(IllegalArgumentException("Account not found."))

            val resolvedType = newType
                ?: TransactionType.entries.firstOrNull { it.name == existing.type }
                ?: TransactionType.CREDIT_GIVEN

            val now = clock()
            val validation = FinancialCalculator.validateTransaction(
                account = account,
                type = resolvedType,
                amountPaise = newAmountPaise,
                transactionDateEpochMs = newTransactionDateEpochMs,
                nowEpochMs = now
            )
            if (validation is FinancialCalculator.ValidationResult.Invalid) {
                return Result.failure(IllegalArgumentException(validation.reason))
            }

            val activePaidPaise = mutationDao.getActivePaidAmountForTransaction(transactionId)
            if (activePaidPaise > 0L) {
                if (resolvedType != TransactionType.CREDIT_GIVEN) {
                    return Result.failure(
                        IllegalStateException(
                            "Cannot change entry type while active payments are recorded on this Udhaar."
                        )
                    )
                }
                if (newAmountPaise < activePaidPaise) {
                    val paidText = FinancialCalculator.formatPaiseToInr(activePaidPaise)
                    return Result.failure(
                        IllegalArgumentException(
                            "Amount cannot be lower than already paid amount ($paidText). Undo a payment first."
                        )
                    )
                }
            }

            val cleanDescription = newItemDescription.trim().ifEmpty { resolvedType.traditionalTerm }
            val cleanReason = editReason.trim().ifEmpty { "Updated entry details" }
            val isBackdated = newTransactionDateEpochMs < (now - 12L * 60L * 60L * 1000L)

            val prevAmountText = FinancialCalculator.formatPaiseToInr(existing.amountPaise)
            val newAmountText = FinancialCalculator.formatPaiseToInr(newAmountPaise)
            val dateChanged = existing.transactionDateEpochMs != newTransactionDateEpochMs
            val auditSummary = buildString {
                append("Edited ${resolvedType.traditionalTerm}: ")
                append("$prevAmountText -> $newAmountText")
                if (existing.itemDescription != cleanDescription) {
                    append(" | Items/Desc: \"${existing.itemDescription}\" -> \"$cleanDescription\"")
                }
                if (dateChanged) {
                    append(" | Date updated")
                }
                append(" | Reason: $cleanReason")
            }

            val auditLog = AuditLogEntity(
                id = "audit_edit_${UUID.randomUUID()}",
                accountId = existing.accountId,
                transactionId = existing.id,
                actionType = "EDITED",
                summary = auditSummary,
                previousAmountPaise = existing.amountPaise,
                newAmountPaise = newAmountPaise,
                timestampEpochMs = now
            )

            // Refresh unsynced PENDING outbox payload if still queued locally; never mutate SYNCED cloud rows.
            val pendingQueue = mutationDao.getPendingTransactionSyncEntry(existing.id)
            val updatedPendingPayloadJson = if (pendingQueue != null) {
                val createdAudit = dao.getAuditLogForTransaction(existing.id)
                OutboxPayloadCodec.encodeTransaction(
                    TransactionOutboxPayloadV2(
                        id = existing.id,
                        accountId = existing.accountId,
                        idempotencyKey = existing.idempotencyKey,
                        type = resolvedType.name,
                        amountPaise = newAmountPaise,
                        itemDescription = cleanDescription,
                        transactionDateEpochMs = newTransactionDateEpochMs,
                        createdAtEpochMs = existing.createdAtEpochMs,
                        isBackdated = isBackdated,
                        auditLogId = createdAudit?.id ?: auditLog.id,
                        auditSummary = createdAudit?.summary ?: auditLog.summary
                    )
                )
            } else {
                null
            }

            val updatedEntity = mutationDao.editTransactionTransactional(
                transactionId = existing.id,
                newType = resolvedType.name,
                newAmountPaise = newAmountPaise,
                newItemDescription = cleanDescription,
                newTransactionDateEpochMs = newTransactionDateEpochMs,
                newIsBackdated = isBackdated,
                auditLog = auditLog,
                updatedPendingPayloadJson = updatedPendingPayloadJson,
                updatedAtEpochMs = now
            )

            Result.success(updatedEntity.toDomain())
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun recordUdhaarPayment(
        udhaarTransactionId: String,
        idempotencyKey: String,
        amountPaise: Long,
        paidAtEpochMs: Long,
        note: String
    ): Result<TransactionPayment> {
        return try {
            val mutationDao = transactionMutationDao
                ?: return Result.failure(IllegalStateException("Payment DAO is unavailable."))

            val cleanKey = idempotencyKey.trim()
            if (cleanKey.isEmpty()) {
                return Result.failure(IllegalArgumentException("Payment idempotency key is required."))
            }

            val existingPayment = mutationDao.getPaymentByIdempotencyKey(cleanKey)
            if (existingPayment != null) {
                return Result.success(existingPayment.toDomain())
            }

            val tx = dao.getTransactionById(udhaarTransactionId)
                ?: return Result.failure(IllegalArgumentException("Udhaar transaction not found."))

            if (tx.isReversedByCorrection) {
                return Result.failure(IllegalStateException("Cannot apply payment to a reversed entry."))
            }
            if (tx.type != TransactionType.CREDIT_GIVEN.name) {
                return Result.failure(
                    IllegalArgumentException("Only customer Udhaar entries can be marked as paid.")
                )
            }

            val account = dao.getAccountById(tx.accountId)?.toDomain()
                ?: return Result.failure(IllegalArgumentException("Account not found."))
            if (account.accountType != AccountType.CUSTOMER) {
                return Result.failure(
                    IllegalArgumentException("Udhaar payments apply only to Customer accounts.")
                )
            }

            if (amountPaise <= 0L) {
                return Result.failure(IllegalArgumentException("Payment amount must be greater than ₹0."))
            }
            val now = clock()
            if (paidAtEpochMs > now + 5 * 60 * 1000L) {
                return Result.failure(IllegalArgumentException("Payment date cannot be in the future."))
            }
            val tenYearsMs = 10L * 365 * 24 * 60 * 60 * 1000L
            if (paidAtEpochMs < now - tenYearsMs) {
                return Result.failure(IllegalArgumentException("Payment date cannot be older than 10 years."))
            }

            val alreadyPaidPaise = mutationDao.getActivePaidAmountForTransaction(udhaarTransactionId)
            val remainingBeforePaise = tx.amountPaise - alreadyPaidPaise
            if (remainingBeforePaise <= 0L) {
                return Result.failure(IllegalStateException("This Udhaar entry is already fully paid."))
            }
            if (amountPaise > remainingBeforePaise) {
                val remText = FinancialCalculator.formatPaiseToInr(remainingBeforePaise)
                return Result.failure(
                    IllegalArgumentException("Payment cannot exceed remaining balance ($remText).")
                )
            }

            val remainingAfterPaise = remainingBeforePaise - amountPaise
            val cleanNote = note.trim()
            val paymentEntity = TransactionPaymentEntity(
                id = "pay_${UUID.randomUUID()}",
                udhaarTransactionId = tx.id,
                accountId = tx.accountId,
                idempotencyKey = cleanKey,
                amountPaise = amountPaise,
                paidAtEpochMs = paidAtEpochMs,
                createdAtEpochMs = now,
                note = cleanNote,
                isUndone = false,
                undoneAtEpochMs = null,
                undoReason = null
            )

            val paidText = FinancialCalculator.formatPaiseToInr(amountPaise)
            val remAfterText = FinancialCalculator.formatPaiseToInr(remainingAfterPaise)
            val statusWord = if (remainingAfterPaise == 0L) "Fully Paid" else "Partial Payment"
            val auditLog = AuditLogEntity(
                id = "audit_pay_${UUID.randomUUID()}",
                accountId = tx.accountId,
                transactionId = tx.id,
                actionType = "PAYMENT_APPLIED",
                summary = buildString {
                    append("$statusWord of $paidText recorded against Udhaar. Remaining: $remAfterText")
                    if (cleanNote.isNotEmpty()) {
                        append(" | Note: $cleanNote")
                    }
                },
                previousAmountPaise = remainingBeforePaise,
                newAmountPaise = remainingAfterPaise,
                timestampEpochMs = now
            )

            val persisted = mutationDao.recordUdhaarPaymentTransactional(
                payment = paymentEntity,
                auditLog = auditLog
            )
            Result.success(persisted.toDomain())
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun undoUdhaarPayment(
        paymentId: String,
        undoReason: String
    ): Result<TransactionPayment> {
        return try {
            val mutationDao = transactionMutationDao
                ?: return Result.failure(IllegalStateException("Payment DAO is unavailable."))

            val existing = mutationDao.getPaymentById(paymentId)
                ?: return Result.failure(IllegalArgumentException("Payment record not found."))
            if (existing.isUndone) {
                return Result.failure(IllegalStateException("This payment has already been undone."))
            }

            val tx = dao.getTransactionById(existing.udhaarTransactionId)
                ?: return Result.failure(IllegalArgumentException("Linked Udhaar transaction not found."))

            val now = clock()
            val activePaidBefore = mutationDao.getActivePaidAmountForTransaction(existing.udhaarTransactionId)
            val remainingBefore = (tx.amountPaise - activePaidBefore).coerceAtLeast(0L)
            val remainingAfter = (remainingBefore + existing.amountPaise).coerceAtMost(tx.amountPaise)
            val cleanReason = undoReason.trim().ifEmpty { "Marked unpaid by shopkeeper" }

            val paidText = FinancialCalculator.formatPaiseToInr(existing.amountPaise)
            val remAfterText = FinancialCalculator.formatPaiseToInr(remainingAfter)
            val auditLog = AuditLogEntity(
                id = "audit_undo_pay_${UUID.randomUUID()}",
                accountId = existing.accountId,
                transactionId = existing.udhaarTransactionId,
                actionType = "PAYMENT_UNDONE",
                summary = "Undid payment of $paidText. Restored remaining balance to $remAfterText. Reason: $cleanReason",
                previousAmountPaise = remainingBefore,
                newAmountPaise = remainingAfter,
                timestampEpochMs = now
            )

            val undone = mutationDao.undoUdhaarPaymentTransactional(
                paymentId = paymentId,
                undoneAtEpochMs = now,
                undoReason = cleanReason,
                auditLog = auditLog
            )
            Result.success(undone.toDomain())
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun recordTransactionCorrection(
        originalTransactionId: String,
        newType: TransactionType,
        newAmountPaise: Long,
        newItemDescription: String,
        correctionReason: String
    ): Result<LedgerTransaction> {
        return try {
            val originalEntity = dao.getTransactionById(originalTransactionId)
                ?: return Result.failure(IllegalArgumentException("Original transaction not found."))

            if (originalEntity.isReversedByCorrection) {
                return Result.failure(IllegalStateException("This entry has already been corrected."))
            }

            // Local parity with Phase 3A SQLSTATE 40902 (CONFLICT_CANNOT_CORRECT_CORRECTION).
            if (originalEntity.correctsTransactionId != null) {
                return Result.failure(
                    IllegalStateException("A correction entry cannot be corrected again.")
                )
            }

            val trimmedReason = correctionReason.trim()
            if (trimmedReason.isEmpty()) {
                return Result.failure(IllegalArgumentException("Please enter a reason for the audit trail correction."))
            }

            val account = dao.getAccountById(originalEntity.accountId)?.toDomain()
                ?: return Result.failure(IllegalArgumentException("Account not found."))

            val now = clock()
            val validation = FinancialCalculator.validateTransaction(
                account = account,
                type = newType,
                amountPaise = newAmountPaise,
                transactionDateEpochMs = originalEntity.transactionDateEpochMs,
                nowEpochMs = now
            )
            if (validation is FinancialCalculator.ValidationResult.Invalid) {
                return Result.failure(IllegalArgumentException(validation.reason))
            }

            val correctionTxId = "tx_corr_${UUID.randomUUID()}"
            val idempotencyKey = "corr_$originalTransactionId"
            val cleanDesc = newItemDescription.trim().ifEmpty { originalEntity.itemDescription }

            val correctionTx = LedgerTransaction(
                id = correctionTxId,
                idempotencyKey = idempotencyKey,
                accountId = originalEntity.accountId,
                type = newType,
                amountPaise = newAmountPaise,
                itemDescription = "$cleanDesc (Correction)",
                transactionDateEpochMs = originalEntity.transactionDateEpochMs,
                createdAtEpochMs = now,
                isBackdated = originalEntity.isBackdated,
                correctsTransactionId = originalTransactionId,
                correctionReason = trimmedReason,
                isReversedByCorrection = false,
                voiceTranscript = null,
                syncStatus = SyncStatus.PENDING
            )

            val prevFormatted = FinancialCalculator.formatPaiseToInr(originalEntity.amountPaise)
            val newFormatted = FinancialCalculator.formatPaiseToInr(newAmountPaise)

            val auditLog = AuditLogEntity(
                id = "audit_${UUID.randomUUID()}",
                accountId = originalEntity.accountId,
                transactionId = correctionTxId,
                actionType = "CORRECTED",
                summary = "Corrected entry from $prevFormatted to $newFormatted. Reason: $trimmedReason",
                previousAmountPaise = originalEntity.amountPaise,
                newAmountPaise = newAmountPaise,
                timestampEpochMs = now
            )

            // Immutable v2 payload aligned 1-to-1 with public.rpc_sync_record_correction.
            val payloadJson = OutboxPayloadCodec.encodeCorrection(
                CorrectionOutboxPayloadV2(
                    correctionId = correctionTx.id,
                    originalTransactionId = originalTransactionId,
                    accountId = correctionTx.accountId,
                    idempotencyKey = correctionTx.idempotencyKey,
                    newType = correctionTx.type.name,
                    newAmountPaise = correctionTx.amountPaise,
                    newItemDescription = correctionTx.itemDescription,
                    correctionReason = trimmedReason,
                    transactionDateEpochMs = correctionTx.transactionDateEpochMs,
                    createdAtEpochMs = correctionTx.createdAtEpochMs,
                    isBackdated = correctionTx.isBackdated,
                    auditLogId = auditLog.id,
                    auditSummary = auditLog.summary
                )
            )

            val syncEntry = SyncQueueEntity(
                id = "sync_${UUID.randomUUID()}",
                entityType = "TRANSACTION_CORRECTION",
                entityId = correctionTxId,
                idempotencyKey = idempotencyKey,
                payloadJson = payloadJson,
                status = SyncStatus.PENDING.name,
                retryCount = 0,
                lastAttemptEpochMs = null,
                createdAtEpochMs = now
            )

            dao.correctTransactionTransactional(
                originalTransactionId = originalTransactionId,
                correctionTransaction = TransactionEntity.fromDomain(correctionTx),
                auditLog = auditLog,
                syncEntry = syncEntry
            )

            Result.success(correctionTx)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Non-destructively upgrades legacy pre-v3 (`schemaVersion != 2`) pending outbox rows to
     * canonical immutable v2 payloads so migrated devices can sync cleanly without payload drift.
     * Already-v2 payloads are never touched.
     */
    suspend fun hydrateLegacyOutboxPayloads(): Int {
        var upgradedCount = 0
        val pendingItems = dao.getPendingSyncQueue()
        for (item in pendingItems) {
            if (OutboxPayloadCodec.isCurrentSchemaVersion(item.payloadJson)) {
                continue
            }
            val upgradedPayload = when (item.entityType) {
                "ACCOUNT" -> {
                    val account = dao.getAccountById(item.entityId) ?: continue
                    val stableKey = item.idempotencyKey.ifBlank {
                        account.idempotencyKey.ifBlank { "acc_create_${account.id}" }
                    }
                    OutboxPayloadCodec.encodeAccount(
                        AccountOutboxPayloadV2(
                            id = account.id,
                            idempotencyKey = stableKey,
                            pageNumber = account.pageNumber,
                            name = account.name,
                            accountType = account.accountType,
                            openingBalancePaise = account.openingBalancePaise,
                            villageOrNotes = account.villageOrNotes,
                            createdAtEpochMs = account.createdAtEpochMs,
                            updatedAtEpochMs = account.createdAtEpochMs
                        )
                    )
                }
                "TRANSACTION" -> {
                    val tx = dao.getTransactionById(item.entityId) ?: continue
                    val audit = dao.getAuditLogForTransaction(tx.id)
                    val auditId = audit?.id ?: "audit_legacy_${tx.id}"
                    val auditSummary = audit?.summary?.takeIf { it.isNotBlank() }
                        ?: "Recorded ${tx.type} (${tx.itemDescription})"
                    OutboxPayloadCodec.encodeTransaction(
                        TransactionOutboxPayloadV2(
                            id = tx.id,
                            accountId = tx.accountId,
                            idempotencyKey = item.idempotencyKey.ifBlank { tx.idempotencyKey },
                            type = tx.type,
                            amountPaise = tx.amountPaise,
                            itemDescription = tx.itemDescription.ifBlank { tx.type },
                            transactionDateEpochMs = tx.transactionDateEpochMs,
                            createdAtEpochMs = tx.createdAtEpochMs,
                            isBackdated = tx.isBackdated,
                            auditLogId = auditId,
                            auditSummary = auditSummary
                        )
                    )
                }
                "TRANSACTION_CORRECTION" -> {
                    val corr = dao.getTransactionById(item.entityId) ?: continue
                    val originalId = corr.correctsTransactionId
                        ?: OutboxPayloadCodec.extractOriginalTransactionIdOrNull(item.payloadJson)
                        ?: continue
                    val audit = dao.getAuditLogForTransaction(corr.id)
                    val auditId = audit?.id ?: "audit_legacy_${corr.id}"
                    val auditSummary = audit?.summary?.takeIf { it.isNotBlank() }
                        ?: "Corrected entry ${originalId}"
                    val reason = corr.correctionReason?.takeIf { it.isNotBlank() } ?: "Correction"
                    OutboxPayloadCodec.encodeCorrection(
                        CorrectionOutboxPayloadV2(
                            correctionId = corr.id,
                            originalTransactionId = originalId,
                            accountId = corr.accountId,
                            idempotencyKey = item.idempotencyKey.ifBlank { corr.idempotencyKey },
                            newType = corr.type,
                            newAmountPaise = corr.amountPaise,
                            newItemDescription = corr.itemDescription.ifBlank { corr.type },
                            correctionReason = reason,
                            transactionDateEpochMs = corr.transactionDateEpochMs,
                            createdAtEpochMs = corr.createdAtEpochMs,
                            isBackdated = corr.isBackdated,
                            auditLogId = auditId,
                            auditSummary = auditSummary
                        )
                    )
                }
                else -> null
            }
            if (upgradedPayload != null) {
                dao.updateSyncQueuePayload(id = item.id, payloadJson = upgradedPayload)
                upgradedCount++
            }
        }
        return upgradedCount
    }

    override suspend fun syncPendingQueue(): Result<SyncBatchSummary> =
        syncPendingQueue(SyncTriggerMode.MANUAL)

    override suspend fun syncPendingQueue(triggerMode: SyncTriggerMode): Result<SyncBatchSummary> {
        return try {
            syncMutex.withLock {
                // Never fabricate SYNCED status when no remote backend is configured.
                if (!remoteSyncGateway.isConfigured) {
                    val pending = dao.getPendingSyncQueue()
                    return@withLock Result.success(
                        SyncBatchSummary(
                            backendConfigured = false,
                            isOffline = false,
                            attemptedCount = 0,
                            acknowledgedCount = 0,
                            duplicateAcknowledgedCount = 0,
                            failedRetryableCount = 0,
                            remainingPendingCount = pending.size,
                            lastFailureReason = null,
                            message = if (pending.isEmpty()) {
                                "Cloud sync backend is not configured. Ledger data is stored safely on this device."
                            } else {
                                "Cloud sync backend is not configured. ${pending.size} record(s) remain safely saved locally as Pending."
                            }
                        )
                    )
                }

                // Upgrade any legacy pre-v3 pending outbox rows before pushing.
                hydrateLegacyOutboxPayloads()

                val pending = dao.getPendingSyncQueue()
                if (pending.isEmpty()) {
                    return@withLock Result.success(
                        SyncBatchSummary(
                            backendConfigured = true,
                            isOffline = false,
                            attemptedCount = 0,
                            acknowledgedCount = 0,
                            duplicateAcknowledgedCount = 0,
                            failedRetryableCount = 0,
                            remainingPendingCount = 0,
                            lastFailureReason = null,
                            message = "All ledger pages and transactions are confirmed by the backend."
                        )
                    )
                }

                var backendConfigured = true
                var isOffline = false
                var ownershipBlocked = false
                var attemptedCount = 0
                var acknowledgedCount = 0
                var duplicateAcknowledgedCount = 0
                var failedRetryableCount = 0
                var conflictCount = 0
                var deferredCount = 0
                var cappedRetryCount = 0
                var lastFailureReason: SyncFailureReason? = null
                var lastFailureMessage: String? = null

                for (item in pending) {
                    val currentStatus = SyncStatus.entries.firstOrNull { it.name == item.status }
                        ?: SyncStatus.PENDING

                    // 1. Exponential backoff & 20-attempt automatic retry cap (MANUAL bypasses both).
                    when (
                        SyncBackoffPolicy.evaluate(
                            status = currentStatus,
                            retryCount = item.retryCount,
                            lastAttemptEpochMs = item.lastAttemptEpochMs,
                            nowEpochMs = clock(),
                            triggerMode = triggerMode
                        )
                    ) {
                        RetryEligibility.AUTOMATIC_CAP_REACHED -> {
                            cappedRetryCount++
                            continue
                        }
                        RetryEligibility.BACKOFF_DEFERRED -> {
                            deferredCount++
                            continue
                        }
                        RetryEligibility.ELIGIBLE -> Unit
                    }

                    val request = RemoteSyncUploadRequest(
                        queueEntryId = item.id,
                        entityType = item.entityType,
                        entityId = item.entityId,
                        idempotencyKey = item.idempotencyKey,
                        payloadJson = item.payloadJson,
                        attemptNumber = item.retryCount + 1,
                        createdAtEpochMs = item.createdAtEpochMs
                    )

                    // 2. Strict positive-evidence parent dependency gate (Final Correction #2).
                    val parentCheck = evaluateParentDependencies(item)
                    val ackResult: RemoteSyncAckResult = when (parentCheck) {
                        is ParentDependencyState.Deferred -> {
                            deferredCount++
                            continue
                        }
                        is ParentDependencyState.MissingLocalParent -> {
                            RemoteSyncAckResult.PermanentConflict(
                                errorCode = "MISSING_LOCAL_PARENT",
                                message = parentCheck.reason
                            )
                        }
                        ParentDependencyState.Ready -> {
                            val rawOutcome = try {
                                remoteSyncGateway.upload(request)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Exception) {
                                RemoteSyncAckResult.RetryableFailure(
                                    reason = SyncFailureReason.UNKNOWN_ERROR,
                                    message = e.message ?: "Unexpected sync upload failure."
                                )
                            }
                            // Final Correction #4 (P0002 default): retry if referenced parent exists
                            // locally; permanent conflict ONLY if genuinely absent locally.
                            if (rawOutcome is RemoteSyncAckResult.RetryableFailure &&
                                rawOutcome.reason == SyncFailureReason.DEPENDENCY_MISSING &&
                                !hasAllReferencedLocalParents(item)
                            ) {
                                RemoteSyncAckResult.PermanentConflict(
                                    errorCode = "P0002",
                                    message = rawOutcome.message
                                )
                            } else {
                                rawOutcome
                            }
                        }
                    }

                    val transition = SyncStateMachine.evaluateOutcome(
                        request = request,
                        currentStatus = currentStatus,
                        currentRetryCount = item.retryCount,
                        result = ackResult
                    )

                    var persistedError: String? = null
                    var persistedReceiptId: String? = null
                    var persistedServerSyncSeq: Long? = null

                    when (ackResult) {
                        is RemoteSyncAckResult.BackendNotConfigured -> {
                            backendConfigured = false
                            lastFailureMessage = ackResult.reason
                        }
                        is RemoteSyncAckResult.Offline -> {
                            isOffline = true
                            lastFailureReason = SyncFailureReason.OFFLINE_OR_NETWORK
                            lastFailureMessage = ackResult.reason
                        }
                        is RemoteSyncAckResult.Acknowledged -> {
                            attemptedCount++
                            if (transition.wasAcknowledged) {
                                acknowledgedCount++
                                persistedReceiptId = ackResult.serverReceiptId
                                persistedServerSyncSeq = ackResult.serverSyncSeq
                                persistedError = null
                                if (transition.wasDuplicateAck) {
                                    duplicateAcknowledgedCount++
                                }
                            } else {
                                failedRetryableCount++
                                lastFailureReason = transition.failureReason
                                lastFailureMessage = "Backend returned an invalid acknowledgement receipt."
                                persistedError = lastFailureMessage
                            }
                        }
                        is RemoteSyncAckResult.RetryableFailure -> {
                            attemptedCount++
                            failedRetryableCount++
                            lastFailureReason = ackResult.reason
                            lastFailureMessage = ackResult.message
                            persistedError = ackResult.message
                        }
                        is RemoteSyncAckResult.PermanentConflict -> {
                            attemptedCount++
                            conflictCount++
                            lastFailureReason = SyncFailureReason.PERMANENT_CONFLICT
                            persistedError = SyncConflictDetailCodec.encode(
                                errorCode = ackResult.errorCode,
                                message = ackResult.message,
                                winningCorrectionId = SyncConflictDetailCodec.extractWinningCorrectionId(ackResult.detail)
                            )
                            lastFailureMessage = persistedError
                        }
                        is RemoteSyncAckResult.OwnershipBlocked -> {
                            ownershipBlocked = true
                            lastFailureReason = SyncFailureReason.MERCHANT_OWNERSHIP_BLOCKED
                            lastFailureMessage = ackResult.reason
                        }
                    }

                    if (transition.shouldPersistUpdate) {
                        val now = clock()
                        val relatedTransactionId = extractRelatedTransactionId(
                            entityType = item.entityType,
                            payloadJson = item.payloadJson
                        )
                        val persistenceDao = syncPersistenceDao
                        if (persistenceDao != null) {
                            persistenceDao.applyPushOutcomeTransactional(
                                queueEntryId = item.id,
                                entityType = item.entityType,
                                entityId = item.entityId,
                                relatedTransactionId = relatedTransactionId,
                                newStatus = transition.newStatus.name,
                                retryCount = transition.newRetryCount,
                                lastAttemptEpochMs = now,
                                lastError = persistedError,
                                serverReceiptId = persistedReceiptId,
                                serverSyncSeq = persistedServerSyncSeq
                            )
                        } else {
                            dao.applySyncOutcomeTransactional(
                                queueEntryId = item.id,
                                entityType = item.entityType,
                                entityId = item.entityId,
                                relatedTransactionId = relatedTransactionId,
                                newStatus = transition.newStatus.name,
                                retryCount = transition.newRetryCount,
                                lastAttemptEpochMs = now,
                                lastError = persistedError,
                                serverReceiptId = persistedReceiptId
                            )
                        }
                    }

                    if (transition.shouldHaltBatch) {
                        break
                    }
                }

                val remainingCount = dao.getPendingSyncQueue().size
                val summaryMessage = when {
                    !backendConfigured -> {
                        lastFailureMessage
                            ?: "Cloud sync backend is not configured. $remainingCount record(s) remain safely saved locally."
                    }
                    ownershipBlocked -> {
                        lastFailureMessage
                            ?: "Cloud sync is blocked pending merchant ownership verification. Local ledger records remain safe."
                    }
                    isOffline -> {
                        "Device is offline. $remainingCount record(s) remain safely queued locally."
                    }
                    conflictCount > 0 -> {
                        val detail = lastFailureMessage?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                        "Confirmed $acknowledgedCount record(s); $conflictCount conflict(s) quarantined without altering local ledger data$detail."
                    }
                    failedRetryableCount > 0 -> {
                        val detail = lastFailureMessage?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                        "Confirmed $acknowledgedCount record(s); $failedRetryableCount failed and remain queued for safe retry$detail."
                    }
                    cappedRetryCount > 0 || deferredCount > 0 -> {
                        "Confirmed $acknowledgedCount record(s); $deferredCount deferred and $cappedRetryCount awaiting manual retry."
                    }
                    else -> {
                        "Backend confirmed $acknowledgedCount ledger record(s)."
                    }
                }

                Result.success(
                    SyncBatchSummary(
                        backendConfigured = backendConfigured,
                        isOffline = isOffline,
                        attemptedCount = attemptedCount,
                        acknowledgedCount = acknowledgedCount,
                        duplicateAcknowledgedCount = duplicateAcknowledgedCount,
                        failedRetryableCount = failedRetryableCount,
                        remainingPendingCount = remainingCount,
                        lastFailureReason = lastFailureReason,
                        message = summaryMessage,
                        conflictCount = conflictCount,
                        ownershipBlocked = ownershipBlocked,
                        deferredCount = deferredCount,
                        cappedRetryCount = cappedRetryCount
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun processPendingSyncQueue(): Result<Int> {
        val summaryResult = syncPendingQueue()
        return summaryResult.fold(
            onSuccess = { summary ->
                if (summary.backendConfigured &&
                    !summary.isOffline &&
                    !summary.ownershipBlocked &&
                    summary.failedRetryableCount == 0 &&
                    summary.conflictCount == 0 &&
                    summary.deferredCount == 0 &&
                    summary.cappedRetryCount == 0
                ) {
                    Result.success(summary.acknowledgedCount)
                } else {
                    Result.failure(IllegalStateException(summary.message))
                }
            },
            onFailure = { Result.failure(it) }
        )
    }

    override suspend fun pullCloudUpdates(): Result<SyncPullSummary> {
        return try {
            syncMutex.withLock {
                val coordinator = pullPersistenceCoordinator
                if (!remotePullGateway.isConfigured || coordinator == null) {
                    val currentCursor = coordinator?.getLastPullSyncSeq()
                        ?: dao.getSyncMetadata()?.lastPullSyncSeq ?: 0L
                    return@withLock Result.success(
                        SyncPullSummary(
                            backendConfigured = false,
                            isOffline = false,
                            newPullCursorSyncSeq = currentCursor,
                            message = "Cloud pull sync backend is not configured. Ledger records remain safely saved locally."
                        )
                    )
                }

                val currentCursor = coordinator.getLastPullSyncSeq()
                when (val pullResult = remotePullGateway.pullUpdates(afterSyncSeq = currentCursor)) {
                    is RemotePullResult.BackendNotConfigured -> Result.success(
                        SyncPullSummary(
                            backendConfigured = false,
                            isOffline = false,
                            newPullCursorSyncSeq = currentCursor,
                            message = pullResult.reason
                        )
                    )

                    is RemotePullResult.Offline -> Result.success(
                        SyncPullSummary(
                            backendConfigured = true,
                            isOffline = true,
                            newPullCursorSyncSeq = currentCursor,
                            lastFailureReason = SyncFailureReason.OFFLINE_OR_NETWORK,
                            message = pullResult.reason
                        )
                    )

                    is RemotePullResult.OwnershipBlocked -> Result.success(
                        SyncPullSummary(
                            backendConfigured = true,
                            isOffline = false,
                            ownershipBlocked = true,
                            newPullCursorSyncSeq = currentCursor,
                            lastFailureReason = SyncFailureReason.MERCHANT_OWNERSHIP_BLOCKED,
                            message = pullResult.reason
                        )
                    )

                    is RemotePullResult.RetryableFailure -> Result.success(
                        SyncPullSummary(
                            backendConfigured = true,
                            isOffline = false,
                            newPullCursorSyncSeq = currentCursor,
                            lastFailureReason = pullResult.reason,
                            message = pullResult.message
                        )
                    )

                    is RemotePullResult.Success -> {
                        val applied = coordinator.applyPullSnapshotTransactional(pullResult)
                        val msg = buildString {
                            append(
                                "Pulled ${applied.appliedAccountCount} account(s), " +
                                    "${applied.appliedTransactionCount} transaction(s), " +
                                    "${applied.appliedAuditLogCount} audit record(s)."
                            )
                            if (applied.reconciledConflictCount > 0) {
                                append(" Reconciled ${applied.reconciledConflictCount} conflict(s) with authoritative cloud data.")
                            }
                            if (applied.remainingConflictCount > 0) {
                                append(" ${applied.remainingConflictCount} conflict(s) remain quarantined.")
                            }
                        }
                        Result.success(
                            SyncPullSummary(
                                backendConfigured = true,
                                isOffline = false,
                                pulledAccountCount = applied.appliedAccountCount,
                                pulledTransactionCount = applied.appliedTransactionCount,
                                pulledAuditLogCount = applied.appliedAuditLogCount,
                                reconciledConflictCount = applied.reconciledConflictCount,
                                remainingConflictCount = applied.remainingConflictCount,
                                newPullCursorSyncSeq = applied.newPullCursorSyncSeq,
                                message = msg
                            )
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private sealed interface ParentDependencyState {
        data object Ready : ParentDependencyState
        data class Deferred(val reason: String) : ParentDependencyState
        data class MissingLocalParent(val reason: String) : ParentDependencyState
    }

    private suspend fun evaluateParentDependencies(item: SyncQueueEntity): ParentDependencyState {
        return when (item.entityType) {
            "ACCOUNT" -> ParentDependencyState.Ready

            "TRANSACTION" -> {
                val accountId = OutboxPayloadCodec.decodeTransaction(item.payloadJson)
                    .getOrNull()?.accountId
                    ?: dao.getTransactionById(item.entityId)?.accountId
                    ?: return ParentDependencyState.MissingLocalParent(
                        "Transaction '${item.entityId}' has no resolvable local parent account."
                    )
                checkAccountParentSynced(accountId)
            }

            "TRANSACTION_CORRECTION" -> {
                val decoded = OutboxPayloadCodec.decodeCorrection(item.payloadJson).getOrNull()
                val localCorr = if (decoded == null) dao.getTransactionById(item.entityId) else null
                val accountId = decoded?.accountId ?: localCorr?.accountId
                    ?: return ParentDependencyState.MissingLocalParent(
                        "Correction '${item.entityId}' has no resolvable local parent account."
                    )
                val originalTxId = decoded?.originalTransactionId
                    ?: localCorr?.correctsTransactionId
                    ?: OutboxPayloadCodec.extractOriginalTransactionIdOrNull(item.payloadJson)
                    ?: return ParentDependencyState.MissingLocalParent(
                        "Correction '${item.entityId}' has no resolvable original transaction."
                    )

                val accountState = checkAccountParentSynced(accountId)
                if (accountState !is ParentDependencyState.Ready) {
                    return accountState
                }
                checkTransactionParentSynced(originalTxId)
            }

            else -> ParentDependencyState.Ready
        }
    }

    /**
     * Verifies BOTH local existence AND positive server-sync evidence for a parent account.
     * Never allows a child record to push merely because the parent's queue row is absent.
     */
    private suspend fun checkAccountParentSynced(accountId: String): ParentDependencyState {
        val account = dao.getAccountById(accountId)
            ?: return ParentDependencyState.MissingLocalParent(
                "Parent account '$accountId' does not exist locally."
            )
        val parentQueue = findQueueEntry(entityType = "ACCOUNT", entityId = accountId)
        if (parentQueue != null && parentQueue.status != SyncStatus.SYNCED.name) {
            return ParentDependencyState.Deferred(
                "Parent account '$accountId' is ${parentQueue.status}."
            )
        }
        val hasPositiveSyncEvidence =
            (parentQueue != null &&
                parentQueue.status == SyncStatus.SYNCED.name &&
                !parentQueue.serverReceiptId.isNullOrBlank()) ||
                (account.serverSyncSeq != null && account.serverSyncSeq > 0L) ||
                account.syncStatus == SyncStatus.SYNCED.name

        return if (hasPositiveSyncEvidence) {
            ParentDependencyState.Ready
        } else {
            ParentDependencyState.Deferred(
                "Parent account '$accountId' has no verified server synchronization evidence."
            )
        }
    }

    /**
     * Verifies BOTH local existence AND positive server-sync evidence for an original transaction
     * referenced by a `TRANSACTION_CORRECTION`.
     *
     * Note: creating a local correction transitions the original row's `syncStatus` to `'PENDING'`
     * via `markTransactionReversed`, so positive evidence includes a `SYNCED` queue entry with a
     * non-blank `serverReceiptId` OR a positive `serverSyncSeq` on the original transaction row.
     */
    private suspend fun checkTransactionParentSynced(transactionId: String): ParentDependencyState {
        val originalTx = dao.getTransactionById(transactionId)
            ?: return ParentDependencyState.MissingLocalParent(
                "Original transaction '$transactionId' does not exist locally."
            )
        val parentQueue = findQueueEntry(entityType = "TRANSACTION", entityId = transactionId)
        if (parentQueue != null && parentQueue.status != SyncStatus.SYNCED.name) {
            return ParentDependencyState.Deferred(
                "Original transaction '$transactionId' is ${parentQueue.status}."
            )
        }
        val hasPositiveSyncEvidence =
            (parentQueue != null &&
                parentQueue.status == SyncStatus.SYNCED.name &&
                !parentQueue.serverReceiptId.isNullOrBlank()) ||
                (originalTx.serverSyncSeq != null && originalTx.serverSyncSeq > 0L) ||
                originalTx.syncStatus == SyncStatus.SYNCED.name

        return if (hasPositiveSyncEvidence) {
            ParentDependencyState.Ready
        } else {
            ParentDependencyState.Deferred(
                "Original transaction '$transactionId' has no verified server synchronization evidence."
            )
        }
    }

    private suspend fun hasAllReferencedLocalParents(item: SyncQueueEntity): Boolean {
        return when (item.entityType) {
            "TRANSACTION" -> {
                val accountId = OutboxPayloadCodec.decodeTransaction(item.payloadJson)
                    .getOrNull()?.accountId
                    ?: dao.getTransactionById(item.entityId)?.accountId
                    ?: return false
                dao.getAccountById(accountId) != null
            }
            "TRANSACTION_CORRECTION" -> {
                val decoded = OutboxPayloadCodec.decodeCorrection(item.payloadJson).getOrNull()
                val localCorr = if (decoded == null) dao.getTransactionById(item.entityId) else null
                val accountId = decoded?.accountId ?: localCorr?.accountId ?: return false
                val originalTxId = decoded?.originalTransactionId
                    ?: localCorr?.correctsTransactionId
                    ?: OutboxPayloadCodec.extractOriginalTransactionIdOrNull(item.payloadJson)
                    ?: return false
                dao.getAccountById(accountId) != null && dao.getTransactionById(originalTxId) != null
            }
            else -> true
        }
    }

    private suspend fun findQueueEntry(entityType: String, entityId: String): SyncQueueEntity? {
        val persistenceDao = syncPersistenceDao
        if (persistenceDao != null) {
            return persistenceDao.getSyncQueueEntryForEntity(entityType = entityType, entityId = entityId)
        }
        return dao.observeSyncQueue().first()
            .firstOrNull { it.entityType == entityType && it.entityId == entityId }
    }

    private fun extractRelatedTransactionId(entityType: String, payloadJson: String): String? {
        if (entityType != "TRANSACTION_CORRECTION") return null
        return OutboxPayloadCodec.extractOriginalTransactionIdOrNull(payloadJson)
    }

    override suspend fun seedDevelopmentDemoData(isDebugBuild: Boolean): Result<Int> {
        if (!isDebugBuild) {
            return Result.failure(
                IllegalStateException("Demo data seeding is disabled in production builds.")
            )
        }
        val existing = dao.getAllAccountsList()
        if (existing.isNotEmpty()) {
            return Result.failure(
                IllegalStateException("Cannot load demo data into a ledger that already contains accounts.")
            )
        }

        val now = clock()
        val oneDayMs = 24 * 60 * 60 * 1000L
        var createdAccounts = 0

        // Page 1: Ravi Kumar (Sample Customer — Dev Only)
        val raviResult = createAccount(
            name = "Ravi Kumar",
            phoneNumber = "9848012345",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = FinancialCalculator.rupeesToPaise(250),
            villageOrNotes = "Gandhi Nagar, Gali No. 3"
        )
        raviResult.getOrNull()?.let { ravi ->
            createdAccounts++
            recordConfirmedTransaction(
                accountId = ravi.id,
                idempotencyKey = "dev_seed_ravi_1",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = FinancialCalculator.rupeesToPaise(500),
                itemDescription = "Aashirvaad Atta 10kg & Toor Dal 2kg",
                transactionDateEpochMs = now - (3 * oneDayMs),
                isBackdated = true,
                voiceTranscript = "Ravi ki account mein 500 rupees udhaar likho"
            )
            recordConfirmedTransaction(
                accountId = ravi.id,
                idempotencyKey = "dev_seed_ravi_2",
                type = TransactionType.PAYMENT_RECEIVED,
                amountPaise = FinancialCalculator.rupeesToPaise(200),
                itemDescription = "Cash Jama at shop counter",
                transactionDateEpochMs = now - oneDayMs,
                isBackdated = true,
                voiceTranscript = "Ravi paid 200 rupees"
            )
        }

        // Page 2: Ravi Traders (Sample Supplier — Dev Only)
        val supplierResult = createAccount(
            name = "Ravi Traders",
            phoneNumber = "9849098765",
            accountType = AccountType.SUPPLIER,
            openingBalancePaise = 0L,
            villageOrNotes = "Grain Market Yard, Wholesale"
        )
        supplierResult.getOrNull()?.let { traders ->
            createdAccounts++
            recordConfirmedTransaction(
                accountId = traders.id,
                idempotencyKey = "dev_seed_traders_1",
                type = TransactionType.SUPPLIER_PURCHASE,
                amountPaise = FinancialCalculator.rupeesToPaise(5000),
                itemDescription = "Sona Masoori Rice 5 Bags (25kg each)",
                transactionDateEpochMs = now - (2 * oneDayMs),
                isBackdated = true,
                voiceTranscript = "Ravi Traders se 5000 rupees ka rice kharida"
            )
            recordConfirmedTransaction(
                accountId = traders.id,
                idempotencyKey = "dev_seed_traders_2",
                type = TransactionType.SUPPLIER_PAYMENT,
                amountPaise = FinancialCalculator.rupeesToPaise(2000),
                itemDescription = "Part payment by Cash/UPI",
                transactionDateEpochMs = now - (oneDayMs / 2),
                isBackdated = false,
                voiceTranscript = "Paid Ravi Traders 2000 rupees"
            )
        }

        // Page 3: Lakshmi Devi (Sample Customer — Dev Only)
        val lakshmiResult = createAccount(
            name = "Lakshmi Devi",
            phoneNumber = "9908112233",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 0L,
            villageOrNotes = "Near Hanuman Temple"
        )
        lakshmiResult.getOrNull()?.let { lakshmi ->
            createdAccounts++
            recordConfirmedTransaction(
                accountId = lakshmi.id,
                idempotencyKey = "dev_seed_lakshmi_1",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = FinancialCalculator.rupeesToPaise(340, 50),
                itemDescription = "Sunflower Oil 2L, Sugar 2kg, Tea Powder",
                transactionDateEpochMs = now - oneDayMs,
                isBackdated = true,
                voiceTranscript = "Lakshmi khata lo 340 rupees 50 paise udhaar"
            )
        }

        // Page 4: Annapurna Agencies (Sample Supplier — Dev Only)
        val annapurnaResult = createAccount(
            name = "Annapurna Agencies",
            phoneNumber = "9440155667",
            accountType = AccountType.SUPPLIER,
            openingBalancePaise = FinancialCalculator.rupeesToPaise(1500),
            villageOrNotes = "Kirana Mandi Road"
        )
        annapurnaResult.getOrNull()?.let { annapurna ->
            createdAccounts++
            recordConfirmedTransaction(
                accountId = annapurna.id,
                idempotencyKey = "dev_seed_annapurna_1",
                type = TransactionType.SUPPLIER_PURCHASE,
                amountPaise = FinancialCalculator.rupeesToPaise(3200),
                itemDescription = "Spices, Haldi, Mirchi & Groundnut cartons",
                transactionDateEpochMs = now - oneDayMs,
                isBackdated = true,
                voiceTranscript = null
            )
        }

        return Result.success(createdAccounts)
    }
}
