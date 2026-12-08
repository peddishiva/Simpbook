package com.example

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.example.core.data.security.MerchantSecurityController
import com.example.core.platform.speech.SpeechController
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.screens.createAndroidLocalCalendarOps
import com.example.ui.viewmodel.NotebookOverlay
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.composeapp.components.EditTransactionOverlay
import com.shivapeddi.simpbook.composeapp.components.RecordUdhaarPaymentOverlay
import com.shivapeddi.simpbook.composeapp.components.UndoPaymentConfirmOverlay
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme
import com.shivapeddi.simpbook.composeapp.ledger.FeedbackBannerUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountPageUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAuditLogUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCallbacks
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCloudSyncState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerOverlayUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerScreenUiState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncItemUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncStatus
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import com.shivapeddi.simpbook.composeapp.ledger.TransactionPaymentRecordUi
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi
import com.shivapeddi.simpbook.composeapp.screen.SimpbookLedgerRoot
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.TransactionPayment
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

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
    fun activeCustomerUdhaarExposesEditAndPaidButtonsWhileReversedEntryDoesNot() {
        val reversedTx = normalTx.copy(
            id = "tx_rev",
            isReversedByCorrection = true
        )
        val pageWithReversed = samplePage.copy(
            transactions = listOf(normalTx, reversedTx)
        )
        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        pages = listOf(pageWithReversed),
                        currentPageIndex = 0
                    ),
                    callbacks = LedgerCallbacks()
                )
            }
        }
        composeRule.waitForIdle()

        // Expand normal customer Udhaar entry -> both "Edit" and "Paid" buttons are visible.
        composeRule.onNodeWithTag("transaction_row_header_tx_orig").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("edit_transaction_button_tx_orig").assertIsDisplayed()
        composeRule.onNodeWithTag("mark_paid_button_tx_orig").assertIsDisplayed()

        // Collapse normal entry, then expand reversed entry -> neither "Edit" nor "Paid" button is exposed.
        composeRule.onNodeWithTag("transaction_row_header_tx_orig").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_row_header_tx_rev").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("transaction_expanded_detail_tx_rev").assertIsDisplayed()
        composeRule.onNodeWithTag("edit_transaction_button_tx_rev").assertDoesNotExist()
        composeRule.onNodeWithTag("mark_paid_button_tx_rev").assertDoesNotExist()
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

    @Test
    fun micPermissionDenialBannerShowsOpenSettingsActionAndOpensCommandTrayWhileKeepingAddEntryUsable() {
        var settingsActionClicks = 0
        var submittedTypedCommand: String? = null

        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        language = LedgerLanguage.ENGLISH,
                        pages = listOf(samplePage),
                        currentPageIndex = 0,
                        commandTrayOpenRequestId = 1,
                        feedbackBanner = FeedbackBannerUi(
                            title = LedgerStrings.micPermissionTitle(LedgerLanguage.ENGLISH),
                            body = LedgerStrings.micPermissionPermanentDenialBody(LedgerLanguage.ENGLISH),
                            isWarningOrError = true,
                            actionLabel = LedgerStrings.openSettingsLabel(LedgerLanguage.ENGLISH)
                        )
                    ),
                    callbacks = LedgerCallbacks(
                        onBannerAction = { settingsActionClicks++ },
                        onSubmitVoiceText = { submittedTypedCommand = it }
                    )
                )
            }
        }

        // BUG-01: Localized permission banner + Open Settings button
        composeRule.onNodeWithTag("assistant_feedback_banner").assertIsDisplayed()
        composeRule.onNodeWithText(LedgerStrings.micPermissionTitle(LedgerLanguage.ENGLISH)).assertIsDisplayed()
        composeRule.onNodeWithTag("banner_action_button").assertIsDisplayed().performClick()
        assertEquals(1, settingsActionClicks)

        // Command tray auto-expanded and accepts typed command
        composeRule.onNodeWithTag("voice_command_text_input").assertIsDisplayed()
            .performTextInput("Ravi 500 udhaar")
        composeRule.onNodeWithTag("send_voice_text_button").assertIsDisplayed().performClick()
        assertEquals("Ravi 500 udhaar", submittedTypedCommand)

        // Manual entry remains enabled and accessible
        composeRule.onNodeWithTag("dock_add_manual_button").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun offlineSpeechBannerAutoOpensCommandTrayWithoutEmulatorWording() {
        var submittedCommand: String? = null

        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        language = LedgerLanguage.ENGLISH,
                        pages = listOf(samplePage),
                        currentPageIndex = 0,
                        commandTrayOpenRequestId = 1,
                        feedbackBanner = FeedbackBannerUi(
                            title = LedgerStrings.speechOfflineTitle(LedgerLanguage.ENGLISH),
                            body = LedgerStrings.speechOfflineBody(LedgerLanguage.ENGLISH),
                            isWarningOrError = true
                        )
                    ),
                    callbacks = LedgerCallbacks(
                        onSubmitVoiceText = { submittedCommand = it }
                    )
                )
            }
        }

        composeRule.onNodeWithText(LedgerStrings.speechOfflineTitle(LedgerLanguage.ENGLISH)).assertIsDisplayed()
        composeRule.onNodeWithText("emulator", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithTag("voice_command_text_input").assertIsDisplayed()
            .performTextInput("Ravi paid 200")
        composeRule.onNodeWithTag("send_voice_text_button").performClick()
        assertEquals("Ravi paid 200", submittedCommand)
    }

    @Test
    fun allFiveBug03OverlaysRenderLocalizedCopyInHindiAndTelugu() {
        val activeLanguage = mutableStateOf(LedgerLanguage.HINDI)
        val activeOverlay = mutableStateOf<LedgerOverlayUi>(
            LedgerOverlayUi.ManualEntry(
                accountId = samplePage.id,
                defaultType = LedgerTransactionType.CREDIT_GIVEN
            )
        )
        val isPinLocked = mutableStateOf(false)

        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        language = activeLanguage.value,
                        isPinEnabled = true,
                        isPinLocked = isPinLocked.value,
                        pages = listOf(samplePage),
                        currentPageIndex = 0,
                        activeAuditLogs = listOf(
                            LedgerAuditLogUi(
                                id = "audit_1",
                                actionType = "CREATED",
                                summary = "₹150 added",
                                formattedTimestamp = "06 Dec 2026"
                            )
                        ),
                        syncQueue = listOf(
                            LedgerSyncItemUi(
                                id = "sync_1",
                                entityType = "TRANSACTION",
                                idempotencyKey = "tx_key_1",
                                payloadPreview = "{}",
                                status = LedgerSyncStatus.PENDING,
                                statusLabel = LedgerStrings.syncItemStatusLabel(
                                    LedgerSyncStatus.PENDING,
                                    false,
                                    activeLanguage.value
                                )
                            )
                        ),
                        cloudSyncState = LedgerCloudSyncState.PENDING,
                        activeOverlay = activeOverlay.value
                    ),
                    callbacks = LedgerCallbacks()
                )
            }
        }

        for (lang in listOf(LedgerLanguage.HINDI, LedgerLanguage.TELUGU)) {
            activeLanguage.value = lang
            isPinLocked.value = false

            // 1. Add Entry (ManualEntryOverlay)
            activeOverlay.value = LedgerOverlayUi.ManualEntry(
                accountId = samplePage.id,
                defaultType = LedgerTransactionType.CREDIT_GIVEN
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithText(LedgerStrings.quickEntryModeLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.itemizedProductsModeLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.confirmAndSaveLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText("Quick Entry").assertDoesNotExist()
            composeRule.onNodeWithText("Confirm & Save").assertDoesNotExist()

            // 2. Audit Correction (AuditCorrectionOverlay)
            activeOverlay.value = LedgerOverlayUi.CorrectEntry(
                accountId = samplePage.id,
                transaction = normalTx
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithText(LedgerStrings.auditCorrectionDialogTitle(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.saveCorrectionLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText("Audit Trail Correction").assertDoesNotExist()
            composeRule.onNodeWithText("Save Correction").assertDoesNotExist()

            // 3. Audit History (AuditHistoryOverlay)
            activeOverlay.value = LedgerOverlayUi.AuditHistory(
                accountId = samplePage.id,
                accountName = samplePage.name,
                pageNumber = samplePage.pageNumber
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithText(LedgerStrings.auditHistoryTitle(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.auditActionTypeLabel("CREATED", lang)).assertIsDisplayed()
            composeRule.onNodeWithText("Audit History").assertDoesNotExist()

            // 4. Sync Queue (SyncQueueOverlay)
            activeOverlay.value = LedgerOverlayUi.SyncQueue
            composeRule.waitForIdle()
            composeRule.onNodeWithText(LedgerStrings.syncQueueTitle(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.cloudSyncStateLabel(LedgerCloudSyncState.PENDING, lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.processSyncQueueButtonLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText("Offline Sync Queue").assertDoesNotExist()
            composeRule.onNodeWithText("Process Sync Queue").assertDoesNotExist()

            // 5a. Shop & Security Settings (MerchantSettingsOverlay)
            activeOverlay.value = LedgerOverlayUi.Settings
            composeRule.waitForIdle()
            composeRule.onNodeWithText(LedgerStrings.shopAndSecurityTitle(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.removePinButtonLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.lockNowButtonLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.saveSettingsButtonLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText("Shop & Security").assertDoesNotExist()

            // 5b. Shopkeeper PIN Lock Screen (MerchantPinLockScreen)
            activeOverlay.value = LedgerOverlayUi.None
            isPinLocked.value = true
            composeRule.waitForIdle()
            composeRule.onNodeWithText(LedgerStrings.pinLockPrompt(lang)).assertIsDisplayed()
            composeRule.onNodeWithText(LedgerStrings.unlockLedgerButtonLabel(lang)).assertIsDisplayed()
            composeRule.onNodeWithText("Unlock Ledger").assertDoesNotExist()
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

    @Test
    fun editTransactionOverlayGuardsTodayDateAndRequiresExplicitSaveConfirmation() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val todayNoon = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 8, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val page = LedgerAccountPageUi(
            id = "acc_edit_ui",
            pageNumber = 1,
            name = "Ramesh Kirana",
            phoneNumber = "9000000001",
            villageOrNotes = "",
            accountType = LedgerAccountType.CUSTOMER,
            openingBalancePaise = 0L,
            formattedOpeningBalance = "₹0",
            formattedCreatedDate = "08 Dec 2026",
            netBalancePaise = 400_00L,
            formattedNetBalanceAbs = "₹400",
            balanceStatusLabel = "Customer Owes You",
            formattedTotalAdditions = "₹400",
            formattedTotalReductions = "₹0",
            activeTransactionCount = 1,
            transactions = emptyList()
        )
        val originalTx = TransactionRecordUi(
            id = "tx_edit_ui_1",
            accountId = page.id,
            type = LedgerTransactionType.CREDIT_GIVEN,
            typeShortLabel = "UDHAAR",
            typeFullLabel = "Credit Given",
            amountPaise = 400_00L,
            formattedAmount = "₹400",
            runningBalancePaise = 400_00L,
            formattedRunningBalance = "₹400",
            formattedDate = "08 Dec 2026",
            rawDescription = "Rice 5kg",
            categoryTitle = "Rice 5kg",
            collapsedDescription = "Rice 5kg",
            items = emptyList(),
            isBackdated = false,
            isReversedByCorrection = false,
            isCorrectionEntry = false,
            correctionReason = null,
            voiceTranscript = null,
            syncStatus = LedgerSyncStatus.PENDING,
            transactionDateEpochMs = todayNoon,
            remainingBalancePaise = 400_00L,
            formattedRemainingBalance = "₹400"
        )

        var confirmedAmountPaise: Long? = null
        var confirmedDesc: String? = null
        var confirmedDateMs: Long? = null
        var confirmedReason: String? = null

        composeRule.setContent {
            SimpbookDesignTheme {
                EditTransactionOverlay(
                    account = page,
                    originalTransaction = originalTx,
                    language = LedgerLanguage.ENGLISH,
                    calendarOps = createAndroidLocalCalendarOps(
                        nowProvider = { todayNoon },
                        timeZoneProvider = { tz }
                    ),
                    onConfirmEdit = { _, _, amountPaise, desc, dateMs, reason ->
                        confirmedAmountPaise = amountPaise
                        confirmedDesc = desc
                        confirmedDateMs = dateMs
                        confirmedReason = reason
                    },
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()

        // On today's local calendar date, +1 Day MUST be disabled
        composeRule.onNodeWithTag("edit_date_plus_day").performScrollTo().assertIsNotEnabled()

        // Step back 1 day -> +1 Day becomes enabled again
        composeRule.onNodeWithTag("edit_date_minus_day").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("edit_date_plus_day").performScrollTo().assertIsEnabled()

        // Edit amount, description, and reason; nothing saved until Save Changes is tapped
        composeRule.onNodeWithTag("edit_amount_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("edit_amount_input").performTextInput("475.50")
        composeRule.onNodeWithTag("edit_description_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("edit_description_input").performTextInput("Rice 5kg + Dal")
        composeRule.onNodeWithTag("edit_reason_input").performScrollTo().performTextInput("Rate corrected")
        composeRule.waitForIdle()
        assertNull("Editing inputs must not write before clicking Save Changes", confirmedAmountPaise)

        composeRule.onNodeWithTag("edit_save_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(475_50L, confirmedAmountPaise)
        assertEquals("Rice 5kg + Dal", confirmedDesc)
        assertEquals("Rate corrected", confirmedReason)
        assertTrue("Stepped-back date should be earlier than todayNoon", (confirmedDateMs ?: 0L) < todayNoon)
    }

    @Test
    fun recordUdhaarPaymentAndUndoPaymentOverlaysRequireExplicitConfirmationBeforeWriting() {
        val todayMs = 1_765_175_400_000L
        val page = LedgerAccountPageUi(
            id = "acc_pay_ui",
            pageNumber = 1,
            name = "Sita Devi",
            phoneNumber = "9000000002",
            villageOrNotes = "",
            accountType = LedgerAccountType.CUSTOMER,
            openingBalancePaise = 0L,
            formattedOpeningBalance = "₹0",
            formattedCreatedDate = "08 Dec 2026",
            netBalancePaise = 500_00L,
            formattedNetBalanceAbs = "₹500",
            balanceStatusLabel = "Customer Owes You",
            formattedTotalAdditions = "₹500",
            formattedTotalReductions = "₹0",
            activeTransactionCount = 1,
            transactions = emptyList()
        )
        val udhaarTx = TransactionRecordUi(
            id = "tx_pay_ui_1",
            accountId = page.id,
            type = LedgerTransactionType.CREDIT_GIVEN,
            typeShortLabel = "UDHAAR",
            typeFullLabel = "Credit Given",
            amountPaise = 500_00L,
            formattedAmount = "₹500",
            runningBalancePaise = 500_00L,
            formattedRunningBalance = "₹500",
            formattedDate = "08 Dec 2026",
            rawDescription = "Groceries",
            categoryTitle = "Groceries",
            collapsedDescription = "Groceries",
            items = emptyList(),
            isBackdated = false,
            isReversedByCorrection = false,
            isCorrectionEntry = false,
            correctionReason = null,
            voiceTranscript = null,
            syncStatus = LedgerSyncStatus.PENDING,
            transactionDateEpochMs = todayMs,
            remainingBalancePaise = 500_00L,
            formattedRemainingBalance = "₹500"
        )
        val existingPayment = TransactionPaymentRecordUi(
            id = "pay_ui_1",
            udhaarTransactionId = udhaarTx.id,
            amountPaise = 200_00L,
            formattedAmount = "₹200",
            formattedPaidDate = "08 Dec 2026",
            note = "Partial cash",
            isUndone = false
        )

        val showUndoOverlay = mutableStateOf(false)
        var recordedPaymentPaise: Long? = null
        var recordedPaymentNote: String? = null
        var undonePaymentId: String? = null
        var undoneReason: String? = null

        composeRule.setContent {
            SimpbookDesignTheme {
                if (!showUndoOverlay.value) {
                    RecordUdhaarPaymentOverlay(
                        account = page,
                        udhaarTransaction = udhaarTx,
                        defaultPaidAtEpochMs = todayMs,
                        language = LedgerLanguage.ENGLISH,
                        onConfirmPayment = { _, amountPaise, _, note ->
                            recordedPaymentPaise = amountPaise
                            recordedPaymentNote = note
                        },
                        onDismiss = {}
                    )
                } else {
                    UndoPaymentConfirmOverlay(
                        account = page,
                        udhaarTransaction = udhaarTx,
                        payment = existingPayment,
                        language = LedgerLanguage.ENGLISH,
                        onConfirmUndo = { paymentId, reason ->
                            undonePaymentId = paymentId
                            undoneReason = reason
                        },
                        onDismiss = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 1. Partial payment entry in RecordUdhaarPaymentOverlay
        composeRule.onNodeWithTag("payment_amount_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("payment_amount_input").performTextInput("200")
        composeRule.onNodeWithTag("payment_note_input").performScrollTo().performTextInput("Cash received")
        composeRule.waitForIdle()
        assertNull("Payment must not be recorded before tapping Confirm", recordedPaymentPaise)

        composeRule.onNodeWithTag("payment_confirm_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(200_00L, recordedPaymentPaise)
        assertEquals("Cash received", recordedPaymentNote)

        // 2. Switch to UndoPaymentConfirmOverlay and confirm undo
        showUndoOverlay.value = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("undo_reason_input").performScrollTo().performTextInput("Marked by mistake")
        composeRule.waitForIdle()
        assertNull("Undo must not execute before tapping Confirm Undo", undonePaymentId)

        composeRule.onNodeWithTag("undo_payment_confirm_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("pay_ui_1", undonePaymentId)
        assertEquals("Marked by mistake", undoneReason)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelEmitsLocalizedHindiBannersForEditPaymentAndUndoActions() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val acc = LedgerAccount(
                id = "acc_hi",
                pageNumber = 1,
                name = "Ravi",
                phoneNumber = "",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 0L,
                villageOrNotes = "",
                createdAtEpochMs = 1_000L,
                updatedAtEpochMs = 1_000L
            )
            val tx = LedgerTransaction(
                id = "tx_hi",
                accountId = acc.id,
                idempotencyKey = "idem_hi",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 250_00L,
                itemDescription = "Sugar",
                transactionDateEpochMs = 1_000L,
                isBackdated = false,
                createdAtEpochMs = 1_000L
            )
            val payment = TransactionPayment(
                id = "pay_hi",
                udhaarTransactionId = tx.id,
                accountId = acc.id,
                idempotencyKey = "idem_pay_hi",
                amountPaise = 100_00L,
                paidAtEpochMs = 2_000L,
                note = "",
                createdAtEpochMs = 2_000L
            )
            val repo = object : StubRepo(acc) {
                override suspend fun editTransaction(
                    transactionId: String,
                    newAmountPaise: Long,
                    newItemDescription: String,
                    newTransactionDateEpochMs: Long,
                    editReason: String,
                    newType: TransactionType?
                ): Result<LedgerTransaction> = Result.success(tx.copy(amountPaise = newAmountPaise))

                override suspend fun recordUdhaarPayment(
                    udhaarTransactionId: String,
                    idempotencyKey: String,
                    amountPaise: Long,
                    paidAtEpochMs: Long,
                    note: String
                ): Result<TransactionPayment> = Result.success(payment.copy(amountPaise = amountPaise))

                override suspend fun undoUdhaarPayment(
                    paymentId: String,
                    undoReason: String
                ): Result<TransactionPayment> = Result.success(payment.copy(isUndone = true, undoReason = undoReason))
            }
            val security = object : StubSecurity() {
                override val selectedLanguageFlow: Flow<AppLanguage> = MutableStateFlow(AppLanguage.HINDI)
            }
            val vm = SimpbookViewModel(
                repository = repo,
                voiceInterpreter = StubVoice(),
                speechService = StubSpeech(),
                securityManager = security,
                isDebugBuild = false
            )
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            vm.editTransaction(tx.id, TransactionType.CREDIT_GIVEN, 300_00L, "Sugar 2kg", 1_000L, "Updated")
            advanceUntilIdle()
            assertEquals(
                LedgerStrings.entryUpdatedBannerTitle(LedgerLanguage.HINDI),
                vm.uiState.value.assistantBanner?.title
            )

            vm.recordUdhaarPayment(tx.id, 100_00L, 2_000L, "Cash")
            advanceUntilIdle()
            assertEquals(
                LedgerStrings.paymentRecordedBannerTitle(LedgerLanguage.HINDI),
                vm.uiState.value.assistantBanner?.title
            )

            vm.undoUdhaarPayment(payment.id, "Mistake")
            advanceUntilIdle()
            assertEquals(
                LedgerStrings.paymentUndoneBannerTitle(LedgerLanguage.HINDI),
                vm.uiState.value.assistantBanner?.title
            )

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private open class StubRepo(acc: LedgerAccount) : LedgerRepository {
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

    private open class StubSecurity : MerchantSecurityController {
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
