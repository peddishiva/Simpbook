package com.example.core.data.local

import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudAccount
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudTransaction
import com.shivapeddi.simpbook.core.domain.sync.RemotePullResult

/**
 * Pure transactional applier executing inside [SimpbookPullPersistenceDao.applyPullSnapshotTransactional].
 *
 * Ensures atomicity, merchant ownership consistency, parent dependency integrity, `UNIQUE(pageNumber)`
 * collision resolution, and non-destructive `40901` correction reconciliation without losing pending
 * local transactions or audit history.
 */
internal object PullSnapshotApplier {

    suspend fun apply(
        dao: SimpbookPullPersistenceDao,
        snapshot: RemotePullResult.Success
    ): PullApplyOutcome {
        dao.insertSyncMetadataIfAbsent(SyncMetadataEntity(id = SyncMetadataEntity.SINGLETON_ID))
        val metadata = dao.getSyncMetadata()
            ?: throw IllegalStateException("Sync metadata singleton row is missing.")

        if (metadata.linkedMerchantId != snapshot.expectedMerchantId) {
            throw IllegalStateException(
                "Merchant ownership mismatch during pull persistence (expected '${snapshot.expectedMerchantId}', linked '${metadata.linkedMerchantId}')."
            )
        }
        if (!metadata.syncBlockedReason.isNullOrBlank()) {
            throw IllegalStateException(
                "Cloud sync is blocked (${metadata.syncBlockedReason}); aborting pull persistence."
            )
        }

        val dedupAccounts = deduplicateByIdKeepLatestSeq(snapshot.accounts, { it.id }, { it.syncSeq })
        val dedupTransactions = deduplicateByIdKeepLatestSeq(snapshot.transactions, { it.id }, { it.syncSeq })
        val dedupAuditLogs = deduplicateByIdKeepLatestSeq(snapshot.auditLogs, { it.id }, { it.syncSeq })

        validateMerchantOwnership(dedupAccounts, dedupTransactions, dedupAuditLogs, snapshot.expectedMerchantId)

        val queueEntries = dao.getAllSyncQueueEntries()
        val localAccounts = dao.getAllAccounts().associateBy { it.id }.toMutableMap()
        val localTransactions = dao.getAllTransactions().associateBy { it.id }.toMutableMap()
        val localAuditLogs = dao.getAllAuditLogs().associateBy { it.id }.toMutableMap()

        val pulledTxById = dedupTransactions.associateBy { it.id }
        validateParentDependencies(
            localAccounts = localAccounts,
            localTransactions = localTransactions,
            dedupAccounts = dedupAccounts,
            dedupTransactions = dedupTransactions,
            dedupAuditLogs = dedupAuditLogs
        )

        applyAccounts(
            dao = dao,
            dedupAccounts = dedupAccounts,
            localAccounts = localAccounts,
            queueEntries = queueEntries,
            fetchedAtEpochMs = snapshot.fetchedAtEpochMs
        )

        val txOutcome = applyTransactionsAndReconcile(
            dao = dao,
            dedupTransactions = dedupTransactions,
            pulledTxById = pulledTxById,
            localTransactions = localTransactions,
            localAuditLogs = localAuditLogs,
            queueEntries = queueEntries,
            fetchedAtEpochMs = snapshot.fetchedAtEpochMs
        )

        var appliedAuditCount = 0
        for (cloudAudit in dedupAuditLogs) {
            val existingAudit = localAuditLogs[cloudAudit.id]
            if (existingAudit == null) {
                val newAudit = AuditLogEntity(
                    id = cloudAudit.id,
                    accountId = cloudAudit.accountId,
                    transactionId = cloudAudit.transactionId,
                    actionType = cloudAudit.actionType,
                    summary = cloudAudit.summary,
                    previousAmountPaise = cloudAudit.previousAmountPaise,
                    newAmountPaise = cloudAudit.newAmountPaise,
                    timestampEpochMs = cloudAudit.timestampEpochMs,
                    serverSyncSeq = cloudAudit.syncSeq
                )
                dao.insertAuditLogIfAbsent(newAudit)
                localAuditLogs[newAudit.id] = newAudit
                appliedAuditCount++
            } else {
                val mergedSeq = maxSeq(existingAudit.serverSyncSeq, cloudAudit.syncSeq)
                if (mergedSeq != null && mergedSeq != existingAudit.serverSyncSeq) {
                    dao.updateAuditLogSyncSeq(existingAudit.id, mergedSeq)
                    localAuditLogs[existingAudit.id] = existingAudit.copy(serverSyncSeq = mergedSeq)
                }
            }
        }

        val nextCursorSeq = maxOf(metadata.lastPullSyncSeq, snapshot.nextCursorSyncSeq)
        dao.updatePullSyncCursor(
            lastPullSyncSeq = nextCursorSeq,
            pullEpochMs = snapshot.fetchedAtEpochMs
        )

        val remainingConflicts = localTransactions.values.count { it.syncStatus == SyncStatus.CONFLICT.name } +
            localAccounts.values.count { it.syncStatus == SyncStatus.CONFLICT.name }

        return PullApplyOutcome(
            appliedAccountCount = dedupAccounts.size,
            appliedTransactionCount = txOutcome.appliedCount,
            appliedAuditLogCount = appliedAuditCount,
            reconciledConflictCount = txOutcome.reconciledConflictCount,
            remainingConflictCount = remainingConflicts,
            newPullCursorSyncSeq = nextCursorSeq
        )
    }

