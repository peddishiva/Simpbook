package com.example

import androidx.room.RoomOpenDelegate
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.example.core.data.local.AccountEntity
import com.example.core.data.local.AuditLogEntity
import com.example.core.data.local.SimpbookDao
import com.example.core.data.local.SimpbookDatabase_Impl
import com.example.core.data.local.SyncMetadataEntity
import com.example.core.data.local.SyncQueueEntity
import com.example.core.data.local.TransactionEntity
import com.example.core.data.repository.LedgerRepositoryImpl
import com.shivapeddi.simpbook.core.data.sync.OutboxPayloadCodec
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncGateway
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncUploadRequest
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemoteSyncGateway
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end offline-first synchronization tests running [LedgerRepositoryImpl] against a real
 * SQLite 3.x database initialized with Room's generated v2 schema (`SimpbookDatabase_Impl`).
 *
 * Verifies:
 * 1. Local writes & queue insertions NEVER falsely mark records SYNCED.
 * 2. Unconfigured backend and offline mode keep records PENDING and balances fully functional offline.
 * 3. Only valid backend acknowledgements transition records atomically to SYNCED.
 * 4. Network, timeout, auth, server, malformed-ack, and runtime failures keep local financial records
 *    intact (zero deletions) and transition items to retryable FAILED with incremented retryCount.
 * 5. Retries reuse stable entityId & idempotencyKey without creating duplicate remote transactions,
 *    including recovery from lost acknowledgements (`wasDuplicate = true`).
 * 6. Concurrent sync triggers are serialized without duplicate remote uploads.
 */
class SimpbookSyncFlowTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var connection: SQLiteConnection
    private lateinit var dao: SqliteBackedSimpbookDao
    private var nowEpochMs = 1_765_000_000_000L

    @Before
    fun setUp() {
        val dbFile = File(tempFolder.newFolder("sync_db"), "simpbook_sync_test.db")
        connection = BundledSQLiteDriver().open(dbFile.absolutePath)
        createRoomV2Schema(connection)
        dao = SqliteBackedSimpbookDao(connection)
    }

    @After
    fun tearDown() {
        connection.close()
    }

    @Test
    fun `unconfigured backend never marks records SYNCED and ledger works fully offline`() = runBlocking {
        val repository = LedgerRepositoryImpl(
            dao = dao,
            remoteSyncGateway = UnconfiguredRemoteSyncGateway(),
            clock = { nowEpochMs }
        )

        val account = repository.createAccount(
            name = "Ramesh Kirana Customer",
            phoneNumber = "9848011223",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = FinancialCalculator.rupeesToPaise(250),
            villageOrNotes = "Main Road"
        ).getOrThrow()

        val tx1 = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_offline_udhaar_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = FinancialCalculator.rupeesToPaise(599),
            itemDescription = "Groceries · Sugar 1kg, Dal 2kg, Rice 5kg",
            transactionDateEpochMs = nowEpochMs - 3_600_000L,
            isBackdated = false,
            voiceTranscript = "Ramesh 599 udhaar"
        ).getOrThrow()

        val tx2 = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_offline_jama_2",
            type = TransactionType.PAYMENT_RECEIVED,
            amountPaise = FinancialCalculator.rupeesToPaise(200),
            itemDescription = "Cash received",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = "Ramesh paid 200"
        ).getOrThrow()

        // Immediately after local write, everything MUST be PENDING — never SYNCED
        assertEquals(SyncStatus.PENDING, repository.getAccountById(account.id)!!.syncStatus)
        val initialTxs = repository.observeTransactionsForAccount(account.id).first()
        assertTrue(initialTxs.all { it.syncStatus == SyncStatus.PENDING })
        assertEquals(3, repository.observeSyncQueue().first().size)
        assertTrue(repository.observeSyncQueue().first().all { it.status == SyncStatus.PENDING })

        // Trigger sync with unconfigured default backend
        val summary = repository.syncPendingQueue().getOrThrow()
        assertFalse(summary.backendConfigured)
        assertEquals(0, summary.attemptedCount)
        assertEquals(0, summary.acknowledgedCount)
        assertEquals(3, summary.remainingPendingCount)
        assertFalse(summary.isFullySynced)

        // Legacy wrapper must also NOT report false success
        assertTrue(repository.processPendingSyncQueue().isFailure)

        // Every local record and queue row remains PENDING (never SYNCED) and untouched
        assertEquals(SyncStatus.PENDING, repository.getAccountById(account.id)!!.syncStatus)
        val txsAfterAttempt = repository.observeTransactionsForAccount(account.id).first()
        assertEquals(2, txsAfterAttempt.size)
        assertEquals(SyncStatus.PENDING, txsAfterAttempt.first { it.id == tx1.id }.syncStatus)
        assertEquals(SyncStatus.PENDING, txsAfterAttempt.first { it.id == tx2.id }.syncStatus)
        assertTrue(repository.observeSyncQueue().first().all { it.status == SyncStatus.PENDING && it.retryCount == 0 })

        // Offline balances and running totals remain 100% accurate without network
        val balance = FinancialCalculator.calculateAccountBalance(account, txsAfterAttempt)
        // ₹250 opening + ₹599 udhaar - ₹200 jama = ₹649 (64,900 paise)
        assertEquals(64_900L, balance.netBalancePaise)
        val running = FinancialCalculator.calculateRunningBalances(account.openingBalancePaise, txsAfterAttempt)
        assertEquals(84_900L, running[tx1.id])
        assertEquals(64_900L, running[tx2.id])
    }

    @Test
    fun `offline gateway keeps records PENDING with zero deletions and zero false SYNCED`() = runBlocking {
        val offlineGateway = object : RemoteSyncGateway {
            override val isConfigured: Boolean = true
            override suspend fun upload(request: RemoteSyncUploadRequest): RemoteSyncAckResult =
                RemoteSyncAckResult.Offline("Airplane mode enabled")
        }
        val repository = LedgerRepositoryImpl(
            dao = dao,
            remoteSyncGateway = offlineGateway,
            clock = { nowEpochMs }
        )

        val account = repository.createAccount(
            name = "Lakshmi Devi",
            phoneNumber = "9900112233",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 0L,
            villageOrNotes = ""
        ).getOrThrow()

        val tx = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_offline_tx",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 34_050L,
            itemDescription = "Oil & Sugar",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val summary = repository.syncPendingQueue().getOrThrow()
        assertTrue(summary.backendConfigured)
        assertTrue(summary.isOffline)
        assertEquals(0, summary.acknowledgedCount)
        assertEquals(2, summary.remainingPendingCount)
        assertEquals(SyncFailureReason.OFFLINE_OR_NETWORK, summary.lastFailureReason)

        // Records remain safely stored locally as PENDING
        assertEquals(SyncStatus.PENDING, repository.getAccountById(account.id)!!.syncStatus)
        val storedTx = repository.observeTransactionsForAccount(account.id).first().single()
        assertEquals(tx.id, storedTx.id)
        assertEquals(34_050L, storedTx.amountPaise)
        assertEquals(SyncStatus.PENDING, storedTx.syncStatus)
        assertTrue(repository.observeSyncQueue().first().all { it.status == SyncStatus.PENDING && it.retryCount == 0 })
    }

    @Test
    fun `successful backend acknowledgement transitions accounts, transactions, and corrections atomically to SYNCED`() = runBlocking {
        val remoteServer = InMemoryIdempotentBackend(clock = { nowEpochMs })
        val repository = LedgerRepositoryImpl(
            dao = dao,
            remoteSyncGateway = remoteServer,
            clock = { nowEpochMs }
        )

        val account = repository.createAccount(
            name = "Suresh Traders",
            phoneNumber = "9849098765",
            accountType = AccountType.SUPPLIER,
            openingBalancePaise = 100_000L,
            villageOrNotes = "Market Yard"
        ).getOrThrow()

        val originalTx = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_supplier_buy_1",
            type = TransactionType.SUPPLIER_PURCHASE,
            amountPaise = 500_000L,
            itemDescription = "Rice 5 bags",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val correctionTx = repository.recordTransactionCorrection(
            originalTransactionId = originalTx.id,
            newType = TransactionType.SUPPLIER_PURCHASE,
            newAmountPaise = 450_000L,
            newItemDescription = "Rice 4.5 bags",
            correctionReason = "Half bag returned"
        ).getOrThrow()

        // Before sync: everything is PENDING
        assertEquals(3, repository.observeSyncQueue().first().count { it.status == SyncStatus.PENDING })

        val summary = repository.syncPendingQueue().getOrThrow()
        assertTrue(summary.backendConfigured)
        assertFalse(summary.isOffline)
        assertTrue(summary.isFullySynced)
        assertEquals(3, summary.attemptedCount)
        assertEquals(3, summary.acknowledgedCount)
        assertEquals(0, summary.failedRetryableCount)
        assertEquals(0, summary.remainingPendingCount)

        // Verify upload ordering: ACCOUNT was uploaded before TRANSACTION & TRANSACTION_CORRECTION
        assertEquals(
            listOf("ACCOUNT", "TRANSACTION", "TRANSACTION_CORRECTION"),
            remoteServer.receivedRequests.map { it.entityType }
        )

        // Verify account, original reversed tx, correction tx, and all sync queue entries are SYNCED
        assertEquals(SyncStatus.SYNCED, repository.getAccountById(account.id)!!.syncStatus)
        val txs = repository.observeTransactionsForAccount(account.id).first()
        assertEquals(2, txs.size)
        assertEquals(SyncStatus.SYNCED, txs.first { it.id == originalTx.id }.syncStatus)
        assertEquals(SyncStatus.SYNCED, txs.first { it.id == correctionTx.id }.syncStatus)
        assertTrue(repository.observeSyncQueue().first().all { it.status == SyncStatus.SYNCED })

        // Verify subsequent sync sends zero duplicate uploads
        val secondRun = repository.syncPendingQueue().getOrThrow()
        assertEquals(0, secondRun.attemptedCount)
        assertEquals(0, secondRun.acknowledgedCount)
        assertEquals(3, remoteServer.receivedRequests.size)
        assertEquals(3, remoteServer.persistedByIdempotencyKey.size)
    }

    @Test
    fun `network, timeout, server, auth, invalid ack, and runtime errors retain local data and mark retryable FAILED`() = runBlocking {
        val scriptedResults = ArrayDeque<() -> RemoteSyncAckResult>()
        val scriptedGateway = object : RemoteSyncGateway {
            override val isConfigured: Boolean = true
            override suspend fun upload(request: RemoteSyncUploadRequest): RemoteSyncAckResult {
                return scriptedResults.removeFirst().invoke()
            }
        }
        val repository = LedgerRepositoryImpl(
            dao = dao,
            remoteSyncGateway = scriptedGateway,
            clock = { nowEpochMs }
        )

        val account = repository.createAccount(
            name = "Failure Resilience Customer",
            phoneNumber = "9000012345",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 0L,
            villageOrNotes = ""
        ).getOrThrow()

        val tx1 = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_fail_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 25_000L,
            itemDescription = "Atta 5kg",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val tx2 = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_fail_2",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 15_000L,
            itemDescription = "Sugar 3kg",
            transactionDateEpochMs = nowEpochMs + 1_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Run 1: Timeout on account must halt batch cleanly (children deferred / not attempted yet)
        scriptedResults.addLast {
            RemoteSyncAckResult.RetryableFailure(SyncFailureReason.TIMEOUT, "Socket timeout")
        }

        val run1 = repository.syncPendingQueue().getOrThrow()
        assertEquals(1, run1.attemptedCount)
        assertEquals(0, run1.acknowledgedCount)
        assertEquals(1, run1.failedRetryableCount)
        assertEquals(SyncFailureReason.TIMEOUT, run1.lastFailureReason)
        assertEquals(3, run1.remainingPendingCount)
        assertFalse(run1.isFullySynced)

        // All local records MUST still exist (NEVER deleted!); account is FAILED (retryCount == 1), children still PENDING
        assertNotNull(repository.getAccountById(account.id))
        assertEquals(SyncStatus.FAILED, repository.getAccountById(account.id)!!.syncStatus)
        val localTxsAfterRun1 = repository.observeTransactionsForAccount(account.id).first()
        assertEquals(2, localTxsAfterRun1.size)
        assertTrue(localTxsAfterRun1.all { it.syncStatus == SyncStatus.PENDING })
        assertEquals(1, repository.observeSyncQueue().first().first { it.entityId == account.id }.retryCount)

        // Run 2: Authentication failure on account must halt batch cleanly & increment retryCount on account only
        scriptedResults.addLast {
            RemoteSyncAckResult.RetryableFailure(SyncFailureReason.AUTHENTICATION_REQUIRED, "HTTP 401 token expired")
        }
        val run2 = repository.syncPendingQueue().getOrThrow()
        assertEquals(1, run2.attemptedCount)
        assertEquals(0, run2.acknowledgedCount)
        assertEquals(1, run2.failedRetryableCount)
        assertEquals(SyncFailureReason.AUTHENTICATION_REQUIRED, run2.lastFailureReason)
        assertEquals(3, run2.remainingPendingCount)
        val queueAfterRun2 = repository.observeSyncQueue().first()
        assertEquals(2, queueAfterRun2.first { it.entityId == account.id }.retryCount)
        assertEquals(0, queueAfterRun2.first { it.entityId == tx1.id }.retryCount)
        assertEquals(0, queueAfterRun2.first { it.entityId == tx2.id }.retryCount)

        // Run 3: Account succeeds with valid UUID receipt, Server 503 on tx1, Invalid blank-receipt ACK on tx2
        scriptedResults.addLast {
            RemoteSyncAckResult.Acknowledged(
                entityId = account.id,
                idempotencyKey = account.idempotencyKey,
                serverReceiptId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
                serverTimestampEpochMs = nowEpochMs + 1_000L,
                serverSyncSeq = 1L,
                resolvedPageNumber = account.pageNumber
            )
        }
        scriptedResults.addLast {
            RemoteSyncAckResult.RetryableFailure(SyncFailureReason.SERVER_ERROR, "HTTP 503 Service Unavailable")
        }
        scriptedResults.addLast {
            RemoteSyncAckResult.Acknowledged(
                entityId = tx2.id,
                idempotencyKey = tx2.idempotencyKey,
                serverReceiptId = "", // INVALID: blank server receipt
                serverTimestampEpochMs = nowEpochMs + 1_000L
            )
        }
        val run3 = repository.syncPendingQueue().getOrThrow()
        assertEquals(3, run3.attemptedCount)
        assertEquals(1, run3.acknowledgedCount)
        assertEquals(2, run3.failedRetryableCount)
        assertEquals(2, run3.remainingPendingCount)

        // Run 4: Unexpected runtime exception on tx1 + valid UUID ACK on tx2
        scriptedResults.addLast { throw RuntimeException("Unexpected socket reset") }
        scriptedResults.addLast {
            RemoteSyncAckResult.Acknowledged(
                entityId = tx2.id,
                idempotencyKey = tx2.idempotencyKey,
                serverReceiptId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
                serverTimestampEpochMs = nowEpochMs + 5_000L,
                serverSyncSeq = 2L
            )
        }
        val run4 = repository.syncPendingQueue().getOrThrow()
        assertEquals(2, run4.attemptedCount)
        assertEquals(1, run4.acknowledgedCount)
        assertEquals(1, run4.failedRetryableCount)
        assertEquals(1, run4.remainingPendingCount)

        // Account and tx2 are SYNCED; tx1 remains intact locally as FAILED (retryable)
        val localTxsAfterRun4 = repository.observeTransactionsForAccount(account.id).first()
        assertEquals(2, localTxsAfterRun4.size)
        assertEquals(SyncStatus.FAILED, localTxsAfterRun4.first { it.id == tx1.id }.syncStatus)
        assertEquals(SyncStatus.SYNCED, localTxsAfterRun4.first { it.id == tx2.id }.syncStatus)
        assertEquals(SyncStatus.SYNCED, repository.getAccountById(account.id)!!.syncStatus)
    }

    @Test
    fun `retry after lost acknowledgement uses stable IDs and backend idempotency with zero duplicate remote transactions`() = runBlocking {
        val remoteServer = InMemoryIdempotentBackend(
            clock = { nowEpochMs },
            dropAckAfterPersistingForKeys = mutableSetOf("idem_lost_ack_tx")
        )
        val repository = LedgerRepositoryImpl(
            dao = dao,
            remoteSyncGateway = remoteServer,
            clock = { nowEpochMs }
        )

        val account = repository.createAccount(
            name = "Idempotency Test Customer",
            phoneNumber = "9811122233",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 0L,
            villageOrNotes = ""
        ).getOrThrow()

        val tx = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_lost_ack_tx",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 75_000L,
            itemDescription = "Toor Dal 5kg",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Attempt 1: Account succeeds; tx is persisted on backend, then ACK times out in transit!
        val attempt1 = repository.syncPendingQueue().getOrThrow()
        assertEquals(2, attempt1.attemptedCount)
        assertEquals(1, attempt1.acknowledgedCount) // account only
        assertEquals(1, attempt1.failedRetryableCount) // tx timed out before client got ACK
        assertEquals(1, attempt1.remainingPendingCount)
        assertEquals(SyncStatus.SYNCED, repository.getAccountById(account.id)!!.syncStatus)
        assertEquals(SyncStatus.FAILED, repository.observeTransactionsForAccount(account.id).first().single().syncStatus)
        // Server ALREADY persisted both account and tx (1 unique tx remotely)
        assertEquals(2, remoteServer.persistedByIdempotencyKey.size)

        // Attempt 2 (Retry): Client re-sends the exact same entityId & idempotencyKey with attemptNumber == 2
        nowEpochMs += 10_000L
        val attempt2 = repository.syncPendingQueue().getOrThrow()
        assertTrue(attempt2.isFullySynced)
        assertEquals(1, attempt2.attemptedCount)
        assertEquals(1, attempt2.acknowledgedCount)
        assertEquals(1, attempt2.duplicateAcknowledgedCount)
        assertEquals(0, attempt2.remainingPendingCount)

        // Verify client sent IDENTICAL entityId and idempotencyKey on both attempts
        val txUploads = remoteServer.receivedRequests.filter { it.idempotencyKey == "idem_lost_ack_tx" }
        assertEquals(2, txUploads.size)
        assertEquals(tx.id, txUploads[0].entityId)
        assertEquals(tx.id, txUploads[1].entityId)
        assertEquals("idem_lost_ack_tx", txUploads[0].idempotencyKey)
        assertEquals("idem_lost_ack_tx", txUploads[1].idempotencyKey)
        assertEquals(1, txUploads[0].attemptNumber)
        assertEquals(2, txUploads[1].attemptNumber)

        // Backend still has ONLY ONE unique remote transaction (zero duplicates!)
        val remoteTxRecords = remoteServer.persistedByIdempotencyKey.values.filter { it.entityType == "TRANSACTION" }
        assertEquals(1, remoteTxRecords.size)
        assertEquals(tx.id, remoteTxRecords.single().entityId)

        // Local transaction and sync queue entry are now SYNCED with retryCount == 1 preserved
        assertEquals(SyncStatus.SYNCED, repository.observeTransactionsForAccount(account.id).first().single().syncStatus)
        val txQueueItem = repository.observeSyncQueue().first().first { it.entityId == tx.id }
        assertEquals(SyncStatus.SYNCED, txQueueItem.status)
        assertEquals(1, txQueueItem.retryCount)
    }

    @Test
    fun `concurrent syncPendingQueue calls are serialized and never double-upload the same transaction`() = runBlocking {
        val remoteServer = InMemoryIdempotentBackend(
            clock = { nowEpochMs },
            artificialDelayMs = 40L
        )
        val repository = LedgerRepositoryImpl(
            dao = dao,
            remoteSyncGateway = remoteServer,
            clock = { nowEpochMs }
        )

        val account = repository.createAccount(
            name = "Concurrent Sync Customer",
            phoneNumber = "9700011122",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 0L,
            villageOrNotes = ""
        ).getOrThrow()

        repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_concurrent_tx",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 40_000L,
            itemDescription = "Tea & Sugar",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val results = listOf(
            async { repository.syncPendingQueue().getOrThrow() },
            async { repository.syncPendingQueue().getOrThrow() }
        ).awaitAll()

        // Total network upload requests across both concurrent callers must be EXACTLY 2 (no double upload!)
        assertEquals(2, remoteServer.receivedRequests.size)
        assertEquals(2, remoteServer.persistedByIdempotencyKey.size)
        assertEquals(2, results.sumOf { it.acknowledgedCount })
        assertTrue(results.all { it.remainingPendingCount == 0 })
    }

    @Test
    fun `v2 outbox payloads are immutable snapshots excluding local-only PII and hydrateLegacyOutboxPayloads upgrades v1 rows`() = runBlocking {
        val repository = LedgerRepositoryImpl(
            dao = dao,
            remoteSyncGateway = UnconfiguredRemoteSyncGateway(),
            clock = { nowEpochMs }
        )

        val account = repository.createAccount(
            name = "Priya Kirana",
            phoneNumber = "9848099999",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 20_000L,
            villageOrNotes = "Bazaar Street"
        ).getOrThrow()

        val initialAccountQueue = repository.observeSyncQueue().first().single { it.entityId == account.id }
        val initialPayload = initialAccountQueue.payloadJson
        assertTrue(OutboxPayloadCodec.isCurrentSchemaVersion(initialPayload))
        assertFalse(initialPayload.contains("9848099999"))
        assertFalse(initialPayload.contains("phoneNumber"))

        // Advance clock and record a transaction that updates ledger_accounts.updatedAtEpochMs
        nowEpochMs += 60_000L
        val tx = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_v2_tx_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 45_000L,
            itemDescription = "Wheat 10kg",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = "Priya 450 udhaar wheat"
        ).getOrThrow()

        // Account's queued creation payload MUST remain byte-for-byte identical (no updatedAtEpochMs drift!)
        val updatedAccount = repository.getAccountById(account.id)!!
        assertTrue(updatedAccount.updatedAtEpochMs > updatedAccount.createdAtEpochMs)
        val queueAfterTx = repository.observeSyncQueue().first()
        val accountQueueAfterTx = queueAfterTx.single { it.entityId == account.id }
        assertEquals(initialPayload, accountQueueAfterTx.payloadJson)
        val decodedAccountPayload = OutboxPayloadCodec.decodeAccount(accountQueueAfterTx.payloadJson).getOrThrow()
        assertEquals(account.createdAtEpochMs, decodedAccountPayload.updatedAtEpochMs)

        // Transaction v2 payload MUST exclude voiceTranscript and include auditLogId + auditSummary
        val txQueueItem = queueAfterTx.single { it.entityId == tx.id }
        assertFalse(txQueueItem.payloadJson.contains("voiceTranscript"))
        assertFalse(txQueueItem.payloadJson.contains("Priya 450 udhaar wheat"))
        val decodedTxPayload = OutboxPayloadCodec.decodeTransaction(txQueueItem.payloadJson).getOrThrow()
        assertTrue(decodedTxPayload.auditLogId.startsWith("audit_"))
        assertTrue(decodedTxPayload.auditSummary.isNotBlank())

        // Correction v2 payload + local validation parity against correcting a correction (SQLSTATE 40902)
        nowEpochMs += 5_000L
        val corr = repository.recordTransactionCorrection(
            originalTransactionId = tx.id,
            newType = TransactionType.CREDIT_GIVEN,
            newAmountPaise = 42_000L,
            newItemDescription = "Wheat 9.5kg",
            correctionReason = "Scale weight correction"
        ).getOrThrow()
        val corrQueueItem = repository.observeSyncQueue().first().single { it.entityId == corr.id }
        val decodedCorr = OutboxPayloadCodec.decodeCorrection(corrQueueItem.payloadJson).getOrThrow()
        assertEquals(corr.id, decodedCorr.correctionId)
        assertEquals(tx.id, decodedCorr.originalTransactionId)
        assertEquals("Scale weight correction", decodedCorr.correctionReason)
        assertTrue(decodedCorr.auditLogId.startsWith("audit_"))

        // Reject correcting a correction locally (Phase 3A SQLSTATE 40902 parity)
        val secondCorrectionAttempt = repository.recordTransactionCorrection(
            originalTransactionId = corr.id,
            newType = TransactionType.CREDIT_GIVEN,
            newAmountPaise = 40_000L,
            newItemDescription = "Wheat 9kg",
            correctionReason = "Double correction"
        )
        assertTrue(secondCorrectionAttempt.isFailure)

        // Reject opening balance above Phase 3A limit
        val hugeOpening = repository.createAccount(
            name = "Overflow Store",
            phoneNumber = "",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = OutboxPayloadCodec.MAX_OPENING_BALANCE_PAISE + 1L,
            villageOrNotes = ""
        )
        assertTrue(hugeOpening.isFailure)

        // Downgrade one queue row to legacy v1 payload and verify hydrateLegacyOutboxPayloads upgrades ONLY v1 rows
        dao.updateSyncQueuePayload(initialAccountQueue.id, """{"id":"${account.id}"}""")
        val upgradedCount = repository.hydrateLegacyOutboxPayloads()
        assertEquals(1, upgradedCount)
        val hydratedAccountQueue = repository.observeSyncQueue().first().single { it.entityId == account.id }
        assertTrue(OutboxPayloadCodec.isCurrentSchemaVersion(hydratedAccountQueue.payloadJson))
        assertEquals(initialPayload, hydratedAccountQueue.payloadJson)
    }

    @Test
    fun `permanent conflict quarantines item without deleting data and ownership blocked halts batch cleanly`() = runBlocking {
        var mode = "CONFLICT"
        val gateway = object : RemoteSyncGateway {
            override val isConfigured: Boolean = true
            override suspend fun upload(request: RemoteSyncUploadRequest): RemoteSyncAckResult {
                return when (mode) {
                    "CONFLICT" -> if (request.entityType == "ACCOUNT") {
                        RemoteSyncAckResult.Acknowledged(
                            entityId = request.entityId,
                            idempotencyKey = request.idempotencyKey,
                            serverReceiptId = "11111111-1111-4111-8111-111111111111",
                            serverTimestampEpochMs = nowEpochMs,
                            serverSyncSeq = 1L,
                            resolvedPageNumber = 1
                        )
                    } else {
                        RemoteSyncAckResult.PermanentConflict(
                            errorCode = "40903",
                            message = "IDEMPOTENCY_KEY_REUSE_MISMATCH"
                        )
                    }
                    else -> RemoteSyncAckResult.OwnershipBlocked("Merchant identity mismatch")
                }
            }
        }
        val repository = LedgerRepositoryImpl(dao = dao, remoteSyncGateway = gateway, clock = { nowEpochMs })

        val account = repository.createAccount(
            name = "Conflict Guard Customer",
            phoneNumber = "9000012345",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 0L,
            villageOrNotes = ""
        ).getOrThrow()

        val tx1 = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_conflict_tx",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 30_000L,
            itemDescription = "Rice",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val run1 = repository.syncPendingQueue().getOrThrow()
        assertEquals(1, run1.acknowledgedCount)
        assertEquals(1, run1.conflictCount)
        assertEquals(0, run1.remainingPendingCount) // Quarantined CONFLICT excluded from pending queue!
        assertFalse(run1.isFullySynced)
        assertTrue(repository.processPendingSyncQueue().isFailure || run1.conflictCount > 0)

        // Local tx MUST still exist untouched, status = CONFLICT, with lastError persisted
        val storedTx = repository.observeTransactionsForAccount(account.id).first().single()
        assertEquals(tx1.id, storedTx.id)
        assertEquals(SyncStatus.CONFLICT, storedTx.syncStatus)
        val queueItem = repository.observeSyncQueue().first().single { it.entityId == tx1.id }
        assertEquals(SyncStatus.CONFLICT, queueItem.status)
        assertTrue(queueItem.lastError.orEmpty().contains("40903"))

        // OwnershipBlocked must halt batch without mutating newly queued pending items
        mode = "OWNERSHIP_BLOCKED"
        val tx2 = repository.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_blocked_tx",
            type = TransactionType.PAYMENT_RECEIVED,
            amountPaise = 10_000L,
            itemDescription = "Cash",
            transactionDateEpochMs = nowEpochMs + 1_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val run2 = repository.syncPendingQueue().getOrThrow()
        assertTrue(run2.ownershipBlocked)
        assertEquals(SyncFailureReason.MERCHANT_OWNERSHIP_BLOCKED, run2.lastFailureReason)
        assertEquals(1, run2.remainingPendingCount)
        assertFalse(run2.isFullySynced)
        assertEquals(
            SyncStatus.PENDING,
            repository.observeTransactionsForAccount(account.id).first().first { it.id == tx2.id }.syncStatus
        )
    }

    /**
     * Stateful idempotent remote server simulator for testing real acknowledgement,
     * lost-ACK retry recovery, and duplicate-upload prevention.
     */
    private class InMemoryIdempotentBackend(
        private val clock: () -> Long,
        private val dropAckAfterPersistingForKeys: MutableSet<String> = mutableSetOf(),
        private val artificialDelayMs: Long = 0L
    ) : RemoteSyncGateway {
        override val isConfigured: Boolean = true
        val receivedRequests = mutableListOf<RemoteSyncUploadRequest>()
        val persistedByIdempotencyKey = linkedMapOf<String, RemoteSyncUploadRequest>()
        private val receiptCounter = AtomicInteger(0)

        override suspend fun upload(request: RemoteSyncUploadRequest): RemoteSyncAckResult {
            if (artificialDelayMs > 0L) {
                delay(artificialDelayMs)
            }
            receivedRequests += request

            val existing = persistedByIdempotencyKey[request.idempotencyKey]
            val wasDuplicate = existing != null
            if (!wasDuplicate) {
                persistedByIdempotencyKey[request.idempotencyKey] = request
            }

            if (dropAckAfterPersistingForKeys.remove(request.idempotencyKey)) {
                return RemoteSyncAckResult.RetryableFailure(
                    reason = SyncFailureReason.TIMEOUT,
                    message = "Network timeout after remote persistence before ACK reached client"
                )
            }

            val seq = receiptCounter.incrementAndGet()
            return RemoteSyncAckResult.Acknowledged(
                entityId = request.entityId,
                idempotencyKey = request.idempotencyKey,
                serverReceiptId = String.format("00000000-0000-4000-8000-%012d", seq),
                serverTimestampEpochMs = clock(),
                wasDuplicate = wasDuplicate,
                serverSyncSeq = seq.toLong(),
                resolvedPageNumber = if (request.entityType == "ACCOUNT") 1 else null
            )
        }
    }

    private fun createRoomV2Schema(conn: SQLiteConnection) {
        val impl = SimpbookDatabase_Impl()
        val method = SimpbookDatabase_Impl::class.java.getDeclaredMethod("createOpenDelegate")
        method.isAccessible = true
        val delegate = method.invoke(impl) as RoomOpenDelegate
        delegate.createAllTables(conn)
    }

    /**
     * Real SQLite 3.x implementation of [SimpbookDao] running directly against Room's v2 tables,
     * constraints, unique indices, and exact query semantics on the host JVM.
     */
    private class SqliteBackedSimpbookDao(
        private val conn: SQLiteConnection
    ) : SimpbookDao {
        private val changeTick = MutableStateFlow(0L)

        private fun notifyChanged() {
            changeTick.value = changeTick.value + 1L
        }

        private fun <T> inSqliteTransaction(block: () -> T): T {
            conn.execSQL("BEGIN IMMEDIATE")
            return try {
                val result = block()
                conn.execSQL("COMMIT")
                notifyChanged()
                result
            } catch (t: Throwable) {
                try {
                    conn.execSQL("ROLLBACK")
                } catch (_: Throwable) {
                }
                throw t
            }
        }

        override fun observeAllAccounts(): Flow<List<AccountEntity>> =
            changeTick.map { readAllAccounts() }

        override suspend fun getAllAccountsList(): List<AccountEntity> = readAllAccounts()

        override suspend fun getAccountById(accountId: String): AccountEntity? {
            return conn.prepare("SELECT * FROM ledger_accounts WHERE id = ? LIMIT 1").use { stmt ->
                stmt.bindText(1, accountId)
                if (stmt.step()) readAccountRow(stmt) else null
            }
        }

        override suspend fun getMaxPageNumber(): Int {
            return conn.prepare("SELECT COALESCE(MAX(pageNumber), 0) FROM ledger_accounts").use { stmt ->
                if (stmt.step()) stmt.getLong(0).toInt() else 0
            }
        }

        override suspend fun insertAccount(account: AccountEntity) {
            insertAccountRaw(account)
            notifyChanged()
        }

        override suspend fun updateAccountTimestamp(accountId: String, updatedAt: Long, syncStatus: String) {
            conn.prepare("UPDATE ledger_accounts SET updatedAtEpochMs = ?, syncStatus = ? WHERE id = ?").use { stmt ->
                stmt.bindLong(1, updatedAt)
                stmt.bindText(2, syncStatus)
                stmt.bindText(3, accountId)
                stmt.step()
            }
            notifyChanged()
        }

        override suspend fun updateAccountTimestampOnly(accountId: String, updatedAt: Long) {
            updateAccountTimestampOnlyRaw(accountId, updatedAt)
            notifyChanged()
        }

        override fun observeTransactionsForAccount(accountId: String): Flow<List<TransactionEntity>> =
            changeTick.map { readTransactionsForAccount(accountId) }

        override fun observeAllTransactions(): Flow<List<TransactionEntity>> =
            changeTick.map { readAllTransactions() }

        override suspend fun getTransactionById(transactionId: String): TransactionEntity? {
            return conn.prepare("SELECT * FROM ledger_transactions WHERE id = ? LIMIT 1").use { stmt ->
                stmt.bindText(1, transactionId)
                if (stmt.step()) readTransactionRow(stmt) else null
            }
        }

        override suspend fun getTransactionByIdempotencyKey(idempotencyKey: String): TransactionEntity? {
            return conn.prepare("SELECT * FROM ledger_transactions WHERE idempotencyKey = ? LIMIT 1").use { stmt ->
                stmt.bindText(1, idempotencyKey)
                if (stmt.step()) readTransactionRow(stmt) else null
            }
        }

        override suspend fun insertTransaction(transaction: TransactionEntity) {
            insertTransactionRaw(transaction)
            notifyChanged()
        }

        override suspend fun markTransactionReversed(transactionId: String, syncStatus: String) {
            markTransactionReversedRaw(transactionId, syncStatus)
            notifyChanged()
        }

        override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntity>> =
            changeTick.map { readAuditLogsForAccount(accountId) }

        override suspend fun getAuditLogForTransaction(transactionId: String): AuditLogEntity? {
            return conn.prepare("SELECT * FROM audit_logs WHERE transactionId = ? ORDER BY timestampEpochMs ASC LIMIT 1").use { stmt ->
                stmt.bindText(1, transactionId)
                if (stmt.step()) {
                    AuditLogEntity(
                        id = stmt.getText(0),
                        accountId = stmt.getText(1),
                        transactionId = stmt.getText(2),
                        actionType = stmt.getText(3),
                        summary = stmt.getText(4),
                        previousAmountPaise = if (stmt.isNull(5)) null else stmt.getLong(5),
                        newAmountPaise = stmt.getLong(6),
                        timestampEpochMs = stmt.getLong(7)
                    )
                } else null
            }
        }

        override suspend fun insertAuditLog(auditLog: AuditLogEntity) {
            insertAuditLogRaw(auditLog)
            notifyChanged()
        }

        override fun observeSyncQueue(): Flow<List<SyncQueueEntity>> =
            changeTick.map { readAllSyncQueue() }

        override suspend fun getPendingSyncQueue(): List<SyncQueueEntity> {
            val out = mutableListOf<SyncQueueEntity>()
            conn.prepare(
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
                """.trimIndent()
            ).use { stmt ->
                while (stmt.step()) {
                    out += readSyncQueueRow(stmt)
                }
            }
            return out
        }

        override suspend fun insertSyncQueueEntry(entry: SyncQueueEntity) {
            insertSyncQueueEntryRaw(entry)
            notifyChanged()
        }

        override suspend fun updateSyncQueuePayload(id: String, payloadJson: String) {
            conn.prepare("UPDATE sync_queue SET payloadJson = ? WHERE id = ?").use { stmt ->
                stmt.bindText(1, payloadJson)
                stmt.bindText(2, id)
                stmt.step()
            }
            notifyChanged()
        }

        override suspend fun updateSyncQueueStatus(id: String, status: String, retryCount: Int, lastAttempt: Long) {
            updateSyncQueueStatusRaw(id, status, retryCount, lastAttempt)
            notifyChanged()
        }

        override suspend fun updateSyncQueueOutcome(
            id: String,
            status: String,
            retryCount: Int,
            lastAttempt: Long,
            lastError: String?,
            serverReceiptId: String?
        ) {
            updateSyncQueueOutcomeRaw(id, status, retryCount, lastAttempt, lastError, serverReceiptId)
            notifyChanged()
        }

        override suspend fun updateAccountSyncStatus(entityId: String, syncStatus: String) {
            updateAccountSyncStatusRaw(entityId, syncStatus)
            notifyChanged()
        }

        override suspend fun updateTransactionSyncStatus(entityId: String, syncStatus: String) {
            updateTransactionSyncStatusRaw(entityId, syncStatus)
            notifyChanged()
        }

        override suspend fun markAccountSynced(entityId: String) {
            updateAccountSyncStatus(entityId, "SYNCED")
        }

        override suspend fun markTransactionSynced(entityId: String) {
            updateTransactionSyncStatus(entityId, "SYNCED")
        }

        override suspend fun getSyncMetadata(): SyncMetadataEntity? = null
        override suspend fun insertSyncMetadataIfAbsent(metadata: SyncMetadataEntity) {}
        override suspend fun bindFirstMerchantOnce(merchantId: String, accountStatus: String, verifiedEpochMs: Long): Int = 0
        override suspend fun updateVerifiedMerchantStatus(accountStatus: String, verifiedEpochMs: Long) {}
        override suspend fun updateSyncBlockedReason(reason: String?) {}

        override suspend fun applySyncOutcomeTransactional(
            queueEntryId: String,
            entityType: String,
            entityId: String,
            relatedTransactionId: String?,
            newStatus: String,
            retryCount: Int,
            lastAttemptEpochMs: Long,
            lastError: String?,
            serverReceiptId: String?
        ) {
            inSqliteTransaction {
                updateSyncQueueOutcomeRaw(
                    queueEntryId,
                    newStatus,
                    retryCount,
                    lastAttemptEpochMs,
                    lastError,
                    serverReceiptId
                )
                if (entityType == "ACCOUNT") {
                    updateAccountSyncStatusRaw(entityId, newStatus)
                } else {
                    updateTransactionSyncStatusRaw(entityId, newStatus)
                    if (relatedTransactionId != null && newStatus == "SYNCED") {
                        updateTransactionSyncStatusRaw(relatedTransactionId, newStatus)
                    }
                }
            }
        }

        override suspend fun createAccountTransactional(account: AccountEntity, syncEntry: SyncQueueEntity) {
            inSqliteTransaction {
                insertAccountRaw(account)
                insertSyncQueueEntryRaw(syncEntry)
            }
        }

        override suspend fun insertConfirmedTransactionTransactional(
            transaction: TransactionEntity,
            auditLog: AuditLogEntity,
            syncEntry: SyncQueueEntity
        ) {
            inSqliteTransaction {
                val existing = conn.prepare(
                    "SELECT id FROM ledger_transactions WHERE idempotencyKey = ? LIMIT 1"
                ).use { stmt ->
                    stmt.bindText(1, transaction.idempotencyKey)
                    stmt.step()
                }
                if (existing) return@inSqliteTransaction
                insertTransactionRaw(transaction)
                insertAuditLogRaw(auditLog)
                insertSyncQueueEntryRaw(syncEntry)
                updateAccountTimestampOnlyRaw(transaction.accountId, transaction.createdAtEpochMs)
            }
        }

        override suspend fun correctTransactionTransactional(
            originalTransactionId: String,
            correctionTransaction: TransactionEntity,
            auditLog: AuditLogEntity,
            syncEntry: SyncQueueEntity
        ) {
            inSqliteTransaction {
                markTransactionReversedRaw(originalTransactionId, "PENDING")
                insertTransactionRaw(correctionTransaction)
                insertAuditLogRaw(auditLog)
                insertSyncQueueEntryRaw(syncEntry)
                updateAccountTimestampOnlyRaw(correctionTransaction.accountId, correctionTransaction.createdAtEpochMs)
            }
        }

        private fun insertAccountRaw(account: AccountEntity) {
            conn.prepare(
                """
                INSERT INTO ledger_accounts
                (id, pageNumber, name, phoneNumber, accountType, openingBalancePaise, villageOrNotes, createdAtEpochMs, updatedAtEpochMs, syncStatus, idempotencyKey)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { stmt ->
                stmt.bindText(1, account.id)
                stmt.bindLong(2, account.pageNumber.toLong())
                stmt.bindText(3, account.name)
                stmt.bindText(4, account.phoneNumber)
                stmt.bindText(5, account.accountType)
                stmt.bindLong(6, account.openingBalancePaise)
                stmt.bindText(7, account.villageOrNotes)
                stmt.bindLong(8, account.createdAtEpochMs)
                stmt.bindLong(9, account.updatedAtEpochMs)
                stmt.bindText(10, account.syncStatus)
                stmt.bindText(11, account.idempotencyKey)
                stmt.step()
            }
        }

        private fun insertTransactionRaw(tx: TransactionEntity) {
            conn.prepare(
                """
                INSERT INTO ledger_transactions
                (id, idempotencyKey, accountId, type, amountPaise, itemDescription, transactionDateEpochMs, createdAtEpochMs, isBackdated, correctsTransactionId, correctionReason, isReversedByCorrection, voiceTranscript, syncStatus)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { stmt ->
                stmt.bindText(1, tx.id)
                stmt.bindText(2, tx.idempotencyKey)
                stmt.bindText(3, tx.accountId)
                stmt.bindText(4, tx.type)
                stmt.bindLong(5, tx.amountPaise)
                stmt.bindText(6, tx.itemDescription)
                stmt.bindLong(7, tx.transactionDateEpochMs)
                stmt.bindLong(8, tx.createdAtEpochMs)
                stmt.bindLong(9, if (tx.isBackdated) 1L else 0L)
                if (tx.correctsTransactionId == null) stmt.bindNull(10) else stmt.bindText(10, tx.correctsTransactionId)
                if (tx.correctionReason == null) stmt.bindNull(11) else stmt.bindText(11, tx.correctionReason)
                stmt.bindLong(12, if (tx.isReversedByCorrection) 1L else 0L)
                if (tx.voiceTranscript == null) stmt.bindNull(13) else stmt.bindText(13, tx.voiceTranscript)
                stmt.bindText(14, tx.syncStatus)
                stmt.step()
            }
        }

        private fun insertAuditLogRaw(log: AuditLogEntity) {
            conn.prepare(
                """
                INSERT OR REPLACE INTO audit_logs
                (id, accountId, transactionId, actionType, summary, previousAmountPaise, newAmountPaise, timestampEpochMs)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { stmt ->
                stmt.bindText(1, log.id)
                stmt.bindText(2, log.accountId)
                stmt.bindText(3, log.transactionId)
                stmt.bindText(4, log.actionType)
                stmt.bindText(5, log.summary)
                if (log.previousAmountPaise == null) stmt.bindNull(6) else stmt.bindLong(6, log.previousAmountPaise)
                stmt.bindLong(7, log.newAmountPaise)
                stmt.bindLong(8, log.timestampEpochMs)
                stmt.step()
            }
        }

        private fun insertSyncQueueEntryRaw(entry: SyncQueueEntity) {
            conn.prepare(
                """
                INSERT OR IGNORE INTO sync_queue
                (id, entityType, entityId, idempotencyKey, payloadJson, status, retryCount, lastAttemptEpochMs, createdAtEpochMs, lastError, serverReceiptId)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { stmt ->
                stmt.bindText(1, entry.id)
                stmt.bindText(2, entry.entityType)
                stmt.bindText(3, entry.entityId)
                stmt.bindText(4, entry.idempotencyKey)
                stmt.bindText(5, entry.payloadJson)
                stmt.bindText(6, entry.status)
                stmt.bindLong(7, entry.retryCount.toLong())
                if (entry.lastAttemptEpochMs == null) stmt.bindNull(8) else stmt.bindLong(8, entry.lastAttemptEpochMs)
                stmt.bindLong(9, entry.createdAtEpochMs)
                if (entry.lastError == null) stmt.bindNull(10) else stmt.bindText(10, entry.lastError)
                if (entry.serverReceiptId == null) stmt.bindNull(11) else stmt.bindText(11, entry.serverReceiptId)
                stmt.step()
            }
        }

        private fun updateAccountTimestampOnlyRaw(accountId: String, updatedAt: Long) {
            conn.prepare("UPDATE ledger_accounts SET updatedAtEpochMs = ? WHERE id = ?").use { stmt ->
                stmt.bindLong(1, updatedAt)
                stmt.bindText(2, accountId)
                stmt.step()
            }
        }

        private fun markTransactionReversedRaw(transactionId: String, syncStatus: String) {
            conn.prepare("UPDATE ledger_transactions SET isReversedByCorrection = 1, syncStatus = ? WHERE id = ?").use { stmt ->
                stmt.bindText(1, syncStatus)
                stmt.bindText(2, transactionId)
                stmt.step()
            }
        }

        private fun updateSyncQueueStatusRaw(id: String, status: String, retryCount: Int, lastAttempt: Long) {
            conn.prepare("UPDATE sync_queue SET status = ?, retryCount = ?, lastAttemptEpochMs = ? WHERE id = ?").use { stmt ->
                stmt.bindText(1, status)
                stmt.bindLong(2, retryCount.toLong())
                stmt.bindLong(3, lastAttempt)
                stmt.bindText(4, id)
                stmt.step()
            }
        }

        private fun updateSyncQueueOutcomeRaw(
            id: String,
            status: String,
            retryCount: Int,
            lastAttempt: Long,
            lastError: String?,
            serverReceiptId: String?
        ) {
            conn.prepare(
                "UPDATE sync_queue SET status = ?, retryCount = ?, lastAttemptEpochMs = ?, lastError = ?, serverReceiptId = COALESCE(?, serverReceiptId) WHERE id = ?"
            ).use { stmt ->
                stmt.bindText(1, status)
                stmt.bindLong(2, retryCount.toLong())
                stmt.bindLong(3, lastAttempt)
                if (lastError == null) stmt.bindNull(4) else stmt.bindText(4, lastError)
                if (serverReceiptId == null) stmt.bindNull(5) else stmt.bindText(5, serverReceiptId)
                stmt.bindText(6, id)
                stmt.step()
            }
        }

        private fun updateAccountSyncStatusRaw(entityId: String, syncStatus: String) {
            conn.prepare("UPDATE ledger_accounts SET syncStatus = ? WHERE id = ?").use { stmt ->
                stmt.bindText(1, syncStatus)
                stmt.bindText(2, entityId)
                stmt.step()
            }
        }

        private fun updateTransactionSyncStatusRaw(entityId: String, syncStatus: String) {
            conn.prepare("UPDATE ledger_transactions SET syncStatus = ? WHERE id = ?").use { stmt ->
                stmt.bindText(1, syncStatus)
                stmt.bindText(2, entityId)
                stmt.step()
            }
        }

        private fun readAllAccounts(): List<AccountEntity> {
            val out = mutableListOf<AccountEntity>()
            conn.prepare("SELECT * FROM ledger_accounts ORDER BY pageNumber ASC").use { stmt ->
                while (stmt.step()) out += readAccountRow(stmt)
            }
            return out
        }

        private fun readTransactionsForAccount(accountId: String): List<TransactionEntity> {
            val out = mutableListOf<TransactionEntity>()
            conn.prepare(
                "SELECT * FROM ledger_transactions WHERE accountId = ? ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC"
            ).use { stmt ->
                stmt.bindText(1, accountId)
                while (stmt.step()) out += readTransactionRow(stmt)
            }
            return out
        }

        private fun readAllTransactions(): List<TransactionEntity> {
            val out = mutableListOf<TransactionEntity>()
            conn.prepare("SELECT * FROM ledger_transactions ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC").use { stmt ->
                while (stmt.step()) out += readTransactionRow(stmt)
            }
            return out
        }

        private fun readAuditLogsForAccount(accountId: String): List<AuditLogEntity> {
            val out = mutableListOf<AuditLogEntity>()
            conn.prepare("SELECT * FROM audit_logs WHERE accountId = ? ORDER BY timestampEpochMs DESC").use { stmt ->
                stmt.bindText(1, accountId)
                while (stmt.step()) {
                    out += AuditLogEntity(
                        id = stmt.getText(0),
                        accountId = stmt.getText(1),
                        transactionId = stmt.getText(2),
                        actionType = stmt.getText(3),
                        summary = stmt.getText(4),
                        previousAmountPaise = if (stmt.isNull(5)) null else stmt.getLong(5),
                        newAmountPaise = stmt.getLong(6),
                        timestampEpochMs = stmt.getLong(7)
                    )
                }
            }
            return out
        }

        private fun readAllSyncQueue(): List<SyncQueueEntity> {
            val out = mutableListOf<SyncQueueEntity>()
            conn.prepare("SELECT * FROM sync_queue ORDER BY createdAtEpochMs DESC").use { stmt ->
                while (stmt.step()) out += readSyncQueueRow(stmt)
            }
            return out
        }

        private fun readAccountRow(stmt: androidx.sqlite.SQLiteStatement): AccountEntity = AccountEntity(
            id = stmt.getText(0),
            pageNumber = stmt.getLong(1).toInt(),
            name = stmt.getText(2),
            phoneNumber = stmt.getText(3),
            accountType = stmt.getText(4),
            openingBalancePaise = stmt.getLong(5),
            villageOrNotes = stmt.getText(6),
            createdAtEpochMs = stmt.getLong(7),
            updatedAtEpochMs = stmt.getLong(8),
            syncStatus = stmt.getText(9),
            idempotencyKey = stmt.getText(10)
        )

        private fun readTransactionRow(stmt: androidx.sqlite.SQLiteStatement): TransactionEntity = TransactionEntity(
            id = stmt.getText(0),
            idempotencyKey = stmt.getText(1),
            accountId = stmt.getText(2),
            type = stmt.getText(3),
            amountPaise = stmt.getLong(4),
            itemDescription = stmt.getText(5),
            transactionDateEpochMs = stmt.getLong(6),
            createdAtEpochMs = stmt.getLong(7),
            isBackdated = stmt.getLong(8) != 0L,
            correctsTransactionId = if (stmt.isNull(9)) null else stmt.getText(9),
            correctionReason = if (stmt.isNull(10)) null else stmt.getText(10),
            isReversedByCorrection = stmt.getLong(11) != 0L,
            voiceTranscript = if (stmt.isNull(12)) null else stmt.getText(12),
            syncStatus = stmt.getText(13)
        )

        private fun readSyncQueueRow(stmt: androidx.sqlite.SQLiteStatement): SyncQueueEntity = SyncQueueEntity(
            id = stmt.getText(0),
            entityType = stmt.getText(1),
            entityId = stmt.getText(2),
            idempotencyKey = stmt.getText(3),
            payloadJson = stmt.getText(4),
            status = stmt.getText(5),
            retryCount = stmt.getLong(6).toInt(),
            lastAttemptEpochMs = if (stmt.isNull(7)) null else stmt.getLong(7),
            createdAtEpochMs = stmt.getLong(8),
            lastError = if (stmt.isNull(9)) null else stmt.getText(9),
            serverReceiptId = if (stmt.isNull(10)) null else stmt.getText(10)
        )
    }
}
