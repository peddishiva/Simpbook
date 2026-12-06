package com.example

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.RoomOpenDelegate
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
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
import com.example.core.data.security.MerchantSecurityController
import com.example.core.data.sync.AuthenticatedSupabasePushGateway
import com.example.core.data.sync.CloudSyncFactory
import com.example.core.data.sync.CloudSyncRuntime
import com.example.core.platform.speech.SpeechController
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.core.data.sync.AccountOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.CorrectionOutboxPayloadV2
import com.shivapeddi.simpbook.core.data.sync.SupabaseClassifiedError
import com.shivapeddi.simpbook.core.data.sync.SupabaseConfig
import com.shivapeddi.simpbook.core.data.sync.SupabasePostgrestErrorParser
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcExecutor
import com.shivapeddi.simpbook.core.data.sync.SupabasePushRpcOutcome
import com.shivapeddi.simpbook.core.data.sync.TransactionOutboxPayloadV2
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import com.shivapeddi.simpbook.core.domain.security.PinVerificationResult
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionReadResult
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionStore
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemoteSyncGateway
import com.shivapeddi.simpbook.core.domain.sync.VerifiedMerchantProfile
import com.shivapeddi.simpbook.core.domain.voice.VoiceIntentInterpreter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * App-level integration tests verifying the complete Phase 3B-2 wiring path:
 * [ViewModelProvider] -> [CloudSyncFactory] -> [LedgerRepositoryImpl] ->
 * [AuthenticatedSupabasePushGateway] / [UnconfiguredRemoteSyncGateway] ->
 * [CloudAuthManager] -> [SimpbookSyncPersistenceDao] -> real SQLite 3.x Room v3 database ->
 * [SimpbookViewModel].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppCloudSyncIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var connection: SQLiteConnection
    private lateinit var sqliteStore: AppSyncSqliteV3Store
    private lateinit var sessionStore: InMemorySessionStore
    private lateinit var authProvider: FakeCloudAuthProvider
    private lateinit var bootstrapProvider: FakeMerchantBootstrapProvider

    private var nowEpochMs = 1_765_500_000_000L
    private var isOnline = true

    private val merchantId = "11111111-1111-4111-8111-111111111111"

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val dbFile = File(tempFolder.newFolder("app_sync_int"), "simpbook_v3_app_sync.db")
        connection = BundledSQLiteDriver().open(dbFile.absolutePath)
        createRoomV3Schema(connection)
        sqliteStore = AppSyncSqliteV3Store(connection)
        sessionStore = InMemorySessionStore()
        authProvider = FakeCloudAuthProvider(merchantId = merchantId, clock = { nowEpochMs })
        bootstrapProvider = FakeMerchantBootstrapProvider(merchantId = merchantId)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        connection.close()
    }

    @Test
    fun `configured CloudSyncFactory injects AuthenticatedSupabasePushGateway and ViewModelStore clears runtime once`() =
        runTest(testDispatcher) {
            val closeCount = AtomicInteger(0)
            val factoryInvocations = AtomicInteger(0)
            val speech = FakeSpeechController()
            val rpcExecutor = FakePushRpcExecutor(clock = { nowEpochMs })

            val store = ViewModelStore()
            var capturedRuntimeIsConfigured = false
            var capturedGatewayIsAuthenticated = false

            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    factoryInvocations.incrementAndGet()
                    val runtime = CloudSyncFactory.createFromComponents(
                        dao = sqliteStore,
                        syncPersistenceDao = sqliteStore,
                        isConfigured = true,
                        sessionStore = sessionStore,
                        authProvider = authProvider,
                        bootstrapProvider = bootstrapProvider,
                        pushRpcExecutor = rpcExecutor,
                        connectivityChecker = { isOnline },
                        clockEpochMs = { nowEpochMs },
                        onClose = { closeCount.incrementAndGet() }
                    )
                    capturedRuntimeIsConfigured = runtime.isConfigured
                    capturedGatewayIsAuthenticated = runtime.pushGateway is AuthenticatedSupabasePushGateway
                    val repository = CloudSyncFactory.createLedgerRepository(
                        dao = sqliteStore,
                        syncPersistenceDao = sqliteStore,
                        cloudSyncRuntime = runtime,
                        clock = { nowEpochMs }
                    )
                    return SimpbookViewModel(
                        repository = repository,
                        voiceInterpreter = FakeVoiceInterpreter(),
                        speechService = speech,
                        securityManager = FakeSecurityController(),
                        isDebugBuild = false,
                        cloudAuthManager = runtime.cloudAuthManager,
                        onCloseCloudRuntime = runtime::close
                    ) as T
                }
            }

            // Simulate initial creation and Activity recreation sharing the same ViewModelStore.
            val vm1 = ViewModelProvider(store, factory)[SimpbookViewModel::class.java]
            val vm2 = ViewModelProvider(store, factory)[SimpbookViewModel::class.java]
            assertSame("ViewModelStore must retain single SimpbookViewModel instance", vm1, vm2)
            assertEquals(
                "CloudSyncRuntime + Repository must be constructed once per ViewModelStore",
                1,
                factoryInvocations.get()
            )
            assertTrue(capturedRuntimeIsConfigured)
            assertTrue(capturedGatewayIsAuthenticated)
            assertTrue(vm1.isCloudSyncConfigured)
            assertEquals(0, closeCount.get())

            store.clear()
            advanceUntilIdle()

            assertEquals("CloudSyncRuntime.close() must run once in ViewModel.onCleared()", 1, closeCount.get())
            assertEquals("SpeechController.shutdown() must run once in ViewModel.onCleared()", 1, speech.shutdownCount.get())
        }

    @Test
    fun `missing Supabase configuration falls back to UnconfiguredRemoteSyncGateway and preserves local records`() =
        runTest(testDispatcher) {
            assertNull(SupabaseConfig.fromBuildValues("", ""))
            assertNull(
                SupabaseConfig.fromBuildValues(
                    "YOUR_SUPABASE_URL_HERE",
                    "YOUR_SUPABASE_PUBLISHABLE_KEY_HERE"
                )
            )
            assertNull(
                SupabaseConfig.fromBuildValues(
                    "https://your-project-ref.supabase.co",
                    "sb_publishable_valid_placeholder_check"
                )
            )
            assertNull(
                SupabaseConfig.fromBuildValues(
                    "https://validref.supabase.co",
                    "sb_secret_never_allowed_on_client_devices"
                )
            )
            assertNull(SupabaseConfig.fromBuildValues("http://insecure.supabase.co", "sb_publishable_1234567890"))

            val runtime = CloudSyncFactory.createFromComponents(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                isConfigured = false,
                clockEpochMs = { nowEpochMs }
            )
            assertFalse(runtime.isConfigured)
            assertNull(runtime.cloudAuthManager)
            assertTrue(runtime.pushGateway is UnconfiguredRemoteSyncGateway)

            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "Ramesh Traders",
                phoneNumber = "9848012345",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 15_000L,
                villageOrNotes = "Station Road"
            ).getOrThrow()
            val tx = repository.recordConfirmedTransaction(
                accountId = account.id,
                idempotencyKey = "idem_unconfigured_tx",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 40_000L,
                itemDescription = "Wheat 10kg",
                transactionDateEpochMs = nowEpochMs - 1_000L,
                isBackdated = false,
                voiceTranscript = "Ramesh 400"
            ).getOrThrow()

            vm.triggerSyncNow()
            advanceUntilIdle()

            assertEquals("Cloud Sync Not Configured", vm.uiState.value.assistantBanner?.title)
            assertTrue(vm.uiState.value.assistantBanner?.isClarificationOrError == true)
            assertEquals("PENDING", sqliteStore.getAccountById(account.id)?.syncStatus)
            assertEquals("PENDING", sqliteStore.getTransactionById(tx.id)?.syncStatus)
            assertEquals(40_000L, sqliteStore.getTransactionById(tx.id)?.amountPaise)

            collector.cancel()
        }

    @Test
    fun `configured but unauthenticated blocks push with zero RPC calls and preserves local records`() =
        runTest(testDispatcher) {
            val rpcExecutor = FakePushRpcExecutor(clock = { nowEpochMs })
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "Sita General Store",
                phoneNumber = "9000011223",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 0L,
                villageOrNotes = ""
            ).getOrThrow()

            vm.triggerSyncNow()
            advanceUntilIdle()

            assertEquals(0, rpcExecutor.totalCalls.get())
            assertEquals(0, bootstrapProvider.callCount.get())
            assertTrue(vm.cloudOwnershipState.value is MerchantOwnershipState.Unauthenticated)
            assertEquals("Cloud Sign-In or Verification Required", vm.uiState.value.assistantBanner?.title)
            assertEquals("PENDING", sqliteStore.getAccountById(account.id)?.syncStatus)

            collector.cancel()
        }

    @Test
    fun `manual sync through SimpbookViewModel auto-verifies restored session and persists validated server receipts`() =
        runTest(testDispatcher) {
            seedPersistedSessionAndLinkedMerchant()
            val rpcExecutor = FakePushRpcExecutor(clock = { nowEpochMs })
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // ViewModel init restored persisted session into AuthenticatedUnverified.
            assertTrue(vm.cloudOwnershipState.value is MerchantOwnershipState.AuthenticatedUnverified)

            val account = repository.createAccount(
                name = "Lakshmi Kirana",
                phoneNumber = "9848099887",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 10_000L,
                villageOrNotes = "Market Yard"
            ).getOrThrow()
            val tx = repository.recordConfirmedTransaction(
                accountId = account.id,
                idempotencyKey = "idem_manual_sync_tx",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 75_000L,
                itemDescription = "Oil 5L",
                transactionDateEpochMs = nowEpochMs - 2_000L,
                isBackdated = false,
                voiceTranscript = "Lakshmi 750 oil"
            ).getOrThrow()

            vm.triggerSyncNow()
            advanceUntilIdle()

            assertEquals(1, bootstrapProvider.callCount.get())
            assertTrue(vm.cloudOwnershipState.value is MerchantOwnershipState.VerifiedMatch)
            assertEquals(2, rpcExecutor.totalCalls.get())
            assertEquals("Cloud Sync Confirmed ✓", vm.uiState.value.assistantBanner?.title)
            assertFalse(vm.uiState.value.assistantBanner?.isClarificationOrError == true)

            val syncedAccount = sqliteStore.getAccountById(account.id)!!
            val syncedTx = sqliteStore.getTransactionById(tx.id)!!
            val accountQueue = sqliteStore.getSyncQueueEntryForEntity("ACCOUNT", account.id)!!
            val txQueue = sqliteStore.getSyncQueueEntryForEntity("TRANSACTION", tx.id)!!
            val audit = sqliteStore.getAuditLogForTransaction(tx.id)!!
            val metadata = sqliteStore.getSyncMetadata()!!

            assertEquals("SYNCED", syncedAccount.syncStatus)
            assertEquals(10L, syncedAccount.serverSyncSeq)
            assertEquals("SYNCED", syncedTx.syncStatus)
            assertEquals(20L, syncedTx.serverSyncSeq)
            assertEquals(20L, audit.serverSyncSeq)
            assertEquals("SYNCED", accountQueue.status)
            assertNotNull(accountQueue.serverReceiptId)
            assertEquals("SYNCED", txQueue.status)
            assertNotNull(txQueue.serverReceiptId)
            assertEquals(nowEpochMs, metadata.lastPushEpochMs)

            collector.cancel()
        }

    @Test
    fun `HTTP 403 authorization failure does not blindly refresh token and preserves local financial records`() =
        runTest(testDispatcher) {
            seedPersistedSessionAndLinkedMerchant()
            val rpcExecutor = FakePushRpcExecutor(
                clock = { nowEpochMs },
                forcedHttpError = SupabasePostgrestErrorParser.parse(
                    httpStatus = 403,
                    rawBody = """{"code":"42501","message":"permission denied for function rpc_push_account"}"""
                )
            )
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "Gopal Provision",
                phoneNumber = "9123456789",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 50_000L,
                villageOrNotes = ""
            ).getOrThrow()

            vm.triggerSyncNow()
            advanceUntilIdle()

            assertEquals("Generic HTTP 403 must never trigger blind token refresh", 0, authProvider.refreshCalls.get())
            assertEquals("Cloud Sync Permission Denied", vm.uiState.value.assistantBanner?.title)
            assertTrue(vm.uiState.value.assistantBanner?.isClarificationOrError == true)

            val preservedAccount = sqliteStore.getAccountById(account.id)!!
            assertEquals("FAILED", preservedAccount.syncStatus)
            assertEquals(50_000L, preservedAccount.openingBalancePaise)
            assertNull(preservedAccount.serverSyncSeq)

            collector.cancel()
        }

    @Test
    fun `expired session with failed refresh reports sign-in required and preserves local financial records`() =
        runTest(testDispatcher) {
            sessionStore.saveSession(
                CloudAuthSession(
                    accessToken = "expired-access-token",
                    refreshToken = "revoked-refresh-token",
                    userId = merchantId,
                    email = "merchant@kirana.in",
                    expiresAtEpochMs = nowEpochMs - 60_000L
                )
            )
            sqliteStore.insertSyncMetadataIfAbsent(
                SyncMetadataEntity(
                    id = 1,
                    linkedMerchantId = merchantId,
                    lastPullSyncSeq = 0L,
                    lastPushEpochMs = null,
                    lastPullEpochMs = null,
                    lastVerifiedEpochMs = nowEpochMs - 120_000L,
                    merchantAccountStatus = "ACTIVE",
                    syncBlockedReason = null
                )
            )
            authProvider.refreshError = CloudAuthError.SessionExpired

            val rpcExecutor = FakePushRpcExecutor(clock = { nowEpochMs })
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "Kiran Stores",
                phoneNumber = "9988776655",
                accountType = AccountType.SUPPLIER,
                openingBalancePaise = 30_000L,
                villageOrNotes = ""
            ).getOrThrow()

            vm.triggerSyncNow()
            advanceUntilIdle()

            assertEquals(1, authProvider.refreshCalls.get())
            assertEquals(0, rpcExecutor.totalCalls.get())
            assertEquals("Cloud Sign-In Required", vm.uiState.value.assistantBanner?.title)
            assertEquals("PENDING", sqliteStore.getAccountById(account.id)?.syncStatus)
            assertEquals(30_000L, sqliteStore.getAccountById(account.id)?.openingBalancePaise)

            collector.cancel()
        }

    @Test
    fun `rapid repeated triggerSyncNow calls prevent duplicate concurrent push uploads`() =
        runTest(testDispatcher) {
            seedPersistedSessionAndLinkedMerchant()
            val uploadEntered = CompletableDeferred<Unit>()
            val releaseUpload = CompletableDeferred<Unit>()
            val rpcExecutor = FakePushRpcExecutor(
                clock = { nowEpochMs },
                onAccountPushEntered = {
                    uploadEntered.complete(Unit)
                    releaseUpload.await()
                }
            )
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "Duplicate Guard Kirana",
                phoneNumber = "9000088888",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 20_000L,
                villageOrNotes = ""
            ).getOrThrow()

            // First trigger enters the suspended account push RPC.
            vm.triggerSyncNow()
            runCurrent()
            uploadEntered.await()

            // Fire three overlapping manual sync triggers while first push is in-flight.
            vm.triggerSyncNow()
            vm.triggerSyncNow()
            vm.triggerSyncNow()
            runCurrent()

            releaseUpload.complete(Unit)
            advanceUntilIdle()

            assertEquals("In-flight guard must prevent duplicate account RPCs", 1, rpcExecutor.accountCalls.get())
            assertEquals("SYNCED", sqliteStore.getAccountById(account.id)?.syncStatus)
            assertEquals("Cloud Sync Confirmed ✓", vm.uiState.value.assistantBanner?.title)

            collector.cancel()
        }

    @Test
    fun `offline mode and retryable 503 network failures preserve local records and recover on manual retry`() =
        runTest(testDispatcher) {
            seedPersistedSessionAndLinkedMerchant()
            val rpcExecutor = FakePushRpcExecutor(clock = { nowEpochMs })
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "Anand Mart",
                phoneNumber = "9012345678",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 12_500L,
                villageOrNotes = ""
            ).getOrThrow()

            // Step 1: Device offline -> zero push RPCs, record stays PENDING.
            isOnline = false
            vm.triggerSyncNow()
            advanceUntilIdle()
            assertEquals(0, rpcExecutor.totalCalls.get())
            assertEquals("Offline — Saved Locally", vm.uiState.value.assistantBanner?.title)
            assertEquals("PENDING", sqliteStore.getAccountById(account.id)?.syncStatus)

            // Step 2: Online, server returns transient HTTP 503 -> FAILED, never SYNCED.
            isOnline = true
            rpcExecutor.forcedHttpError = SupabasePostgrestErrorParser.parse(
                httpStatus = 503,
                rawBody = """{"message":"Service temporarily unavailable"}"""
            )
            vm.triggerSyncNow()
            advanceUntilIdle()
            assertEquals(1, rpcExecutor.totalCalls.get())
            assertEquals("Sync Incomplete — Retry Queued", vm.uiState.value.assistantBanner?.title)
            assertEquals("FAILED", sqliteStore.getAccountById(account.id)?.syncStatus)
            assertEquals(12_500L, sqliteStore.getAccountById(account.id)?.openingBalancePaise)

            // Step 3: Server recovers -> manual retry bypasses automatic backoff and confirms SYNCED.
            rpcExecutor.forcedHttpError = null
            vm.triggerSyncNow()
            advanceUntilIdle()
            assertEquals(2, rpcExecutor.totalCalls.get())
            assertEquals("Cloud Sync Confirmed ✓", vm.uiState.value.assistantBanner?.title)
            assertEquals("SYNCED", sqliteStore.getAccountById(account.id)?.syncStatus)
            assertEquals(10L, sqliteStore.getAccountById(account.id)?.serverSyncSeq)

            collector.cancel()
        }

    @Test
    fun `malformed or mismatched server receipt is rejected and never marks records SYNCED`() =
        runTest(testDispatcher) {
            seedPersistedSessionAndLinkedMerchant()
            val rpcExecutor = FakePushRpcExecutor(
                clock = { nowEpochMs },
                malformedAccountReceipt = true
            )
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "Strict Receipt Store",
                phoneNumber = "9000077777",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 88_000L,
                villageOrNotes = ""
            ).getOrThrow()

            vm.triggerSyncNow()
            advanceUntilIdle()

            assertEquals(1, rpcExecutor.accountCalls.get())
            assertTrue(vm.uiState.value.assistantBanner?.isClarificationOrError == true)
            assertEquals("Sync Incomplete — Retry Queued", vm.uiState.value.assistantBanner?.title)

            val storedAccount = sqliteStore.getAccountById(account.id)!!
            val queueEntry = sqliteStore.getSyncQueueEntryForEntity("ACCOUNT", account.id)!!
            assertEquals("FAILED", storedAccount.syncStatus)
            assertNull(storedAccount.serverSyncSeq)
            assertEquals(88_000L, storedAccount.openingBalancePaise)
            assertEquals("FAILED", queueEntry.status)
            assertNull(queueEntry.serverReceiptId)

            collector.cancel()
        }

    @Test
    fun `signOutCloudSync cancels in-flight sync, clears session, preserves linkedMerchantId and local records, and blocks sync`() =
        runTest(testDispatcher) {
            seedPersistedSessionAndLinkedMerchant()
            val uploadEntered = CompletableDeferred<Unit>()
            val neverEndingUpload = CompletableDeferred<Unit>()
            var uploadCancelled = false
            val rpcExecutor = FakePushRpcExecutor(
                clock = { nowEpochMs },
                onAccountPushEntered = {
                    uploadEntered.complete(Unit)
                    try {
                        neverEndingUpload.await()
                    } catch (ce: CancellationException) {
                        uploadCancelled = true
                        throw ce
                    }
                }
            )
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "SignOut Safe Kirana",
                phoneNumber = "9000055555",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 64_000L,
                villageOrNotes = ""
            ).getOrThrow()

            // Start sync and pause inside remote RPC.
            vm.triggerSyncNow()
            runCurrent()
            uploadEntered.await()

            // Sign out while sync is in-flight.
            vm.signOutCloudSync()
            advanceUntilIdle()

            assertTrue("In-flight push RPC must be cancelled on sign-out", uploadCancelled)
            assertTrue(vm.cloudOwnershipState.value is MerchantOwnershipState.Unauthenticated)
            assertEquals(CloudSessionReadResult.Empty, sessionStore.readSession())
            assertEquals("Signed Out of Cloud Sync", vm.uiState.value.assistantBanner?.title)

            // Verify linkedMerchantId and local financial records are completely preserved.
            assertEquals(merchantId, sqliteStore.getSyncMetadata()?.linkedMerchantId)
            val preservedAccount = sqliteStore.getAccountById(account.id)!!
            assertEquals("PENDING", preservedAccount.syncStatus)
            assertEquals(64_000L, preservedAccount.openingBalancePaise)

            // Subsequent manual sync performs zero additional RPCs.
            val callsBeforeRetry = rpcExecutor.totalCalls.get()
            vm.triggerSyncNow()
            advanceUntilIdle()
            assertEquals(callsBeforeRetry, rpcExecutor.totalCalls.get())
            assertEquals("Cloud Sign-In or Verification Required", vm.uiState.value.assistantBanner?.title)

            collector.cancel()
        }

    @Test
    fun `triggerSyncNow during slow signOutCloudSync waits for local wipe and executes zero push RPCs`() =
        runTest(testDispatcher) {
            seedPersistedSessionAndLinkedMerchant()
            val remoteSignOutEntered = CompletableDeferred<Unit>()
            val releaseRemoteSignOut = CompletableDeferred<Unit>()
            authProvider.onSignOutEntered = {
                remoteSignOutEntered.complete(Unit)
                releaseRemoteSignOut.await()
            }

            val rpcExecutor = FakePushRpcExecutor(clock = { nowEpochMs })
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "Race Guard Store",
                phoneNumber = "9000033333",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 22_000L,
                villageOrNotes = ""
            ).getOrThrow()

            // Start sign-out; local encrypted session is wiped immediately before remote revoke suspends.
            vm.signOutCloudSync()
            runCurrent()
            remoteSignOutEntered.await()
            assertEquals(CloudSessionReadResult.Empty, sessionStore.readSession())
            assertTrue(vm.cloudOwnershipState.value is MerchantOwnershipState.Unauthenticated)

            // Trigger manual sync while remote sign-out HTTP call is still suspended.
            vm.triggerSyncNow()
            runCurrent()
            assertEquals(0, rpcExecutor.totalCalls.get())

            releaseRemoteSignOut.complete(Unit)
            advanceUntilIdle()

            assertEquals("No RPCs may run after sign-out is initiated", 0, rpcExecutor.totalCalls.get())
            assertEquals("PENDING", sqliteStore.getAccountById(account.id)?.syncStatus)
            assertEquals("Cloud Sign-In or Verification Required", vm.uiState.value.assistantBanner?.title)

            collector.cancel()
        }

    @Test
    fun `merchant mismatch during triggerSyncNow preserves account mismatch banner with zero push RPCs and intact local records`() =
        runTest(testDispatcher) {
            val otherMerchantId = "22222222-2222-4222-8222-222222222222"
            // Local ledger is permanently linked to merchantId, while persisted session belongs to otherMerchantId.
            sessionStore.saveSession(
                CloudAuthSession(
                    accessToken = "other-merchant-token",
                    refreshToken = "other-merchant-refresh",
                    userId = otherMerchantId,
                    email = "other@kirana.in",
                    expiresAtEpochMs = nowEpochMs + 3_600_000L
                )
            )
            sqliteStore.insertSyncMetadataIfAbsent(
                SyncMetadataEntity(
                    id = 1,
                    linkedMerchantId = merchantId,
                    lastPullSyncSeq = 0L,
                    lastPushEpochMs = null,
                    lastPullEpochMs = null,
                    lastVerifiedEpochMs = nowEpochMs - 60_000L,
                    merchantAccountStatus = "ACTIVE",
                    syncBlockedReason = null
                )
            )
            bootstrapProvider = FakeMerchantBootstrapProvider(merchantId = otherMerchantId)

            val rpcExecutor = FakePushRpcExecutor(clock = { nowEpochMs })
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            val vm = createViewModel(repository, runtime)
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val account = repository.createAccount(
                name = "Protected Local Customer",
                phoneNumber = "9000044444",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 99_500L,
                villageOrNotes = ""
            ).getOrThrow()

            vm.triggerSyncNow()
            advanceUntilIdle()

            assertEquals("Zero push RPCs allowed on merchant mismatch", 0, rpcExecutor.totalCalls.get())
            assertTrue(vm.cloudOwnershipState.value is MerchantOwnershipState.MerchantMismatch)
            assertEquals(
                "Mismatch warning must never be downgraded to generic sign-in prompt",
                "Cloud Sync Blocked — Account Mismatch",
                vm.uiState.value.assistantBanner?.title
            )
            assertEquals("MERCHANT_MISMATCH", sqliteStore.getSyncMetadata()?.syncBlockedReason)
            assertEquals(merchantId, sqliteStore.getSyncMetadata()?.linkedMerchantId)
            assertEquals(99_500L, sqliteStore.getAccountById(account.id)?.openingBalancePaise)
            assertEquals("PENDING", sqliteStore.getAccountById(account.id)?.syncStatus)

            collector.cancel()
        }

    @Test
    fun `cold start triggerSyncNow passes persisted shopName and language to bootstrap RPC before UI collection`() =
        runTest(testDispatcher) {
            seedPersistedSessionAndLinkedMerchant()
            val customSecurity = FakeSecurityController(
                initialShopName = "Balaji Telugu Kirana",
                initialLanguage = AppLanguage.TELUGU
            )
            val rpcExecutor = FakePushRpcExecutor(clock = { nowEpochMs })
            val runtime = createConfiguredRuntime(rpcExecutor)
            val repository = CloudSyncFactory.createLedgerRepository(
                dao = sqliteStore,
                syncPersistenceDao = sqliteStore,
                cloudSyncRuntime = runtime,
                clock = { nowEpochMs }
            )
            // Intentionally do NOT attach a uiState collector first (simulates cold-start trigger).
            val vm = createViewModel(repository, runtime, securityManager = customSecurity)

            vm.triggerSyncNow()
            advanceUntilIdle()

            assertEquals(1, bootstrapProvider.callCount.get())
            assertEquals("Balaji Telugu Kirana", bootstrapProvider.lastShopName)
            assertEquals("TELUGU", bootstrapProvider.lastLanguage)
            assertTrue(vm.cloudOwnershipState.value is MerchantOwnershipState.VerifiedMatch)
        }

    private suspend fun seedPersistedSessionAndLinkedMerchant() {
        sessionStore.saveSession(
            CloudAuthSession(
                accessToken = "valid-access-token",
                refreshToken = "valid-refresh-token",
                userId = merchantId,
                email = "merchant@kirana.in",
                expiresAtEpochMs = nowEpochMs + 3_600_000L
            )
        )
        sqliteStore.insertSyncMetadataIfAbsent(
            SyncMetadataEntity(
                id = 1,
                linkedMerchantId = merchantId,
                lastPullSyncSeq = 0L,
                lastPushEpochMs = null,
                lastPullEpochMs = null,
                lastVerifiedEpochMs = nowEpochMs - 60_000L,
                merchantAccountStatus = "ACTIVE",
                syncBlockedReason = null
            )
        )
    }

    private fun createConfiguredRuntime(rpcExecutor: SupabasePushRpcExecutor): CloudSyncRuntime =
        CloudSyncFactory.createFromComponents(
            dao = sqliteStore,
            syncPersistenceDao = sqliteStore,
            isConfigured = true,
            sessionStore = sessionStore,
            authProvider = authProvider,
            bootstrapProvider = bootstrapProvider,
            pushRpcExecutor = rpcExecutor,
            connectivityChecker = { isOnline },
            clockEpochMs = { nowEpochMs }
        )

    private fun createViewModel(
        repository: LedgerRepositoryImpl,
        runtime: CloudSyncRuntime,
        securityManager: MerchantSecurityController = FakeSecurityController()
    ): SimpbookViewModel = SimpbookViewModel(
        repository = repository,
        voiceInterpreter = FakeVoiceInterpreter(),
        speechService = FakeSpeechController(),
        securityManager = securityManager,
        isDebugBuild = false,
        cloudAuthManager = runtime.cloudAuthManager,
        onCloseCloudRuntime = runtime::close
    )

    private fun createRoomV3Schema(conn: SQLiteConnection) {
        val dbImpl = SimpbookDatabase_Impl()
        val method = SimpbookDatabase_Impl::class.java.getDeclaredMethod("createOpenDelegate")
        method.isAccessible = true
        val delegate = method.invoke(dbImpl) as RoomOpenDelegate
        delegate.createAllTables(conn)
    }

    // --- Fakes & SQLite Room v3 Harness ---

    private class InMemorySessionStore : CloudSessionStore {
        private var stored: CloudAuthSession? = null
        override suspend fun readSession(): CloudSessionReadResult =
            stored?.let { CloudSessionReadResult.Present(it) } ?: CloudSessionReadResult.Empty

        override suspend fun saveSession(session: CloudAuthSession) {
            stored = session
        }

        override suspend fun clearSession() {
            stored = null
        }
    }

    private class FakeCloudAuthProvider(
        private val merchantId: String,
        private val clock: () -> Long
    ) : CloudAuthProvider {
        val refreshCalls = AtomicInteger(0)
        var refreshError: CloudAuthError? = null
        var onSignOutEntered: (suspend () -> Unit)? = null

        override suspend fun sendEmailOtp(email: String): Result<Unit> = Result.success(Unit)

        override suspend fun verifyEmailOtp(email: String, otpCode: String): Result<CloudAuthSession> =
            Result.success(
                CloudAuthSession(
                    accessToken = "fresh-access-token",
                    refreshToken = "fresh-refresh-token",
                    userId = merchantId,
                    email = email,
                    expiresAtEpochMs = clock() + 3_600_000L
                )
            )

        override suspend fun refreshSession(refreshToken: String): Result<CloudAuthSession> {
            refreshCalls.incrementAndGet()
            refreshError?.let { return Result.failure(CloudAuthException(it, "Refresh failed: $it")) }
            return Result.success(
                CloudAuthSession(
                    accessToken = "refreshed-access-token",
                    refreshToken = "refreshed-refresh-token",
                    userId = merchantId,
                    email = "merchant@kirana.in",
                    expiresAtEpochMs = clock() + 3_600_000L
                )
            )
        }

        override suspend fun signOut(accessToken: String): Result<Unit> {
            onSignOutEntered?.invoke()
            return Result.success(Unit)
        }
    }

    private class FakeMerchantBootstrapProvider(
        private val merchantId: String
    ) : MerchantBootstrapProvider {
        val callCount = AtomicInteger(0)
        var accountStatus = MerchantAccountStatus.ACTIVE
        var lastShopName: String? = null
        var lastLanguage: String? = null

        override suspend fun bootstrapMerchant(
            accessToken: String,
            shopName: String,
            preferredLanguage: String
        ): Result<VerifiedMerchantProfile> {
            callCount.incrementAndGet()
            lastShopName = shopName
            lastLanguage = preferredLanguage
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

    private class FakePushRpcExecutor(
        private val clock: () -> Long,
        var forcedHttpError: SupabaseClassifiedError? = null,
        private val malformedAccountReceipt: Boolean = false,
        private val onAccountPushEntered: (suspend () -> Unit)? = null
    ) : SupabasePushRpcExecutor {
        val totalCalls = AtomicInteger(0)
        val accountCalls = AtomicInteger(0)
        private var seqCounter = 0L

        override suspend fun pushAccount(
            accessToken: String,
            payload: AccountOutboxPayloadV2
        ): SupabasePushRpcOutcome {
            totalCalls.incrementAndGet()
            accountCalls.incrementAndGet()
            onAccountPushEntered?.invoke()
            forcedHttpError?.let { return SupabasePushRpcOutcome.HttpError(it) }
            if (malformedAccountReceipt) {
                return SupabasePushRpcOutcome.Acknowledged(
                    RemoteSyncAckResult.Acknowledged(
                        entityId = "wrong-entity-id",
                        idempotencyKey = payload.idempotencyKey,
                        serverReceiptId = "not-a-valid-uuid",
                        serverTimestampEpochMs = clock(),
                        wasDuplicate = false,
                        serverSyncSeq = 0L,
                        resolvedPageNumber = payload.pageNumber
                    )
                )
            }
            seqCounter += 10L
            return SupabasePushRpcOutcome.Acknowledged(
                RemoteSyncAckResult.Acknowledged(
                    entityId = payload.id,
                    idempotencyKey = payload.idempotencyKey,
                    serverReceiptId = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1",
                    serverTimestampEpochMs = clock(),
                    wasDuplicate = false,
                    serverSyncSeq = seqCounter,
                    resolvedPageNumber = payload.pageNumber
                )
            )
        }

        override suspend fun pushTransaction(
            accessToken: String,
            payload: TransactionOutboxPayloadV2
        ): SupabasePushRpcOutcome {
            totalCalls.incrementAndGet()
            forcedHttpError?.let { return SupabasePushRpcOutcome.HttpError(it) }
            seqCounter += 10L
            return SupabasePushRpcOutcome.Acknowledged(
                RemoteSyncAckResult.Acknowledged(
                    entityId = payload.id,
                    idempotencyKey = payload.idempotencyKey,
                    serverReceiptId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2",
                    serverTimestampEpochMs = clock(),
                    wasDuplicate = false,
                    serverSyncSeq = seqCounter
                )
            )
        }

        override suspend fun pushCorrection(
            accessToken: String,
            payload: CorrectionOutboxPayloadV2
        ): SupabasePushRpcOutcome {
            totalCalls.incrementAndGet()
            forcedHttpError?.let { return SupabasePushRpcOutcome.HttpError(it) }
            seqCounter += 10L
            return SupabasePushRpcOutcome.Acknowledged(
                RemoteSyncAckResult.Acknowledged(
                    entityId = payload.correctionId,
                    idempotencyKey = payload.idempotencyKey,
                    serverReceiptId = "cccccccc-cccc-4ccc-8ccc-ccccccccccc3",
                    serverTimestampEpochMs = clock(),
                    wasDuplicate = false,
                    serverSyncSeq = seqCounter
                )
            )
        }
    }

    private class FakeSpeechController : SpeechController {
        private val _listenState = MutableStateFlow<SpeechListenState>(SpeechListenState.Idle)
        override val listenState: StateFlow<SpeechListenState> = _listenState.asStateFlow()
        val shutdownCount = AtomicInteger(0)

        override fun setTtsLanguage(language: AppLanguage) {}
        override fun speakConfirmation(message: String, language: AppLanguage, enabled: Boolean) {}
        override fun startListening(language: AppLanguage) {}
        override fun stopListening() {}
        override fun resetState() {
            _listenState.value = SpeechListenState.Idle
        }

        override fun shutdown() {
            shutdownCount.incrementAndGet()
        }
    }

    private class FakeSecurityController(
        initialShopName: String = "Test Kirana Store",
        initialLanguage: AppLanguage = AppLanguage.ENGLISH
    ) : MerchantSecurityController {
        override val selectedLanguageFlow: Flow<AppLanguage> = MutableStateFlow(initialLanguage)
        override val shopNameFlow: Flow<String> = MutableStateFlow(initialShopName)
        override val isPinEnabledFlow: Flow<Boolean> = MutableStateFlow(false)
        override val isVoiceResponseEnabledFlow: Flow<Boolean> = MutableStateFlow(true)
        override suspend fun setLanguage(language: AppLanguage) {}
        override suspend fun setShopName(shopName: String) {}
        override suspend fun setVoiceResponseEnabled(enabled: Boolean) {}
        override suspend fun configurePin(pin: String): Result<Unit> = Result.success(Unit)
        override suspend fun disablePin() {}
        override suspend fun verifyPinDetailed(enteredPin: String): PinVerificationResult =
            PinVerificationResult.CredentialUnavailable

        override suspend fun verifyPin(enteredPin: String): Boolean = false
    }

    private class FakeVoiceInterpreter : VoiceIntentInterpreter {
        override suspend fun interpretVoiceCommand(
            transcript: String,
            existingAccounts: List<LedgerAccount>,
            currentAccount: LedgerAccount?,
            language: AppLanguage,
            nowEpochMs: Long
        ): VoiceInterpretationResult = VoiceInterpretationResult.ClarificationNeeded(
            rawTranscript = transcript,
            questionToAskUser = "Clarify"
        )
    }

    /**
     * Real SQLite 3.x Room v3 store implementing [SimpbookDao] and [SimpbookSyncPersistenceDao]
     * directly against the generated `SimpbookDatabase_Impl` schema.
     */
    private class AppSyncSqliteV3Store(
        private val conn: SQLiteConnection
    ) : SimpbookDao, SimpbookSyncPersistenceDao {

        private val changeTick = MutableStateFlow(0L)
        private fun bump() {
            changeTick.value = changeTick.value + 1L
        }

        private inline fun <T> inTransaction(block: () -> T): T {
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

        override fun observeAllAccounts(): Flow<List<AccountEntity>> = changeTick.map { readAllAccounts() }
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
            changeTick.map { readTransactionsForAccount(accountId) }

        override fun observeAllTransactions(): Flow<List<TransactionEntity>> =
            changeTick.map { readAllTransactions() }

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
            changeTick.map { readAuditLogsForAccount(accountId) }

        override suspend fun getAuditLogForTransaction(transactionId: String): AuditLogEntity? =
            conn.prepare("SELECT * FROM audit_logs WHERE transactionId = ? ORDER BY timestampEpochMs ASC LIMIT 1").use { s ->
                s.bindText(1, transactionId)
                if (s.step()) readAudit(s) else null
            }

        override suspend fun insertAuditLog(auditLog: AuditLogEntity) {
            insertAuditLogRaw(auditLog)
            bump()
        }

        override fun observeSyncQueue(): Flow<List<SyncQueueEntity>> = changeTick.map { readAllSyncQueue() }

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
                "UPDATE sync_metadata SET linkedMerchantId = ?, merchantAccountStatus = ?, lastVerifiedEpochMs = ?, syncBlockedReason = NULL WHERE id = 1 AND linkedMerchantId IS NULL"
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
            inTransaction {
                updateSyncQueueOutcomeRaw(queueEntryId, newStatus, retryCount, lastAttemptEpochMs, lastError, serverReceiptId)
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
            inTransaction {
                insertAccountRaw(account)
                insertSyncQueueEntryRaw(syncEntry)
            }
        }

        override suspend fun insertConfirmedTransactionTransactional(
            transaction: TransactionEntity,
            auditLog: AuditLogEntity,
            syncEntry: SyncQueueEntity
        ) {
            inTransaction {
                val exists = conn.prepare("SELECT 1 FROM ledger_transactions WHERE idempotencyKey = ? LIMIT 1").use { s ->
                    s.bindText(1, transaction.idempotencyKey)
                    s.step()
                }
                if (exists) return@inTransaction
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
            inTransaction {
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

        private fun insertTransactionRaw(t: TransactionEntity) {
            conn.prepare(
                """
                INSERT INTO ledger_transactions
                (id, idempotencyKey, accountId, type, amountPaise, itemDescription, transactionDateEpochMs, createdAtEpochMs, isBackdated, correctsTransactionId, correctionReason, isReversedByCorrection, voiceTranscript, syncStatus, serverSyncSeq)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { s ->
                s.bindText(1, t.id)
                s.bindText(2, t.idempotencyKey)
                s.bindText(3, t.accountId)
                s.bindText(4, t.type)
                s.bindLong(5, t.amountPaise)
                s.bindText(6, t.itemDescription)
                s.bindLong(7, t.transactionDateEpochMs)
                s.bindLong(8, t.createdAtEpochMs)
                s.bindLong(9, if (t.isBackdated) 1L else 0L)
                if (t.correctsTransactionId == null) s.bindNull(10) else s.bindText(10, t.correctsTransactionId)
                if (t.correctionReason == null) s.bindNull(11) else s.bindText(11, t.correctionReason)
                s.bindLong(12, if (t.isReversedByCorrection) 1L else 0L)
                if (t.voiceTranscript == null) s.bindNull(13) else s.bindText(13, t.voiceTranscript)
                s.bindText(14, t.syncStatus)
                if (t.serverSyncSeq == null) s.bindNull(15) else s.bindLong(15, t.serverSyncSeq)
                s.step()
            }
        }

        private fun insertAuditLogRaw(l: AuditLogEntity) {
            conn.prepare(
                """
                INSERT INTO audit_logs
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

        private fun insertSyncQueueEntryRaw(q: SyncQueueEntity) {
            conn.prepare(
                """
                INSERT OR REPLACE INTO sync_queue
                (id, entityType, entityId, idempotencyKey, payloadJson, status, retryCount, lastAttemptEpochMs, createdAtEpochMs, lastError, serverReceiptId)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { s ->
                s.bindText(1, q.id)
                s.bindText(2, q.entityType)
                s.bindText(3, q.entityId)
                s.bindText(4, q.idempotencyKey)
                s.bindText(5, q.payloadJson)
                s.bindText(6, q.status)
                s.bindLong(7, q.retryCount.toLong())
                if (q.lastAttemptEpochMs == null) s.bindNull(8) else s.bindLong(8, q.lastAttemptEpochMs)
                s.bindLong(9, q.createdAtEpochMs)
                if (q.lastError == null) s.bindNull(10) else s.bindText(10, q.lastError)
                if (q.serverReceiptId == null) s.bindNull(11) else s.bindText(11, q.serverReceiptId)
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
            conn.prepare("UPDATE ledger_accounts SET syncStatus = ?, serverSyncSeq = COALESCE(?, serverSyncSeq) WHERE id = ?").use { s ->
                s.bindText(1, syncStatus)
                if (serverSyncSeq == null) s.bindNull(2) else s.bindLong(2, serverSyncSeq)
                s.bindText(3, entityId)
                s.step()
            }
        }

        private fun updateTransactionSyncOutcomeRaw(entityId: String, syncStatus: String, serverSyncSeq: Long?) {
            conn.prepare("UPDATE ledger_transactions SET syncStatus = ?, serverSyncSeq = COALESCE(?, serverSyncSeq) WHERE id = ?").use { s ->
                s.bindText(1, syncStatus)
                if (serverSyncSeq == null) s.bindNull(2) else s.bindLong(2, serverSyncSeq)
                s.bindText(3, entityId)
                s.step()
            }
        }

        private fun restoreOriginalTransactionSyncedIfPendingRaw(transactionId: String) {
            conn.prepare(
                """
                UPDATE ledger_transactions SET syncStatus = 'SYNCED'
                WHERE id = ? AND syncStatus = 'PENDING'
                  AND NOT EXISTS (
                      SELECT 1 FROM sync_queue
                      WHERE entityType = 'TRANSACTION' AND entityId = ? AND status IN ('PENDING', 'FAILED', 'CONFLICT')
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
            conn.prepare("SELECT * FROM ledger_transactions WHERE accountId = ? ORDER BY transactionDateEpochMs ASC, createdAtEpochMs ASC").use { s ->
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

        private fun readAccount(s: SQLiteStatement): AccountEntity = AccountEntity(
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

        private fun readTransaction(s: SQLiteStatement): TransactionEntity = TransactionEntity(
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

        private fun readAudit(s: SQLiteStatement): AuditLogEntity = AuditLogEntity(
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

        private fun readQueue(s: SQLiteStatement): SyncQueueEntity = SyncQueueEntity(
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