    private fun validateMerchantOwnership(
        accounts: List<PulledCloudAccount>,
        transactions: List<PulledCloudTransaction>,
        auditLogs: List<com.shivapeddi.simpbook.core.domain.sync.PulledCloudAuditLog>,
        expectedMerchantId: String
    ) {
        for (acc in accounts) {
            if (acc.merchantId != null && acc.merchantId != expectedMerchantId) {
                throw IllegalStateException("Incoming account '${acc.id}' belongs to another merchant.")
            }
        }
        for (tx in transactions) {
            if (tx.merchantId != null && tx.merchantId != expectedMerchantId) {
                throw IllegalStateException("Incoming transaction '${tx.id}' belongs to another merchant.")
            }
        }
        for (audit in auditLogs) {
            if (audit.merchantId != null && audit.merchantId != expectedMerchantId) {
                throw IllegalStateException("Incoming audit log '${audit.id}' belongs to another merchant.")
            }
        }
    }

    private fun validateParentDependencies(
        localAccounts: Map<String, AccountEntity>,
        localTransactions: Map<String, TransactionEntity>,
        dedupAccounts: List<PulledCloudAccount>,
        dedupTransactions: List<PulledCloudTransaction>,
        dedupAuditLogs: List<com.shivapeddi.simpbook.core.domain.sync.PulledCloudAuditLog>
    ) {
        val availableAccountIds = HashSet<String>(localAccounts.size + dedupAccounts.size)
        availableAccountIds.addAll(localAccounts.keys)
        dedupAccounts.forEach { availableAccountIds.add(it.id) }

        val availableTxAccountIds = HashMap<String, String>(localTransactions.size + dedupTransactions.size)
        localTransactions.values.forEach { availableTxAccountIds[it.id] = it.accountId }
        dedupTransactions.forEach { availableTxAccountIds[it.id] = it.accountId }

        for (tx in dedupTransactions) {
            if (tx.accountId !in availableAccountIds) {
                throw IllegalStateException(
                    "Pulled transaction '${tx.id}' references missing parent account '${tx.accountId}'."
                )
            }
            val origId = tx.correctsTransactionId
            if (origId != null) {
                if (origId == tx.id) {
                    throw IllegalStateException("Transaction '${tx.id}' cannot correct itself.")
                }
                val origAccountId = availableTxAccountIds[origId]
                    ?: throw IllegalStateException(
                        "Pulled correction '${tx.id}' references missing original transaction '$origId'."
                    )
                if (origAccountId != tx.accountId) {
                    throw IllegalStateException(
                        "Pulled correction '${tx.id}' accountId mismatch vs original transaction '$origId'."
                    )
                }
            }
        }
        for (audit in dedupAuditLogs) {
            if (audit.accountId !in availableAccountIds) {
                throw IllegalStateException(
                    "Pulled audit log '${audit.id}' references missing parent account '${audit.accountId}'."
                )
            }
            val txAccountId = availableTxAccountIds[audit.transactionId]
                ?: throw IllegalStateException(
                    "Pulled audit log '${audit.id}' references missing transaction '${audit.transactionId}'."
                )
            if (txAccountId != audit.accountId) {
                throw IllegalStateException(
                    "Pulled audit log '${audit.id}' accountId mismatch vs transaction '${audit.transactionId}'."
                )
            }
        }
    }

