package com.example

import androidx.room.RoomOpenDelegate
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.example.core.data.local.AccountEntity
import com.example.core.data.local.AuditLogEntity
import com.example.core.data.local.SimpbookDao
import com.example.core.data.local.SimpbookDatabase_Impl
import com.example.core.data.local.SimpbookSyncPersistenceDao
import com.example.core.data.local.SyncMetadataEntity
import com.example.core.data.local.SyncQueueEntity
import com.example.core.data.local.TransactionEntity
import com.example.core.data.repository.LedgerRepositoryImpl
import com.example.core.data.sync.AuthenticatedSupabasePushGateway
import com.example.core.data.sync.CloudAuthManager
import com.example.core.data.sync.RoomSyncMetadataStore
import com.shivapeddi.simpbook.core.data.sync.AccountOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.CorrectionOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.OutboxPayloadCodec
import com.shivapeddi.simpbook.core.data.sync.SupabaseClassifiedError
import com.shivapeddi.simpbook.core.data.sync.SupabasePostgrestErrorParser
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcExecutor
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcOutcome
import com.shivapeddi.simpbook.core.data.sync.SyncBackoffPolicy
import com.shivapeddi.simpbook.core.data.sync.TransactionOutboxPayloadV2
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionReadResult
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionStore
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.VerifiedMerchantProfile
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.SyncConflictDetailCodec
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end Phase 3B-2 integration suite executing:
 * [LedgerRepositoryImpl] -> [AuthenticatedSupabasePushGateway] -> [CloudAuthManager] ->
 * [RoomSyncMetadataStore] -> real SQLite 3.x Room v3 database (`SimpbookDatabase_Impl`).
 */
class PushSyncEndToEndTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var connection: SQLiteConnection
    private lateinit var sqliteStore: SqliteRoomV3Harness
    private lateinit var metadataStore: RoomSyncMetadataStore
    private lateinit var sessionStore: InMemoryCloudSessionStore
    private lateinit var authProvider: ScriptableAuthProvider
    private lateinit var bootstrapProvider: ScriptableBootstrapProvider
    private lateinit var authManager: CloudAuthManager

    private var nowEpochMs = 1_765_000_000_000L
    private var isOnline = true

    private val merchantId = "11111111-1111-4111-8111-111111111111"
    private val otherMerchantId = "22222222-2222-4222-8222-222222222222"

    @Before
    fun setUp() {
        val dbFile = File(tempFolder.newFolder("push_e2e_db"), "simpbook_v3_e2e.db")
        connection = BundledSQLiteDriver().open(dbFile.absolutePath)
        createRoomV3Schema(connection)
        sqliteStore = SqliteRoomV3Harness(connection)
        metadataStore = RoomSyncMetadataStore(dao = sqliteStore, syncPersistenceDao = sqliteStore)
        sessionStore = InMemoryCloudSessionStore()
        authProvider = ScriptableAuthProvider(
            merchantId = merchantId,
            clock = { nowEpochMs }
        )
        bootstrapProvider = ScriptableBootstrapProvider(merchantId = merchantId)
        authManager = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = authProvider,
            bootstrapProvider = bootstrapProvider,
            syncMetadataStore = metadataStore,
            clockEpochMs = { nowEpochMs }
        )
    }

    @After
    fun tearDown() {
        connection.close()
    }

    private suspend fun signInVerifyAndBindMerchant(
        status: MerchantAccountStatus = MerchantAccountStatus.ACTIVE
    ) {
        bootstrapProvider.accountStatus = status
        val state = authManager.verifyEmailOtpAndBootstrap(
            email = "merchant@kirana.in",
            otpCode = "123456",
            shopName = "Sri Balaji Kirana",
            preferredLanguage = "TELUGU"
        ).getOrThrow()
        assertTrue(state is MerchantOwnershipState.RequiresFirstBindConfirmation)
        if (status == MerchantAccountStatus.ACTIVE) {
            val bound = authManager.confirmFirstTimeLedgerBinding(userConfirmed = true).getOrThrow()
            assertTrue(bound is MerchantOwnershipState.VerifiedMatch)
        }
    }

    private fun createRepo(executor: SupabasePushRpcExecutor): LedgerRepositoryImpl {
        val gateway = AuthenticatedSupabasePushGateway(
            cloudAuthManager = authManager,
            syncMetadataStore = metadataStore,
            pushRpcExecutor = executor,
            connectivityChecker = { isOnline }
        )
        return LedgerRepositoryImpl(
            dao = sqliteStore,
            remoteSyncGateway = gateway,
            clock = { nowEpochMs },
            syncPersistenceDao = sqliteStore
        )
    }

    @Test
    fun `end to end push persists receipts, serverSyncSeq, audit logs, preserves original tx seq, and keeps local pageNumber`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(
            clock = { nowEpochMs },
            accountResolvedPageOverride = 9 // Server resolved page differs from local page 1 (Option B!)
        )
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount(
            name = "Venkatesh Kirana",
            phoneNumber = "9848011223",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 25_000L,
            villageOrNotes = "Main Bazaar"
        ).getOrThrow()
        assertEquals(1, account.pageNumber)

        val origTx = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_orig_tx_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 50_000L,
            itemDescription = "Rice 10kg",
            transactionDateEpochMs = nowEpochMs - 1_000L,
            isBackdated = false,
            voiceTranscript = "Venkatesh 500 udhaar"
        ).getOrThrow()

        // First push: syncs account (seq=10, resolved_page=9) and origTx (seq=20)
        val pass1 = repo.syncPendingQueue(SyncTriggerMode.AUTOMATIC).getOrThrow()
        assertEquals(2, pass1.acknowledgedCount)
        assertEquals(0, pass1.remainingPendingCount)

        val syncedAccount = sqliteStore.getAccountById(account.id)!!
        assertEquals("SYNCED", syncedAccount.syncStatus)
        assertEquals(10L, syncedAccount.serverSyncSeq)
        // Option B: local pageNumber MUST NOT be mutated during push ACK!
        assertEquals(1, syncedAccount.pageNumber)

        val syncedOrigTxBeforeCorr = sqliteStore.getTransactionById(origTx.id)!!
        assertEquals("SYNCED", syncedOrigTxBeforeCorr.syncStatus)
        assertEquals(20L, syncedOrigTxBeforeCorr.serverSyncSeq)
        val origAuditBeforeCorr = sqliteStore.getAuditLogForTransaction(origTx.id)!!
        assertEquals(20L, origAuditBeforeCorr.serverSyncSeq)

        // Now record a correction against the already-synced original tx
        nowEpochMs += 5_000L
        val corrTx = repo.recordTransactionCorrection(
            originalTransactionId = origTx.id,
            newType = TransactionType.CREDIT_GIVEN,
            newAmountPaise = 45_000L,
            newItemDescription = "Rice 9kg",
            correctionReason = "Bag weighed 9kg"
        ).getOrThrow()

        // Locally, original tx syncStatus flipped to PENDING by correctTransactionTransactional,
        // while its queue entry is SYNCED + serverSyncSeq == 20.
        assertEquals("PENDING", sqliteStore.getTransactionById(origTx.id)!!.syncStatus)

        // Second push: correction passes strict positive-evidence check and syncs with seq=30
        nowEpochMs += 5_000L
        val pass2 = repo.syncPendingQueue(SyncTriggerMode.AUTOMATIC).getOrThrow()
        assertEquals(1, pass2.acknowledgedCount)
        assertEquals(0, pass2.remainingPendingCount)
        assertEquals(
            listOf("ACCOUNT", "TRANSACTION", "TRANSACTION_CORRECTION"),
            rpcExecutor.callOrder
        )

        // Final Correction #1: original tx syncStatus restored to SYNCED, AND its serverSyncSeq stays 20 (NOT 30!)
        val origTxAfterCorr = sqliteStore.getTransactionById(origTx.id)!!
        assertEquals("SYNCED", origTxAfterCorr.syncStatus)
        assertEquals(20L, origTxAfterCorr.serverSyncSeq)

        // Correction tx and its CORRECTED audit log receive seq=30
        val corrTxAfter = sqliteStore.getTransactionById(corrTx.id)!!
        assertEquals("SYNCED", corrTxAfter.syncStatus)
        assertEquals(30L, corrTxAfter.serverSyncSeq)
        val corrAuditAfter = sqliteStore.getAuditLogForTransaction(corrTx.id)!!
        assertEquals("CORRECTED", corrAuditAfter.actionType)
        assertEquals(30L, corrAuditAfter.serverSyncSeq)

        // Original CREATED audit log keeps seq=20 untouched
        assertEquals(20L, sqliteStore.getAuditLogForTransaction(origTx.id)!!.serverSyncSeq)

        // sync_metadata.lastPushEpochMs updated atomically
        assertEquals(nowEpochMs, metadataStore.getSyncMetadata().lastPushEpochMs)
    }

    @Test
    fun `idempotent retry after lost ACK recovers with wasDuplicate true and zero duplicate remote rows`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(
            clock = { nowEpochMs },
            timeoutAfterPersistForKeys = mutableSetOf("idem_lost_ack_e2e")
        )
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount("Raju Store", "", AccountType.CUSTOMER, 0L, "").getOrThrow()
        val tx = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_lost_ack_e2e",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 30_000L,
            itemDescription = "Sugar",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Attempt 1: Account syncs, tx persists on server then times out before ACK arrives
        val run1 = repo.syncPendingQueue(SyncTriggerMode.AUTOMATIC).getOrThrow()
        assertEquals(1, run1.acknowledgedCount)
        assertEquals(1, run1.failedRetryableCount)
        assertEquals(SyncFailureReason.TIMEOUT, run1.lastFailureReason)
        assertEquals("FAILED", sqliteStore.getTransactionById(tx.id)!!.syncStatus)
        assertEquals(2, rpcExecutor.persistedByKey.size)

        // Attempt 2 after backoff window: server returns was_duplicate = true with exact same seq/receipt
        nowEpochMs += 10_000L
        val run2 = repo.syncPendingQueue(SyncTriggerMode.AUTOMATIC).getOrThrow()
        assertTrue(run2.isFullySynced)
        assertEquals(1, run2.acknowledgedCount)
        assertEquals(1, run2.duplicateAcknowledgedCount)
        assertEquals(2, rpcExecutor.persistedByKey.size) // zero duplicates!
        assertEquals("SYNCED", sqliteStore.getTransactionById(tx.id)!!.syncStatus)
        assertEquals(20L, sqliteStore.getTransactionById(tx.id)!!.serverSyncSeq)
    }

    @Test
    fun `correction conflict 40901 preserves both records, stores winning correction id, flags reconciliation, and does not block unrelated items`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(clock = { nowEpochMs })
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount("Sita Devi", "", AccountType.CUSTOMER, 10_000L, "").getOrThrow()
        val origTx = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_sita_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 50_000L,
            itemDescription = "Oil",
            transactionDateEpochMs = nowEpochMs - 2_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()
        repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()

        // Create local correction AND another unrelated transaction on the same account
        val corrTx = repo.recordTransactionCorrection(
            originalTransactionId = origTx.id,
            newType = TransactionType.CREDIT_GIVEN,
            newAmountPaise = 40_000L,
            newItemDescription = "Oil 2L",
            correctionReason = "Price adjustment"
        ).getOrThrow()
        val unrelatedTx = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_sita_unrelated_2",
            type = TransactionType.PAYMENT_RECEIVED,
            amountPaise = 15_000L,
            itemDescription = "Cash Jama",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Server rejects correction with 40901 + DETAIL winning_correction_id
        rpcExecutor.scriptedHttpErrorForKey[corrTx.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(
                409,
                """{"code":"40901","message":"CONFLICT_ALREADY_CORRECTED","details":"winning_correction_id=tx_corr_remote_winner_77"}"""
            )

        val summary = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(1, summary.acknowledgedCount) // unrelatedTx synced!
        assertEquals(1, summary.conflictCount) // corrTx quarantined!
        assertEquals(0, summary.remainingPendingCount)

        // Both original tx and local correction are preserved locally (zero deletions)
        val allTxs = repo.observeTransactionsForAccount(account.id).first()
        assertEquals(3, allTxs.size)
        assertEquals(SyncStatus.SYNCED, allTxs.first { it.id == unrelatedTx.id }.syncStatus)
        assertEquals(SyncStatus.CONFLICT, allTxs.first { it.id == corrTx.id }.syncStatus)

        // Winning correction ID encoded via SyncConflictDetailCodec in sync_queue.lastError
        val corrQueue = sqliteStore.getSyncQueueEntryForEntity("TRANSACTION_CORRECTION", corrTx.id)!!
        assertEquals("CONFLICT", corrQueue.status)
        val parsed = SyncConflictDetailCodec.decode(corrQueue.lastError)
        assertNotNull(parsed)
        assertEquals("40901", parsed!!.errorCode)
        assertEquals("tx_corr_remote_winner_77", parsed.winningCorrectionId)

        // Domain AccountBalanceSummary explicitly flags awaiting authoritative reconciliation
        val balance = FinancialCalculator.calculateAccountBalance(account, allTxs)
        assertEquals(1, balance.unresolvedConflictCount)
        assertEquals(1, balance.unresolvedCorrectionConflictCount)
        assertTrue(balance.requiresAuthoritativeReconciliation)
        assertFalse(balance.isBalanceAuthoritative)
    }

    @Test
    fun `strict positive-evidence parent dependency gate defers unsynced or conflict parents and quarantines missing local parents`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(clock = { nowEpochMs })
        val repo = createRepo(rpcExecutor)

        // Case A: Account exists locally (PENDING, serverSyncSeq=null) with ABSENT sync_queue row -> MUST DEFER child!
        val accNoQueue = repo.createAccount("Missing Queue Parent", "", AccountType.CUSTOMER, 0L, "").getOrThrow()
        val childOfNoQueue = repo.recordConfirmedTransaction(
            accountId = accNoQueue.id,
            idempotencyKey = "idem_child_no_parent_q",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 10_000L,
            itemDescription = "Salt",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()
        // Delete ONLY the ACCOUNT queue row to simulate missing queue entry without sync proof
        connection.execSQL("DELETE FROM sync_queue WHERE entityType = 'ACCOUNT' AND entityId = '${accNoQueue.id}'")

        val runA = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(0, runA.attemptedCount)
        assertEquals(1, runA.deferredCount)
        assertEquals(0, rpcExecutor.callOrder.size)
        assertEquals(0, sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", childOfNoQueue.id)!!.retryCount)
        assertEquals("PENDING", sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", childOfNoQueue.id)!!.status)

        // Case B: Parent account quarantined in CONFLICT -> child stays PENDING deferred (no CONFLICT cascade, 0 RPCs)
        val accConflict = repo.createAccount("Conflict Parent", "", AccountType.CUSTOMER, 0L, "").getOrThrow()
        val childOfConflict = repo.recordConfirmedTransaction(
            accountId = accConflict.id,
            idempotencyKey = "idem_child_conflict_parent",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 12_000L,
            itemDescription = "Tea",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()
        rpcExecutor.scriptedHttpErrorForKey[accConflict.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(409, """{"code":"40903","message":"IDEMPOTENCY_KEY_REUSE_MISMATCH"}""")

        val runB = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(1, runB.conflictCount) // parent quarantined
        assertEquals(2, runB.deferredCount) // childOfNoQueue + childOfConflict both deferred!
        assertEquals(listOf("ACCOUNT"), rpcExecutor.callOrder) // child RPC NEVER sent!
        assertEquals("PENDING", sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", childOfConflict.id)!!.status)
        assertEquals(0, sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", childOfConflict.id)!!.retryCount)

        // Case C: Child transaction whose parent account is genuinely absent locally -> quarantined MISSING_LOCAL_PARENT (0 RPCs)
        val orphanPayload = OutboxPayloadCodec.encodeTransaction(
            TransactionOutboxPayloadV2(
                id = "tx_orphan_1",
                accountId = "acc_genuinely_missing",
                idempotencyKey = "idem_orphan_1",
                type = "CREDIT_GIVEN",
                amountPaise = 5_000L,
                itemDescription = "Orphan",
                transactionDateEpochMs = nowEpochMs,
                createdAtEpochMs = nowEpochMs,
                isBackdated = false,
                auditLogId = "audit_orphan_1",
                auditSummary = "Orphan"
            )
        )
        sqliteStore.insertSyncQueueEntry(
            SyncQueueEntity(
                id = "sync_orphan_1",
                entityType = "TRANSACTION",
                entityId = "tx_orphan_1",
                idempotencyKey = "idem_orphan_1",
                payloadJson = orphanPayload,
                status = "PENDING",
                retryCount = 0,
                lastAttemptEpochMs = null,
                createdAtEpochMs = nowEpochMs
            )
        )
        rpcExecutor.callOrder.clear()
        val runC = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(1, runC.conflictCount)
        assertEquals(0, rpcExecutor.callOrder.size)
        val orphanQ = sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", "tx_orphan_1")!!
        assertEquals("CONFLICT", orphanQ.status)
        assertTrue(orphanQ.lastError.orEmpty().contains("MISSING_LOCAL_PARENT"))

        // Case D: Server returns P0002 when local parent DOES exist -> retryable FAILED (DEPENDENCY_MISSING), NOT CONFLICT
        val accSynced = repo.createAccount("Synced Parent", "", AccountType.CUSTOMER, 0L, "").getOrThrow()
        val txP0002 = repo.recordConfirmedTransaction(
            accountId = accSynced.id,
            idempotencyKey = "idem_p0002_retryable",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 8_000L,
            itemDescription = "Soap",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()
        rpcExecutor.scriptedHttpErrorForKey[txP0002.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(404, """{"code":"P0002","message":"ACCOUNT_NOT_FOUND"}""")

        val runD = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(1, runD.acknowledgedCount) // accSynced
        assertEquals(1, runD.failedRetryableCount) // txP0002 retryable
        assertEquals(SyncFailureReason.DEPENDENCY_MISSING, runD.lastFailureReason)
        assertEquals("FAILED", sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", txP0002.id)!!.status)
    }

    @Test
    fun `clock skew 22023 retries with preserved payload and succeeds while other 22023 quarantines to CONFLICT`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(clock = { nowEpochMs })
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount("Clock Skew Store", "", AccountType.CUSTOMER, 0L, "").getOrThrow()
        val txClockSkew = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_clock_skew_tx",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 20_000L,
            itemDescription = "Milk",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()
        val txBadValidation = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_other_22023_tx",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 25_000L,
            itemDescription = "Bread",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val originalPayload = sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", txClockSkew.id)!!.payloadJson
        rpcExecutor.scriptedHttpErrorForKey[txClockSkew.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(400, """{"code":"22023","message":"INVALID_TRANSACTION_DATE: future timestamp"}""")
        rpcExecutor.scriptedHttpErrorForKey[txBadValidation.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(400, """{"code":"22023","message":"INVALID_ACCOUNT_TYPE"}""")

        val run1 = repo.syncPendingQueue(SyncTriggerMode.AUTOMATIC).getOrThrow()
        assertEquals(1, run1.acknowledgedCount) // account
        assertEquals(1, run1.failedRetryableCount) // txClockSkew
        assertEquals(1, run1.conflictCount) // txBadValidation
        assertEquals("FAILED", sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", txClockSkew.id)!!.status)
        assertEquals("CONFLICT", sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", txBadValidation.id)!!.status)
        assertEquals(originalPayload, sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", txClockSkew.id)!!.payloadJson)

        // Clock aligns & error clears -> retry after backoff succeeds with identical payload
        rpcExecutor.scriptedHttpErrorForKey.remove(txClockSkew.idempotencyKey)
        nowEpochMs += 10_000L
        val run2 = repo.syncPendingQueue(SyncTriggerMode.AUTOMATIC).getOrThrow()
        assertEquals(1, run2.acknowledgedCount)
        assertEquals("SYNCED", sqliteStore.getTransactionById(txClockSkew.id)!!.syncStatus)
    }

    @Test
    fun `automatic mode enforces backoff and 20-attempt cap while manual mode bypasses both`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(clock = { nowEpochMs })
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount("Retry Cap Store", "", AccountType.CUSTOMER, 0L, "").getOrThrow()
        rpcExecutor.scriptedHttpErrorForKey[account.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(503, """{"message":"Service Unavailable"}""")

        // Attempt 1 fails -> retryCount == 1, backoff == 5s
        val run1 = repo.syncPendingQueue(SyncTriggerMode.AUTOMATIC).getOrThrow()
        assertEquals(1, run1.failedRetryableCount)

        // 2s later: AUTOMATIC defers due to backoff (0 RPCs)
        nowEpochMs += 2_000L
        rpcExecutor.callOrder.clear()
        val runDeferred = repo.syncPendingQueue(SyncTriggerMode.AUTOMATIC).getOrThrow()
        assertEquals(0, runDeferred.attemptedCount)
        assertEquals(1, runDeferred.deferredCount)
        assertTrue(rpcExecutor.callOrder.isEmpty())

        // Simulate 20 failed attempts reached
        val accQ = sqliteStore.getSyncQueueEntryForEntity("ACCOUNT", account.id)!!
        sqliteStore.updateSyncQueueOutcome(
            id = accQ.id,
            status = "FAILED",
            retryCount = SyncBackoffPolicy.MAX_AUTOMATIC_RETRY_ATTEMPTS,
            lastAttempt = nowEpochMs,
            lastError = "Service Unavailable",
            serverReceiptId = null
        )

        // Even 1 hour later, AUTOMATIC skips capped item without deleting or quarantining
        nowEpochMs += 3_600_000L
        rpcExecutor.scriptedHttpErrorForKey.remove(account.idempotencyKey)
        val runCapped = repo.syncPendingQueue(SyncTriggerMode.AUTOMATIC).getOrThrow()
        assertEquals(0, runCapped.attemptedCount)
        assertEquals(1, runCapped.cappedRetryCount)
        assertTrue(rpcExecutor.callOrder.isEmpty())
        assertEquals("FAILED", sqliteStore.getSyncQueueEntryForEntity("ACCOUNT", account.id)!!.status)

        // MANUAL bypasses both backoff and 20-attempt cap and succeeds!
        val runManual = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertTrue(runManual.isFullySynced)
        assertEquals(1, runManual.acknowledgedCount)
        assertEquals("SYNCED", sqliteStore.getAccountById(account.id)!!.syncStatus)
    }

    @Test
    fun `http 403 and generic 42501 halt batch as AUTHORIZATION_FORBIDDEN with zero token refreshes`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(clock = { nowEpochMs })
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount("Forbidden Test", "", AccountType.CUSTOMER, 0L, "").getOrThrow()
        val tx = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_forbidden_tx",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 10_000L,
            itemDescription = "Item",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // 1. Generic HTTP 403
        rpcExecutor.scriptedHttpErrorForKey[account.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(403, """{"message":"Permission denied"}""")

        val run403 = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(1, run403.attemptedCount)
        assertEquals(SyncFailureReason.AUTHORIZATION_FORBIDDEN, run403.lastFailureReason)
        assertEquals(0, authProvider.refreshCount) // Final Correction #3: ZERO token refreshes!
        assertNotNull(sqliteStore.getAccountById(account.id))
        assertEquals("PENDING", sqliteStore.getTransactionById(tx.id)!!.syncStatus) // batch halted cleanly

        // 2. Generic SQLSTATE 42501 RLS violation
        rpcExecutor.scriptedHttpErrorForKey[account.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(403, """{"code":"42501","message":"new row violates row-level security policy"}""")

        val run42501 = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(SyncFailureReason.AUTHORIZATION_FORBIDDEN, run42501.lastFailureReason)
        assertEquals(0, authProvider.refreshCount) // Still ZERO token refreshes!
    }

    @Test
    fun `explicit 401 triggers max one single-flight refresh and replay and halts cleanly on repeated 401`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(clock = { nowEpochMs })
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount("Refresh Replay Store", "", AccountType.CUSTOMER, 0L, "").getOrThrow()

        // First call returns 401 PGRST301, second call (after refresh) succeeds
        rpcExecutor.oneShotErrorsByKey[account.idempotencyKey] = ArrayDeque(
            listOf(SupabasePostgrestErrorParser.parse(401, """{"code":"PGRST301","message":"JWT expired"}"""))
        )

        val run1 = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertTrue(run1.isFullySynced)
        assertEquals(1, run1.acknowledgedCount)
        assertEquals(1, authProvider.refreshCount)
        assertEquals("jwt_refreshed_1", rpcExecutor.lastTokenReceived)

        // Now test double-401: must refresh AT MOST ONCE and halt cleanly
        val tx = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_double_401",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 15_000L,
            itemDescription = "Dal",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()
        rpcExecutor.scriptedHttpErrorForKey[tx.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(401, """{"code":"28000","message":"UNAUTHENTICATED"}""")

        val run2 = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(1, run2.failedRetryableCount)
        assertEquals(SyncFailureReason.AUTHENTICATION_REQUIRED, run2.lastFailureReason)
        assertEquals(2, authProvider.refreshCount) // only +1 refresh for run2, never loops!
    }

    @Test
    fun `sqlstate 28000 ACTIVE_MERCHANT_NOT_FOUND and ambiguous 28000 reverify ownership fail closed`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(clock = { nowEpochMs })
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount("28000 Test Store", "", AccountType.CUSTOMER, 0L, "").getOrThrow()

        // Subcase A: Ambiguous 28000 where bootstrap explicitly returns SessionExpired -> 1 refresh + reverify -> replay succeeds!
        rpcExecutor.oneShotErrorsByKey[account.idempotencyKey] = ArrayDeque(
            listOf(SupabasePostgrestErrorParser.parse(400, """{"code":"28000","message":"invalid authorization specification"}"""))
        )
        bootstrapProvider.oneShotFailure = CloudAuthException(CloudAuthError.SessionExpired, "Token expired on bootstrap")

        val runA = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertTrue(runA.isFullySynced)
        assertEquals(1, authProvider.refreshCount)
        assertEquals("SYNCED", sqliteStore.getAccountById(account.id)!!.syncStatus)

        // Subcase B: Ambiguous 28000 where bootstrap returns VerifiedMatch + ACTIVE -> fail closed (0 refreshes, no loop!)
        val txB = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_28000_ambiguous_fail_closed",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 10_000L,
            itemDescription = "Rice",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()
        rpcExecutor.scriptedHttpErrorForKey[txB.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(400, """{"code":"28000","message":"authorization error"}""")
        val refreshesBeforeB = authProvider.refreshCount

        val runB = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(SyncFailureReason.AUTHENTICATION_REQUIRED, runB.lastFailureReason)
        assertEquals(refreshesBeforeB, authProvider.refreshCount) // 0 extra refreshes!

        // Subcase C: 28000 ACTIVE_MERCHANT_NOT_FOUND -> re-verifies status without clearing tokens, marks blocked, halts
        bootstrapProvider.accountStatus = MerchantAccountStatus.PENDING_DELETION
        rpcExecutor.scriptedHttpErrorForKey[txB.idempotencyKey] =
            SupabasePostgrestErrorParser.parse(400, """{"code":"28000","message":"ACTIVE_MERCHANT_NOT_FOUND"}""")

        val runC = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(SyncFailureReason.MERCHANT_NOT_ACTIVE, runC.lastFailureReason)
        assertEquals("MERCHANT_PENDING_DELETION", metadataStore.getSyncMetadata().syncBlockedReason)
        // Session tokens were NOT wiped!
        assertTrue(sessionStore.readSession() is CloudSessionReadResult.Present)
    }

    @Test
    fun `ownership gates block push with zero RPCs and zero DB mutations across all unverified states`() = runBlocking {
        val rpcExecutor = StatefulPushRpcExecutor(clock = { nowEpochMs })
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount("Ownership Gate Store", "", AccountType.CUSTOMER, 5_000L, "").getOrThrow()

        // 1. Unauthenticated
        val unauthRun = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertTrue(unauthRun.ownershipBlocked)
        assertEquals(0, rpcExecutor.callOrder.size)
        assertEquals("PENDING", sqliteStore.getAccountById(account.id)!!.syncStatus)

        // 2. AuthenticatedUnverified (restored session without bootstrap)
        sessionStore.saveSession(
            CloudAuthSession("jwt_1", "rt_1", merchantId, "merchant@kirana.in", nowEpochMs + 3_600_000L)
        )
        authManager.restoreSession()
        val unverifiedRun = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertTrue(unverifiedRun.ownershipBlocked)
        assertEquals(0, rpcExecutor.callOrder.size)

        // 3. RequiresFirstBindConfirmation (bootstrap complete, user NOT yet confirmed)
        authManager.verifyEmailOtpAndBootstrap("merchant@kirana.in", "123456", "Shop", "ENGLISH").getOrThrow()
        val firstBindRun = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertTrue(firstBindRun.ownershipBlocked)
        assertEquals(0, rpcExecutor.callOrder.size)

        // 4. MerchantMismatch (ledger bound to otherMerchantId)
        metadataStore.bindFirstMerchant(otherMerchantId, "ACTIVE", nowEpochMs)
        val mismatchState = authManager.verifyEmailOtpAndBootstrap("merchant@kirana.in", "123456", "Shop", "ENGLISH").getOrThrow()
        assertTrue(mismatchState is MerchantOwnershipState.MerchantMismatch)
        val mismatchRun = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertTrue(mismatchRun.ownershipBlocked)
        assertEquals(0, rpcExecutor.callOrder.size)
        assertEquals(otherMerchantId, metadataStore.getSyncMetadata().linkedMerchantId) // Never overwritten!
        assertEquals("PENDING", sqliteStore.getAccountById(account.id)!!.syncStatus)
        assertEquals(0, sqliteStore.getSyncQueueEntryForEntity("ACCOUNT", account.id)!!.retryCount)
    }

    @Test
    fun `legacy pre-v3 outbox payload auto-hydrates before push and offline keeps ledger intact`() = runBlocking {
        signInVerifyAndBindMerchant()
        val rpcExecutor = StatefulPushRpcExecutor(clock = { nowEpochMs })
        val repo = createRepo(rpcExecutor)

        val account = repo.createAccount("Legacy Hydration Store", "9848099999", AccountType.CUSTOMER, 15_000L, "Lane 1").getOrThrow()
        val accQ = sqliteStore.getSyncQueueEntryForEntity("ACCOUNT", account.id)!!
        sqliteStore.updateSyncQueuePayload(accQ.id, """{"id":"${account.id}"}""")

        // Offline: 0 RPCs, local ledger stays intact
        isOnline = false
        val offlineRun = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertTrue(offlineRun.isOffline)
        assertEquals(0, rpcExecutor.callOrder.size)
        assertEquals("PENDING", sqliteStore.getAccountById(account.id)!!.syncStatus)

        // Online: auto-hydrates v1 -> v2 (excluding phoneNumber) and pushes cleanly
        isOnline = true
        val onlineRun = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertTrue(onlineRun.isFullySynced)
        assertEquals(1, onlineRun.acknowledgedCount)
        val hydratedQ = sqliteStore.getSyncQueueEntryForEntity("ACCOUNT", account.id)!!
        assertTrue(OutboxPayloadCodec.isCurrentSchemaVersion(hydratedQ.payloadJson))
        assertFalse(hydratedQ.payloadJson.contains("9848099999"))
    }

    // -------------------------------------------------------------------------
    // Deterministic Test Fakes & Real SQLite 3.x Room v3 Harness
    // -------------------------------------------------------------------------

    private class InMemoryCloudSessionStore : CloudSessionStore {
        private var current: CloudAuthSession? = null
        override suspend fun readSession(): CloudSessionReadResult =
            current?.let { CloudSessionReadResult.Present(it) } ?: CloudSessionReadResult.Empty

        override suspend fun saveSession(session: CloudAuthSession) {
            current = session
        }

        override suspend fun clearSession() {
            current = null
        }
    }

    private class ScriptableAuthProvider(
        private val merchantId: String,
        private val clock: () -> Long
    ) : CloudAuthProvider {
        var refreshCount: Int = 0

        override suspend fun sendEmailOtp(email: String): Result<Unit> = Result.success(Unit)

        override suspend fun verifyEmailOtp(email: String, otpCode: String): Result<CloudAuthSession> =
            Result.success(
                CloudAuthSession(
                    accessToken = "jwt_initial",
                    refreshToken = "rt_initial",
                    userId = merchantId,
                    email = email,
                    expiresAtEpochMs = clock() + 3_600_000L
                )
            )

        override suspend fun refreshSession(refreshToken: String): Result<CloudAuthSession> {
            refreshCount++
            return Result.success(
                CloudAuthSession(
                    accessToken = "jwt_refreshed_$refreshCount",
                    refreshToken = "rt_refreshed_$refreshCount",
                    userId = merchantId,
                    email = "merchant@kirana.in",
                    expiresAtEpochMs = clock() + 3_600_000L
                )
            )
        }

        override suspend fun signOut(accessToken: String): Result<Unit> = Result.success(Unit)
    }

    private class ScriptableBootstrapProvider(
        private val merchantId: String
    ) : MerchantBootstrapProvider {
        var accountStatus: MerchantAccountStatus = MerchantAccountStatus.ACTIVE
        var oneShotFailure: Throwable? = null

        override suspend fun bootstrapMerchant(
            accessToken: String,
            shopName: String,
            preferredLanguage: String
        ): Result<VerifiedMerchantProfile> {
            oneShotFailure?.let { err ->
                oneShotFailure = null
                return Result.failure(err)
            }
            return Result.success(
                VerifiedMerchantProfile(
                    merchantId = merchantId,
                    shopName = shopName,
                    preferredLanguage = preferredLanguage,
                    accountStatus = accountStatus,
                    lastSyncSeq = 0L
                )
            )
        }
    }

    private class StatefulPushRpcExecutor(
        private val clock: () -> Long,
        private val accountResolvedPageOverride: Int? = null,
        private val timeoutAfterPersistForKeys: MutableSet<String> = mutableSetOf()
    ) : SupabasePushRpcExecutor {
        val callOrder = mutableListOf<String>()
        val persistedByKey = linkedMapOf<String, RemoteSyncAckResult.Acknowledged>()
        val scriptedHttpErrorForKey = mutableMapOf<String, SupabaseClassifiedError>()
        val oneShotErrorsByKey = mutableMapOf<String, ArrayDeque<SupabaseClassifiedError>>()
        var lastTokenReceived: String? = null
        private val seqCounter = AtomicInteger(0)

        private fun handle(
            entityType: String,
            accessToken: String,
            entityId: String,
            idempotencyKey: String,
            resolvedPage: Int?
        ): SupabasePushRpcOutcome {
            lastTokenReceived = accessToken
            callOrder += entityType

            oneShotErrorsByKey[idempotencyKey]?.removeFirstOrNull()?.let { err ->
                return SupabasePushRpcOutcome.HttpError(err)
            }
            scriptedHttpErrorForKey[idempotencyKey]?.let { err ->
                return SupabasePushRpcOutcome.HttpError(err)
            }

            val existing = persistedByKey[idempotencyKey]
            val ack = if (existing != null) {
                existing.copy(wasDuplicate = true, serverTimestampEpochMs = clock())
            } else {
                val seq = seqCounter.incrementAndGet() * 10L
                val created = RemoteSyncAckResult.Acknowledged(
                    entityId = entityId,
                    idempotencyKey = idempotencyKey,
                    serverReceiptId = String.format("10000000-0000-4000-8000-%012d", seq),
                    serverTimestampEpochMs = clock(),
                    wasDuplicate = false,
                    serverSyncSeq = seq,
                    resolvedPageNumber = resolvedPage
                )
                persistedByKey[idempotencyKey] = created
                created
            }

            if (timeoutAfterPersistForKeys.remove(idempotencyKey)) {
                return SupabasePushRpcOutcome.TransportFailure(
                    isTimeout = true,
                    isOffline = false,
                    message = "Socket timeout after server commit"
                )
            }

            return SupabasePushRpcOutcome.Acknowledged(ack)
        }

        override suspend fun pushAccount(
            accessToken: String,
            payload: AccountOutboxPayloadV2
        ): SupabasePushRpcOutcome = handle(
            entityType = "ACCOUNT",
            accessToken = accessToken,
            entityId = payload.id,
            idempotencyKey = payload.idempotencyKey,
            resolvedPage = accountResolvedPageOverride ?: payload.pageNumber
        )

        override suspend fun pushTransaction(
            accessToken: String,
            payload: TransactionOutboxPayloadV2
        ): SupabasePushRpcOutcome = handle(
            entityType = "TRANSACTION",
            accessToken = accessToken,
            entityId = payload.id,
            idempotencyKey = payload.idempotencyKey,
            resolvedPage = null
        )

        override suspend fun pushCorrection(
            accessToken: String,
            payload: CorrectionOutboxPayloadV2
        ): SupabasePushRpcOutcome = handle(
            entityType = "TRANSACTION_CORRECTION",
            accessToken = accessToken,
            entityId = payload.correctionId,
            idempotencyKey = payload.idempotencyKey,
            resolvedPage = null
        )
    }

    private fun createRoomV3Schema(conn: SQLiteConnection) {
        val impl = SimpbookDatabase_Impl()
        val method = SimpbookDatabase_Impl::class.java.getDeclaredMethod("createOpenDelegate")
        method.isAccessible = true
        val delegate = method.invoke(impl) as RoomOpenDelegate
        delegate.createAllTables(conn)
    }

    /**
     * Real SQLite 3.x implementation of both [SimpbookDao] and [SimpbookSyncPersistenceDao]
     * running directly against Room's generated v3 schema.
     */
    private class SqliteRoomV3Harness(
        private val conn: SQLiteConnection
    ) : SimpbookDao, SimpbookSyncPersistenceDao {
        private val tick = MutableStateFlow(0L)
        private fun bump() {
            tick.value = tick.value + 1L
        }

        private fun <T> inTx(block: () -> T): T {
            conn.execSQL("BEGIN IMMEDIATE")
            return try {
                val res = block()
                conn.execSQL("COMMIT")
                bump()
                res
            } catch (t: Throwable) {
                runCatching { conn.execSQL("ROLLBACK") }
                throw t
            }
        }

        override fun observeAllAccounts(): Flow<List<AccountEntity>> = tick.map { readAllAccounts() }
        override suspend fun getAllAccountsList(): List<AccountEntity> = readAllAccounts()
        override suspend fun getAccountById(accountId: String): AccountEntity? =
            conn.prepare("SELECT * FROM ledger_accounts WHERE id = ? LIMIT 1").use { s ->
                s.bindText(1, accountId)
                if (s.step()) readAccount(s) else null
            }

        override suspend fun getMaxPageNumber(): Int =
            conn.prepare("SELECT COALESCE(MAX(pageNumber), 0) FROM ledger_accounts").use { s ->
                if (s.step()) s.getLong(0).toInt() else 0
            }

        override suspend fun insertAccount(account: AccountEntity) {
            insertAccountRaw(account)
            bump()
        }

        override suspend fun updateAccountTimestamp(accountId: String, updatedAt: Long, syncStatus: String) {
            conn.prepare("UPDATE ledger_accounts SET updatedAtEpochMs = ?, syncStatus = ? WHERE id = ?").use { s ->
                s.bindLong(1, updatedAt)
                s.bindText(2, syncStatus)
                s.bindText(3, accountId)
                s.step()
            }
            bump()
        }

        override suspend fun updateAccountTimestampOnly(accountId: String, updatedAt: Long) {
            updateAccountTimestampOnlyRaw(accountId, updatedAt)
            bump()
        }

        override fun observeTransactionsForAccount(accountId: String): Flow<List<TransactionEntity>> =
            tick.map { readTransactionsForAccount(accountId) }

        override fun observeAllTransactions(): Flow<List<TransactionEntity>> =
            tick.map { readAllTransactions() }

        override suspend fun getTransactionById(transactionId: String): TransactionEntity? =
            conn.prepare("SELECT * FROM ledger_transactions WHERE id = ? LIMIT 1").use { s ->
                s.bindText(1, transactionId)
                if (s.step()) readTransaction(s) else null
            }

        override suspend fun getTransactionByIdempotencyKey(idempotencyKey: String): TransactionEntity? =
            conn.prepare("SELECT * FROM ledger_transactions WHERE idempotencyKey = ? LIMIT 1").use { s ->
                s.bindText(1, idempotencyKey)
                if (s.step()) readTransaction(s) else null
            }

        override suspend fun insertTransaction(transaction: TransactionEntity) {
            insertTransactionRaw(transaction)
            bump()
        }

        override suspend fun markTransactionReversed(transactionId: String, syncStatus: String) {
            markTransactionReversedRaw(transactionId, syncStatus)
            bump()
        }

        override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntity>> =
            tick.map { readAuditLogsForAccount(accountId) }

        override suspend fun getAuditLogForTransaction(transactionId: String): AuditLogEntity? =
            conn.prepare("SELECT * FROM audit_logs WHERE transactionId = ? ORDER BY timestampEpochMs ASC LIMIT 1").use { s ->
                s.bindText(1, transactionId)
                if (s.step()) readAudit(s) else null
            }

        override suspend fun insertAuditLog(auditLog: AuditLogEntity) {
            insertAuditLogRaw(auditLog)
            bump()
        }

        override fun observeSyncQueue(): Flow<List<SyncQueueEntity>> = tick.map { readAllSyncQueue() }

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
            ).use { s ->
                while (s.step()) out += readQueue(s)
            }
            return out
        }

        override suspend fun insertSyncQueueEntry(entry: SyncQueueEntity) {
            insertSyncQueueEntryRaw(entry)
            bump()
        }

        override suspend fun updateSyncQueuePayload(id: String, payloadJson: String) {
            conn.prepare("UPDATE sync_queue SET payloadJson = ? WHERE id = ?").use { s ->
                s.bindText(1, payloadJson)
                s.bindText(2, id)
                s.step()
            }
            bump()
        }

        override suspend fun updateSyncQueueStatus(id: String, status: String, retryCount: Int, lastAttempt: Long) {
            conn.prepare("UPDATE sync_queue SET status = ?, retryCount = ?, lastAttemptEpochMs = ? WHERE id = ?").use { s ->
                s.bindText(1, status)
                s.bindLong(2, retryCount.toLong())
                s.bindLong(3, lastAttempt)
                s.bindText(4, id)
                s.step()
            }
            bump()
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
            bump()
        }

        override suspend fun updateAccountSyncStatus(entityId: String, syncStatus: String) {
            conn.prepare("UPDATE ledger_accounts SET syncStatus = ? WHERE id = ?").use { s ->
                s.bindText(1, syncStatus)
                s.bindText(2, entityId)
                s.step()
            }
            bump()
        }

        override suspend fun updateTransactionSyncStatus(entityId: String, syncStatus: String) {
            conn.prepare("UPDATE ledger_transactions SET syncStatus = ? WHERE id = ?").use { s ->
                s.bindText(1, syncStatus)
                s.bindText(2, entityId)
                s.step()
            }
            bump()
        }

        override suspend fun markAccountSynced(entityId: String) = updateAccountSyncStatus(entityId, "SYNCED")
        override suspend fun markTransactionSynced(entityId: String) = updateTransactionSyncStatus(entityId, "SYNCED")

        override suspend fun getSyncMetadata(): SyncMetadataEntity? =
            conn.prepare("SELECT * FROM sync_metadata WHERE id = 1 LIMIT 1").use { s ->
                if (s.step()) {
                    SyncMetadataEntity(
                        id = s.getLong(0).toInt(),
                        linkedMerchantId = if (s.isNull(1)) null else s.getText(1),
                        lastPullSyncSeq = s.getLong(2),
                        lastPushEpochMs = if (s.isNull(3)) null else s.getLong(3),
                        lastPullEpochMs = if (s.isNull(4)) null else s.getLong(4),
                        lastVerifiedEpochMs = if (s.isNull(5)) null else s.getLong(5),
                        merchantAccountStatus = if (s.isNull(6)) null else s.getText(6),
                        syncBlockedReason = if (s.isNull(7)) null else s.getText(7)
                    )
                } else null
            }

        override suspend fun insertSyncMetadataIfAbsent(metadata: SyncMetadataEntity) {
            insertSyncMetadataIfAbsentRaw(metadata)
            bump()
        }

        override suspend fun bindFirstMerchantOnce(
            merchantId: String,
            accountStatus: String,
            verifiedEpochMs: Long
        ): Int {
            conn.prepare(
                """
                UPDATE sync_metadata
                SET linkedMerchantId = ?, merchantAccountStatus = ?, lastVerifiedEpochMs = ?, syncBlockedReason = NULL
                WHERE id = 1 AND linkedMerchantId IS NULL
                """.trimIndent()
            ).use { s ->
                s.bindText(1, merchantId)
                s.bindText(2, accountStatus)
                s.bindLong(3, verifiedEpochMs)
                s.step()
            }
            val changes = conn.prepare("SELECT changes()").use { s -> if (s.step()) s.getLong(0).toInt() else 0 }
            bump()
            return changes
        }

        override suspend fun updateVerifiedMerchantStatus(accountStatus: String, verifiedEpochMs: Long) {
            conn.prepare(
                "UPDATE sync_metadata SET merchantAccountStatus = ?, lastVerifiedEpochMs = ?, syncBlockedReason = NULL WHERE id = 1"
            ).use { s ->
                s.bindText(1, accountStatus)
                s.bindLong(2, verifiedEpochMs)
                s.step()
            }
            bump()
        }

        override suspend fun updateSyncBlockedReason(reason: String?) {
            conn.prepare("UPDATE sync_metadata SET syncBlockedReason = ? WHERE id = 1").use { s ->
                if (reason == null) s.bindNull(1) else s.bindText(1, reason)
                s.step()
            }
            bump()
        }

        // --- SimpbookSyncPersistenceDao methods ---

        override suspend fun getSyncQueueEntryForEntity(entityType: String, entityId: String): SyncQueueEntity? =
            conn.prepare(
                "SELECT * FROM sync_queue WHERE entityType = ? AND entityId = ? ORDER BY createdAtEpochMs DESC LIMIT 1"
            ).use { s ->
                s.bindText(1, entityType)
                s.bindText(2, entityId)
                if (s.step()) readQueue(s) else null
            }

        override suspend fun updateAccountSyncOutcome(entityId: String, syncStatus: String, serverSyncSeq: Long?) {
            updateAccountSyncOutcomeRaw(entityId, syncStatus, serverSyncSeq)
            bump()
        }

        override suspend fun updateTransactionSyncOutcome(entityId: String, syncStatus: String, serverSyncSeq: Long?) {
            updateTransactionSyncOutcomeRaw(entityId, syncStatus, serverSyncSeq)
            bump()
        }

        override suspend fun restoreOriginalTransactionSyncedIfPending(transactionId: String) {
            restoreOriginalTransactionSyncedIfPendingRaw(transactionId)
            bump()
        }

        override suspend fun updateAuditLogServerSyncSeq(transactionId: String, serverSyncSeq: Long) {
            updateAuditLogServerSyncSeqRaw(transactionId, serverSyncSeq)
            bump()
        }

        override suspend fun updateLastPushEpochMs(pushEpochMs: Long) {
            updateLastPushEpochMsRaw(pushEpochMs)
            bump()
        }

        override suspend fun applyPushOutcomeTransactional(
            queueEntryId: String,
            entityType: String,
            entityId: String,
            relatedTransactionId: String?,
            newStatus: String,
            retryCount: Int,
            lastAttemptEpochMs: Long,
            lastError: String?,
            serverReceiptId: String?,
            serverSyncSeq: Long?
        ) {
            inTx {
                updateSyncQueueOutcomeRaw(
                    queueEntryId,
                    newStatus,
                    retryCount,
                    lastAttemptEpochMs,
                    lastError,
                    serverReceiptId
                )
                val validSeq = serverSyncSeq?.takeIf { newStatus == "SYNCED" && it > 0L }
                if (entityType == "ACCOUNT") {
                    updateAccountSyncOutcomeRaw(entityId, newStatus, validSeq)
                } else {
                    updateTransactionSyncOutcomeRaw(entityId, newStatus, validSeq)
                    if (validSeq != null) {
                        updateAuditLogServerSyncSeqRaw(entityId, validSeq)
                    }
                    if (entityType == "TRANSACTION_CORRECTION" &&
                        relatedTransactionId != null &&
                        newStatus == "SYNCED"
                    ) {
                        restoreOriginalTransactionSyncedIfPendingRaw(relatedTransactionId)
                    }
                }
                if (newStatus == "SYNCED") {
                    insertSyncMetadataIfAbsentRaw(SyncMetadataEntity(id = SyncMetadataEntity.SINGLETON_ID))
                    updateLastPushEpochMsRaw(lastAttemptEpochMs)
                }
            }
        }

        override suspend fun createAccountTransactional(account: AccountEntity, syncEntry: SyncQueueEntity) {
            inTx {
                insertAccountRaw(account)
                insertSyncQueueEntryRaw(syncEntry)
            }
        }

        override suspend fun insertConfirmedTransactionTransactional(
            transaction: TransactionEntity,
            auditLog: AuditLogEntity,
            syncEntry: SyncQueueEntity
        ) {
            inTx {
                val exists = conn.prepare("SELECT 1 FROM ledger_transactions WHERE idempotencyKey = ? LIMIT 1").use { s ->
                    s.bindText(1, transaction.idempotencyKey)
                    s.step()
                }
                if (exists) return@inTx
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
            inTx {
                markTransactionReversedRaw(originalTransactionId, "PENDING")
                insertTransactionRaw(correctionTransaction)
                insertAuditLogRaw(auditLog)
                insertSyncQueueEntryRaw(syncEntry)
                updateAccountTimestampOnlyRaw(correctionTransaction.accountId, correctionTransaction.createdAtEpochMs)
            }
        }

        // --- Raw SQL helpers ---

        private fun insertAccountRaw(a: AccountEntity) {
            conn.prepare(
                """
                INSERT INTO ledger_accounts
                (id, pageNumber, name, phoneNumber, accountType, openingBalancePaise, villageOrNotes, createdAtEpochMs, updatedAtEpochMs, syncStatus, idempotencyKey, serverSyncSeq)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { s ->
                s.bindText(1, a.id)
                s.bindLong(2, a.pageNumber.toLong())
                s.bindText(3, a.name)
                s.bindText(4, a.phoneNumber)
                s.bindText(5, a.accountType)
                s.bindLong(6, a.openingBalancePaise)
                s.bindText(7, a.villageOrNotes)
                s.bindLong(8, a.createdAtEpochMs)
                s.bindLong(9, a.updatedAtEpochMs)
                s.bindText(10, a.syncStatus)
                s.bindText(11, a.idempotencyKey)
                if (a.serverSyncSeq == null) s.bindNull(12) else s.bindLong(12, a.serverSyncSeq)
                s.step()
            }
        }

        private fun insertTransactionRaw(tx: TransactionEntity) {
            conn.prepare(
                """
                INSERT INTO ledger_transactions
                (id, idempotencyKey, accountId, type, amountPaise, itemDescription, transactionDateEpochMs, createdAtEpochMs, isBackdated, correctsTransactionId, correctionReason, isReversedByCorrection, voiceTranscript, syncStatus, serverSyncSeq)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { s ->
                s.bindText(1, tx.id)
                s.bindText(2, tx.idempotencyKey)
                s.bindText(3, tx.accountId)
                s.bindText(4, tx.type)
                s.bindLong(5, tx.amountPaise)
                s.bindText(6, tx.itemDescription)
                s.bindLong(7, tx.transactionDateEpochMs)
                s.bindLong(8, tx.createdAtEpochMs)
                s.bindLong(9, if (tx.isBackdated) 1L else 0L)
                if (tx.correctsTransactionId == null) s.bindNull(10) else s.bindText(10, tx.correctsTransactionId)
                if (tx.correctionReason == null) s.bindNull(11) else s.bindText(11, tx.correctionReason)
                s.bindLong(12, if (tx.isReversedByCorrection) 1L else 0L)
                if (tx.voiceTranscript == null) s.bindNull(13) else s.bindText(13, tx.voiceTranscript)
                s.bindText(14, tx.syncStatus)
                if (tx.serverSyncSeq == null) s.bindNull(15) else s.bindLong(15, tx.serverSyncSeq)
                s.step()
            }
        }

        private fun insertAuditLogRaw(l: AuditLogEntity) {
            conn.prepare(
                """
                INSERT OR REPLACE INTO audit_logs
                (id, accountId, transactionId, actionType, summary, previousAmountPaise, newAmountPaise, timestampEpochMs, serverSyncSeq)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { s ->
                s.bindText(1, l.id)
                s.bindText(2, l.accountId)
                s.bindText(3, l.transactionId)
                s.bindText(4, l.actionType)
                s.bindText(5, l.summary)
                if (l.previousAmountPaise == null) s.bindNull(6) else s.bindLong(6, l.previousAmountPaise)
                s.bindLong(7, l.newAmountPaise)
                s.bindLong(8, l.timestampEpochMs)
                if (l.serverSyncSeq == null) s.bindNull(9) else s.bindLong(9, l.serverSyncSeq)
                s.step()
            }
        }

        private fun insertSyncQueueEntryRaw(e: SyncQueueEntity) {
            conn.prepare(
                """
                INSERT OR IGNORE INTO sync_queue
                (id, entityType, entityId, idempotencyKey, payloadJson, status, retryCount, lastAttemptEpochMs, createdAtEpochMs, lastError, serverReceiptId)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { s ->
                s.bindText(1, e.id)
                s.bindText(2, e.entityType)
                s.bindText(3, e.entityId)
                s.bindText(4, e.idempotencyKey)
                s.bindText(5, e.payloadJson)
                s.bindText(6, e.status)
                s.bindLong(7, e.retryCount.toLong())
                if (e.lastAttemptEpochMs == null) s.bindNull(8) else s.bindLong(8, e.lastAttemptEpochMs)
                s.bindLong(9, e.createdAtEpochMs)
                if (e.lastError == null) s.bindNull(10) else s.bindText(10, e.lastError)
                if (e.serverReceiptId == null) s.bindNull(11) else s.bindText(11, e.serverReceiptId)
                s.step()
            }
        }

        private fun insertSyncMetadataIfAbsentRaw(m: SyncMetadataEntity) {
            conn.prepare(
                """
                INSERT OR IGNORE INTO sync_metadata
                (id, linkedMerchantId, lastPullSyncSeq, lastPushEpochMs, lastPullEpochMs, lastVerifiedEpochMs, merchantAccountStatus, syncBlockedReason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { s ->
                s.bindLong(1, m.id.toLong())
                if (m.linkedMerchantId == null) s.bindNull(2) else s.bindText(2, m.linkedMerchantId)
                s.bindLong(3, m.lastPullSyncSeq)
                if (m.lastPushEpochMs == null) s.bindNull(4) else s.bindLong(4, m.lastPushEpochMs)
                if (m.lastPullEpochMs == null) s.bindNull(5) else s.bindLong(5, m.lastPullEpochMs)
                if (m.lastVerifiedEpochMs == null) s.bindNull(6) else s.bindLong(6, m.lastVerifiedEpochMs)
                if (m.merchantAccountStatus == null) s.bindNull(7) else s.bindText(7, m.merchantAccountStatus)
                if (m.syncBlockedReason == null) s.bindNull(8) else s.bindText(8, m.syncBlockedReason)
                s.step()
            }
        }

        private fun updateAccountTimestampOnlyRaw(accountId: String, updatedAt: Long) {
            conn.prepare("UPDATE ledger_accounts SET updatedAtEpochMs = ? WHERE id = ?").use { s ->
                s.bindLong(1, updatedAt)
                s.bindText(2, accountId)
                s.step()
            }
        }

        private fun markTransactionReversedRaw(txId: String, syncStatus: String) {
            conn.prepare("UPDATE ledger_transactions SET isReversedByCorrection = 1, syncStatus = ? WHERE id = ?").use { s ->
                s.bindText(1, syncStatus)
                s.bindText(2, txId)
                s.step()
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
            ).use { s ->
                s.bindText(1, status)
                s.bindLong(2, retryCount.toLong())
                s.bindLong(3, lastAttempt)
                if (lastError == null) s.bindNull(4) else s.bindText(4, lastError)
                if (serverReceiptId == null) s.bindNull(5) else s.bindText(5, serverReceiptId)
                s.bindText(6, id)
                s.step()
            }
        }

        private fun updateAccountSyncOutcomeRaw(entityId: String, syncStatus: String, serverSyncSeq: Long?) {
            conn.prepare(
                "UPDATE ledger_accounts SET syncStatus = ?, serverSyncSeq = COALESCE(?, serverSyncSeq) WHERE id = ?"
            ).use { s ->
                s.bindText(1, syncStatus)
                if (serverSyncSeq == null) s.bindNull(2) else s.bindLong(2, serverSyncSeq)
                s.bindText(3, entityId)
                s.step()
            }
        }

        private fun updateTransactionSyncOutcomeRaw(entityId: String, syncStatus: String, serverSyncSeq: Long?) {
            conn.prepare(
                "UPDATE ledger_transactions SET syncStatus = ?, serverSyncSeq = COALESCE(?, serverSyncSeq) WHERE id = ?"
            ).use { s ->
                s.bindText(1, syncStatus)
                if (serverSyncSeq == null) s.bindNull(2) else s.bindLong(2, serverSyncSeq)
                s.bindText(3, entityId)
                s.step()
            }
        }

        private fun restoreOriginalTransactionSyncedIfPendingRaw(transactionId: String) {
            conn.prepare(
                """
                UPDATE ledger_transactions
                SET syncStatus = 'SYNCED'
                WHERE id = ?
                  AND syncStatus = 'PENDING'
                  AND NOT EXISTS (
                      SELECT 1 FROM sync_queue
                      WHERE entityType = 'TRANSACTION'
                        AND entityId = ?
                        AND status IN ('PENDING', 'FAILED', 'CONFLICT')
                  )
                """.trimIndent()
            ).use { s ->
                s.bindText(1, transactionId)
                s.bindText(2, transactionId)
                s.step()
            }
        }

        private fun updateAuditLogServerSyncSeqRaw(transactionId: String, serverSyncSeq: Long) {
            conn.prepare("UPDATE audit_logs SET serverSyncSeq = ? WHERE transactionId = ?").use { s ->
                s.bindLong(1, serverSyncSeq)
                s.bindText(2, transactionId)
                s.step()
            }
        }

        private fun updateLastPushEpochMsRaw(pushEpochMs: Long) {
            conn.prepare("UPDATE sync_metadata SET lastPushEpochMs = ? WHERE id = 1").use { s ->
                s.bindLong(1, pushEpochMs)
                s.step()
            }
        }

        private fun readAllAccounts(): List<AccountEntity> {
            val out = mutableListOf<AccountEntity>()
            conn.prepare("SELECT * FROM ledger_accounts ORDER BY pageNumber ASC").use { s ->
                while (s.step()) out += readAccount(s)
            }
            return out
        }

        private fun readTransactionsForAccount(accountId: String): List<TransactionEntity> {
            val out = mutableListOf<TransactionEntity>()
            conn.prepare(
                "SELECT * FROM ledger_transactions WHERE accountId = ? ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC"
            ).use { s ->
                s.bindText(1, accountId)
                while (s.step()) out += readTransaction(s)
            }
            return out
        }

        private fun readAllTransactions(): List<TransactionEntity> {
            val out = mutableListOf<TransactionEntity>()
            conn.prepare("SELECT * FROM ledger_transactions ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC").use { s ->
                while (s.step()) out += readTransaction(s)
            }
            return out
        }

        private fun readAuditLogsForAccount(accountId: String): List<AuditLogEntity> {
            val out = mutableListOf<AuditLogEntity>()
            conn.prepare("SELECT * FROM audit_logs WHERE accountId = ? ORDER BY timestampEpochMs DESC").use { s ->
                s.bindText(1, accountId)
                while (s.step()) out += readAudit(s)
            }
            return out
        }

        private fun readAllSyncQueue(): List<SyncQueueEntity> {
            val out = mutableListOf<SyncQueueEntity>()
            conn.prepare("SELECT * FROM sync_queue ORDER BY createdAtEpochMs DESC").use { s ->
                while (s.step()) out += readQueue(s)
            }
            return out
        }

        private fun readAccount(s: androidx.sqlite.SQLiteStatement): AccountEntity = AccountEntity(
            id = s.getText(0),
            pageNumber = s.getLong(1).toInt(),
            name = s.getText(2),
            phoneNumber = s.getText(3),
            accountType = s.getText(4),
            openingBalancePaise = s.getLong(5),
            villageOrNotes = s.getText(6),
            createdAtEpochMs = s.getLong(7),
            updatedAtEpochMs = s.getLong(8),
            syncStatus = s.getText(9),
            idempotencyKey = s.getText(10),
            serverSyncSeq = if (s.isNull(11)) null else s.getLong(11)
        )

        private fun readTransaction(s: androidx.sqlite.SQLiteStatement): TransactionEntity = TransactionEntity(
            id = s.getText(0),
            idempotencyKey = s.getText(1),
            accountId = s.getText(2),
            type = s.getText(3),
            amountPaise = s.getLong(4),
            itemDescription = s.getText(5),
            transactionDateEpochMs = s.getLong(6),
            createdAtEpochMs = s.getLong(7),
            isBackdated = s.getLong(8) != 0L,
            correctsTransactionId = if (s.isNull(9)) null else s.getText(9),
            correctionReason = if (s.isNull(10)) null else s.getText(10),
            isReversedByCorrection = s.getLong(11) != 0L,
            voiceTranscript = if (s.isNull(12)) null else s.getText(12),
            syncStatus = s.getText(13),
            serverSyncSeq = if (s.isNull(14)) null else s.getLong(14)
        )

        private fun readAudit(s: androidx.sqlite.SQLiteStatement): AuditLogEntity = AuditLogEntity(
            id = s.getText(0),
            accountId = s.getText(1),
            transactionId = s.getText(2),
            actionType = s.getText(3),
            summary = s.getText(4),
            previousAmountPaise = if (s.isNull(5)) null else s.getLong(5),
            newAmountPaise = s.getLong(6),
            timestampEpochMs = s.getLong(7),
            serverSyncSeq = if (s.isNull(8)) null else s.getLong(8)
        )

        private fun readQueue(s: androidx.sqlite.SQLiteStatement): SyncQueueEntity = SyncQueueEntity(
            id = s.getText(0),
            entityType = s.getText(1),
            entityId = s.getText(2),
            idempotencyKey = s.getText(3),
            payloadJson = s.getText(4),
            status = s.getText(5),
            retryCount = s.getLong(6).toInt(),
            lastAttemptEpochMs = if (s.isNull(7)) null else s.getLong(7),
            createdAtEpochMs = s.getLong(8),
            lastError = if (s.isNull(9)) null else s.getText(9),
            serverReceiptId = if (s.isNull(10)) null else s.getText(10)
        )
    }
}
