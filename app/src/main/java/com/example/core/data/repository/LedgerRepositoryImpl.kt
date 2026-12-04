package com.example.core.data.repository

import com.example.core.data.local.AccountEntity
import com.example.core.data.local.AuditLogEntity
import com.example.core.data.local.SimpbookDao
import com.example.core.data.local.SyncQueueEntity
import com.example.core.data.local.TransactionEntity
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.repository.LedgerRepository
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncGateway
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncUploadRequest
import com.shivapeddi.simpbook.core.domain.sync.SyncBatchSummary
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncStateMachine
import com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemoteSyncGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Production implementation of [LedgerRepository] backed by Room SQLite with atomic `@Transaction`
 * guarantees, idempotency protection, audit trail logging, and truthful offline-first sync.
 */
class LedgerRepositoryImpl(
    private val dao: SimpbookDao,
    private val remoteSyncGateway: RemoteSyncGateway = UnconfiguredRemoteSyncGateway(),
    private val clock: () -> Long = { System.currentTimeMillis() }
) : LedgerRepository {

    private val syncMutex = Mutex()

    override fun observeAllAccounts(): Flow<List<LedgerAccount>> =
        dao.observeAllAccounts().map { list -> list.map { it.toDomain() } }

    override fun observeTransactionsForAccount(accountId: String): Flow<List<LedgerTransaction>> =
        dao.observeTransactionsForAccount(accountId).map { list -> list.map { it.toDomain() } }

    override fun observeAllTransactions(): Flow<List<LedgerTransaction>> =
        dao.observeAllTransactions().map { list -> list.map { it.toDomain() } }

    override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntry>> =
        dao.observeAuditLogsForAccount(accountId).map { list -> list.map { it.toDomain() } }

    override fun observeSyncQueue(): Flow<List<SyncQueueEntry>> =
        dao.observeSyncQueue().map { list -> list.map { it.toDomain() } }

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

            val now = clock()
            val nextPageNumber = dao.getMaxPageNumber() + 1
            val accountId = "acc_${UUID.randomUUID()}"

            val account = LedgerAccount(
                id = accountId,
                pageNumber = nextPageNumber,
                name = trimmedName,
                phoneNumber = phoneNumber.trim(),
                accountType = accountType,
                openingBalancePaise = openingBalancePaise,
                villageOrNotes = villageOrNotes.trim(),
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
                syncStatus = SyncStatus.PENDING
            )

            val payloadJson = encodeJsonObject(
                "id" to account.id,
                "pageNumber" to account.pageNumber,
                "name" to account.name,
                "accountType" to account.accountType.name,
                "openingBalancePaise" to account.openingBalancePaise,
                "createdAtEpochMs" to account.createdAtEpochMs
            )

            val syncEntry = SyncQueueEntity(
                id = "sync_${UUID.randomUUID()}",
                entityType = "ACCOUNT",
                entityId = account.id,
                idempotencyKey = "acc_create_${account.id}",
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

            val payloadJson = encodeJsonObject(
                "id" to transaction.id,
                "idempotencyKey" to transaction.idempotencyKey,
                "accountId" to transaction.accountId,
                "type" to transaction.type.name,
                "amountPaise" to transaction.amountPaise,
                "itemDescription" to transaction.itemDescription,
                "transactionDateEpochMs" to transaction.transactionDateEpochMs,
                "isBackdated" to transaction.isBackdated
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

            val payloadJson = encodeJsonObject(
                "id" to correctionTx.id,
                "idempotencyKey" to correctionTx.idempotencyKey,
                "correctsTransactionId" to originalTransactionId,
                "accountId" to correctionTx.accountId,
                "type" to correctionTx.type.name,
                "amountPaise" to correctionTx.amountPaise,
                "correctionReason" to trimmedReason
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

    override suspend fun syncPendingQueue(): Result<SyncBatchSummary> {
        return try {
            syncMutex.withLock {
                val pending = dao.getPendingSyncQueue()

                // Never fabricate SYNCED status when no remote backend is configured.
                if (!remoteSyncGateway.isConfigured) {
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
                var attemptedCount = 0
                var acknowledgedCount = 0
                var duplicateAcknowledgedCount = 0
                var failedRetryableCount = 0
                var lastFailureReason: SyncFailureReason? = null
                var lastFailureMessage: String? = null

                for (item in pending) {
                    val currentStatus = SyncStatus.entries.firstOrNull { it.name == item.status }
                        ?: SyncStatus.PENDING
                    val request = RemoteSyncUploadRequest(
                        queueEntryId = item.id,
                        entityType = item.entityType,
                        entityId = item.entityId,
                        idempotencyKey = item.idempotencyKey,
                        payloadJson = item.payloadJson,
                        attemptNumber = item.retryCount + 1,
                        createdAtEpochMs = item.createdAtEpochMs
                    )

                    val ackResult = try {
                        remoteSyncGateway.upload(request)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        RemoteSyncAckResult.RetryableFailure(
                            reason = SyncFailureReason.UNKNOWN_ERROR,
                            message = e.message ?: "Unexpected sync upload failure."
                        )
                    }

                    val transition = SyncStateMachine.evaluateOutcome(
                        request = request,
                        currentStatus = currentStatus,
                        currentRetryCount = item.retryCount,
                        result = ackResult
                    )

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
                                if (transition.wasDuplicateAck) {
                                    duplicateAcknowledgedCount++
                                }
                            } else {
                                failedRetryableCount++
                                lastFailureReason = transition.failureReason
                                lastFailureMessage = "Backend returned an invalid acknowledgement receipt."
                            }
                        }
                        is RemoteSyncAckResult.RetryableFailure -> {
                            attemptedCount++
                            failedRetryableCount++
                            lastFailureReason = ackResult.reason
                            lastFailureMessage = ackResult.message
                        }
                    }

                    if (transition.shouldPersistUpdate) {
                        val now = clock()
                        val relatedTransactionId = extractRelatedTransactionId(
                            entityType = item.entityType,
                            payloadJson = item.payloadJson
                        )
                        dao.applySyncOutcomeTransactional(
                            queueEntryId = item.id,
                            entityType = item.entityType,
                            entityId = item.entityId,
                            relatedTransactionId = relatedTransactionId,
                            newStatus = transition.newStatus.name,
                            retryCount = transition.newRetryCount,
                            lastAttemptEpochMs = now
                        )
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
                    isOffline -> {
                        "Device is offline. $remainingCount record(s) remain safely queued locally."
                    }
                    failedRetryableCount > 0 -> {
                        val detail = lastFailureMessage?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                        "Confirmed $acknowledgedCount record(s); $failedRetryableCount failed and remain queued for safe retry$detail."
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
                        message = summaryMessage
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
                if (summary.backendConfigured && !summary.isOffline && summary.failedRetryableCount == 0) {
                    Result.success(summary.acknowledgedCount)
                } else {
                    Result.failure(IllegalStateException(summary.message))
                }
            },
            onFailure = { Result.failure(it) }
        )
    }

    private fun extractRelatedTransactionId(entityType: String, payloadJson: String): String? {
        if (entityType != "TRANSACTION_CORRECTION") return null
        return extractJsonStringField(payloadJson, "correctsTransactionId")
    }

    private fun encodeJsonObject(vararg fields: Pair<String, Any?>): String {
        val sb = StringBuilder()
        sb.append('{')
        fields.forEachIndexed { index, (key, value) ->
            if (index > 0) sb.append(',')
            sb.append('"').append(escapeJsonString(key)).append("\":")
            when (value) {
                null -> sb.append("null")
                is Number, is Boolean -> sb.append(value.toString())
                else -> sb.append('"').append(escapeJsonString(value.toString())).append('"')
            }
        }
        sb.append('}')
        return sb.toString()
    }

    private fun escapeJsonString(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun extractJsonStringField(json: String, fieldName: String): String? {
        val keyToken = "\"${escapeJsonString(fieldName)}\""
        val keyIndex = json.indexOf(keyToken)
        if (keyIndex < 0) return null
        val colonIndex = json.indexOf(':', startIndex = keyIndex + keyToken.length)
        if (colonIndex < 0) return null
        var i = colonIndex + 1
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != '"') return null
        i++ // skip opening quote
        val sb = StringBuilder()
        while (i < json.length) {
            val ch = json[i]
            if (ch == '\\' && i + 1 < json.length) {
                when (val escaped = json[i + 1]) {
                    '"', '\\', '/' -> sb.append(escaped)
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    else -> sb.append(escaped)
                }
                i += 2
            } else if (ch == '"') {
                return sb.toString().takeIf { it.isNotBlank() }
            } else {
                sb.append(ch)
                i++
            }
        }
        return null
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