    private suspend fun applyAccounts(
        dao: SimpbookPullPersistenceDao,
        dedupAccounts: List<PulledCloudAccount>,
        localAccounts: MutableMap<String, AccountEntity>,
        queueEntries: List<SyncQueueEntity>,
        fetchedAtEpochMs: Long
    ) {
        if (dedupAccounts.isEmpty()) return

        val pulledById = dedupAccounts.associateBy { it.id }
        val targetMergedAccounts = LinkedHashMap<String, AccountEntity>(dedupAccounts.size)

        for (cloudAcc in dedupAccounts) {
            val existingById = localAccounts[cloudAcc.id]
            val existingByIdem = localAccounts.values.firstOrNull {
                it.idempotencyKey == cloudAcc.idempotencyKey && it.id != cloudAcc.id
            }
            if (existingByIdem != null) {
                val conflicted = existingByIdem.copy(syncStatus = SyncStatus.CONFLICT.name)
                dao.upsertAccount(conflicted)
                localAccounts[conflicted.id] = conflicted
                markMatchingQueueConflict(
                    dao = dao,
                    queueEntries = queueEntries,
                    entityType = "ACCOUNT",
                    entityId = existingByIdem.id,
                    message = "40903|Account idempotency key collides with cloud account ${cloudAcc.id}",
                    attemptMs = fetchedAtEpochMs
                )
                continue
            }

            if (existingById != null) {
                val coreMismatch = existingById.name != cloudAcc.name ||
                    existingById.accountType != cloudAcc.accountType.name ||
                    existingById.openingBalancePaise != cloudAcc.openingBalancePaise ||
                    existingById.createdAtEpochMs != cloudAcc.createdAtEpochMs
                if (coreMismatch && existingById.syncStatus != SyncStatus.SYNCED.name) {
                    val conflicted = existingById.copy(syncStatus = SyncStatus.CONFLICT.name)
                    dao.upsertAccount(conflicted)
                    localAccounts[conflicted.id] = conflicted
                    markMatchingQueueConflict(
                        dao = dao,
                        queueEntries = queueEntries,
                        entityType = "ACCOUNT",
                        entityId = existingById.id,
                        message = "CONFLICT|Cloud account ${cloudAcc.id} differs from pending local account",
                        attemptMs = fetchedAtEpochMs
                    )
                    continue
                }
                val merged = existingById.copy(
                    idempotencyKey = cloudAcc.idempotencyKey,
                    pageNumber = cloudAcc.pageNumber,
                    name = cloudAcc.name,
                    accountType = cloudAcc.accountType.name,
                    openingBalancePaise = cloudAcc.openingBalancePaise,
                    villageOrNotes = cloudAcc.villageOrNotes.ifEmpty { existingById.villageOrNotes },
                    updatedAtEpochMs = maxOf(existingById.updatedAtEpochMs, cloudAcc.updatedAtEpochMs),
                    syncStatus = SyncStatus.SYNCED.name,
                    serverSyncSeq = maxSeq(existingById.serverSyncSeq, cloudAcc.syncSeq)
                )
                targetMergedAccounts[merged.id] = merged
            } else {
                val newAcc = AccountEntity(
                    id = cloudAcc.id,
                    pageNumber = cloudAcc.pageNumber,
                    name = cloudAcc.name,
                    phoneNumber = "",
                    accountType = cloudAcc.accountType.name,
                    openingBalancePaise = cloudAcc.openingBalancePaise,
                    villageOrNotes = cloudAcc.villageOrNotes,
                    createdAtEpochMs = cloudAcc.createdAtEpochMs,
                    updatedAtEpochMs = cloudAcc.updatedAtEpochMs,
                    syncStatus = SyncStatus.SYNCED.name,
                    idempotencyKey = cloudAcc.idempotencyKey,
                    serverSyncSeq = cloudAcc.syncSeq
                )
                targetMergedAccounts[newAcc.id] = newAcc
            }
        }

        val reservedPages = HashSet<Int>()
        val pageUpdatesNeeded = LinkedHashMap<String, Int>()
        for (merged in targetMergedAccounts.values) {
            if (!reservedPages.add(merged.pageNumber)) {
                throw IllegalStateException(
                    "Duplicate server pageNumber ${merged.pageNumber} in pulled account batch."
                )
            }
        }
        // Include every local account not being merged (including quarantined conflictIds) so that
        // any conflicted account whose pageNumber is claimed by a valid merged cloud account receives
        // a valid positive replacement page, while uncollided accounts keep their existing positive page.
        val remainingLocal = localAccounts.values.filter {
            it.id !in targetMergedAccounts
        }
        for (local in remainingLocal) {
            if (local.pageNumber > 0 && !reservedPages.contains(local.pageNumber)) {
                reservedPages.add(local.pageNumber)
            } else {
                var candidate = maxOf(
                    reservedPages.maxOrNull() ?: 0,
                    localAccounts.values.maxOfOrNull { it.pageNumber } ?: 0
                ) + 1
                while (reservedPages.contains(candidate)) {
                    candidate++
                }
                reservedPages.add(candidate)
                pageUpdatesNeeded[local.id] = candidate
            }
        }

        // Only move accounts to a temporary negative page if they have a guaranteed positive
        // destination page in targetMergedAccounts or pageUpdatesNeeded; never strand a row at < 1.
        val usedTempPages = HashSet<Int>()
        var tempPage = -1
        for ((id, oldAcc) in localAccounts) {
            val newPage = targetMergedAccounts[id]?.pageNumber ?: pageUpdatesNeeded[id]
            if (newPage != null && newPage != oldAcc.pageNumber) {
                while (localAccounts.values.any { it.pageNumber == tempPage } || !usedTempPages.add(tempPage)) {
                    tempPage--
                }
                dao.updateAccountPageNumber(id, tempPage)
                tempPage--
            }
        }

        for ((accId, accEntity) in targetMergedAccounts) {
            if (localAccounts.containsKey(accId)) {
                dao.upsertAccount(accEntity)
            } else {
                dao.insertAccount(accEntity)
            }
            localAccounts[accId] = accEntity
            val cloudSource = pulledById.getValue(accId)
            val matchingQueue = queueEntries.firstOrNull {
                it.entityType == "ACCOUNT" &&
                    it.entityId == accId &&
                    it.idempotencyKey == cloudSource.idempotencyKey &&
                    it.status != SyncStatus.SYNCED.name
            }
            if (matchingQueue != null) {
                dao.updateSyncQueueReconciliation(
                    id = matchingQueue.id,
                    status = SyncStatus.SYNCED.name,
                    lastAttemptEpochMs = fetchedAtEpochMs,
                    lastError = null,
                    serverReceiptId = cloudSource.serverReceiptId
                )
            }
        }

        for ((localId, assignedPage) in pageUpdatesNeeded) {
            dao.updateAccountPageNumber(localId, assignedPage)
            localAccounts[localId]?.let { prev ->
                localAccounts[localId] = prev.copy(pageNumber = assignedPage)
            }
        }

    }

