package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.local.SimpbookDatabase
import com.example.core.data.repository.LedgerRepositoryImpl
import com.example.core.data.sync.AuthenticatedSupabasePullGateway
import com.example.core.data.sync.AuthenticatedSupabasePushGateway
import com.example.core.data.sync.CloudAuthManager
import com.example.core.data.sync.RoomSyncMetadataStore
import com.shivapeddi.simpbook.core.data.sync.AccountOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.CorrectionOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.SupabaseClassifiedError
import com.shivapeddi.simpbook.core.data.sync.SupabasePostgrestErrorParser
import com.shivapeddi.simpbook.core.data.sync.SupabasePullPageOutcome
import com.shivapeddi.simpbook.core.data.sync.SupabasePullRpcExecutor
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcExecutor
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcOutcome
import com.shivapeddi.simpbook.core.data.sync.TransactionOutboxPayloadV2
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionReadResult
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionStore
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudAccount
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudAuditLog
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudTransaction
import com.shivapeddi.simpbook.core.domain.sync.RemotePullGateway
import com.shivapeddi.simpbook.core.domain.sync.RemotePullResult
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode
import com.shivapeddi.simpbook.core.domain.sync.VerifiedMerchantProfile
import kotlinx.coroutines.flow.first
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/**
 * End-to-end Phase 3B-3 tests running against a real file-backed Room v3 [SimpbookDatabase]
 * (via Robolectric), verifying keyset pull sync, cursor persistence, atomic rollback,
 * parent/tenant validation, `40901` & pending correction reconciliation, pending preservation,
 * deterministic paise balance calculation, and offline safety.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PullSyncAndReconciliationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var dbFile: File
    private lateinit var db: SimpbookDatabase
    private lateinit var metadataStore: RoomSyncMetadataStore
    private lateinit var sessionStore: InMemorySessionStore
    private lateinit var authProvider: FakeAuthProvider
    private lateinit var bootstrapProvider: FakeBootstrapProvider

    private val merchantId = "11111111-1111-4111-8111-111111111111"
    private val secondMerchantId = "22222222-2222-4222-8222-222222222222"
    private var nowEpochMs = 1_766_000_000_000L
    private var isOnline = true

    @Before
    fun setUp() {
        dbFile = File(tempFolder.newFolder("room_pull"), "simpbook_pull_test.db")
        db = openDb()
        metadataStore = RoomSyncMetadataStore(db.simpbookDao(), db.syncPersistenceDao())
        sessionStore = InMemorySessionStore()
        authProvider = FakeAuthProvider(merchantId) { nowEpochMs }
        bootstrapProvider = FakeBootstrapProvider(merchantId)
    }

    @After
    fun tearDown() {
        if (::db.isInitialized && db.isOpen) {
            db.close()
        }
    }

    private fun openDb(): SimpbookDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room.databaseBuilder(context, SimpbookDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
    }

    private suspend fun signInAndBind(targetMerchantId: String = merchantId): CloudAuthManager {
        bootstrapProvider.merchantId = targetMerchantId
        authProvider.userId = targetMerchantId
        val authManager = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = authProvider,
            bootstrapProvider = bootstrapProvider,
            syncMetadataStore = metadataStore,
            clockEpochMs = { nowEpochMs }
        )
        authManager.verifyEmailOtpAndBootstrap("merchant@shop.in", "123456", "Kirana Store", "ENGLISH").getOrThrow()
        if (authManager.ownershipState.value is com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState.RequiresFirstBindConfirmation) {
            authManager.confirmFirstTimeLedgerBinding(userConfirmed = true).getOrThrow()
        }
        return authManager
    }

    private fun createRepo(
        authManager: CloudAuthManager,
        pushExecutor: FakePushExecutor = FakePushExecutor { nowEpochMs },
        pullExecutor: FakePullExecutor = FakePullExecutor(),
        pageSize: Int = 200,
        maxTransientRetries: Int = 2
    ): LedgerRepositoryImpl {
        val pushGateway = AuthenticatedSupabasePushGateway(
            cloudAuthManager = authManager,
            syncMetadataStore = metadataStore,
            pushRpcExecutor = pushExecutor,
            connectivityChecker = { isOnline }
        )
        val pullGateway = AuthenticatedSupabasePullGateway(
            cloudAuthManager = authManager,
            syncMetadataStore = metadataStore,
            pullRpcExecutor = pullExecutor,
            connectivityChecker = { isOnline },
            clockEpochMs = { nowEpochMs },
            pageSize = pageSize,
            maxTransientRetries = maxTransientRetries,
            retryDelayMs = { }
        )
        return LedgerRepositoryImpl(
            dao = db.simpbookDao(),
            remoteSyncGateway = pushGateway,
            clock = { nowEpochMs },
            syncPersistenceDao = db.syncPersistenceDao(),
            remotePullGateway = pullGateway,
            pullPersistenceCoordinator = db.pullPersistenceDao(),
            transactionMutationDao = db.transactionMutationDao()
        )
    }

    @Test
    fun `1 successful cloud pull persists accounts transactions audit logs and advances cursor`() = runBlocking {
        val authManager = signInAndBind()
        val pullExecutor = FakePullExecutor().apply {
            accounts += cloudAccount(id = "acc_cloud_1", pageNumber = 1, name = "Asha Devi", openingPaise = 20_000L, syncSeq = 1L, upperBound = 3L)
            transactions += cloudTx(id = "tx_cloud_1", accountId = "acc_cloud_1", type = TransactionType.CREDIT_GIVEN, amountPaise = 50_000L, desc = "Rice", syncSeq = 2L, upperBound = 3L)
            transactions += cloudTx(id = "tx_cloud_2", accountId = "acc_cloud_1", type = TransactionType.PAYMENT_RECEIVED, amountPaise = 15_000L, desc = "Cash", syncSeq = 3L, upperBound = 3L)
            auditLogs += cloudAudit(id = "audit_cloud_1", accountId = "acc_cloud_1", txId = "tx_cloud_1", action = "CREATED", prevPaise = null, newPaise = 50_000L, syncSeq = 2L, upperBound = 3L)
            auditLogs += cloudAudit(id = "audit_cloud_2", accountId = "acc_cloud_1", txId = "tx_cloud_2", action = "CREATED", prevPaise = null, newPaise = 15_000L, syncSeq = 3L, upperBound = 3L)
        }
        val repo = createRepo(authManager, pullExecutor = pullExecutor)

        val summary = repo.pullCloudUpdates().getOrThrow()

        assertTrue(summary.isSuccess)
        assertEquals(1, summary.pulledAccountCount)
        assertEquals(2, summary.pulledTransactionCount)
        assertEquals(2, summary.pulledAuditLogCount)
        assertEquals(3L, summary.newPullCursorSyncSeq)

        val accounts = repo.observeAllAccounts().first()
        val txs = repo.observeTransactionsForAccount("acc_cloud_1").first()
        val audits = repo.observeAuditLogsForAccount("acc_cloud_1").first()
        assertEquals(1, accounts.size)
        assertEquals(SyncStatus.SYNCED, accounts.single().syncStatus)
        assertEquals(2, txs.size)
        assertTrue(txs.all { it.syncStatus == SyncStatus.SYNCED })
        assertEquals(2, audits.size)
        assertEquals(3L, metadataStore.getSyncMetadata().lastPullSyncSeq)

        val bal = FinancialCalculator.calculateAccountBalance(accounts.single(), txs)
        assertEquals(55_000L, bal.netBalancePaise) // 200 + 500 - 150 = 550 INR
    }

    @Test
    fun `2 empty cloud response succeeds without advancing cursor or mutating local data`() = runBlocking {
        val authManager = signInAndBind()
        val repo = createRepo(authManager, pullExecutor = FakePullExecutor())
        val localAcc = repo.createAccount("Local Only", "99999", AccountType.CUSTOMER, 5_000L, "").getOrThrow()

        val summary = repo.pullCloudUpdates().getOrThrow()

        assertTrue(summary.isSuccess)
        assertEquals(0, summary.pulledAccountCount)
        assertEquals(0, summary.pulledTransactionCount)
        assertEquals(0, summary.pulledAuditLogCount)
        assertEquals(0L, summary.newPullCursorSyncSeq)
        assertEquals(0L, metadataStore.getSyncMetadata().lastPullSyncSeq)

        val stored = repo.getAccountById(localAcc.id)!!
        assertEquals(SyncStatus.PENDING, stored.syncStatus)
        assertEquals("99999", stored.phoneNumber)
    }

    @Test
    fun `3 multi-page keyset cursor pagination handles page boundaries and shared sync_seq ties`() = runBlocking {
        val authManager = signInAndBind()
        val pullExecutor = FakePullExecutor().apply {
            accounts += cloudAccount(id = "acc_1", pageNumber = 1, name = "A1", openingPaise = 0L, syncSeq = 1L, upperBound = 5L)
            accounts += cloudAccount(id = "acc_2", pageNumber = 2, name = "A2", openingPaise = 0L, syncSeq = 2L, upperBound = 5L)
            accounts += cloudAccount(id = "acc_3", pageNumber = 3, name = "A3", openingPaise = 0L, syncSeq = 3L, upperBound = 5L)
            // Three transactions across 2 pages (pageSize = 2), including shared sync_seq = 5 for orig + corr
            transactions += cloudTx(
                id = "tx_orig",
                accountId = "acc_1",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 40_000L,
                desc = "Flour",
                isReversed = true,
                syncSeq = 5L,
                upperBound = 5L
            )
            transactions += cloudTx(
                id = "tx_a1",
                accountId = "acc_1",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 10_000L,
                desc = "Sugar",
                syncSeq = 4L,
                upperBound = 5L
            )
            transactions += cloudTx(
                id = "tx_corr_win",
                accountId = "acc_1",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 35_000L,
                desc = "Flour (Correction)",
                correctsId = "tx_orig",
                reason = "Scale fix",
                isReversed = false,
                syncSeq = 5L,
                upperBound = 5L
            )
            auditLogs += cloudAudit(id = "aud_1", accountId = "acc_1", txId = "tx_a1", action = "CREATED", prevPaise = null, newPaise = 10_000L, syncSeq = 4L, upperBound = 5L)
            auditLogs += cloudAudit(id = "aud_2", accountId = "acc_1", txId = "tx_corr_win", action = "CORRECTED", prevPaise = 40_000L, newPaise = 35_000L, syncSeq = 5L, upperBound = 5L)
        }
        val repo = createRepo(authManager, pullExecutor = pullExecutor, pageSize = 2)

        val summary = repo.pullCloudUpdates().getOrThrow()

        assertTrue(summary.isSuccess)
        assertEquals(3, summary.pulledAccountCount)
        assertEquals(3, summary.pulledTransactionCount)
        assertEquals(2, summary.pulledAuditLogCount)
        assertEquals(5L, summary.newPullCursorSyncSeq)
        // Page size = 2 with 3 accounts triggers 2 RPC pages, 3 txs triggers 2 RPC pages, 2 audits triggers 2 RPC pages (last page size == 2 triggers empty check)
        assertEquals(2, pullExecutor.accountCalls.size)
        assertEquals(2, pullExecutor.txCalls.size)
        assertEquals(5L, pullExecutor.txCalls[1].upperBoundSeq)
        assertEquals(5L, pullExecutor.txCalls[1].cursorSeq)
        assertEquals("tx_corr_win", pullExecutor.txCalls[1].cursorId) // tx_corr_win < tx_orig lexicographically!
    }

    @Test
    fun `4 duplicate cloud records apply idempotently without duplicate rows or losing local phone and transcript`() = runBlocking {
        val authManager = signInAndBind()
        val pushExecutor = FakePushExecutor { nowEpochMs }
        val pullExecutor = FakePullExecutor()
        val repo = createRepo(authManager, pushExecutor, pullExecutor)

        val acc = repo.createAccount("Raju", "9876543210", AccountType.CUSTOMER, 0L, "Lane 1").getOrThrow()
        val tx = repo.recordConfirmedTransaction(
            accountId = acc.id,
            idempotencyKey = "idem_raju_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 25_000L,
            itemDescription = "Tea",
            transactionDateEpochMs = nowEpochMs - 1_000L,
            isBackdated = false,
            voiceTranscript = "Raju ko 250 udhaar"
        ).getOrThrow()
        repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()

        // Same records appear twice from cloud
        pullExecutor.accounts += cloudAccount(id = acc.id, idemKey = acc.idempotencyKey, pageNumber = acc.pageNumber, name = acc.name, openingPaise = 0L, createdMs = acc.createdAtEpochMs, updatedMs = acc.createdAtEpochMs, syncSeq = 1L, upperBound = 2L)
        pullExecutor.accounts += cloudAccount(id = acc.id, idemKey = acc.idempotencyKey, pageNumber = acc.pageNumber, name = acc.name, openingPaise = 0L, createdMs = acc.createdAtEpochMs, updatedMs = acc.createdAtEpochMs, syncSeq = 1L, upperBound = 2L)
        pullExecutor.transactions += cloudTx(id = tx.id, accountId = acc.id, idemKey = tx.idempotencyKey, type = TransactionType.CREDIT_GIVEN, amountPaise = 25_000L, desc = tx.itemDescription, txDateMs = tx.transactionDateEpochMs, createdMs = tx.createdAtEpochMs, syncSeq = 2L, upperBound = 2L)

        val pull1 = repo.pullCloudUpdates().getOrThrow()
        assertTrue(pull1.isSuccess)
        // Re-pull at cursor=0 scenario or no-op second pull
        val pull2 = repo.pullCloudUpdates().getOrThrow()
        assertTrue(pull2.isSuccess)

        val allAccounts = repo.observeAllAccounts().first()
        val allTxs = repo.observeAllTransactions().first()
        assertEquals(1, allAccounts.size)
        assertEquals("9876543210", allAccounts.single().phoneNumber)
        assertEquals(1, allTxs.size)
        assertEquals("Raju ko 250 udhaar", allTxs.single().voiceTranscript)
    }

    @Test
    fun `5 interrupted pull retries temporary network failures and keeps cursor unchanged on abort`() = runBlocking {
        val authManager = signInAndBind()
        val pullExecutor = FakePullExecutor().apply {
            accounts += cloudAccount(id = "acc_1", pageNumber = 1, name = "Kiran", openingPaise = 0L, syncSeq = 1L, upperBound = 3L)
            transactions += cloudTx(id = "tx_1", accountId = "acc_1", type = TransactionType.CREDIT_GIVEN, amountPaise = 10_000L, desc = "Dal", syncSeq = 2L, upperBound = 3L)
            transactions += cloudTx(id = "tx_2", accountId = "acc_1", type = TransactionType.PAYMENT_RECEIVED, amountPaise = 4_000L, desc = "Cash", syncSeq = 3L, upperBound = 3L)
        }
        // Fail persistently on page 2 of transactions (exceeds maxTransientRetries = 1) -> must abort cleanly!
        pullExecutor.txTransientFailuresRemainingOnPage2 = 3
        val repo = createRepo(authManager, pullExecutor = pullExecutor, pageSize = 1, maxTransientRetries = 1)

        val aborted = repo.pullCloudUpdates().getOrThrow()
        assertFalse(aborted.isSuccess)
        assertEquals(SyncFailureReason.OFFLINE_OR_NETWORK, aborted.lastFailureReason)
        assertEquals(0L, metadataStore.getSyncMetadata().lastPullSyncSeq)
        assertTrue(repo.observeAllAccounts().first().isEmpty())
        assertTrue(repo.observeAllTransactions().first().isEmpty())

        // Retry with 1 transient blip (recovers within maxTransientRetries = 1) -> succeeds cleanly!
        pullExecutor.txTransientFailuresRemainingOnPage2 = 1
        val recovered = repo.pullCloudUpdates().getOrThrow()
        assertTrue(recovered.isSuccess)
        assertEquals(3L, metadataStore.getSyncMetadata().lastPullSyncSeq)
        assertEquals(1, repo.observeAllAccounts().first().size)
        assertEquals(2, repo.observeAllTransactions().first().size)
    }

    @Test
    fun `6 database transaction rollback leaves zero partial writes and unchanged cursor`() = runBlocking {
        val authManager = signInAndBind()
        // Direct snapshot containing a valid account followed by an audit log referencing a missing transaction -> triggers Room @Transaction rollback!
        val invalidSnapshot = RemotePullResult.Success(
            expectedMerchantId = merchantId,
            accounts = listOf(
                cloudAccount(id = "acc_rollback_1", pageNumber = 1, name = "Should Rollback", openingPaise = 5_000L, syncSeq = 1L, upperBound = 2L)
            ),
            transactions = emptyList(),
            auditLogs = listOf(
                cloudAudit(id = "aud_orphan", accountId = "acc_rollback_1", txId = "tx_missing", action = "CREATED", prevPaise = null, newPaise = 5_000L, syncSeq = 2L, upperBound = 2L)
            ),
            nextCursorSyncSeq = 2L,
            upperBoundSyncSeq = 2L,
            fetchedAtEpochMs = nowEpochMs
        )

        val thrown = runCatching {
            db.pullPersistenceDao().applyPullSnapshotTransactional(invalidSnapshot)
        }
        assertTrue(thrown.isFailure)
        assertTrue(db.simpbookDao().getAllAccountsList().isEmpty())
        assertEquals(0L, metadataStore.getSyncMetadata().lastPullSyncSeq)
    }

    @Test
    fun `7 parent account dependency rejects orphan transaction and resolves pageNumber collision without constraint error`() = runBlocking {
        val authManager = signInAndBind()
        val pullExecutor = FakePullExecutor()
        val repo = createRepo(authManager, pullExecutor = pullExecutor)

        // Create unpushed local PENDING account taking pageNumber = 1
        val localPending = repo.createAccount("Local Page 1", "88888", AccountType.CUSTOMER, 0L, "").getOrThrow()
        assertEquals(1, localPending.pageNumber)

        // Part A: Orphan transaction referencing missing account -> rejected cleanly before writes!
        pullExecutor.transactions += cloudTx(
            id = "tx_orphan",
            accountId = "acc_nonexistent",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 10_000L,
            desc = "Orphan",
            syncSeq = 1L,
            upperBound = 1L
        )
        val orphanPull = repo.pullCloudUpdates()
        assertTrue(orphanPull.isFailure)
        assertEquals(1, repo.observeAllAccounts().first().size)
        assertEquals(0L, metadataStore.getSyncMetadata().lastPullSyncSeq)

        // Part B: Now cloud also includes acc_cloud_p1 claiming authoritative pageNumber = 1
        pullExecutor.accounts += cloudAccount(
            id = "acc_cloud_p1",
            pageNumber = 1,
            name = "Cloud Authoritative Page 1",
            openingPaise = 0L,
            syncSeq = 1L,
            upperBound = 2L
        )
        pullExecutor.transactions.clear()
        pullExecutor.transactions += cloudTx(
            id = "tx_valid_child",
            accountId = "acc_cloud_p1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 30_000L,
            desc = "Valid Item",
            syncSeq = 2L,
            upperBound = 2L
        )

        val okPull = repo.pullCloudUpdates().getOrThrow()
        assertTrue(okPull.isSuccess)

        val allAccounts = repo.observeAllAccounts().first()
        assertEquals(2, allAccounts.size)
        val cloudStored = allAccounts.first { it.id == "acc_cloud_p1" }
        val localBumped = allAccounts.first { it.id == localPending.id }
        assertEquals(1, cloudStored.pageNumber)
        assertEquals(SyncStatus.SYNCED, cloudStored.syncStatus)
        assertEquals(2, localBumped.pageNumber)
        assertEquals(SyncStatus.PENDING, localBumped.syncStatus)
        assertEquals("88888", localBumped.phoneNumber)
    }

    @Test
    fun `8 merchant ownership mismatch blocks pull and rejects foreign merchant records without touching local data`() = runBlocking {
        val authManager = signInAndBind(merchantId)
        val pullExecutor = FakePullExecutor()
        val repo = createRepo(authManager, pullExecutor = pullExecutor)
        val localAcc = repo.createAccount("My Store Customer", "77777", AccountType.CUSTOMER, 10_000L, "").getOrThrow()

        // Case A: Incoming payload carries wrong optional merchant_id -> fail closed & block sync!
        pullExecutor.accounts += cloudAccount(
            id = "acc_foreign",
            pageNumber = 2,
            name = "Foreign Tenant",
            openingPaise = 99_900L,
            syncSeq = 1L,
            upperBound = 1L,
            merchantId = secondMerchantId
        )
        val blocked = repo.pullCloudUpdates().getOrThrow()
        assertFalse(blocked.isSuccess)
        assertTrue(blocked.ownershipBlocked)
        assertEquals("MERCHANT_MISMATCH", metadataStore.getSyncMetadata().syncBlockedReason)
        assertEquals(1, repo.observeAllAccounts().first().size)
        assertEquals(localAcc.id, repo.observeAllAccounts().first().single().id)
        assertEquals(0L, metadataStore.getSyncMetadata().lastPullSyncSeq)

        // Case B: Different merchant signs in against already-bound ledger -> blocked with 0 pull RPCs!
        pullExecutor.accounts.clear()
        val pullCallsBefore = pullExecutor.accountCalls.size
        authProvider.userId = secondMerchantId
        bootstrapProvider.merchantId = secondMerchantId
        authManager.verifyEmailOtpAndBootstrap("other@shop.in", "654321", "Other", "ENGLISH").getOrThrow()
        val blockedMismatch = repo.pullCloudUpdates().getOrThrow()
        assertTrue(blockedMismatch.ownershipBlocked)
        assertEquals(pullCallsBefore, pullExecutor.accountCalls.size)
    }

    @Test
    fun `9 10 11 40901 conflict reconciliation preserves pending txs and audit logs without duplicates and recalculates balance`() = runBlocking {
        val authManager = signInAndBind()
        val pushExecutor = FakePushExecutor { nowEpochMs }
        val pullExecutor = FakePullExecutor()
        val repo = createRepo(authManager, pushExecutor, pullExecutor)

        // Initial synced account & original ₹500 Udhaar
        val account = repo.createAccount("Sita Devi", "9111122222", AccountType.CUSTOMER, 10_000L, "").getOrThrow()
        val origTx = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_orig_sita",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 50_000L,
            itemDescription = "Cooking Oil",
            transactionDateEpochMs = nowEpochMs - 10_000L,
            isBackdated = false,
            voiceTranscript = "Sita 500 oil"
        ).getOrThrow()
        repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()

        // Device A offline creates local correction (₹400), plus another normal pending payment (₹150)
        val localCorr = repo.recordTransactionCorrection(
            originalTransactionId = origTx.id,
            newType = TransactionType.CREDIT_GIVEN,
            newAmountPaise = 40_000L,
            newItemDescription = "Oil 2L",
            correctionReason = "Local discount"
        ).getOrThrow()
        val localPendingPayment = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_local_pending_payment",
            type = TransactionType.PAYMENT_RECEIVED,
            amountPaise = 15_000L,
            itemDescription = "Cash Jama offline",
            transactionDateEpochMs = nowEpochMs - 2_000L,
            isBackdated = false,
            voiceTranscript = "Sita paid 150"
        ).getOrThrow()

        // Push fails for localCorr with Phase 3A SQLSTATE 40901 (bare winning_correction_id token in DETAIL!)
        pushExecutor.httpErrorByIdemKey[localCorr.idempotencyKey] = SupabasePostgrestErrorParser.parse(
            409,
            """{"code":"40901","message":"CONFLICT_ALREADY_CORRECTED","details":"tx_corr_cloud_winner"}"""
        )
        // Temporarily keep localPendingPayment offline-rejected after localCorr? No, push localPendingPayment succeeds cleanly!
        val pushSummary = repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()
        assertEquals(1, pushSummary.conflictCount)
        assertEquals(1, pushSummary.acknowledgedCount)

        // Add another brand-new local pending transaction AFTER push so Test #10 also proves unpushed pending txs stay intact!
        val brandNewPendingTx = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_brand_new_pending",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 20_000L,
            itemDescription = "Sugar offline",
            transactionDateEpochMs = nowEpochMs - 500L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Meanwhile cloud has Device B's winning correction tx_corr_cloud_winner (₹600) with SAME idempotencyKey!
        pullExecutor.transactions += cloudTx(
            id = origTx.id,
            accountId = account.id,
            idemKey = origTx.idempotencyKey,
            type = origTx.type,
            amountPaise = origTx.amountPaise,
            desc = origTx.itemDescription,
            txDateMs = origTx.transactionDateEpochMs,
            createdMs = origTx.createdAtEpochMs,
            isReversed = true,
            syncSeq = 5L,
            upperBound = 5L
        )
        pullExecutor.transactions += cloudTx(
            id = "tx_corr_cloud_winner",
            accountId = account.id,
            idemKey = localCorr.idempotencyKey, // Same "corr_<origTx.id>"!
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 60_000L,
            desc = "Oil 2L Premium (Correction)",
            txDateMs = origTx.transactionDateEpochMs,
            createdMs = nowEpochMs - 5_000L,
            correctsId = origTx.id,
            reason = "Remote device verified price",
            isReversed = false,
            syncSeq = 5L,
            upperBound = 5L
        )
        pullExecutor.auditLogs += cloudAudit(
            id = "audit_cloud_winner",
            accountId = account.id,
            txId = "tx_corr_cloud_winner",
            action = "CORRECTED",
            prevPaise = 50_000L,
            newPaise = 60_000L,
            syncSeq = 5L,
            upperBound = 5L
        )

        val pullSummary = repo.pullCloudUpdates().getOrThrow()

        assertTrue(pullSummary.isSuccess)
        assertEquals(1, pullSummary.reconciledConflictCount)
        assertEquals(0, pullSummary.remainingConflictCount)
        assertEquals(5L, pullSummary.newPullCursorSyncSeq)

        val finalTxs = repo.observeTransactionsForAccount(account.id).first()
        // Zero duplicate correction entries for origTx!
        val correctionsForOrig = finalTxs.filter { it.correctsTransactionId == origTx.id }
        assertEquals(1, correctionsForOrig.size)
        assertEquals("tx_corr_cloud_winner", correctionsForOrig.single().id)
        assertEquals(60_000L, correctionsForOrig.single().amountPaise)
        assertEquals(SyncStatus.SYNCED, correctionsForOrig.single().syncStatus)

        // Original tx is reversed & synced cleanly, voiceTranscript preserved
        val storedOrig = finalTxs.first { it.id == origTx.id }
        assertTrue(storedOrig.isReversedByCorrection)
        assertEquals(SyncStatus.SYNCED, storedOrig.syncStatus)
        assertEquals("Sita 500 oil", storedOrig.voiceTranscript)

        // Pending local tx NEVER discarded!
        val storedPending = finalTxs.first { it.id == brandNewPendingTx.id }
        assertEquals(SyncStatus.PENDING, storedPending.syncStatus)
        assertEquals(20_000L, storedPending.amountPaise)
        assertEquals(SyncStatus.SYNCED, finalTxs.first { it.id == localPendingPayment.id }.syncStatus)

        // Immutable audit history contains: orig CREATED, local CORRECTED, synced payment CREATED, cloud CORRECTED, AND CONFLICT_RECONCILED!
        val audits = repo.observeAuditLogsForAccount(account.id).first()
        assertTrue(audits.any { it.transactionId == localCorr.id && it.actionType == "CORRECTED" })
        assertTrue(audits.any { it.transactionId == "tx_corr_cloud_winner" && it.actionType == "CORRECTED" })
        val reconAudit = audits.first { it.actionType == "CONFLICT_RECONCILED" }
        assertEquals(40_000L, reconAudit.previousAmountPaise)
        assertEquals(60_000L, reconAudit.newAmountPaise)

        // Local queue entry preserves payloadJson & records reconciliation
        val queueRow = db.syncPersistenceDao().getSyncQueueEntryForEntity("TRANSACTION_CORRECTION", localCorr.id)!!
        assertEquals("SYNCED", queueRow.status)
        assertTrue(queueRow.lastError?.startsWith("RECONCILED|") == true)

        // Deterministic balance check: Opening ₹100 + Cloud Correction ₹600 - Payment ₹150 + Pending ₹200 = ₹750 (75_000 paise)
        val storedAccount = repo.getAccountById(account.id)!!
        val balance = FinancialCalculator.calculateAccountBalance(storedAccount, finalTxs)
        assertEquals(75_000L, balance.netBalancePaise)
        assertEquals(0, balance.unresolvedConflictCount)
        assertEquals(0, balance.unresolvedCorrectionConflictCount)
        assertTrue(balance.isBalanceAuthoritative)
        assertEquals(1, balance.correctionCount)
    }

    @Test
    fun `9b unpushed local pending correction also reconciles cleanly when pull discovers cloud winner`() = runBlocking {
        val authManager = signInAndBind()
        val pushExecutor = FakePushExecutor { nowEpochMs }
        val pullExecutor = FakePullExecutor()
        val repo = createRepo(authManager, pushExecutor, pullExecutor)

        val account = repo.createAccount("Gita", "", AccountType.CUSTOMER, 0L, "").getOrThrow()
        val orig = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_gita_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 30_000L,
            itemDescription = "Rice",
            transactionDateEpochMs = nowEpochMs - 5_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()
        repo.syncPendingQueue(SyncTriggerMode.MANUAL).getOrThrow()

        // Create local correction WITHOUT pushing yet (still PENDING)
        val localPendingCorr = repo.recordTransactionCorrection(
            orig.id, TransactionType.CREDIT_GIVEN, 25_000L, "Rice", "Pending edit"
        ).getOrThrow()
        assertEquals(SyncStatus.PENDING, repo.observeTransactionsForAccount(account.id).first().first { it.id == localPendingCorr.id }.syncStatus)

        pullExecutor.transactions += cloudTx(
            id = "tx_corr_cloud_first",
            accountId = account.id,
            idemKey = localPendingCorr.idempotencyKey,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 35_000L,
            desc = "Rice 10kg (Correction)",
            txDateMs = orig.transactionDateEpochMs,
            createdMs = nowEpochMs - 1_000L,
            correctsId = orig.id,
            reason = "Authoritative weight",
            syncSeq = 10L,
            upperBound = 10L
        )

        val summary = repo.pullCloudUpdates().getOrThrow()
        assertTrue(summary.isSuccess)
        assertEquals(1, summary.reconciledConflictCount)

        val txs = repo.observeTransactionsForAccount(account.id).first()
        assertEquals(1, txs.count { it.correctsTransactionId == orig.id })
        assertEquals(35_000L, FinancialCalculator.calculateAccountBalance(account, txs).netBalancePaise)
        assertTrue(repo.observeAuditLogsForAccount(account.id).first().any { it.actionType == "CONFLICT_RECONCILED" })
    }

    @Test
    fun `12 app restart preserves pulled data and resumes incremental pull from durable cursor`() = runBlocking {
        val authManager1 = signInAndBind()
        val pullExecutor1 = FakePullExecutor().apply {
            accounts += cloudAccount(id = "acc_p1", pageNumber = 1, name = "Page One", openingPaise = 0L, syncSeq = 4L, upperBound = 4L)
        }
        val repo1 = createRepo(authManager1, pullExecutor = pullExecutor1)
        val firstPull = repo1.pullCloudUpdates().getOrThrow()
        assertEquals(4L, firstPull.newPullCursorSyncSeq)

        // Simulate complete process / DB teardown & restart
        db.close()
        db = openDb()
        metadataStore = RoomSyncMetadataStore(db.simpbookDao(), db.syncPersistenceDao())
        val authManager2 = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = authProvider,
            bootstrapProvider = bootstrapProvider,
            syncMetadataStore = metadataStore,
            clockEpochMs = { nowEpochMs }
        )
        authManager2.restoreSession()
        authManager2.verifyAndEvaluateMerchantOwnership("Kirana Store", "ENGLISH").getOrThrow()

        assertEquals(4L, metadataStore.getSyncMetadata().lastPullSyncSeq)

        val pullExecutor2 = FakePullExecutor().apply {
            accounts += cloudAccount(id = "acc_p1", pageNumber = 1, name = "Page One", openingPaise = 0L, syncSeq = 4L, upperBound = 6L)
            transactions += cloudTx(id = "tx_after_restart", accountId = "acc_p1", type = TransactionType.CREDIT_GIVEN, amountPaise = 42_000L, desc = "Soap", syncSeq = 6L, upperBound = 6L)
        }
        val repo2 = createRepo(authManager2, pullExecutor = pullExecutor2)
        val secondPull = repo2.pullCloudUpdates().getOrThrow()

        assertTrue(secondPull.isSuccess)
        // Must have requested cursorSeq = 4 (skipping syncSeq <= 4!)
        assertEquals(4L, pullExecutor2.accountCalls.first().cursorSeq)
        assertEquals(4L, pullExecutor2.txCalls.first().cursorSeq)
        assertEquals(6L, secondPull.newPullCursorSyncSeq)
        assertEquals(1, repo2.observeTransactionsForAccount("acc_p1").first().size)
    }

    @Test
    fun `13 offline pull makes zero RPC calls leaves pending data untouched and marks nothing synced`() = runBlocking {
        val authManager = signInAndBind()
        val pullExecutor = FakePullExecutor()
        val repo = createRepo(authManager, pullExecutor = pullExecutor)
        val pendingAcc = repo.createAccount("Offline Cust", "90000", AccountType.CUSTOMER, 5_000L, "").getOrThrow()

        isOnline = false
        val summary = repo.pullCloudUpdates().getOrThrow()

        assertFalse(summary.isSuccess)
        assertTrue(summary.isOffline)
        assertEquals(0, pullExecutor.accountCalls.size)
        assertEquals(0, pullExecutor.txCalls.size)
        assertEquals(0, pullExecutor.auditCalls.size)
        assertEquals(0L, metadataStore.getSyncMetadata().lastPullSyncSeq)
        assertEquals(SyncStatus.PENDING, repo.getAccountById(pendingAcc.id)!!.syncStatus)
    }

    @Test
    fun `14 conflicted local account retains positive page number and is counted once while preserving pending txs and audits`() = runBlocking {
        val authManager = signInAndBind()
        val pullExecutor = FakePullExecutor()
        val repo = createRepo(authManager, pullExecutor = pullExecutor)

        // Create local PENDING account on pageNumber = 1 with a pending transaction and audit log
        val localAcc = repo.createAccount("Local Page One", "9123456789", AccountType.CUSTOMER, 15_000L, "Shop lane").getOrThrow()
        assertEquals(1, localAcc.pageNumber)
        val pendingTx = repo.recordConfirmedTransaction(
            accountId = localAcc.id,
            idempotencyKey = "idem_local_pending_on_conflict_acc",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 25_000L,
            itemDescription = "Atta 5kg",
            transactionDateEpochMs = nowEpochMs - 2_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Part A: Cloud account collides with localAcc by idempotencyKey AND shares pageNumber = 1.
        // Previously, localAcc was stranded at tempPage = -1 AND remainingConflictCount returned 2 (double-counted).
        pullExecutor.accounts += cloudAccount(
            id = "acc_cloud_idem_collide",
            idemKey = localAcc.idempotencyKey,
            pageNumber = 1,
            name = "Cloud Idem Collide",
            openingPaise = 15_000L,
            syncSeq = 1L,
            upperBound = 1L
        )
        val firstPull = repo.pullCloudUpdates().getOrThrow()
        assertTrue(firstPull.isSuccess)
        assertEquals(1, firstPull.remainingConflictCount)

        val afterPartA = repo.getAccountById(localAcc.id)!!
        assertEquals(SyncStatus.CONFLICT, afterPartA.syncStatus)
        assertEquals(1, afterPartA.pageNumber)
        assertTrue(afterPartA.pageNumber >= 1)

        // Part B: A valid cloud account now legitimately claims authoritative pageNumber = 1 in a pull
        // while the conflicted local account still occupies pageNumber = 1.
        pullExecutor.accounts += cloudAccount(
            id = "acc_cloud_valid_p1",
            idemKey = "acc_create_acc_cloud_valid_p1",
            pageNumber = 1,
            name = "Authoritative Cloud Page 1",
            openingPaise = 0L,
            syncSeq = 2L,
            upperBound = 2L
        )
        val secondPull = repo.pullCloudUpdates().getOrThrow()
        assertTrue(secondPull.isSuccess)
        assertEquals(1, secondPull.remainingConflictCount)

        val allAccounts = repo.observeAllAccounts().first()
        assertEquals(2, allAccounts.size)
        assertTrue(allAccounts.all { it.pageNumber >= 1 })
        assertEquals(2, allAccounts.map { it.pageNumber }.toSet().size)

        val cloudStored = allAccounts.first { it.id == "acc_cloud_valid_p1" }
        val conflictedStored = allAccounts.first { it.id == localAcc.id }
        assertEquals(1, cloudStored.pageNumber)
        assertEquals(SyncStatus.SYNCED, cloudStored.syncStatus)
        assertEquals(2, conflictedStored.pageNumber)
        assertEquals(SyncStatus.CONFLICT, conflictedStored.syncStatus)

        // Existing pending financial transaction and audit history on conflictedStored remain completely intact!
        val txs = repo.observeTransactionsForAccount(localAcc.id).first()
        assertEquals(1, txs.size)
        assertEquals(pendingTx.id, txs.single().id)
        assertEquals(SyncStatus.PENDING, txs.single().syncStatus)
        assertEquals(25_000L, txs.single().amountPaise)
        val audits = repo.observeAuditLogsForAccount(localAcc.id).first()
        assertTrue(audits.any { it.transactionId == pendingTx.id && it.actionType == "CREATED" })
    }

    @Test
    fun `15 concurrent cloud commit arriving after empty accounts and transactions pull is caught up cleanly after audit logs`() = runBlocking {
        val authManager = signInAndBind()
        val pullExecutor = FakePullExecutor()
        val repo = createRepo(authManager, pullExecutor = pullExecutor)

        // Seed an unrelated local PENDING account + transaction to prove local financial records stay intact
        val localAcc = repo.createAccount("Local Pending Cust", "9000011111", AccountType.CUSTOMER, 5_000L, "").getOrThrow()
        val localPendingTx = repo.recordConfirmedTransaction(
            accountId = localAcc.id,
            idempotencyKey = "idem_local_before_concurrent_pull",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 12_000L,
            itemDescription = "Soap",
            transactionDateEpochMs = nowEpochMs - 3_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Both accounts and transactions start empty; right before audit_logs is fetched, another device
        // commits a new account + transaction + audit log at sync_seq = 50.
        var concurrentCommitInjected = false
        pullExecutor.onBeforeAuditFetch = {
            if (!concurrentCommitInjected) {
                concurrentCommitInjected = true
                pullExecutor.accounts += cloudAccount(
                    id = "acc_concurrent_50",
                    pageNumber = 1,
                    name = "Concurrent Device Customer",
                    openingPaise = 10_000L,
                    syncSeq = 50L,
                    upperBound = 50L
                )
                pullExecutor.transactions += cloudTx(
                    id = "tx_concurrent_50",
                    accountId = "acc_concurrent_50",
                    type = TransactionType.CREDIT_GIVEN,
                    amountPaise = 75_000L,
                    desc = "Rice 25kg",
                    syncSeq = 50L,
                    upperBound = 50L
                )
                pullExecutor.auditLogs += cloudAudit(
                    id = "audit_concurrent_50",
                    accountId = "acc_concurrent_50",
                    txId = "tx_concurrent_50",
                    action = "CREATED",
                    prevPaise = null,
                    newPaise = 75_000L,
                    syncSeq = 50L,
                    upperBound = 50L
                )
            }
        }

        val summary = repo.pullCloudUpdates().getOrThrow()

        assertTrue(summary.isSuccess)
        assertEquals(1, summary.pulledAccountCount)
        assertEquals(1, summary.pulledTransactionCount)
        assertEquals(1, summary.pulledAuditLogCount)
        assertEquals(50L, summary.newPullCursorSyncSeq)
        assertEquals(50L, metadataStore.getSyncMetadata().lastPullSyncSeq)

        // Verify catch-up fetches occurred pinned to upperBoundSeq = 50L for both transactions and accounts
        assertEquals(2, pullExecutor.txCalls.size)
        assertEquals(50L, pullExecutor.txCalls[1].upperBoundSeq)
        assertEquals(2, pullExecutor.accountCalls.size)
        assertEquals(50L, pullExecutor.accountCalls[1].upperBoundSeq)

        // Pulled concurrent entities are cleanly persisted and balanced
        val cloudAcc = repo.getAccountById("acc_concurrent_50")!!
        assertEquals(1, cloudAcc.pageNumber)
        assertEquals(SyncStatus.SYNCED, cloudAcc.syncStatus)
        val cloudTxs = repo.observeTransactionsForAccount("acc_concurrent_50").first()
        assertEquals(1, cloudTxs.size)
        assertEquals(85_000L, FinancialCalculator.calculateAccountBalance(cloudAcc, cloudTxs).netBalancePaise)
        assertEquals(1, repo.observeAuditLogsForAccount("acc_concurrent_50").first().size)

        // Pre-existing local pending account (bumped to positive page 2), pending tx, and audit log remain intact
        val storedLocalAcc = repo.getAccountById(localAcc.id)!!
        assertEquals(2, storedLocalAcc.pageNumber)
        assertEquals(SyncStatus.PENDING, storedLocalAcc.syncStatus)
        val storedLocalTxs = repo.observeTransactionsForAccount(localAcc.id).first()
        assertEquals(1, storedLocalTxs.size)
        assertEquals(localPendingTx.id, storedLocalTxs.single().id)
        assertEquals(SyncStatus.PENDING, storedLocalTxs.single().syncStatus)
        assertEquals(1, repo.observeAuditLogsForAccount(localAcc.id).first().size)
    }

    @Test
    fun `16 pull conflict with dependent transaction_payments quarantines local correction without deleting or altering financial meaning`() = runBlocking {
        val authManager = signInAndBind()
        val pullExecutor = FakePullExecutor()
        val repo = createRepo(authManager, pullExecutor = pullExecutor)

        // Seed synced customer account + original Udhaar transaction
        val account = repo.createAccount("Payment Conflict Customer", "9000099999", AccountType.CUSTOMER, 0L, "").getOrThrow()
        val orig = repo.recordConfirmedTransaction(
            accountId = account.id,
            idempotencyKey = "idem_orig_pay_conflict",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 500_00L,
            itemDescription = "Groceries",
            transactionDateEpochMs = nowEpochMs - 20_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Mark account & original transaction as SYNCED so local correction can be recorded against it
        db.syncPersistenceDao().updateAccountSyncOutcome(account.id, SyncStatus.SYNCED.name, 1L)
        db.syncPersistenceDao().updateTransactionSyncOutcome(orig.id, SyncStatus.SYNCED.name, 2L)

        // Create competing local PENDING correction (₹400 Udhaar) and record a ₹150 partial payment against it
        val localCorr = repo.recordTransactionCorrection(
            originalTransactionId = orig.id,
            newType = TransactionType.CREDIT_GIVEN,
            newAmountPaise = 400_00L,
            newItemDescription = "Groceries adjusted locally",
            correctionReason = "Local weight check"
        ).getOrThrow()

        val localPayment = repo.recordUdhaarPayment(
            udhaarTransactionId = localCorr.id,
            idempotencyKey = "idem_pay_on_local_corr",
            amountPaise = 150_00L,
            paidAtEpochMs = nowEpochMs - 5_000L,
            note = "Cash part on local correction"
        ).getOrThrow()

        // Cloud sends a competing authoritative correction for the same orig.id PLUS an unrelated transaction
        pullExecutor.transactions += cloudTx(
            id = "tx_cloud_competing_corr",
            accountId = account.id,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 350_00L,
            desc = "Groceries adjusted on cloud",
            syncSeq = 60L,
            upperBound = 61L,
            correctsId = orig.id,
            reason = "Cloud manager edit"
        )
        pullExecutor.transactions += cloudTx(
            id = "tx_cloud_unrelated_ok",
            accountId = account.id,
            type = TransactionType.PAYMENT_RECEIVED,
            amountPaise = 50_00L,
            desc = "Separate cash Jama",
            syncSeq = 61L,
            upperBound = 61L
        )

        val summary = repo.pullCloudUpdates().getOrThrow()
        assertTrue("Pull must complete cleanly without ON DELETE RESTRICT abort", summary.isSuccess)
        assertEquals(0, summary.reconciledConflictCount)

        // Local correction MUST still exist with its exact original financial meaning intact
        val txs = repo.observeTransactionsForAccount(account.id).first()
        val storedLocalCorr = txs.firstOrNull { it.id == localCorr.id }
        assertNotNull("Conflicted local correction with payments must NOT be deleted", storedLocalCorr)
        assertEquals(400_00L, storedLocalCorr!!.amountPaise)
        assertEquals(TransactionType.CREDIT_GIVEN, storedLocalCorr.type)
        assertFalse(
            "isReversedByCorrection must NEVER be flipped to bypass FK constraint",
            storedLocalCorr.isReversedByCorrection
        )
        assertEquals(SyncStatus.CONFLICT, storedLocalCorr.syncStatus)

        // Competing cloud correction must NOT be double-applied while manual review is pending
        assertTrue(txs.none { it.id == "tx_cloud_competing_corr" })
        // Unrelated cloud transaction in the same batch MUST still apply cleanly
        assertTrue(txs.any { it.id == "tx_cloud_unrelated_ok" && it.amountPaise == 50_00L })

        // Dependent payment history MUST remain completely intact
        val storedPayments = repo.observePaymentsForTransaction(localCorr.id).first()
        assertEquals(1, storedPayments.size)
        assertEquals(localPayment.id, storedPayments.single().id)
        assertEquals(150_00L, storedPayments.single().amountPaise)
        assertFalse(storedPayments.single().isUndone)

        // Sync queue entry quarantined with 40904 CONFLICT status
        val corrQueue = repo.observeSyncQueue().first().first { it.entityId == localCorr.id }
        assertEquals(SyncStatus.CONFLICT, corrQueue.status)
        assertTrue(corrQueue.lastError.orEmpty().startsWith("40904|"))

        // Audit log records stable CONFLICT_REQUIRES_REVIEW identifier
        val audits = repo.observeAuditLogsForAccount(account.id).first()
        assertTrue(audits.any { it.actionType == "CONFLICT_REQUIRES_REVIEW" && it.transactionId == localCorr.id })
    }

    // ---- Test Builders & Deterministic Fakes ----

    private fun cloudAccount(
        id: String,
        idemKey: String = "acc_create_$id",
        pageNumber: Int,
        name: String,
        openingPaise: Long,
        createdMs: Long = nowEpochMs - 20_000L,
        updatedMs: Long = createdMs,
        syncSeq: Long,
        upperBound: Long,
        merchantId: String? = null
    ) = PulledCloudAccount(
        id = id,
        idempotencyKey = idemKey,
        pageNumber = pageNumber,
        name = name,
        accountType = AccountType.CUSTOMER,
        openingBalancePaise = openingPaise,
        villageOrNotes = "",
        createdAtEpochMs = createdMs,
        updatedAtEpochMs = updatedMs,
        syncSeq = syncSeq,
        serverReceiptId = UUID.nameUUIDFromBytes("acc_$id".toByteArray()).toString(),
        upperBoundSeq = upperBound,
        merchantId = merchantId
    )

    private fun cloudTx(
        id: String,
        accountId: String,
        idemKey: String = "idem_$id",
        type: TransactionType,
        amountPaise: Long,
        desc: String,
        txDateMs: Long = nowEpochMs - 10_000L,
        createdMs: Long = nowEpochMs - 9_000L,
        isBackdated: Boolean = false,
        correctsId: String? = null,
        reason: String? = null,
        isReversed: Boolean = false,
        syncSeq: Long,
        upperBound: Long,
        merchantId: String? = null
    ) = PulledCloudTransaction(
        id = id,
        accountId = accountId,
        idempotencyKey = idemKey,
        type = type,
        amountPaise = amountPaise,
        itemDescription = desc,
        transactionDateEpochMs = txDateMs,
        createdAtEpochMs = createdMs,
        isBackdated = isBackdated,
        correctsTransactionId = correctsId,
        correctionReason = reason,
        isReversedByCorrection = isReversed,
        syncSeq = syncSeq,
        serverReceiptId = UUID.nameUUIDFromBytes("tx_$id".toByteArray()).toString(),
        upperBoundSeq = upperBound,
        merchantId = merchantId
    )

    private fun cloudAudit(
        id: String,
        accountId: String,
        txId: String,
        action: String,
        prevPaise: Long?,
        newPaise: Long,
        syncSeq: Long,
        upperBound: Long
    ) = PulledCloudAuditLog(
        id = id,
        accountId = accountId,
        transactionId = txId,
        actionType = action,
        summary = "Audit $action $txId",
        previousAmountPaise = prevPaise,
        newAmountPaise = newPaise,
        timestampEpochMs = nowEpochMs - 9_000L,
        syncSeq = syncSeq,
        upperBoundSeq = upperBound
    )

    private data class PullCall(val cursorSeq: Long, val cursorId: String, val upperBoundSeq: Long?, val pageSize: Int)

    private class FakePullExecutor : SupabasePullRpcExecutor {
        val accounts = mutableListOf<PulledCloudAccount>()
        val transactions = mutableListOf<PulledCloudTransaction>()
        val auditLogs = mutableListOf<PulledCloudAuditLog>()
        val accountCalls = mutableListOf<PullCall>()
        val txCalls = mutableListOf<PullCall>()
        val auditCalls = mutableListOf<PullCall>()
        var txTransientFailuresRemainingOnPage2 = 0
        var onBeforeAuditFetch: (() -> Unit)? = null

        override suspend fun pullAccountsPage(
            accessToken: String,
            cursorSeq: Long,
            cursorId: String,
            upperBoundSeq: Long?,
            pageSize: Int
        ): SupabasePullPageOutcome<PulledCloudAccount> {
            accountCalls += PullCall(cursorSeq, cursorId, upperBoundSeq, pageSize)
            return pageRows(accounts, cursorSeq, cursorId, upperBoundSeq, pageSize, { it.syncSeq }, { it.id }, { it.upperBoundSeq })
        }

        override suspend fun pullTransactionsPage(
            accessToken: String,
            cursorSeq: Long,
            cursorId: String,
            upperBoundSeq: Long?,
            pageSize: Int
        ): SupabasePullPageOutcome<PulledCloudTransaction> {
            txCalls += PullCall(cursorSeq, cursorId, upperBoundSeq, pageSize)
            if (cursorSeq > 0L && txTransientFailuresRemainingOnPage2 > 0) {
                txTransientFailuresRemainingOnPage2--
                return SupabasePullPageOutcome.TransportFailure(
                    isTimeout = false,
                    isOffline = false,
                    message = "Temporary reset during page 2"
                )
            }
            return pageRows(transactions, cursorSeq, cursorId, upperBoundSeq, pageSize, { it.syncSeq }, { it.id }, { it.upperBoundSeq })
        }

        override suspend fun pullAuditLogsPage(
            accessToken: String,
            cursorSeq: Long,
            cursorId: String,
            upperBoundSeq: Long?,
            pageSize: Int
        ): SupabasePullPageOutcome<PulledCloudAuditLog> {
            onBeforeAuditFetch?.invoke()
            auditCalls += PullCall(cursorSeq, cursorId, upperBoundSeq, pageSize)
            return pageRows(auditLogs, cursorSeq, cursorId, upperBoundSeq, pageSize, { it.syncSeq }, { it.id }, { it.upperBoundSeq })
        }

        private fun <T> pageRows(
            all: List<T>,
            cursorSeq: Long,
            cursorId: String,
            upperBoundSeq: Long?,
            pageSize: Int,
            seq: (T) -> Long,
            id: (T) -> String,
            upper: (T) -> Long
        ): SupabasePullPageOutcome.Page<T> {
            val effectiveUpper = upperBoundSeq ?: all.maxOfOrNull(upper)
            val filtered = all
                .filter { item ->
                    val s = seq(item)
                    val i = id(item)
                    val withinUpper = effectiveUpper == null || s <= effectiveUpper
                    withinUpper && (s > cursorSeq || (s == cursorSeq && i > cursorId))
                }
                .sortedWith(compareBy<T> { seq(it) }.thenBy { id(it) })
                .take(pageSize)
            return SupabasePullPageOutcome.Page(
                rows = filtered,
                upperBoundSeq = filtered.firstOrNull()?.let(upper)
            )
        }
    }

    private class FakePushExecutor(private val clock: () -> Long) : SupabasePushRpcExecutor {
        val httpErrorByIdemKey = mutableMapOf<String, SupabaseClassifiedError>()
        private var seqCounter = 1L

        override suspend fun pushAccount(accessToken: String, payload: AccountOutboxPayloadV2): SupabasePushRpcOutcome {
            httpErrorByIdemKey[payload.idempotencyKey]?.let { return SupabasePushRpcOutcome.HttpError(it) }
            val seq = seqCounter++
            return SupabasePushRpcOutcome.Acknowledged(
                RemoteSyncAckResult.Acknowledged(
                    entityId = payload.id,
                    idempotencyKey = payload.idempotencyKey,
                    serverReceiptId = UUID.nameUUIDFromBytes(payload.id.toByteArray()).toString(),
                    serverTimestampEpochMs = clock(),
                    wasDuplicate = false,
                    serverSyncSeq = seq,
                    resolvedPageNumber = payload.pageNumber
                )
            )
        }

        override suspend fun pushTransaction(accessToken: String, payload: TransactionOutboxPayloadV2): SupabasePushRpcOutcome {
            httpErrorByIdemKey[payload.idempotencyKey]?.let { return SupabasePushRpcOutcome.HttpError(it) }
            val seq = seqCounter++
            return SupabasePushRpcOutcome.Acknowledged(
                RemoteSyncAckResult.Acknowledged(
                    entityId = payload.id,
                    idempotencyKey = payload.idempotencyKey,
                    serverReceiptId = UUID.nameUUIDFromBytes(payload.id.toByteArray()).toString(),
                    serverTimestampEpochMs = clock(),
                    wasDuplicate = false,
                    serverSyncSeq = seq
                )
            )
        }

        override suspend fun pushCorrection(accessToken: String, payload: CorrectionOutboxPayloadV2): SupabasePushRpcOutcome {
            httpErrorByIdemKey[payload.idempotencyKey]?.let { return SupabasePushRpcOutcome.HttpError(it) }
            val seq = seqCounter++
            return SupabasePushRpcOutcome.Acknowledged(
                RemoteSyncAckResult.Acknowledged(
                    entityId = payload.correctionId,
                    idempotencyKey = payload.idempotencyKey,
                    serverReceiptId = UUID.nameUUIDFromBytes(payload.correctionId.toByteArray()).toString(),
                    serverTimestampEpochMs = clock(),
                    wasDuplicate = false,
                    serverSyncSeq = seq
                )
            )
        }
    }

    private class InMemorySessionStore : CloudSessionStore {
        private var session: CloudAuthSession? = null
        override suspend fun readSession(): CloudSessionReadResult =
            session?.let { CloudSessionReadResult.Present(it) } ?: CloudSessionReadResult.Empty
        override suspend fun saveSession(session: CloudAuthSession) { this.session = session }
        override suspend fun clearSession() { session = null }
    }

    private class FakeAuthProvider(
        var userId: String,
        private val clock: () -> Long
    ) : CloudAuthProvider {
        override suspend fun sendEmailOtp(email: String) = Result.success(Unit)
        override suspend fun verifyEmailOtp(email: String, otpCode: String) = Result.success(
            CloudAuthSession(
                accessToken = "jwt_$userId",
                refreshToken = "ref_$userId",
                userId = userId,
                email = email,
                expiresAtEpochMs = clock() + 3_600_000L
            )
        )
        override suspend fun refreshSession(refreshToken: String) = verifyEmailOtp("merchant@shop.in", "123456")
        override suspend fun signOut(accessToken: String) = Result.success(Unit)
    }

    private class FakeBootstrapProvider(var merchantId: String) : MerchantBootstrapProvider {
        override suspend fun bootstrapMerchant(accessToken: String, shopName: String, preferredLanguage: String) =
            Result.success(
                VerifiedMerchantProfile(
                    merchantId = merchantId,
                    shopName = shopName,
                    preferredLanguage = preferredLanguage,
                    accountStatus = MerchantAccountStatus.ACTIVE,
                    lastSyncSeq = 0L
                )
            )
    }
}
