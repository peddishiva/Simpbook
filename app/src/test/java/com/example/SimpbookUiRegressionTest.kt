package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.core.data.security.MerchantSecurityController
import com.example.core.platform.speech.SpeechController
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.viewmodel.NotebookOverlay
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme
import com.shivapeddi.simpbook.composeapp.ledger.FeedbackBannerUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountPageUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCallbacks
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerOverlayUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerScreenUiState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncItemUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncStatus
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi
import com.shivapeddi.simpbook.composeapp.screen.SimpbookLedgerRoot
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
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-port")
class SimpbookUiRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val normalTx = TransactionRecordUi(
        id = "tx_orig",
        accountId = "acc_1",
        type = LedgerTransactionType.CREDIT_GIVEN,
        typeShortLabel = "UDHAAR",
        typeFullLabel = "Credit Given (Udhaar)",
        amountPaise = 15_000L,
        formattedAmount = "₹150",
        runningBalancePaise = 15_000L,
        formattedRunningBalance = "₹150",
        formattedDate = "06 Dec 2026",
        rawDescription = "Atta 5kg",
        categoryTitle = "Atta 5kg",
        collapsedDescription = "Atta 5kg",
        items = emptyList(),
        isBackdated = false,
        isReversedByCorrection = false,
        isCorrectionEntry = false,
        correctionReason = null,
        voiceTranscript = null,
        syncStatus = LedgerSyncStatus.PENDING
    )

    private val correctionTx = TransactionRecordUi(
        id = "tx_corr",
        accountId = "acc_1",
        type = LedgerTransactionType.CREDIT_GIVEN,
        typeShortLabel = "UDHAAR",
        typeFullLabel = "Credit Given (Udhaar)",
        amountPaise = 45_000L,
        formattedAmount = "₹450",
        runningBalancePaise = 60_000L,
        formattedRunningBalance = "₹600",
        formattedDate = "06 Dec 2026",
        rawDescription = "Dal and Oil (Correction)",
        categoryTitle = "Dal and Oil (Correction)",
        collapsedDescription = "Dal and Oil (Correction)",
        items = emptyList(),
        isBackdated = true,
        isReversedByCorrection = false,
        isCorrectionEntry = true,
        correctionReason = "Bill weight adjusted",
        voiceTranscript = null,
        syncStatus = LedgerSyncStatus.PENDING
    )

    private val samplePage = LedgerAccountPageUi(
        id = "acc_1",
        pageNumber = 1,
        name = "Ravi Audit",
        phoneNumber = "",
        villageOrNotes = "",
        accountType = LedgerAccountType.CUSTOMER,
        openingBalancePaise = 0L,
        formattedOpeningBalance = "₹0",
        formattedCreatedDate = "06 Dec 2026",
        netBalancePaise = 60_000L,
        formattedNetBalanceAbs = "₹600",
        balanceStatusLabel = "Customer Owes You (Baaki / Udhaar)",
        formattedTotalAdditions = "₹600",
        formattedTotalReductions = "₹0",
        activeTransactionCount = 2,
        transactions = listOf(correctionTx, normalTx)
    )

    @Test
    fun correctionEntryDoesNotExposeCorrectButtonWhileNormalEntryDoes() {
        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        pages = listOf(samplePage),
                        currentPageIndex = 0
                    ),
                    callbacks = LedgerCallbacks()
                )
            }
        }

        // Expand normal entry -> "Correct" button is visible.
        composeRule.onNodeWithTag("transaction_row_header_tx_orig").performClick()
        composeRule.onNodeWithTag("correct_transaction_button_tx_orig").assertIsDisplayed()

        // Expand correction entry -> "Correct" button must NOT be exposed.
        composeRule.onNodeWithTag("transaction_row_header_tx_corr").performClick()
        composeRule.onNodeWithTag("transaction_expanded_detail_tx_corr").assertIsDisplayed()
        composeRule.onNodeWithTag("correct_transaction_button_tx_corr").assertDoesNotExist()
    }

    @Test
    fun modalFeedbackBannerRendersInsideActiveDialogsInsteadOfBehindScrim() {
        val banner = FeedbackBannerUi(
            title = "Cloud Sync Not Configured",
            body = "All 2 ledger records remain safely saved locally on this device (Pending Sync).",
            isWarningOrError = true
        )

        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        pages = listOf(samplePage),
                        currentPageIndex = 0,
                        syncQueue = listOf(
                            LedgerSyncItemUi(
                                id = "sync_1",
                                entityType = "ACCOUNT",
                                idempotencyKey = "acc_create_1",
                                payloadPreview = "{}",
                                status = LedgerSyncStatus.PENDING,
                                statusLabel = "Pending Sync"
                            )
                        ),
                        feedbackBanner = banner,
                        activeOverlay = LedgerOverlayUi.SyncQueue
                    ),
                    callbacks = LedgerCallbacks()
                )
            }
        }

        composeRule.onNodeWithTag("sync_queue_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("overlay_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Cloud Sync Not Configured").assertIsDisplayed()
        composeRule.onNodeWithTag("assistant_feedback_banner").assertDoesNotExist()
    }

    @Test
    fun correctionErrorBannerRendersInsideAuditCorrectionDialog() {
        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        pages = listOf(samplePage),
                        currentPageIndex = 0,
                        feedbackBanner = FeedbackBannerUi(
                            title = "Correction Failed",
                            body = "A correction entry cannot be corrected again.",
                            isWarningOrError = true
                        ),
                        activeOverlay = LedgerOverlayUi.CorrectEntry(
                            accountId = samplePage.id,
                            transaction = normalTx
                        )
                    ),
                    callbacks = LedgerCallbacks()
                )
            }
        }

        composeRule.onNodeWithTag("correction_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("overlay_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Correction Failed").assertIsDisplayed()
        composeRule.onNodeWithText("A correction entry cannot be corrected again.").assertIsDisplayed()
    }

    @Test
    fun expandedCorrectionRowRendersLocalizedHindiAndTeluguChipsAndReason() {
        val activeLanguage = mutableStateOf(LedgerLanguage.HINDI)
        val supersededTx = normalTx.copy(id = "tx_sup", isReversedByCorrection = true)
        val localizedPage = samplePage.copy(transactions = listOf(supersededTx, correctionTx))
        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        language = activeLanguage.value,
                        pages = listOf(localizedPage),
                        currentPageIndex = 0
                    ),
                    callbacks = LedgerCallbacks()
                )
            }
        }

        for (lang in listOf(LedgerLanguage.HINDI, LedgerLanguage.TELUGU)) {
            activeLanguage.value = lang
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("transaction_row_header_tx_sup").performClick()
            composeRule.onNodeWithText(LedgerStrings.supersededByCorrectionLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText("Superseded by Audit Correction").assertDoesNotExist()

            composeRule.onNodeWithTag("transaction_row_header_tx_corr").performClick()
            composeRule.onNodeWithText(LedgerStrings.backdatedLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.auditCorrectionLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(
                LedgerStrings.correctionNoteLabel("Bill weight adjusted", lang)
            ).assertIsDisplayed()
            composeRule.onNodeWithText("Audit Correction").assertDoesNotExist()
            composeRule.onNodeWithText("Backdated").assertDoesNotExist()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun openingOverlayClearsStaleAssistantBannerInViewModel() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val acc = LedgerAccount(
                id = "acc_1",
                pageNumber = 1,
                name = "Ravi",
                phoneNumber = "",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 0L,
                villageOrNotes = "",
                createdAtEpochMs = 1_000L,
                updatedAtEpochMs = 1_000L
            )
            val vm = SimpbookViewModel(
                repository = StubRepo(acc),
                voiceInterpreter = StubVoice(),
                speechService = StubSpeech(),
                securityManager = StubSecurity(),
                isDebugBuild = false
            )
            val collector = launch { vm.uiState.collect {} }
            runCurrent()

            vm.triggerSyncNow()
            advanceUntilIdle()
            assertEquals("Cloud Sync Not Configured", vm.uiState.value.assistantBanner?.title)

            vm.openOverlay(NotebookOverlay.SyncAndBackupSheet)
            runCurrent()
            assertNull(
                "Opening a modal must clear stale background banners",
                vm.uiState.value.assistantBanner
            )

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class StubRepo(acc: LedgerAccount) : LedgerRepository {
        private val accounts = MutableStateFlow(listOf(acc))
        override fun observeAllAccounts(): Flow<List<LedgerAccount>> = accounts
        override fun observeTransactionsForAccount(accountId: String): Flow<List<LedgerTransaction>> =
            MutableStateFlow(emptyList())
        override fun observeAllTransactions(): Flow<List<LedgerTransaction>> = MutableStateFlow(emptyList())
        override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntry>> =
            MutableStateFlow(emptyList())
        override fun observeSyncQueue(): Flow<List<SyncQueueEntry>> = MutableStateFlow(emptyList())
        override suspend fun getAccountById(accountId: String): LedgerAccount? = accounts.value.firstOrNull()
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
        override suspend fun syncPendingQueue(): Result<SyncBatchSummary> = Result.success(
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
            Result.failure(UnsupportedOperationException())
    }

    private class StubVoice : VoiceIntentInterpreter {
        override suspend fun interpretVoiceCommand(
            transcript: String,
            existingAccounts: List<LedgerAccount>,
            currentAccount: LedgerAccount?,
            language: AppLanguage,
            nowEpochMs: Long
        ): VoiceInterpretationResult = VoiceInterpretationResult.ClarificationNeeded(transcript, "Clarify")
    }

    private class StubSpeech : SpeechController {
        private val state = MutableStateFlow<SpeechListenState>(SpeechListenState.Idle)
        override val listenState: StateFlow<SpeechListenState> = state.asStateFlow()
        override fun setTtsLanguage(language: AppLanguage) {}
        override fun speakConfirmation(message: String, language: AppLanguage, enabled: Boolean) {}
        override fun startListening(language: AppLanguage) {}
        override fun stopListening() {}
        override fun resetState() {}
        override fun shutdown() {}
    }

    private class StubSecurity : MerchantSecurityController {
        override val selectedLanguageFlow: Flow<AppLanguage> = MutableStateFlow(AppLanguage.ENGLISH)
        override val shopNameFlow: Flow<String> = MutableStateFlow("Test Store")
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
}