    private data class TxApplyResult(
        val appliedCount: Int,
        val reconciledConflictCount: Int
    )

    private suspend fun applyTransactionsAndReconcile(
        dao: SimpbookPullPersistenceDao,
        dedupTransactions: List<PulledCloudTransaction>,
        pulledTxById: Map<String, PulledCloudTransaction>,
        localTransactions: MutableMap<String, TransactionEntity>,
        localAuditLogs: MutableMap<String, AuditLogEntity>,
        queueEntries: List<SyncQueueEntity>,
        fetchedAtEpochMs: Long
    ): TxApplyResult {
        var appliedCount = 0
        var reconciledConflictCount = 0
        val sortedCloudTxs = dedupTransactions.sortedWith(
            compareBy<PulledCloudTransaction> { it.syncSeq }.thenBy { it.id }
        )

        for (cloudTx in sortedCloudTxs) {
            val origTargetId = cloudTx.correctsTransactionId
            var blockedByDependentPayments = false
            if (origTargetId != null) {
                val competingLocalCorrections = localTransactions.values.filter { local ->
                    local.id != cloudTx.id &&
                        (local.correctsTransactionId == origTargetId ||
                            local.idempotencyKey == cloudTx.idempotencyKey)
                }
                for (localCorr in competingLocalCorrections) {
                    if (localCorr.syncStatus == SyncStatus.SYNCED.name) {
                        throw IllegalStateException(
                            "Conflicting already-synced local correction '${localCorr.id}' collides with cloud correction '${cloudTx.id}'."
                        )
                    }
                    val dependentPaymentCount = dao.countPaymentsForTransaction(localCorr.id)
                    if (dependentPaymentCount > 0) {
                        // Preserve the local transaction and all of its payment history without altering
                        // financial meaning (amount, type, or isReversedByCorrection). Quarantine via CONFLICT.
                        val conflictedLocal = localCorr.copy(syncStatus = SyncStatus.CONFLICT.name)
                        dao.updateTransactionSyncStatus(localCorr.id, SyncStatus.CONFLICT.name)
                        localTransactions[conflictedLocal.id] = conflictedLocal

                        val reviewAuditId = "audit_conflict_review_${cloudTx.id}_${localCorr.id}"
                        if (!localAuditLogs.containsKey(reviewAuditId)) {
                            val prevFormatted = FinancialCalculator.formatPaiseToInr(localCorr.amountPaise)
                            val newFormatted = FinancialCalculator.formatPaiseToInr(cloudTx.amountPaise)
                            val reviewAudit = AuditLogEntity(
                                id = reviewAuditId,
                                accountId = localCorr.accountId,
                                transactionId = localCorr.id,
                                actionType = "CONFLICT_REQUIRES_REVIEW",
                                summary = "Manual review required for $origTargetId: local correction ${localCorr.id} ($prevFormatted) has $dependentPaymentCount local payment record(s) and was preserved instead of being replaced by cloud correction ${cloudTx.id} ($newFormatted).",
                                previousAmountPaise = localCorr.amountPaise,
                                newAmountPaise = cloudTx.amountPaise,
                                timestampEpochMs = fetchedAtEpochMs,
                                serverSyncSeq = cloudTx.syncSeq
                            )
                            dao.insertAuditLogIfAbsent(reviewAudit)
                            localAuditLogs[reviewAudit.id] = reviewAudit
                        }

                        markMatchingQueueConflict(
                            dao = dao,
                            queueEntries = queueEntries,
                            entityType = "TRANSACTION_CORRECTION",
                            entityId = localCorr.id,
                            message = "40904|Local correction ${localCorr.id} has $dependentPaymentCount dependent payment record(s) and requires manual review against cloud correction ${cloudTx.id}",
                            attemptMs = fetchedAtEpochMs
                        )
                        blockedByDependentPayments = true
                        continue
                    }

                    val reconcileAuditId = "audit_reconcile_${cloudTx.id}_${localCorr.id}"
                    if (!localAuditLogs.containsKey(reconcileAuditId)) {
                        val prevFormatted = FinancialCalculator.formatPaiseToInr(localCorr.amountPaise)
                        val newFormatted = FinancialCalculator.formatPaiseToInr(cloudTx.amountPaise)
                        val reconcileAudit = AuditLogEntity(
                            id = reconcileAuditId,
                            accountId = cloudTx.accountId,
                            transactionId = cloudTx.id,
                            actionType = "CONFLICT_RECONCILED",
                            summary = "Reconciled correction for $origTargetId: local correction ${localCorr.id} ($prevFormatted, reason: ${localCorr.correctionReason ?: "N/A"}) superseded by authoritative cloud correction ${cloudTx.id} ($newFormatted, reason: ${cloudTx.correctionReason ?: "N/A"}).",
                            previousAmountPaise = localCorr.amountPaise,
                            newAmountPaise = cloudTx.amountPaise,
                            timestampEpochMs = fetchedAtEpochMs,
                            serverSyncSeq = cloudTx.syncSeq
                        )
                        dao.insertAuditLogIfAbsent(reconcileAudit)
                        localAuditLogs[reconcileAudit.id] = reconcileAudit
                    }
                    queueEntries.filter {
                        it.entityId == localCorr.id && it.entityType == "TRANSACTION_CORRECTION"
                    }.forEach { q ->
                        dao.updateSyncQueueReconciliation(
                            id = q.id,
                            status = SyncStatus.SYNCED.name,
                            lastAttemptEpochMs = fetchedAtEpochMs,
                            lastError = "RECONCILED|Superseded by authoritative cloud correction ${cloudTx.id}",
                            serverReceiptId = cloudTx.serverReceiptId
                        )
                    }
                    dao.deleteSupersededConflictTransaction(localCorr.id)
                    localTransactions.remove(localCorr.id)
                    reconciledConflictCount++
                }
            }
            if (blockedByDependentPayments) {
                continue
            }

            val existingById = localTransactions[cloudTx.id]
            val collidingByKey = localTransactions.values.firstOrNull {
                it.idempotencyKey == cloudTx.idempotencyKey && it.id != cloudTx.id
            }

            if (collidingByKey != null) {
                val conflicted = collidingByKey.copy(syncStatus = SyncStatus.CONFLICT.name)
                dao.upsertTransaction(conflicted)
                localTransactions[conflicted.id] = conflicted
                markMatchingQueueConflict(
                    dao = dao,
                    queueEntries = queueEntries,
                    entityType = if (collidingByKey.correctsTransactionId != null) "TRANSACTION_CORRECTION" else "TRANSACTION",
                    entityId = collidingByKey.id,
                    message = "40903|Transaction idempotency key collides with cloud record ${cloudTx.id}",
                    attemptMs = fetchedAtEpochMs
                )
                continue
            }

            if (existingById == null) {
                val inserted = TransactionEntity(
                    id = cloudTx.id,
                    idempotencyKey = cloudTx.idempotencyKey,
                    accountId = cloudTx.accountId,
                    type = cloudTx.type.name,
                    amountPaise = cloudTx.amountPaise,
                    itemDescription = cloudTx.itemDescription,
                    transactionDateEpochMs = cloudTx.transactionDateEpochMs,
                    createdAtEpochMs = cloudTx.createdAtEpochMs,
                    isBackdated = cloudTx.isBackdated,
                    correctsTransactionId = cloudTx.correctsTransactionId,
                    correctionReason = cloudTx.correctionReason,
                    isReversedByCorrection = cloudTx.isReversedByCorrection,
                    voiceTranscript = null,
                    syncStatus = SyncStatus.SYNCED.name,
                    serverSyncSeq = cloudTx.syncSeq
                )
                dao.insertTransaction(inserted)
                localTransactions[inserted.id] = inserted
                appliedCount++
                markMatchingQueueSynced(
                    dao = dao,
                    queueEntries = queueEntries,
                    entityId = cloudTx.id,
                    idempotencyKey = cloudTx.idempotencyKey,
                    receiptId = cloudTx.serverReceiptId,
                    attemptMs = fetchedAtEpochMs
                )
            } else {
                val coreImmutableDiffers =
                    existingById.accountId != cloudTx.accountId ||
                        existingById.type != cloudTx.type.name ||
                        existingById.amountPaise != cloudTx.amountPaise ||
                        existingById.itemDescription != cloudTx.itemDescription ||
                        existingById.transactionDateEpochMs != cloudTx.transactionDateEpochMs ||
                        existingById.createdAtEpochMs != cloudTx.createdAtEpochMs ||
                        existingById.isBackdated != cloudTx.isBackdated ||
                        existingById.correctsTransactionId != cloudTx.correctsTransactionId ||
                        existingById.correctionReason != cloudTx.correctionReason

                if (coreImmutableDiffers) {
                    val conflicted = existingById.copy(syncStatus = SyncStatus.CONFLICT.name)
                    dao.upsertTransaction(conflicted)
                    localTransactions[conflicted.id] = conflicted
                    markMatchingQueueConflict(
                        dao = dao,
                        queueEntries = queueEntries,
                        entityType = if (existingById.correctsTransactionId != null) "TRANSACTION_CORRECTION" else "TRANSACTION",
                        entityId = existingById.id,
                        message = "CONFLICT|Cloud transaction ${cloudTx.id} differs from local financial record",
                        attemptMs = fetchedAtEpochMs
                    )
                    continue
                }

                val hasActiveLocalCorrectionPending = localTransactions.values.any {
                    it.correctsTransactionId == existingById.id &&
                        it.id !in pulledTxById &&
                        it.syncStatus != SyncStatus.SYNCED.name
                }
                val mergedReversed = existingById.isReversedByCorrection || cloudTx.isReversedByCorrection
                val mergedStatus = if (hasActiveLocalCorrectionPending) {
                    existingById.syncStatus
                } else {
                    SyncStatus.SYNCED.name
                }
                val merged = existingById.copy(
                    isReversedByCorrection = mergedReversed,
                    syncStatus = mergedStatus,
                    serverSyncSeq = maxSeq(existingById.serverSyncSeq, cloudTx.syncSeq)
                )
                dao.upsertTransaction(merged)
                localTransactions[merged.id] = merged
                appliedCount++
                if (mergedStatus == SyncStatus.SYNCED.name) {
                    markMatchingQueueSynced(
                        dao = dao,
                        queueEntries = queueEntries,
                        entityId = cloudTx.id,
                        idempotencyKey = cloudTx.idempotencyKey,
                        receiptId = cloudTx.serverReceiptId,
                        attemptMs = fetchedAtEpochMs
                    )
                }
            }

            if (origTargetId != null) {
                localTransactions[origTargetId]?.let { orig ->
                    if (!orig.isReversedByCorrection || orig.syncStatus != SyncStatus.SYNCED.name) {
                        val updatedOrig = orig.copy(
                            isReversedByCorrection = true,
                            syncStatus = SyncStatus.SYNCED.name,
                            serverSyncSeq = maxSeq(orig.serverSyncSeq, cloudTx.syncSeq)
                        )
                        dao.upsertTransaction(updatedOrig)
                        localTransactions[origTargetId] = updatedOrig
                    }
                }
            }
        }

        return TxApplyResult(
            appliedCount = appliedCount,
            reconciledConflictCount = reconciledConflictCount
        )
    }

