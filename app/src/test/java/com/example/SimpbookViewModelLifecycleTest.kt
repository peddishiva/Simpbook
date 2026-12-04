package com.example

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.example.core.data.security.MerchantSecurityController
import com.example.core.platform.speech.SpeechController
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.viewmodel.NotebookOverlay
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import com.shivapeddi.simpbook.core.domain.repository.LedgerRepository
import com.shivapeddi.simpbook.core.domain.security.PinVerificationResult
import com.shivapeddi.simpbook.core.domain.sync.SyncBatchSummary
import com.shivapeddi.simpbook.core.domain.voice.VoiceIntentInterpreter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Focused Step 6 coroutine lifecycle, collector leak, and ViewModel cleanup tests.
 *
 * Verifies:
 * 1. Opening, switching, and closing AuditHistorySheet never creates duplicate Room collectors,
 *    immediately cancels previous account collectors, and prevents cross-account data leaks.
 * 2. Pausing UI collection (simulating `collectAsStateWithLifecycle` in background) cancels all
 *    upstream repository collectors cleanly after the `WhileSubscribed(5000)` grace window, and
 *    resuming re-attaches without duplicates.
 * 3. Overlapping voice interpretation requests cancel stale in-flight jobs cleanly without
 *    clobbering the active loading state or overwriting newer results.
 * 4. Clearing the ViewModel via [ViewModelStore.clear] cancels `viewModelScope`, cancels all active
 *    collectors and in-flight jobs, and invokes `speechController.shutdown()`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SimpbookViewModelLifecycleTest {

    private val testDispatcher = StandardTestDispatcher()

    private val accountA = LedgerAccount(
        id = "acc_a",
        pageNumber = 1,
        name = "Asha Kirana",
        phoneNumber = "9000011111",
        accountType = AccountType.CUSTOMER,
        openingBalancePaise = 0L,
        villageOrNotes = "",
        createdAtEpochMs = 1_765_000_000_000L,
        updatedAtEpochMs = 1_765_000_000_000L
    )

    private val accountB = LedgerAccount(
        id = "acc_b",
        pageNumber = 2,
        name = "Balaji Traders",
        phoneNumber = "9000022222",
        accountType = AccountType.SUPPLIER,
        openingBalancePaise = 0L,
        villageOrNotes = "",
        createdAtEpochMs = 1_765_000_001_000L,
        updatedAtEpochMs = 1_765_000_001_000L
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `audit history overlay prevents duplicate collectors, cancels on switch or close, and prevents cross-account contamination`() =
        runTest(testDispatcher) {
            val repo = InstrumentedFakeLedgerRepository(listOf(accountA, accountB))
            val logA1 = auditLog("log_a_1", accountA.id, "Created A1")
            val logA2 = auditLog("log_a_2", accountA.id, "Created A2 while viewing B")
            val logB1 = auditLog("log_b_1", accountB.id, "Created B1")
            repo.setAuditLogs(accountA.id, listOf(logA1))
            repo.setAuditLogs(accountB.id, listOf(logB1))

            val speech = InstrumentedFakeSpeechController()
            val security = FakeSecurityController()
            val vm = SimpbookViewModel(
                repository = repo,
                voiceInterpreter = FakeVoiceInterpreter(),
                speechService = speech,
                securityManager = security,
                isDebugBuild = false
            )

            val uiCollector = launch { vm.uiState.collect {} }
            runCurrent()

            // Initially no audit sheet is open -> 0 audit collectors
            assertEquals(0, repo.activeAuditCollectorsTotal.get())
            assertTrue(vm.uiState.value.activeAccountAuditLogs.isEmpty())

            // Open Audit History for Account A -> exactly 1 collector on Account A
            vm.openOverlay(NotebookOverlay.AuditHistorySheet(accountA))
            runCurrent()
            assertEquals(1, repo.activeAuditCollectorsTotal.get())
            assertEquals(1, repo.activeAuditCollectorsFor(accountA.id))
            assertEquals(listOf(logA1), vm.uiState.value.activeAccountAuditLogs)

            // Switch to Account B -> Account A collector MUST be cancelled, only Account B active
            vm.openOverlay(NotebookOverlay.AuditHistorySheet(accountB))
            runCurrent()
            assertEquals(1, repo.activeAuditCollectorsTotal.get())
            assertEquals(0, repo.activeAuditCollectorsFor(accountA.id))
            assertEquals(1, repo.activeAuditCollectorsFor(accountB.id))
            assertEquals(listOf(logB1), vm.uiState.value.activeAccountAuditLogs)

            // Emit a new audit log on Account A while Account B is open -> must NOT contaminate B's UI
            repo.setAuditLogs(accountA.id, listOf(logA2, logA1))
            runCurrent()
            assertEquals(listOf(logB1), vm.uiState.value.activeAccountAuditLogs)

            // Repeatedly reopen/switch/close 10 times -> concurrent collector count must NEVER exceed 1
            repeat(5) {
                vm.openOverlay(NotebookOverlay.AuditHistorySheet(accountA))
                runCurrent()
                vm.openOverlay(NotebookOverlay.AuditHistorySheet(accountB))
                runCurrent()
                vm.closeOverlay()
                runCurrent()
            }
            assertEquals(1, repo.maxConcurrentAuditCollectors.get())
            assertEquals(0, repo.activeAuditCollectorsTotal.get())
            assertTrue(vm.uiState.value.activeAccountAuditLogs.isEmpty())

            uiCollector.cancel()
            advanceTimeBy(6_000L)
            runCurrent()
        }

    @Test
    fun `stopping UI collection pauses upstream repository collectors and resuming re-attaches without duplicates`() =
        runTest(testDispatcher) {
            val repo = InstrumentedFakeLedgerRepository(listOf(accountA))
            repo.setAuditLogs(accountA.id, listOf(auditLog("log_1", accountA.id, "Entry 1")))
            val vm = SimpbookViewModel(
                repository = repo,
                voiceInterpreter = FakeVoiceInterpreter(),
                speechService = InstrumentedFakeSpeechController(),
                securityManager = FakeSecurityController(),
                isDebugBuild = false
            )

            val firstUiCollector = launch { vm.uiState.collect {} }
            vm.openOverlay(NotebookOverlay.AuditHistorySheet(accountA))
            runCurrent()

            assertEquals(1, repo.activeAccountsCollectors.get())
            assertEquals(1, repo.activeTransactionsCollectors.get())
            assertEquals(1, repo.activeSyncQueueCollectors.get())
            assertEquals(1, repo.activeAuditCollectorsTotal.get())

            // Simulate Activity stopping (collectAsStateWithLifecycle unsubscribes)
            firstUiCollector.cancel()
            advanceTimeBy(5_001L)
            runCurrent()

            // Every upstream collector must be cleanly cancelled (0 active)
            assertEquals(0, repo.activeAccountsCollectors.get())
            assertEquals(0, repo.activeTransactionsCollectors.get())
            assertEquals(0, repo.activeSyncQueueCollectors.get())
            assertEquals(0, repo.activeAuditCollectorsTotal.get())

            // Simulate Activity returning to foreground -> re-attaches cleanly with 1 collector each
            val secondUiCollector = launch { vm.uiState.collect {} }
            runCurrent()
            assertEquals(1, repo.activeAccountsCollectors.get())
            assertEquals(1, repo.activeTransactionsCollectors.get())
            assertEquals(1, repo.activeSyncQueueCollectors.get())
            assertEquals(1, repo.activeAuditCollectorsTotal.get())

            secondUiCollector.cancel()
            advanceTimeBy(5_001L)
            runCurrent()
        }

    @Test
    fun `overlapping voice interpretation cancels prior in-flight job without clobbering newer request`() =
        runTest(testDispatcher) {
            val repo = InstrumentedFakeLedgerRepository(listOf(accountA))
            val firstGate = CompletableDeferred<VoiceInterpretationResult>()
            val secondGate = CompletableDeferred<VoiceInterpretationResult>()
            var firstCancelled = false

            val interpreter = object : VoiceIntentInterpreter {
                override suspend fun interpretVoiceCommand(
                    transcript: String,
                    existingAccounts: List<LedgerAccount>,
                    currentAccount: LedgerAccount?,
                    language: AppLanguage,
                    nowEpochMs: Long
                ): VoiceInterpretationResult {
                    return if (transcript == "first slow query") {
                        try {
                            firstGate.await()
                        } catch (ce: CancellationException) {
                            firstCancelled = true
                            throw ce
                        }
                    } else {
                        secondGate.await()
                    }
                }
            }

            val vm = SimpbookViewModel(
                repository = repo,
                voiceInterpreter = interpreter,
                speechService = InstrumentedFakeSpeechController(),
                securityManager = FakeSecurityController(),
                isDebugBuild = false
            )
            val uiCollector = launch { vm.uiState.collect {} }
            runCurrent()

            // Start slow voice command #1
            vm.interpretSpokenOrTypedCommand("first slow query")
            runCurrent()
            assertTrue(vm.uiState.value.isInterpretingVoice)
            assertFalse(firstCancelled)

            // Start newer voice command #2 before #1 finishes
            vm.interpretSpokenOrTypedCommand("second newer query")
            runCurrent()
            assertTrue("Prior voice job must be cancelled", firstCancelled)
            assertTrue("Loading indicator must remain true for active second request", vm.uiState.value.isInterpretingVoice)

            // Complete second voice command
            secondGate.complete(
                VoiceInterpretationResult.ClarificationNeeded(
                    rawTranscript = "second newer query",
                    questionToAskUser = "Please clarify amount for second query"
                )
            )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.isInterpretingVoice)
            assertEquals(
                "Please clarify amount for second query",
                vm.uiState.value.assistantBanner?.body
            )

            uiCollector.cancel()
            advanceTimeBy(6_000L)
            runCurrent()
        }

    @Test
    fun `clearing ViewModel cancels viewModelScope collectors, cancels in-flight voice job, and shuts down speech controller`() =
        runTest(testDispatcher) {
            val repo = InstrumentedFakeLedgerRepository(listOf(accountA))
            val speech = InstrumentedFakeSpeechController()
            val security = FakeSecurityController()
            val voiceGate = CompletableDeferred<VoiceInterpretationResult>()
            var voiceJobCancelledOnClear = false

            val interpreter = object : VoiceIntentInterpreter {
                override suspend fun interpretVoiceCommand(
                    transcript: String,
                    existingAccounts: List<LedgerAccount>,
                    currentAccount: LedgerAccount?,
                    language: AppLanguage,
                    nowEpochMs: Long
                ): VoiceInterpretationResult {
                    try {
                        return voiceGate.await()
                    } catch (ce: CancellationException) {
                        voiceJobCancelledOnClear = true
                        throw ce
                    }
                }
            }

            val store = ViewModelStore()
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return SimpbookViewModel(
                        repository = repo,
                        voiceInterpreter = interpreter,
                        speechService = speech,
                        securityManager = security,
                        isDebugBuild = false
                    ) as T
                }
            }
            val vm = ViewModelProvider(store, factory)[SimpbookViewModel::class.java]

            val uiCollector = launch { vm.uiState.collect {} }
            vm.openOverlay(NotebookOverlay.AuditHistorySheet(accountA))
            vm.interpretSpokenOrTypedCommand("pending voice command")
            runCurrent()

            assertEquals(1, repo.activeAccountsCollectors.get())
            assertEquals(1, repo.activeAuditCollectorsTotal.get())
            assertEquals(0, speech.shutdownCount.get())

            // Clear the ViewModelStore (triggers real ViewModel.onCleared() + viewModelScope cancellation)
            store.clear()
            runCurrent()

            assertEquals("SpeechController must be shut down once onCleared", 1, speech.shutdownCount.get())
            assertTrue("In-flight voice job must be cancelled when ViewModel clears", voiceJobCancelledOnClear)
            assertEquals(0, repo.activeAccountsCollectors.get())
            assertEquals(0, repo.activeTransactionsCollectors.get())
            assertEquals(0, repo.activeSyncQueueCollectors.get())
            assertEquals(0, repo.activeAuditCollectorsTotal.get())

            uiCollector.cancel()
        }

    private fun auditLog(id: String, accountId: String, summary: String) = AuditLogEntry(
        id = id,
        accountId = accountId,
        transactionId = "tx_$id",
        actionType = "CREATED",
        summary = summary,
        previousAmountPaise = null,
        newAmountPaise = 10_000L,
        timestampEpochMs = 1_765_000_000_000L
    )

    private class InstrumentedFakeLedgerRepository(
        initialAccounts: List<LedgerAccount>
    ) : LedgerRepository {
        private val accountsFlow = MutableStateFlow(initialAccounts)
        private val transactionsFlow = MutableStateFlow<List<LedgerTransaction>>(emptyList())
        private val syncQueueFlow = MutableStateFlow<List<SyncQueueEntry>>(emptyList())
        private val auditLogsByAccount = mutableMapOf<String, MutableStateFlow<List<AuditLogEntry>>>()

        val activeAccountsCollectors = AtomicInteger(0)
        val activeTransactionsCollectors = AtomicInteger(0)
        val activeSyncQueueCollectors = AtomicInteger(0)
        val activeAuditCollectorsTotal = AtomicInteger(0)
        val maxConcurrentAuditCollectors = AtomicInteger(0)
        private val activeAuditCollectorsByAccount = mutableMapOf<String, AtomicInteger>()

        fun setAuditLogs(accountId: String, logs: List<AuditLogEntry>) {
            auditLogsByAccount.getOrPut(accountId) { MutableStateFlow(emptyList()) }.value = logs
        }

        fun activeAuditCollectorsFor(accountId: String): Int =
            activeAuditCollectorsByAccount[accountId]?.get() ?: 0

        override fun observeAllAccounts(): Flow<List<LedgerAccount>> = accountsFlow
            .onStart { activeAccountsCollectors.incrementAndGet() }
            .onCompletion { activeAccountsCollectors.decrementAndGet() }

        override fun observeTransactionsForAccount(accountId: String): Flow<List<LedgerTransaction>> =
            transactionsFlow

        override fun observeAllTransactions(): Flow<List<LedgerTransaction>> = transactionsFlow
            .onStart { activeTransactionsCollectors.incrementAndGet() }
            .onCompletion { activeTransactionsCollectors.decrementAndGet() }

        override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntry>> {
            val stream = auditLogsByAccount.getOrPut(accountId) { MutableStateFlow(emptyList()) }
            val perAccount = activeAuditCollectorsByAccount.getOrPut(accountId) { AtomicInteger(0) }
            return stream
                .onStart {
                    perAccount.incrementAndGet()
                    val nowTotal = activeAuditCollectorsTotal.incrementAndGet()
                    maxConcurrentAuditCollectors.accumulateAndGet(nowTotal) { prev, next ->
                        if (next > prev) next else prev
                    }
                }
                .onCompletion {
                    perAccount.decrementAndGet()
                    activeAuditCollectorsTotal.decrementAndGet()
                }
        }

        override fun observeSyncQueue(): Flow<List<SyncQueueEntry>> = syncQueueFlow
            .onStart { activeSyncQueueCollectors.incrementAndGet() }
            .onCompletion { activeSyncQueueCollectors.decrementAndGet() }

        override suspend fun getAccountById(accountId: String): LedgerAccount? =
            accountsFlow.value.firstOrNull { it.id == accountId }

        override suspend fun findAccountByNameFuzzy(query: String): LedgerAccount? = null

        override suspend fun createAccount(
            name: String,
            phoneNumber: String,
            accountType: AccountType,
            openingBalancePaise: Long,
            villageOrNotes: String
        ): Result<LedgerAccount> = Result.failure(UnsupportedOperationException())

        override suspend fun recordConfirmedTransaction(
            accountId: String,
            idempotencyKey: String,
            type: TransactionType,
            amountPaise: Long,
            itemDescription: String,
            transactionDateEpochMs: Long,
            isBackdated: Boolean,
            voiceTranscript: String?
        ): Result<LedgerTransaction> = Result.failure(UnsupportedOperationException())

        override suspend fun recordTransactionCorrection(
            originalTransactionId: String,
            newType: TransactionType,
            newAmountPaise: Long,
            newItemDescription: String,
            correctionReason: String
        ): Result<LedgerTransaction> = Result.failure(UnsupportedOperationException())

        override suspend fun syncPendingQueue(): Result<SyncBatchSummary> =
            Result.success(
                SyncBatchSummary(
                    backendConfigured = false,
                    isOffline = false,
                    attemptedCount = 0,
                    acknowledgedCount = 0,
                    duplicateAcknowledgedCount = 0,
                    failedRetryableCount = 0,
                    remainingPendingCount = 0,
                    message = "Not configured"
                )
            )

        override suspend fun processPendingSyncQueue(): Result<Int> = Result.success(0)

        override suspend fun seedDevelopmentDemoData(isDebugBuild: Boolean): Result<Int> =
            Result.failure(IllegalStateException("Disabled"))
    }

    private class InstrumentedFakeSpeechController : SpeechController {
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
            _listenState.value = SpeechListenState.Idle
        }
    }

    private class FakeSecurityController : MerchantSecurityController {
        override val selectedLanguageFlow: Flow<AppLanguage> = MutableStateFlow(AppLanguage.ENGLISH)
        override val shopNameFlow: Flow<String> = MutableStateFlow("Test Kirana Store")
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
}
