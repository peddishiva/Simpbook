package com.example

import android.speech.SpeechRecognizer
import com.example.core.data.security.MerchantSecurityController
import com.example.core.data.security.PinSecurityManager
import com.example.core.platform.speech.AndroidSpeechService
import com.example.core.platform.speech.MicrophonePermissionAction
import com.example.core.platform.speech.MicrophonePermissionDenialOutcome
import com.example.core.platform.speech.MicrophonePermissionEvaluator
import com.example.core.platform.speech.SpeechController
import com.example.core.platform.speech.SpeechErrorKind
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.adapter.toShared
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MicrophonePermissionStateTest {

    // -------------------------------------------------------------------------
    // BUG-01: Pure MicrophonePermissionEvaluator State Matrix
    // -------------------------------------------------------------------------

    @Test
    fun preRequestReturnsStartListeningWheneverPermissionIsGranted() {
        val combinations = listOf(
            false to false,
            false to true,
            true to false,
            true to true
        )
        for ((hasRequested, shouldShowRationale) in combinations) {
            assertEquals(
                MicrophonePermissionAction.START_LISTENING,
                MicrophonePermissionEvaluator.evaluatePreRequest(
                    isGranted = true,
                    hasRequestedBefore = hasRequested,
                    shouldShowRationale = shouldShowRationale
                )
            )
        }
    }

    @Test
    fun preRequestDistinguishesFirstRequestRevocableDenialAndPermanentDenial() {
        // First-time request (never requested, rationale=false) -> launch dialog
        assertEquals(
            MicrophonePermissionAction.REQUEST_PERMISSION,
            MicrophonePermissionEvaluator.evaluatePreRequest(
                isGranted = false,
                hasRequestedBefore = false,
                shouldShowRationale = false
            )
        )

        // Previously denied once, OS still permits requesting (rationale=true) -> launch dialog
        assertEquals(
            MicrophonePermissionAction.REQUEST_PERMISSION,
            MicrophonePermissionEvaluator.evaluatePreRequest(
                isGranted = false,
                hasRequestedBefore = true,
                shouldShowRationale = true
            )
        )

        // Previously requested and rationale=false -> permanently denied / Don't ask again
        assertEquals(
            MicrophonePermissionAction.SHOW_PERMANENTLY_DENIED_GUIDANCE,
            MicrophonePermissionEvaluator.evaluatePreRequest(
                isGranted = false,
                hasRequestedBefore = true,
                shouldShowRationale = false
            )
        )
    }

    @Test
    fun evaluateDenialDistinguishesFirstTimeRepeatedAndPermanentDenial() {
        // First-time denial where OS allows asking again
        assertEquals(
            MicrophonePermissionDenialOutcome.FIRST_TIME_DENIAL,
            MicrophonePermissionEvaluator.evaluateDenial(
                wasRequestedBefore = false,
                shouldShowRationaleAfterDenial = true
            )
        )

        // Repeated denial where OS still shows rationale
        assertEquals(
            MicrophonePermissionDenialOutcome.REPEATED_DENIAL,
            MicrophonePermissionEvaluator.evaluateDenial(
                wasRequestedBefore = true,
                shouldShowRationaleAfterDenial = true
            )
        )

        // Permanent denial after repeated denial (rationale=false)
        assertEquals(
            MicrophonePermissionDenialOutcome.PERMANENTLY_DENIED,
            MicrophonePermissionEvaluator.evaluateDenial(
                wasRequestedBefore = true,
                shouldShowRationaleAfterDenial = false
            )
        )

        // Permanent denial on first prompt (e.g., OEM / policy immediately suppresses rationale)
        assertEquals(
            MicrophonePermissionDenialOutcome.PERMANENTLY_DENIED,
            MicrophonePermissionEvaluator.evaluateDenial(
                wasRequestedBefore = false,
                shouldShowRationaleAfterDenial = false
            )
        )
    }

    @Test
    fun interruptedPermissionDialogBeforeCallbackNeverMarksPermanentDenial() {
        // Step 1-3: First tap captures wasRequestedBefore = false and launches dialog.
        // App is interrupted / killed BEFORE callback returns -> persisted flag stays false.
        var persistedRequested = false
        val firstAction = MicrophonePermissionEvaluator.evaluatePreRequest(
            isGranted = false,
            hasRequestedBefore = persistedRequested,
            shouldShowRationale = false
        )
        assertEquals(MicrophonePermissionAction.REQUEST_PERMISSION, firstAction)

        // Next launch after interruption: persistedRequested is still false, so next tap
        // requests permission normally instead of falsely assuming permanent denial.
        val nextLaunchAction = MicrophonePermissionEvaluator.evaluatePreRequest(
            isGranted = false,
            hasRequestedBefore = persistedRequested,
            shouldShowRationale = false
        )
        assertEquals(MicrophonePermissionAction.REQUEST_PERMISSION, nextLaunchAction)

        // Step 4-5: User denies first time; callback returns with rationale=true.
        val capturedBeforeLaunch = persistedRequested
        val outcome = MicrophonePermissionEvaluator.evaluateDenial(
            wasRequestedBefore = capturedBeforeLaunch,
            shouldShowRationaleAfterDenial = true
        )
        persistedRequested = true // persisted ONLY after callback returns

        assertEquals(MicrophonePermissionDenialOutcome.FIRST_TIME_DENIAL, outcome)
        assertTrue(persistedRequested)
    }

    @Test
    fun pinSecurityManagerPersistsMicPermissionRequestedFlagInDataStore() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val manager = PinSecurityManager(context)
        // Fresh app process starts with false (or transitions cleanly to true after mark)
        manager.markMicPermissionRequested()
        assertTrue(manager.hasRequestedMicPermissionFlow.first())
    }

    // -------------------------------------------------------------------------
    // BUG-01 + BUG-02 + BUG-03: ViewModel Integration & Localization
    // -------------------------------------------------------------------------

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun viewModelShowsDistinctLocalizedGuidanceForAllMicDenialOutcomesAndKeepsTypedCommandsWorking() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val security = FakeSecurityController()
            val speech = FakeSpeechController()
            val vm = SimpbookViewModel(
                repository = FakeLedgerRepo(),
                voiceInterpreter = FakeVoiceInterpreter(),
                speechService = speech,
                securityManager = security,
                isDebugBuild = false
            )
            val collector = launch { vm.uiState.collect {} }
            runCurrent()

            assertFalse(vm.uiState.value.hasRequestedMicPermission)
            vm.markMicPermissionRequested()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.hasRequestedMicPermission)

            for (appLang in AppLanguage.entries) {
                security.setLanguage(appLang)
                advanceUntilIdle()
                val sharedLang = appLang.toShared()

                // 1. First-time denial: localized explanation, NO Open Settings action needed yet, tray opens
                val beforeFirst = vm.uiState.value.commandTrayOpenRequestId
                vm.onMicrophonePermissionDenied(MicrophonePermissionDenialOutcome.FIRST_TIME_DENIAL)
                runCurrent()
                val firstBanner = vm.uiState.value.assistantBanner
                assertNotNull(firstBanner)
                assertEquals(LedgerStrings.micPermissionTitle(sharedLang), firstBanner!!.title)
                assertEquals(LedgerStrings.micPermissionFirstDenialBody(sharedLang), firstBanner.body)
                assertNull("First-time denial should not force Open Settings button", firstBanner.actionLabel)
                assertEquals(beforeFirst + 1, vm.uiState.value.commandTrayOpenRequestId)

                // 2. Repeated denial: distinct localized copy + Open Settings action
                vm.onMicrophonePermissionDenied(MicrophonePermissionDenialOutcome.REPEATED_DENIAL)
                runCurrent()
                val repeatedBanner = vm.uiState.value.assistantBanner!!
                assertEquals(LedgerStrings.micPermissionRepeatedDenialBody(sharedLang), repeatedBanner.body)
                assertEquals(LedgerStrings.openSettingsLabel(sharedLang), repeatedBanner.actionLabel)

                // 3. Permanent denial: distinct localized copy + Open Settings action
                vm.onMicrophonePermissionDenied(MicrophonePermissionDenialOutcome.PERMANENTLY_DENIED)
                runCurrent()
                val permanentBanner = vm.uiState.value.assistantBanner!!
                assertEquals(LedgerStrings.micPermissionPermanentDenialBody(sharedLang), permanentBanner.body)
                assertEquals(LedgerStrings.openSettingsLabel(sharedLang), permanentBanner.actionLabel)
            }

            // Typed command still works even while microphone permission is denied
            vm.interpretSpokenOrTypedCommand("How much does Ravi owe?")
            advanceUntilIdle()
            assertNotNull(vm.uiState.value.assistantBanner)
            assertTrue(vm.uiState.value.assistantBanner!!.body.contains("Clarify"))

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun classifySpeechErrorMapsError11AndNetworkCodesWithoutEmulatorText() {
        val cases = listOf(
            Triple(SpeechRecognizer.ERROR_SERVER_DISCONNECTED, true, SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE),
            Triple(SpeechRecognizer.ERROR_SERVER_DISCONNECTED, false, SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE),
            Triple(SpeechRecognizer.ERROR_NETWORK, true, SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE),
            Triple(SpeechRecognizer.ERROR_NETWORK_TIMEOUT, true, SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE),
            Triple(SpeechRecognizer.ERROR_SERVER, true, SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE),
            Triple(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, true, SpeechErrorKind.LANGUAGE_UNAVAILABLE),
            Triple(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, false, SpeechErrorKind.PERMISSION_DENIED),
            Triple(SpeechRecognizer.ERROR_NO_MATCH, false, SpeechErrorKind.NO_MATCH),
            Triple(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, false, SpeechErrorKind.SPEECH_TIMEOUT),
            Triple(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, false, SpeechErrorKind.AUDIO_OR_BUSY)
        )

        for ((errorCode, isOffline, expectedKind) in cases) {
            val (kind, message) = AndroidSpeechService.classifySpeechError(
                error = errorCode,
                isOffline = isOffline
            )
            assertEquals("Unexpected kind for error=$errorCode offline=$isOffline", expectedKind, kind)
            assertTrue("Message must not be blank for error=$errorCode", message.isNotBlank())
            assertFalse(
                "Message must never contain emulator wording: $message",
                message.contains("emulator", ignoreCase = true)
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun offlineSpeechError11EmitsLocalizedBannerWithoutEmulatorWordAndOpensCommandTray() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val security = FakeSecurityController()
            val speech = FakeSpeechController()
            val vm = SimpbookViewModel(
                repository = FakeLedgerRepo(),
                voiceInterpreter = FakeVoiceInterpreter(),
                speechService = speech,
                securityManager = security,
                isDebugBuild = false
            )
            val collector = launch { vm.uiState.collect {} }
            runCurrent()

            for (appLang in AppLanguage.entries) {
                security.setLanguage(appLang)
                advanceUntilIdle()
                val sharedLang = appLang.toShared()
                val beforeReqId = vm.uiState.value.commandTrayOpenRequestId

                speech.emitError(
                    SpeechListenState.Error(
                        reason = "Speech recognition unavailable offline.",
                        kind = SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE,
                        errorCode = SpeechRecognizer.ERROR_SERVER_DISCONNECTED
                    )
                )
                advanceUntilIdle()

                val banner = vm.uiState.value.assistantBanner
                assertNotNull(banner)
                assertEquals(LedgerStrings.speechOfflineTitle(sharedLang), banner!!.title)
                assertEquals(LedgerStrings.speechOfflineBody(sharedLang), banner.body)
                assertFalse(
                    "Speech banner must NEVER claim device is an emulator",
                    banner.title.contains("emulator", ignoreCase = true) ||
                        banner.body.contains("emulator", ignoreCase = true)
                )
                assertEquals(
                    "Offline speech error must auto-open typed command tray",
                    beforeReqId + 1,
                    vm.uiState.value.commandTrayOpenRequestId
                )
                speech.resetState()
                advanceUntilIdle()
            }

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pinUnlockAndSettingsMessagesAreLocalizedInHindiAndTelugu() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val security = FakeSecurityController()
            val vm = SimpbookViewModel(
                repository = FakeLedgerRepo(),
                voiceInterpreter = FakeVoiceInterpreter(),
                speechService = FakeSpeechController(),
                securityManager = security,
                isDebugBuild = false
            )
            val collector = launch { vm.uiState.collect {} }
            runCurrent()

            for (appLang in listOf(AppLanguage.HINDI, AppLanguage.TELUGU)) {
                security.setLanguage(appLang)
                advanceUntilIdle()
                val sharedLang = appLang.toShared()

                var capturedError: String? = null
                security.nextPinResult = PinVerificationResult.InvalidPin(
                    failedAttempts = 2,
                    remainingAttemptsBeforeLockout = 3
                )
                vm.unlockWithPin("9999") { capturedError = it }
                advanceUntilIdle()
                assertEquals(LedgerStrings.pinIncorrectAttemptsError(3, sharedLang), capturedError)

                security.nextPinResult = PinVerificationResult.LockedOut(
                    lockoutUntilEpochMs = 45_000L,
                    remainingSeconds = 45L
                )
                vm.unlockWithPin("9999") { capturedError = it }
                advanceUntilIdle()
                assertEquals(LedgerStrings.pinLockedOutError("45s", sharedLang), capturedError)

                vm.configureMerchantPin("1234", "Test Store")
                advanceUntilIdle()
                assertEquals(LedgerStrings.pinEnabledBannerTitle(sharedLang), vm.uiState.value.assistantBanner?.title)

                vm.disableMerchantPin()
                advanceUntilIdle()
                assertEquals(LedgerStrings.pinDisabledBannerTitle(sharedLang), vm.uiState.value.assistantBanner?.title)
            }

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class FakeLedgerRepo : LedgerRepository {
        private val accounts = MutableStateFlow(
            listOf(
                LedgerAccount(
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
            )
        )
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

    private class FakeVoiceInterpreter : VoiceIntentInterpreter {
        override suspend fun interpretVoiceCommand(
            transcript: String,
            existingAccounts: List<LedgerAccount>,
            currentAccount: LedgerAccount?,
            language: AppLanguage,
            nowEpochMs: Long
        ): VoiceInterpretationResult = VoiceInterpretationResult.ClarificationNeeded(
            rawTranscript = transcript,
            questionToAskUser = "Clarify: $transcript"
        )
    }

    private class FakeSpeechController : SpeechController {
        private val state = MutableStateFlow<SpeechListenState>(SpeechListenState.Idle)
        override val listenState: StateFlow<SpeechListenState> = state.asStateFlow()
        fun emitError(error: SpeechListenState.Error) {
            state.value = error
        }
        override fun setTtsLanguage(language: AppLanguage) {}
        override fun speakConfirmation(message: String, language: AppLanguage, enabled: Boolean) {}
        override fun startListening(language: AppLanguage) {}
        override fun stopListening() {}
        override fun resetState() {
            state.value = SpeechListenState.Idle
        }
        override fun shutdown() {}
    }

    private class FakeSecurityController : MerchantSecurityController {
        private val languageFlow = MutableStateFlow(AppLanguage.ENGLISH)
        private val shopFlow = MutableStateFlow("Test Store")
        private val pinEnabledFlow = MutableStateFlow(false)
        private val voiceFlow = MutableStateFlow(true)
        private val micRequestedFlow = MutableStateFlow(false)

        var nextPinResult: PinVerificationResult = PinVerificationResult.Success

        override val selectedLanguageFlow: Flow<AppLanguage> = languageFlow
        override val shopNameFlow: Flow<String> = shopFlow
        override val isPinEnabledFlow: Flow<Boolean> = pinEnabledFlow
        override val isVoiceResponseEnabledFlow: Flow<Boolean> = voiceFlow
        override val hasRequestedMicPermissionFlow: Flow<Boolean> = micRequestedFlow

        override suspend fun setLanguage(language: AppLanguage) {
            languageFlow.value = language
        }
        override suspend fun setShopName(shopName: String) {
            shopFlow.value = shopName
        }
        override suspend fun setVoiceResponseEnabled(enabled: Boolean) {
            voiceFlow.value = enabled
        }
        override suspend fun markMicPermissionRequested() {
            micRequestedFlow.value = true
        }
        override suspend fun configurePin(pin: String): Result<Unit> {
            pinEnabledFlow.value = true
            return Result.success(Unit)
        }
        override suspend fun disablePin() {
            pinEnabledFlow.value = false
        }
        override suspend fun verifyPinDetailed(enteredPin: String): PinVerificationResult = nextPinResult
        override suspend fun verifyPin(enteredPin: String): Boolean =
            nextPinResult == PinVerificationResult.Success
    }
}