    private suspend fun markMatchingQueueSynced(
        dao: SimpbookPullPersistenceDao,
        queueEntries: List<SyncQueueEntity>,
        entityId: String,
        idempotencyKey: String,
        receiptId: String,
        attemptMs: Long
    ) {
        val matches = queueEntries.filter {
            it.entityId == entityId &&
                it.idempotencyKey == idempotencyKey &&
                it.status != SyncStatus.SYNCED.name
        }
        for (q in matches) {
            dao.updateSyncQueueReconciliation(
                id = q.id,
                status = SyncStatus.SYNCED.name,
                lastAttemptEpochMs = attemptMs,
                lastError = null,
                serverReceiptId = receiptId
            )
        }
    }

    private suspend fun markMatchingQueueConflict(
        dao: SimpbookPullPersistenceDao,
        queueEntries: List<SyncQueueEntity>,
        entityType: String,
        entityId: String,
        message: String,
        attemptMs: Long
    ) {
        val matches = queueEntries.filter {
            it.entityType == entityType && it.entityId == entityId
        }
        for (q in matches) {
            dao.updateSyncQueueReconciliation(
                id = q.id,
                status = SyncStatus.CONFLICT.name,
                lastAttemptEpochMs = attemptMs,
                lastError = message,
                serverReceiptId = null
            )
        }
    }

    private fun <T> deduplicateByIdKeepLatestSeq(
        items: List<T>,
        extractId: (T) -> String,
        extractSeq: (T) -> Long
    ): List<T> {
        val byId = LinkedHashMap<String, T>(items.size)
        for (item in items) {
            val id = extractId(item)
            val prev = byId[id]
            if (prev == null || extractSeq(item) >= extractSeq(prev)) {
                byId[id] = item
            }
        }
        return byId.values.toList()
    }

    private fun maxSeq(existing: Long?, incoming: Long): Long? =
        if (existing == null || incoming > existing) incoming else existing
}
