package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.core.data.security.MerchantSecurityController
import com.example.core.data.sync.CloudAuthManager
import com.example.core.platform.speech.SpeechController
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.adapter.SimpbookUiStateMapper
import com.example.ui.viewmodel.NotebookOverlay
import com.example.ui.viewmodel.SimpbookUiState
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCallbacks
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCloudSyncState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerOverlayUi
import com.shivapeddi.simpbook.composeapp.screen.SimpbookLedgerRoot
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import com.shivapeddi.simpbook.core.domain.repository.LedgerRepository
import com.shivapeddi.simpbook.core.domain.security.PinVerificationResult
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionReadResult
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionStore
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.SyncBatchSummary
import com.shivapeddi.simpbook.core.domain.sync.SyncConflictDetailCodec
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadata
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadataStore
import com.shivapeddi.simpbook.core.domain.sync.SyncPullSummary
import com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode
import com.shivapeddi.simpbook.core.domain.sync.VerifiedMerchantProfile
import com.shivapeddi.simpbook.core.domain.voice.VoiceIntentInterpreter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-port")
class SimpbookUiSyncStateTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val account = LedgerAccount(
        id = "acc_ui_1",
        pageNumber = 1,
        name = "Mohan",
        phoneNumber = "90000",
        accountType = AccountType.CUSTOMER,
        openingBalancePaise = 0L,
        villageOrNotes = "",
        createdAtEpochMs = 1_000L,
        updatedAtEpochMs = 1_000L,
        syncStatus = SyncStatus.SYNCED
    )

    @Test
    fun mapperSurfacesAllSixTruthfulSyncStatesAndNeverShowsSyncedWithoutVerifiedEvidence() {
        val unverifiedState = SimpbookUiState(
            isLoading = false,
            accounts = listOf(account),
            isCloudSyncConfigured = false,
            hasVerifiedCloudSyncEvidence = false
        )
        assertEquals(LedgerCloudSyncState.PENDING, SimpbookUiStateMapper.mapToSharedUiState(unverifiedState).cloudSyncState)

        // Even when configured and empty queue, missing verified cloud evidence keeps state PENDING!
        val configuredNoEvidence = unverifiedState.copy(isCloudSyncConfigured = true, hasVerifiedCloudSyncEvidence = false)
        assertEquals(LedgerCloudSyncState.PENDING, SimpbookUiStateMapper.mapToSharedUiState(configuredNoEvidence).cloudSyncState)

        val syncing = configuredNoEvidence.copy(isSyncing = true)
        assertEquals(LedgerCloudSyncState.SYNCING, SimpbookUiStateMapper.mapToSharedUiState(syncing).cloudSyncState)

        val offline = configuredNoEvidence.copy(isCloudOffline = true)
        assertEquals(LedgerCloudSyncState.OFFLINE, SimpbookUiStateMapper.mapToSharedUiState(offline).cloudSyncState)

        val failed = configuredNoEvidence.copy(
            syncQueue = listOf(queueItem(SyncStatus.FAILED, lastError = "Network timeout"))
        )
        assertEquals(LedgerCloudSyncState.FAILED, SimpbookUiStateMapper.mapToSharedUiState(failed).cloudSyncState)

        val conflict = configuredNoEvidence.copy(
            syncQueue = listOf(
                queueItem(
                    SyncStatus.CONFLICT,
                    lastError = SyncConflictDetailCodec.encode("40901", "CONFLICT_ALREADY_CORRECTED", "tx_corr_win")
                )
            )
        )
        val mappedConflict = SimpbookUiStateMapper.mapToSharedUiState(conflict)
        assertEquals(LedgerCloudSyncState.CONFLICT, mappedConflict.cloudSyncState)
        assertEquals("Sync Conflict", mappedConflict.syncQueue.single().statusLabel)

        val synced = configuredNoEvidence.copy(
            hasVerifiedCloudSyncEvidence = true,
            syncQueue = listOf(queueItem(SyncStatus.SYNCED, receiptId = "11111111-1111-4111-8111-111111111111"))
        )
        assertEquals(LedgerCloudSyncState.SYNCED, SimpbookUiStateMapper.mapToSharedUiState(synced).cloudSyncState)
    }

    @Test
    fun syncQueueOverlayRendersConflictSyncingAndOfflineStatesTruthfully() {
        val state = androidx.compose.runtime.mutableStateOf(
            SimpbookUiStateMapper.mapToSharedUiState(
                SimpbookUiState(
                    isLoading = false,
                    accounts = listOf(account),
                    activeOverlay = NotebookOverlay.SyncAndBackupSheet,
                    isCloudSyncConfigured = true,
                    syncQueue = listOf(
                        queueItem(
                            SyncStatus.CONFLICT,
                            lastError = SyncConflictDetailCodec.encode("40901", "CONFLICT_ALREADY_CORRECTED", "tx_win_9")
                        )
                    )
                )
            )
        )

        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(uiState = state.value, callbacks = LedgerCallbacks())
            }
        }

        composeRule.onNodeWithTag("sync_overall_status_chip").assertIsDisplayed()
        composeRule.onNodeWithText("Conflict").assertIsDisplayed()
        composeRule.onNodeWithText("Sync Conflict").assertIsDisplayed()

        state.value = state.value.copy(
            cloudSyncState = LedgerCloudSyncState.SYNCING,
            isSyncing = true
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Syncing").assertIsDisplayed()
        composeRule.onNodeWithTag("process_sync_queue_button").assertIsNotEnabled()

        state.value = state.value.copy(
            cloudSyncState = LedgerCloudSyncState.OFFLINE,
            isSyncing = false
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Offline").assertIsDisplayed()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelTriggerSyncNowRunsPushThenPullReconciliationAndShowsReconciledBanner() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val repo = FakeSyncRepo(account)
            val gate = CompletableDeferred<Unit>()
            repo.pullGate = gate
            val vm = SimpbookViewModel(
                repository = repo,
                voiceInterpreter = FakeVoice(),
                speechService = FakeSpeech(),
                securityManager = FakeSecurity(),
                isDebugBuild = true
            )
            val collector = launch { vm.uiState.collect {} }
            runCurrent()

            vm.triggerSyncNow()
            runCurrent()
            // While suspended inside pull -> isSyncing == true!
            assertEquals(true, vm.uiState.value.isSyncing)

            gate.complete(Unit)
            advanceUntilIdle()

            assertEquals(false, vm.uiState.value.isSyncing)
            assertEquals("Conflicts Reconciled ✓", vm.uiState.value.assistantBanner?.title)

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun blockedSyncMetadataNeverReportsSyncedEvenWhenAllQueueItemsHaveReceipts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val repo = FakeSyncRepo(account).apply {
                syncQueueFlow.value = listOf(
                    queueItem(
                        status = SyncStatus.SYNCED,
                        receiptId = "11111111-1111-4111-8111-111111111111"
                    )
                )
                syncMetaFlow.value = SyncMetadata(
                    linkedMerchantId = "m_1",
                    lastPullSyncSeq = 5L,
                    lastPullEpochMs = 2_000L,
                    syncBlockedReason = null
                )
            }
            val authManager = CloudAuthManager(
                sessionStore = EmptySessionStore(),
                authProvider = NoOpAuthProvider(),
                bootstrapProvider = NoOpBootstrapProvider(),
                syncMetadataStore = InMemorySyncMetadataStore()
            )
            val vm = SimpbookViewModel(
                repository = repo,
                voiceInterpreter = FakeVoice(),
                speechService = FakeSpeech(),
                securityManager = FakeSecurity(),
                isDebugBuild = true,
                cloudAuthManager = authManager
            )
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Unblocked with verified receipt + pull cursor -> truthfully SYNCED
            assertEquals(true, vm.uiState.value.hasVerifiedCloudSyncEvidence)
            assertEquals(
                LedgerCloudSyncState.SYNCED,
                SimpbookUiStateMapper.mapToSharedUiState(vm.uiState.value).cloudSyncState
            )

            // Blocked due to merchant mismatch while historical queue rows remain SYNCED -> NEVER SYNCED!
            repo.syncMetaFlow.value = repo.syncMetaFlow.value.copy(syncBlockedReason = "MERCHANT_MISMATCH")
            advanceUntilIdle()
            assertEquals(false, vm.uiState.value.hasVerifiedCloudSyncEvidence)
            assertEquals(
                LedgerCloudSyncState.PENDING,
                SimpbookUiStateMapper.mapToSharedUiState(vm.uiState.value).cloudSyncState
            )

            // Blocked due to inactive merchant -> NEVER SYNCED!
            repo.syncMetaFlow.value = repo.syncMetaFlow.value.copy(syncBlockedReason = "MERCHANT_NOT_ACTIVE")
            advanceUntilIdle()
            assertEquals(false, vm.uiState.value.hasVerifiedCloudSyncEvidence)
            assertEquals(
                LedgerCloudSyncState.PENDING,
                SimpbookUiStateMapper.mapToSharedUiState(vm.uiState.value).cloudSyncState
            )

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun queueItem(
        status: SyncStatus,
        lastError: String? = null,
        receiptId: String? = null
    ) = SyncQueueEntry(
        id = "sq_1",
        entityType = "TRANSACTION_CORRECTION",
        entityId = "tx_corr_1",
        idempotencyKey = "corr_tx_1",
        payloadJson = "{}",
        status = status,
        retryCount = if (status == SyncStatus.FAILED || status == SyncStatus.CONFLICT) 1 else 0,
        lastAttemptEpochMs = 1_500L,
        createdAtEpochMs = 1_000L,
        lastError = lastError,
        serverReceiptId = receiptId
    )

    private class FakeSyncRepo(acc: LedgerAccount) : LedgerRepository {
        private val accounts = MutableStateFlow(listOf(acc))
        val syncQueueFlow = MutableStateFlow<List<SyncQueueEntry>>(emptyList())
        val syncMetaFlow = MutableStateFlow(SyncMetadata(linkedMerchantId = "m_1", lastPullSyncSeq = 0L))
        var pullGate: CompletableDeferred<Unit>? = null

        override val isPullSyncConfigured: Boolean = true
        override fun observeAllAccounts(): Flow<List<LedgerAccount>> = accounts
        override fun observeTransactionsForAccount(accountId: String): Flow<List<LedgerTransaction>> = MutableStateFlow(emptyList())
        override fun observeAllTransactions(): Flow<List<LedgerTransaction>> = MutableStateFlow(emptyList())
        override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntry>> = MutableStateFlow(emptyList())
        override fun observeSyncQueue(): Flow<List<SyncQueueEntry>> = syncQueueFlow
        override fun observeSyncMetadata(): Flow<SyncMetadata> = syncMetaFlow
        override suspend fun getAccountById(accountId: String): LedgerAccount? = accounts.value.firstOrNull()
        override suspend fun findAccountByNameFuzzy(query: String): LedgerAccount? = null
        override suspend fun createAccount(name: String, phoneNumber: String, accountType: AccountType, openingBalancePaise: Long, villageOrNotes: String): Result<LedgerAccount> = Result.failure(UnsupportedOperationException())
        override suspend fun recordConfirmedTransaction(accountId: String, idempotencyKey: String, type: TransactionType, amountPaise: Long, itemDescription: String, transactionDateEpochMs: Long, isBackdated: Boolean, voiceTranscript: String?): Result<LedgerTransaction> = Result.failure(UnsupportedOperationException())
        override suspend fun recordTransactionCorrection(originalTransactionId: String, newType: TransactionType, newAmountPaise: Long, newItemDescription: String, correctionReason: String): Result<LedgerTransaction> = Result.failure(UnsupportedOperationException())
        override suspend fun syncPendingQueue(): Result<SyncBatchSummary> = syncPendingQueue(SyncTriggerMode.MANUAL)
        override suspend fun syncPendingQueue(triggerMode: SyncTriggerMode): Result<SyncBatchSummary> = Result.success(
            SyncBatchSummary(
                backendConfigured = true,
                isOffline = false,
                attemptedCount = 1,
                acknowledgedCount = 0,
                duplicateAcknowledgedCount = 0,
                failedRetryableCount = 0,
                remainingPendingCount = 0,
                conflictCount = 1,
                message = "Quarantined"
            )
        )
        override suspend fun pullCloudUpdates(): Result<SyncPullSummary> {
            pullGate?.await()
            return Result.success(
                SyncPullSummary(
                    backendConfigured = true,
                    isOffline = false,
                    pulledTransactionCount = 1,
                    pulledAuditLogCount = 1,
                    reconciledConflictCount = 1,
                    remainingConflictCount = 0,
                    newPullCursorSyncSeq = 5L,
                    message = "Pulled 0 account(s), 1 transaction(s), 1 audit record(s). Reconciled 1 conflict(s) with authoritative cloud data."
                )
            )
        }
        override suspend fun processPendingSyncQueue(): Result<Int> = Result.success(0)
        override suspend fun seedDevelopmentDemoData(isDebugBuild: Boolean): Result<Int> = Result.failure(UnsupportedOperationException())
    }

    private class FakeVoice : VoiceIntentInterpreter {
        override suspend fun interpretVoiceCommand(transcript: String, existingAccounts: List<LedgerAccount>, currentAccount: LedgerAccount?, language: AppLanguage, nowEpochMs: Long) =
            VoiceInterpretationResult.ClarificationNeeded(transcript, "Clarify")
    }

    private class FakeSpeech : SpeechController {
        private val state = MutableStateFlow<SpeechListenState>(SpeechListenState.Idle)
        override val listenState: StateFlow<SpeechListenState> = state.asStateFlow()
        override fun setTtsLanguage(language: AppLanguage) {}
        override fun speakConfirmation(message: String, language: AppLanguage, enabled: Boolean) {}
        override fun startListening(language: AppLanguage) {}
        override fun stopListening() {}
        override fun resetState() {}
        override fun shutdown() {}
    }

    private class FakeSecurity : MerchantSecurityController {
        override val selectedLanguageFlow: Flow<AppLanguage> = MutableStateFlow(AppLanguage.ENGLISH)
        override val shopNameFlow: Flow<String> = MutableStateFlow("Test Store")
        override val isPinEnabledFlow: Flow<Boolean> = MutableStateFlow(false)
        override val isVoiceResponseEnabledFlow: Flow<Boolean> = MutableStateFlow(true)
        override suspend fun setLanguage(language: AppLanguage) {}
        override suspend fun setShopName(shopName: String) {}
        override suspend fun setVoiceResponseEnabled(enabled: Boolean) {}
        override suspend fun configurePin(pin: String): Result<Unit> = Result.success(Unit)
        override suspend fun disablePin() {}
        override suspend fun verifyPinDetailed(enteredPin: String) = PinVerificationResult.CredentialUnavailable
        override suspend fun verifyPin(enteredPin: String) = false
    }

    private class EmptySessionStore : CloudSessionStore {
        override suspend fun readSession(): CloudSessionReadResult = CloudSessionReadResult.Empty
        override suspend fun saveSession(session: CloudAuthSession) {}
        override suspend fun clearSession() {}
    }

    private class NoOpAuthProvider : CloudAuthProvider {
        override suspend fun sendEmailOtp(email: String) = Result.success(Unit)
        override suspend fun verifyEmailOtp(email: String, otpCode: String): Result<CloudAuthSession> =
            Result.failure(UnsupportedOperationException())
        override suspend fun refreshSession(refreshToken: String): Result<CloudAuthSession> =
            Result.failure(UnsupportedOperationException())
        override suspend fun signOut(accessToken: String) = Result.success(Unit)
    }

    private class NoOpBootstrapProvider : MerchantBootstrapProvider {
        override suspend fun bootstrapMerchant(accessToken: String, shopName: String, preferredLanguage: String) =
            Result.success(
                VerifiedMerchantProfile(
                    merchantId = "m_1",
                    shopName = shopName,
                    preferredLanguage = preferredLanguage,
                    accountStatus = MerchantAccountStatus.ACTIVE,
                    lastSyncSeq = 0L
                )
            )
    }

    private class InMemorySyncMetadataStore : SyncMetadataStore {
        private var metadata = SyncMetadata()
        override suspend fun getSyncMetadata(): SyncMetadata = metadata
        override suspend fun bindFirstMerchant(merchantId: String, accountStatus: String, verifiedEpochMs: Long) {}
        override suspend fun updateVerifiedMerchantStatus(accountStatus: String, verifiedEpochMs: Long) {}
        override suspend fun markSyncBlocked(reason: String?) { metadata = metadata.copy(syncBlockedReason = reason) }
    }
}
