package com.example

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.local.SimpbookDatabase
import com.example.core.data.repository.LedgerRepositoryImpl
import com.example.core.data.security.MerchantSecurityController
import com.example.core.data.sync.CloudAuthManager
import com.example.core.data.sync.RoomSyncMetadataStore
import com.example.core.platform.speech.SpeechController
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.adapter.SimpbookUiStateMapper
import com.example.ui.viewmodel.CloudAuthFlowStep
import com.example.ui.viewmodel.CloudAuthNoticeType
import com.example.ui.viewmodel.NotebookOverlay
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.composeapp.components.CloudAuthOverlay
import com.shivapeddi.simpbook.composeapp.components.MerchantSettingsOverlay
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme
import com.shivapeddi.simpbook.composeapp.ledger.CloudAccountUiState
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthNoticeKind
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStatusKind
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStep
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCloudSyncState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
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
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionReadResult
import com.shivapeddi.simpbook.core.domain.sync.CloudSessionStore
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.SyncBatchSummary
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-port")
class CloudAuthUiAndViewModelTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val baseEpochMs = System.currentTimeMillis()

    // -------------------------------------------------------------------------
    // 1. Email validation & OTP request success/failure/offline/unconfigured
    // -------------------------------------------------------------------------

    @Test
    fun emailValidationRejectsMalformedInputLocallyAndAdvancesOnValidOtpRequest() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val env = createFakeEnvironment()
            val collector = launch { env.viewModel.uiState.collect {} }
            advanceUntilIdle()

            env.viewModel.openCloudAuthFlow()
            advanceUntilIdle()
            assertEquals(NotebookOverlay.CloudAuthSheet, env.viewModel.uiState.value.activeOverlay)
            assertEquals(CloudAuthFlowStep.EMAIL_ENTRY, env.viewModel.uiState.value.cloudAuthFlow.step)

            // Invalid email -> rejected locally without calling provider
            env.viewModel.requestCloudEmailOtp("not-an-email")
            advanceUntilIdle()
            assertEquals(0, env.authProvider.sendOtpCalls.get())
            assertEquals(CloudAuthNoticeType.INVALID_EMAIL, env.viewModel.uiState.value.cloudAuthFlow.noticeType)
            assertEquals(CloudAuthFlowStep.EMAIL_ENTRY, env.viewModel.uiState.value.cloudAuthFlow.step)

            // Blank email -> rejected locally
            env.viewModel.requestCloudEmailOtp("   ")
            advanceUntilIdle()
            assertEquals(0, env.authProvider.sendOtpCalls.get())

            // Valid email with whitespace & uppercase -> normalized, provider called, advances to OTP step
            env.viewModel.requestCloudEmailOtp("  Owner@Simpbook.IN  ")
            advanceUntilIdle()
            assertEquals(1, env.authProvider.sendOtpCalls.get())
            assertEquals("owner@simpbook.in", env.authProvider.lastOtpEmail)
            assertEquals(CloudAuthFlowStep.OTP_VERIFICATION, env.viewModel.uiState.value.cloudAuthFlow.step)
            assertEquals(CloudAuthNoticeType.OTP_SENT, env.viewModel.uiState.value.cloudAuthFlow.noticeType)
            assertFalse(env.viewModel.uiState.value.cloudAuthFlow.isNoticeError)

            // Offline failure on resend -> surfaces OFFLINE_NETWORK cleanly
            env.authProvider.sendOtpResult = Result.failure(CloudAuthException(CloudAuthError.NetworkFailure, "Network unavailable"))
            env.viewModel.requestCloudEmailOtp("owner@simpbook.in")
            advanceUntilIdle()
            assertEquals(CloudAuthNoticeType.OFFLINE_NETWORK, env.viewModel.uiState.value.cloudAuthFlow.noticeType)
            assertTrue(env.viewModel.uiState.value.cloudAuthFlow.isNoticeError)
            assertTrue(env.viewModel.uiState.value.isCloudOffline)

            // Edit email navigates back without network call
            env.viewModel.editCloudAuthEmail()
            advanceUntilIdle()
            assertEquals(CloudAuthFlowStep.EMAIL_ENTRY, env.viewModel.uiState.value.cloudAuthFlow.step)
            assertEquals(CloudAuthNoticeType.NONE, env.viewModel.uiState.value.cloudAuthFlow.noticeType)

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun unconfiguredCloudBackendSurfacesNotConfiguredGracefullyWithoutCrashing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val repo = FakeLedgerRepo()
            val vm = SimpbookViewModel(
                repository = repo,
                voiceInterpreter = FakeVoice(),
                speechService = FakeSpeech(),
                securityManager = FakeSecurity(),
                isDebugBuild = true,
                cloudAuthManager = null
            )
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            val mapped = SimpbookUiStateMapper.mapToSharedUiState(vm.uiState.value)
            assertEquals(CloudAuthStatusKind.NOT_CONFIGURED, mapped.cloudAccount.statusKind)
            assertFalse(mapped.cloudAccount.isBackendConfigured)
            assertFalse(mapped.cloudAccount.isSyncAvailable)

            vm.openCloudAuthFlow()
            vm.requestCloudEmailOtp("merchant@shop.com")
            advanceUntilIdle()
            assertEquals(CloudAuthNoticeType.NOT_CONFIGURED, vm.uiState.value.cloudAuthFlow.noticeType)

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    // -------------------------------------------------------------------------
    // 2. OTP verification validation, failures, and zero OTP persistence in UI state
    // -------------------------------------------------------------------------

    @Test
    fun otpVerificationValidatesSixDigitsHandlesErrorsAndNeverStoresOtpInState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val env = createFakeEnvironment()
            val collector = launch { env.viewModel.uiState.collect {} }
            advanceUntilIdle()

            env.viewModel.openCloudAuthFlow()
            env.viewModel.requestCloudEmailOtp("merchant@shop.com")
            advanceUntilIdle()

            // Short / non-numeric OTP rejected locally with 0 provider calls
            env.viewModel.verifyCloudEmailOtp("12345")
            env.viewModel.verifyCloudEmailOtp("12ab56")
            advanceUntilIdle()
            assertEquals(0, env.authProvider.verifyOtpCalls.get())
            assertEquals(CloudAuthNoticeType.INVALID_OR_EXPIRED_OTP, env.viewModel.uiState.value.cloudAuthFlow.noticeType)

            // Provider rejects invalid/expired OTP
            val testOtp = "987654"
            env.authProvider.verifyOtpResult = Result.failure(CloudAuthException(CloudAuthError.InvalidOtp, "Invalid OTP"))
            env.viewModel.verifyCloudEmailOtp(testOtp)
            advanceUntilIdle()
            assertEquals(1, env.authProvider.verifyOtpCalls.get())
            assertEquals(CloudAuthNoticeType.INVALID_OR_EXPIRED_OTP, env.viewModel.uiState.value.cloudAuthFlow.noticeType)

            // Verify OTP value NEVER leaks into ViewModel UI state or mapped Compose UI state
            val rawStateDump = env.viewModel.uiState.value.toString()
            val mappedStateDump = SimpbookUiStateMapper.mapToSharedUiState(env.viewModel.uiState.value).toString()
            assertFalse("OTP must never appear in ViewModel state", rawStateDump.contains(testOtp))
            assertFalse("OTP must never appear in Compose UI state", mappedStateDump.contains(testOtp))

            // HTTP 403 -> classified as AUTHORIZATION_FAILED (not session expired)
            env.authProvider.verifyOtpResult = Result.failure(CloudAuthException(CloudAuthError.ServerError(403, "forbidden"), "Forbidden"))
            env.viewModel.verifyCloudEmailOtp("654321")
            advanceUntilIdle()
            assertEquals(CloudAuthNoticeType.AUTHORIZATION_FAILED, env.viewModel.uiState.value.cloudAuthFlow.noticeType)

            // Network offline during verification -> OFFLINE_NETWORK
            env.authProvider.verifyOtpResult = Result.failure(CloudAuthException(CloudAuthError.NetworkFailure, "Offline"))
            env.viewModel.verifyCloudEmailOtp("654321")
            advanceUntilIdle()
            assertEquals(CloudAuthNoticeType.OFFLINE_NETWORK, env.viewModel.uiState.value.cloudAuthFlow.noticeType)
            assertTrue(env.viewModel.uiState.value.isCloudOffline)

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Duplicate submission prevention across OTP send, OTP verify, bind confirm, and sign-out
    // -------------------------------------------------------------------------

    @Test
    fun duplicateSubmissionsAreBlockedWhileAuthRequestsAreInFlight() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val env = createFakeEnvironment()
            val collector = launch { env.viewModel.uiState.collect {} }
            advanceUntilIdle()

            // A) Duplicate Send OTP prevention
            val sendGate = CompletableDeferred<Unit>()
            env.authProvider.sendOtpGate = sendGate
            env.viewModel.openCloudAuthFlow()
            env.viewModel.requestCloudEmailOtp("merchant@shop.com")
            runCurrent()
            assertTrue(env.viewModel.uiState.value.cloudAuthFlow.isRequestingOtp)

            // Rapid second tap while in flight -> ignored
            env.viewModel.requestCloudEmailOtp("merchant@shop.com")
            runCurrent()
            assertEquals(1, env.authProvider.sendOtpCalls.get())

            sendGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(env.viewModel.uiState.value.cloudAuthFlow.isRequestingOtp)
            assertEquals(CloudAuthFlowStep.OTP_VERIFICATION, env.viewModel.uiState.value.cloudAuthFlow.step)

            // B) Duplicate Verify OTP prevention
            val verifyGate = CompletableDeferred<Unit>()
            env.authProvider.verifyOtpGate = verifyGate
            env.viewModel.verifyCloudEmailOtp("123456")
            runCurrent()
            assertTrue(env.viewModel.uiState.value.cloudAuthFlow.isVerifyingOtp)

            env.viewModel.verifyCloudEmailOtp("123456")
            runCurrent()
            assertEquals(1, env.authProvider.verifyOtpCalls.get())

            verifyGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(env.viewModel.uiState.value.cloudAuthFlow.isVerifyingOtp)
            assertEquals(CloudAuthFlowStep.FIRST_BIND_CONFIRMATION, env.viewModel.uiState.value.cloudAuthFlow.step)

            // C) Duplicate Confirm First-Time Binding prevention
            val bindGate = CompletableDeferred<Unit>()
            env.metadataStore.bindGate = bindGate
            env.viewModel.confirmCloudFirstTimeBinding()
            runCurrent()
            assertTrue(env.viewModel.uiState.value.cloudAuthFlow.isConfirmingBinding)

            env.viewModel.confirmCloudFirstTimeBinding()
            runCurrent()
            assertEquals(1, env.metadataStore.bindCalls.get())

            bindGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(env.viewModel.uiState.value.cloudAuthFlow.isConfirmingBinding)
            assertEquals(CloudAuthNoticeType.LEDGER_BOUND, env.viewModel.uiState.value.cloudAuthFlow.noticeType)

            // D) Duplicate Sign-Out prevention
            val signOutGate = CompletableDeferred<Unit>()
            env.authProvider.signOutGate = signOutGate
            env.viewModel.signOutCloudSync()
            runCurrent()
            assertTrue(env.viewModel.uiState.value.cloudAuthFlow.isSigningOut)

            env.viewModel.signOutCloudSync()
            runCurrent()
            assertEquals(1, env.authProvider.signOutCalls.get())

            signOutGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(env.viewModel.uiState.value.cloudAuthFlow.isSigningOut)
            assertEquals(CloudAuthNoticeType.SIGN_OUT_COMPLETED, env.viewModel.uiState.value.cloudAuthFlow.noticeType)

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    // -------------------------------------------------------------------------
    // 4. First-time ledger binding confirmation AND cancellation
    // -------------------------------------------------------------------------

    @Test
    fun firstTimeBindingRequiresExplicitConfirmationAndCancellationMutatesNothing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val env = createFakeEnvironment()
            val collector = launch { env.viewModel.uiState.collect {} }
            advanceUntilIdle()

            env.viewModel.openCloudAuthFlow()
            env.viewModel.requestCloudEmailOtp("shop@owner.in")
            advanceUntilIdle()
            env.viewModel.verifyCloudEmailOtp("123456")
            advanceUntilIdle()

            // Unbound ledger MUST pause at RequiresFirstBindConfirmation and NOT auto-bind!
            assertEquals(0, env.metadataStore.bindCalls.get())
            assertNull(env.metadataStore.metadata.linkedMerchantId)
            assertTrue(env.authManager.ownershipState.value is MerchantOwnershipState.RequiresFirstBindConfirmation)
            assertEquals(CloudAuthFlowStep.FIRST_BIND_CONFIRMATION, env.viewModel.uiState.value.cloudAuthFlow.step)

            val awaitingUi = SimpbookUiStateMapper.mapToSharedUiState(env.viewModel.uiState.value)
            assertEquals(CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION, awaitingUi.cloudAccount.statusKind)
            assertFalse(awaitingUi.cloudAccount.isLedgerBound)
            assertFalse(awaitingUi.cloudAccount.isSyncAvailable)

            // Cancel -> closes modal to Settings without binding or mutating metadata
            env.viewModel.cancelCloudFirstTimeBinding()
            advanceUntilIdle()
            assertEquals(0, env.metadataStore.bindCalls.get())
            assertNull(env.metadataStore.metadata.linkedMerchantId)
            assertEquals(NotebookOverlay.PinSettingsSheet, env.viewModel.uiState.value.activeOverlay)
            assertTrue(env.authManager.ownershipState.value is MerchantOwnershipState.RequiresFirstBindConfirmation)

            // Re-open Cloud Auth -> resumes directly on FIRST_BIND_CONFIRMATION step
            env.viewModel.openCloudAuthFlow()
            advanceUntilIdle()
            assertEquals(CloudAuthFlowStep.FIRST_BIND_CONFIRMATION, env.viewModel.uiState.value.cloudAuthFlow.step)

            // Explicit user confirmation -> calls bindFirstMerchant and transitions to BOUND_AND_READY
            env.viewModel.confirmCloudFirstTimeBinding()
            advanceUntilIdle()
            assertEquals(1, env.metadataStore.bindCalls.get())
            assertEquals("merchant_1", env.metadataStore.metadata.linkedMerchantId)
            assertTrue(env.authManager.ownershipState.value is MerchantOwnershipState.VerifiedMatch)

            env.repo.syncMetaFlow.value = env.metadataStore.metadata
            advanceUntilIdle()
            val boundUi = SimpbookUiStateMapper.mapToSharedUiState(env.viewModel.uiState.value)
            assertEquals(CloudAuthStatusKind.BOUND_AND_READY, boundUi.cloudAccount.statusKind)
            assertTrue(boundUi.cloudAccount.isSignedIn)
            assertTrue(boundUi.cloudAccount.isLedgerBound)
            assertTrue(boundUi.cloudAccount.isSyncAvailable)
            assertEquals("shop@owner.in", boundUi.cloudAccount.authenticatedEmail)
            assertEquals(CloudAuthNoticeKind.LEDGER_BOUND, boundUi.cloudAccount.noticeKind)

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    // -------------------------------------------------------------------------
    // 5. Merchant mismatch, merchant inactive, session expiry & never showing SYNCED when blocked
    // -------------------------------------------------------------------------

    @Test
    fun merchantMismatchInactiveAndSessionExpiryBlockSyncAndNeverReportSynced() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val env = createFakeEnvironment(
                initialMetadata = SyncMetadata(
                    linkedMerchantId = "merchant_original",
                    lastPullSyncSeq = 9L,
                    lastPullEpochMs = baseEpochMs
                )
            )
            // Seed a verified SYNCED receipt so we prove auth/ownership blocks override historical receipts
            env.repo.syncQueueFlow.value = listOf(
                SyncQueueEntry(
                    id = "sq_hist",
                    entityType = "ACCOUNT",
                    entityId = "acc_1",
                    idempotencyKey = "acc_1",
                    payloadJson = "{}",
                    status = SyncStatus.SYNCED,
                    retryCount = 0,
                    lastAttemptEpochMs = baseEpochMs,
                    createdAtEpochMs = baseEpochMs,
                    serverReceiptId = "11111111-1111-4111-8111-111111111111"
                )
            )
            // Bootstrap returns DIFFERENT merchant_id (matching authenticated userId) -> triggers MerchantMismatch
            env.authProvider.userId = "merchant_other"
            env.bootstrapProvider.profile = VerifiedMerchantProfile(
                merchantId = "merchant_other",
                shopName = "Other Shop",
                preferredLanguage = "ENGLISH",
                accountStatus = MerchantAccountStatus.ACTIVE,
                lastSyncSeq = 0L
            )

            val collector = launch { env.viewModel.uiState.collect {} }
            advanceUntilIdle()

            env.viewModel.openCloudAuthFlow()
            env.viewModel.requestCloudEmailOtp("other@shop.in")
            advanceUntilIdle()
            env.viewModel.verifyCloudEmailOtp("123456")
            advanceUntilIdle()
            env.repo.syncMetaFlow.value = env.metadataStore.metadata
            advanceUntilIdle()

            val mismatchMapped = SimpbookUiStateMapper.mapToSharedUiState(env.viewModel.uiState.value)
            assertEquals(CloudAuthStatusKind.MERCHANT_MISMATCH, mismatchMapped.cloudAccount.statusKind)
            assertTrue(mismatchMapped.cloudAccount.isSyncBlocked)
            assertFalse(mismatchMapped.cloudAccount.isSyncAvailable)
            assertFalse(env.viewModel.uiState.value.hasVerifiedCloudSyncEvidence)
            assertEquals(
                "Blocked mismatch must NEVER render SYNCED",
                LedgerCloudSyncState.PENDING,
                mismatchMapped.cloudSyncState
            )

            // Sign out, then verify session expiry during sync never reports SYNCED
            env.viewModel.signOutCloudSync()
            advanceUntilIdle()
            env.metadataStore.metadata = SyncMetadata(
                linkedMerchantId = "merchant_original",
                lastPullSyncSeq = 9L,
                lastPullEpochMs = baseEpochMs,
                syncBlockedReason = null
            )
            env.repo.syncMetaFlow.value = env.metadataStore.metadata
            env.repo.nextPushSummary = SyncBatchSummary(
                backendConfigured = true,
                isOffline = false,
                attemptedCount = 1,
                acknowledgedCount = 0,
                duplicateAcknowledgedCount = 0,
                failedRetryableCount = 1,
                remainingPendingCount = 1,
                lastFailureReason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                message = "Session expired"
            )
            env.viewModel.triggerSyncNow()
            advanceUntilIdle()

            val expiredMapped = SimpbookUiStateMapper.mapToSharedUiState(env.viewModel.uiState.value)
            assertEquals(CloudAuthStatusKind.SESSION_EXPIRED, expiredMapped.cloudAccount.statusKind)
            assertFalse(env.viewModel.uiState.value.hasVerifiedCloudSyncEvidence)
            assertEquals(LedgerCloudSyncState.PENDING, expiredMapped.cloudSyncState)

            // Verify inactive merchant status also blocks SYNCED
            env.authProvider.userId = "merchant_original"
            env.bootstrapProvider.profile = VerifiedMerchantProfile(
                merchantId = "merchant_original",
                shopName = "Original Shop",
                preferredLanguage = "ENGLISH",
                accountStatus = MerchantAccountStatus.PENDING_DELETION,
                lastSyncSeq = 9L
            )
            env.viewModel.openCloudAuthFlow()
            env.viewModel.requestCloudEmailOtp("orig@shop.in")
            advanceUntilIdle()
            env.viewModel.verifyCloudEmailOtp("123456")
            advanceUntilIdle()
            env.repo.syncMetaFlow.value = env.metadataStore.metadata
            advanceUntilIdle()

            val inactiveMapped = SimpbookUiStateMapper.mapToSharedUiState(env.viewModel.uiState.value)
            assertEquals(CloudAuthStatusKind.MERCHANT_INACTIVE, inactiveMapped.cloudAccount.statusKind)
            assertTrue(inactiveMapped.cloudAccount.isSyncBlocked)
            assertFalse(env.viewModel.uiState.value.hasVerifiedCloudSyncEvidence)
            assertEquals(LedgerCloudSyncState.PENDING, inactiveMapped.cloudSyncState)

            collector.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }

    // -------------------------------------------------------------------------
    // 6. Real Room Database Preservation on Sign-Out (Success AND Remote Failure)
    // -------------------------------------------------------------------------

    @Test
    fun signOutClearsSessionEvenOnRemoteRevocationFailureWhilePreservingAllRoomData() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SimpbookDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCoroutineContext(dispatcher)
            .build()
        try {
            val dao = db.simpbookDao()
            val syncMetadataStore = RoomSyncMetadataStore(dao)
            val repository = LedgerRepositoryImpl(dao = dao, clock = { baseEpochMs })

            // Create real financial records in Room v3
            val createdAccount = repository.createAccount(
                name = "Ramesh Traders",
                phoneNumber = "9876543210",
                accountType = AccountType.CUSTOMER,
                openingBalancePaise = 15_000L,
                villageOrNotes = "Main Bazaar"
            ).getOrThrow()

            repository.recordConfirmedTransaction(
                accountId = createdAccount.id,
                idempotencyKey = "tx_key_signout_1",
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 50_000L,
                itemDescription = "Wheat sacks",
                transactionDateEpochMs = baseEpochMs + 1_000L,
                isBackdated = false,
                voiceTranscript = null
            ).getOrThrow()

            val sessionStore = InMemorySessionStore()
            val authProvider = FakeCloudAuthProvider(baseEpochMs)
            val bootstrapProvider = FakeBootstrapProvider()
            val authManager = CloudAuthManager(
                sessionStore = sessionStore,
                authProvider = authProvider,
                bootstrapProvider = bootstrapProvider,
                syncMetadataStore = syncMetadataStore
            )

            val vm = SimpbookViewModel(
                repository = repository,
                voiceInterpreter = FakeVoice(),
                speechService = FakeSpeech(),
                securityManager = FakeSecurity(),
                isDebugBuild = true,
                cloudAuthManager = authManager
            )
            val collector = launch { vm.uiState.collect {} }
            advanceUntilIdle()

            // Sign in and bind local ledger to merchant_1
            vm.openCloudAuthFlow()
            vm.requestCloudEmailOtp("merchant@bahi.in")
            advanceUntilIdle()
            vm.verifyCloudEmailOtp("123456")
            advanceUntilIdle()
            vm.confirmCloudFirstTimeBinding()
            advanceUntilIdle()

            assertNotNull("Session must be saved before sign-out", sessionStore.savedSession)
            assertEquals("merchant_1", syncMetadataStore.getSyncMetadata().linkedMerchantId)

            val accountsBefore = repository.observeAllAccounts().first()
            val transactionsBefore = repository.observeAllTransactions().first()
            val auditsBefore = repository.observeAuditLogsForAccount(createdAccount.id).first()
            val queueBefore = repository.observeSyncQueue().first()
            assertEquals(1, accountsBefore.size)
            assertEquals(1, transactionsBefore.size)
            assertTrue(auditsBefore.isNotEmpty())
            assertTrue(queueBefore.size >= 2)

            // Simulate remote revocation failure (network error) during sign-out
            authProvider.signOutResult = Result.failure(CloudAuthException(CloudAuthError.NetworkFailure, "Network unavailable"))
            vm.signOutCloudSync()
            advanceUntilIdle()

            // Local session MUST be cleared and UI must show Signed Out + success notice
            assertNull("Local session MUST be cleared even when remote sign-out fails", sessionStore.savedSession)
            assertEquals(MerchantOwnershipState.Unauthenticated, authManager.ownershipState.value)
            assertEquals(CloudAuthNoticeType.SIGN_OUT_COMPLETED, vm.uiState.value.cloudAuthFlow.noticeType)

            // ALL local financial records AND linkedMerchantId MUST remain 100% preserved in Room!
            assertEquals(accountsBefore, repository.observeAllAccounts().first())
            assertEquals(transactionsBefore, repository.observeAllTransactions().first())
            assertEquals(auditsBefore, repository.observeAuditLogsForAccount(createdAccount.id).first())
            assertEquals(queueBefore, repository.observeSyncQueue().first())
            assertEquals(
                "linkedMerchantId must be preserved across sign-out for mismatch protection",
                "merchant_1",
                syncMetadataStore.getSyncMetadata().linkedMerchantId
            )

            collector.cancel()
        } finally {
            db.close()
            Dispatchers.resetMain()
        }
    }

    // -------------------------------------------------------------------------
    // 7. Compose UI Rendering & Interactions (Settings, Light/Dark, EN/HI/TE, Auth Modal, Sign-Out Dialog)
    // -------------------------------------------------------------------------

    @Test
    fun settingsCloudAccountSectionRendersStatesAcrossLightDarkThemesAndLanguagesAndConfirmsSignOut() {
        val darkThemeState = mutableStateOf(false)
        val languageState = mutableStateOf(LedgerLanguage.ENGLISH)
        val cloudState = mutableStateOf(
            CloudAccountUiState(
                isBackendConfigured = true,
                statusKind = CloudAuthStatusKind.BOUND_AND_READY,
                isSignedIn = true,
                authenticatedEmail = "owner@simpbook.in",
                isLedgerBound = true,
                isSyncAvailable = true,
                isSyncBlocked = false,
                formattedLastSyncTime = "06 Dec 2026, 13:05"
            )
        )
        var signOutConfirmedCount = 0
        var openAuthCount = 0

        composeRule.setContent {
            SimpbookDesignTheme(darkTheme = darkThemeState.value) {
                MerchantSettingsOverlay(
                    shopName = "Simpbook Mart",
                    isPinEnabled = false,
                    isVoiceResponseEnabled = true,
                    language = languageState.value,
                    cloudAccount = cloudState.value,
                    onSaveSettings = { _, _ -> },
                    onDisablePin = {},
                    onLockNow = {},
                    onToggleVoiceResponse = {},
                    onOpenCloudAuth = { openAuthCount++ },
                    onRetryCloudVerification = {},
                    onSignOutCloud = { signOutConfirmedCount++ },
                    onDismissCloudAuthNotice = {},
                    onDismiss = {}
                )
            }
        }

        // Bound & Ready in Light mode (English)
        composeRule.onNodeWithTag("cloud_account_status_badge")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(CloudAuthStrings.statusBadgeLabel(CloudAuthStatusKind.BOUND_AND_READY, LedgerLanguage.ENGLISH))
        composeRule.onNodeWithTag("cloud_account_email_value")
            .performScrollTo()
            .assertTextContains("owner@simpbook.in")
        composeRule.onNodeWithTag("cloud_account_last_sync_value")
            .performScrollTo()
            .assertTextContains("06 Dec 2026, 13:05")

        // Tap Sign Out -> Confirmation dialog appears -> Cancel preserves session
        composeRule.onNodeWithTag("cloud_sign_out_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cloud_sign_out_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("cloud_sign_out_cancel_button").performClick()
        composeRule.waitForIdle()
        assertEquals(0, signOutConfirmedCount)

        // Tap Sign Out again -> Confirm invokes callback
        composeRule.onNodeWithTag("cloud_sign_out_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cloud_sign_out_confirm_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, signOutConfirmedCount)

        // Switch to Dark Theme + Hindi + Merchant Mismatch warning state
        darkThemeState.value = true
        languageState.value = LedgerLanguage.HINDI
        cloudState.value = CloudAccountUiState(
            isBackendConfigured = true,
            statusKind = CloudAuthStatusKind.MERCHANT_MISMATCH,
            isSignedIn = true,
            authenticatedEmail = "wrong@merchant.in",
            isLedgerBound = true,
            isSyncAvailable = false,
            isSyncBlocked = true
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cloud_account_status_badge")
            .performScrollTo()
            .assertTextContains(CloudAuthStrings.statusBadgeLabel(CloudAuthStatusKind.MERCHANT_MISMATCH, LedgerLanguage.HINDI))
        composeRule.onNodeWithTag("cloud_account_warning_card").performScrollTo().assertIsDisplayed()

        // Switch to Telugu + Signed Out -> Sign In button opens auth flow
        languageState.value = LedgerLanguage.TELUGU
        cloudState.value = CloudAccountUiState(
            isBackendConfigured = true,
            statusKind = CloudAuthStatusKind.SIGNED_OUT,
            isSignedIn = false,
            isLedgerBound = false,
            isSyncAvailable = false
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cloud_account_status_badge")
            .performScrollTo()
            .assertTextContains(CloudAuthStrings.statusBadgeLabel(CloudAuthStatusKind.SIGNED_OUT, LedgerLanguage.TELUGU))
        composeRule.onNodeWithTag("cloud_sign_in_button").performScrollTo().performClick()
        assertEquals(1, openAuthCount)
    }

    @Test
    fun cloudAuthOverlayHandlesEmailOtpFilteringAndFirstTimeBindingConfirmationActions() {
        val cloudState = mutableStateOf(
            CloudAccountUiState(
                isBackendConfigured = true,
                statusKind = CloudAuthStatusKind.SIGNED_OUT,
                step = CloudAuthStep.EMAIL_ENTRY
            )
        )
        var requestedEmail: String? = null
        var verifiedOtp: String? = null
        var editEmailClicked = 0
        var bindConfirmed = 0
        var bindCancelled = 0

        composeRule.setContent {
            SimpbookDesignTheme(darkTheme = true) {
                CloudAuthOverlay(
                    cloudAccount = cloudState.value,
                    language = LedgerLanguage.ENGLISH,
                    onRequestOtp = { requestedEmail = it },
                    onVerifyOtp = { verifiedOtp = it },
                    onEditEmail = { editEmailClicked++ },
                    onConfirmFirstTimeBinding = { bindConfirmed++ },
                    onCancelFirstTimeBinding = { bindCancelled++ },
                    onDismissNotice = {},
                    onDismiss = {}
                )
            }
        }

        // Step A: Email Entry
        composeRule.onNodeWithTag("cloud_auth_email_input").performTextInput("owner@shop.in")
        composeRule.onNodeWithTag("cloud_auth_send_otp_button").performClick()
        assertEquals("owner@shop.in", requestedEmail)

        // Step B: 6-Digit OTP Verification — filters non-digits & requires exactly 6 digits
        cloudState.value = cloudState.value.copy(
            step = CloudAuthStep.OTP_VERIFICATION,
            pendingOtpEmail = "owner@shop.in",
            noticeKind = CloudAuthNoticeKind.OTP_SENT
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cloud_auth_verify_otp_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("cloud_auth_otp_input").performTextInput("12a34")
        composeRule.waitForIdle()
        // Only 4 digits kept -> Verify still disabled
        composeRule.onNodeWithTag("cloud_auth_verify_otp_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("cloud_auth_otp_input").performTextInput("5699")
        composeRule.waitForIdle()
        // Truncated to 6 digits ("123456") -> Verify enabled
        composeRule.onNodeWithTag("cloud_auth_verify_otp_button").assertIsEnabled().performClick()
        assertEquals("123456", verifiedOtp)

        // Change Email button works
        composeRule.onNodeWithTag("cloud_auth_change_email_button").performClick()
        assertEquals(1, editEmailClicked)

        // Step C: First-Time Ledger Binding Confirmation
        cloudState.value = cloudState.value.copy(
            statusKind = CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION,
            step = CloudAuthStep.FIRST_BIND_CONFIRMATION,
            authenticatedEmail = "owner@shop.in",
            isSignedIn = true
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cloud_bind_confirm_step").assertIsDisplayed()
        composeRule.onNodeWithText(CloudAuthStrings.bindConfirmTitle(LedgerLanguage.ENGLISH)).assertIsDisplayed()
        composeRule.onNodeWithTag("cloud_bind_cancel_button").performClick()
        assertEquals(1, bindCancelled)
        composeRule.onNodeWithTag("cloud_bind_confirm_button").performClick()
        assertEquals(1, bindConfirmed)
    }

    // -------------------------------------------------------------------------
    // Test Doubles
    // -------------------------------------------------------------------------

    private data class FakeEnv(
        val repo: FakeLedgerRepo,
        val sessionStore: InMemorySessionStore,
        val authProvider: FakeCloudAuthProvider,
        val bootstrapProvider: FakeBootstrapProvider,
        val metadataStore: InMemoryMetadataStore,
        val authManager: CloudAuthManager,
        val viewModel: SimpbookViewModel
    )

    private fun createFakeEnvironment(initialMetadata: SyncMetadata = SyncMetadata()): FakeEnv {
        val repo = FakeLedgerRepo().apply { syncMetaFlow.value = initialMetadata }
        val sessionStore = InMemorySessionStore()
        val authProvider = FakeCloudAuthProvider(baseEpochMs)
        val bootstrapProvider = FakeBootstrapProvider()
        val metadataStore = InMemoryMetadataStore(initialMetadata)
        val authManager = CloudAuthManager(
            sessionStore = sessionStore,
            authProvider = authProvider,
            bootstrapProvider = bootstrapProvider,
            syncMetadataStore = metadataStore
        )
        val vm = SimpbookViewModel(
            repository = repo,
            voiceInterpreter = FakeVoice(),
            speechService = FakeSpeech(),
            securityManager = FakeSecurity(),
            isDebugBuild = true,
            cloudAuthManager = authManager
        )
        return FakeEnv(repo, sessionStore, authProvider, bootstrapProvider, metadataStore, authManager, vm)
    }

    private class InMemorySessionStore : CloudSessionStore {
        var savedSession: CloudAuthSession? = null
        override suspend fun readSession(): CloudSessionReadResult =
            savedSession?.let { CloudSessionReadResult.Present(it) } ?: CloudSessionReadResult.Empty
        override suspend fun saveSession(session: CloudAuthSession) {
            savedSession = session
        }
        override suspend fun clearSession() {
            savedSession = null
        }
    }

    private class FakeCloudAuthProvider(private val nowEpochMs: Long) : CloudAuthProvider {
        val sendOtpCalls = AtomicInteger(0)
        val verifyOtpCalls = AtomicInteger(0)
        val signOutCalls = AtomicInteger(0)
        var userId: String = "merchant_1"
        var lastOtpEmail: String? = null
        var sendOtpGate: CompletableDeferred<Unit>? = null
        var verifyOtpGate: CompletableDeferred<Unit>? = null
        var signOutGate: CompletableDeferred<Unit>? = null
        var sendOtpResult: Result<Unit> = Result.success(Unit)
        var verifyOtpResult: Result<CloudAuthSession>? = null
        var signOutResult: Result<Unit> = Result.success(Unit)

        override suspend fun sendEmailOtp(email: String): Result<Unit> {
            sendOtpCalls.incrementAndGet()
            lastOtpEmail = email
            sendOtpGate?.await()
            return sendOtpResult
        }

        override suspend fun verifyEmailOtp(email: String, otpCode: String): Result<CloudAuthSession> {
            verifyOtpCalls.incrementAndGet()
            verifyOtpGate?.await()
            return verifyOtpResult ?: Result.success(
                CloudAuthSession(
                    accessToken = "access_tok_valid",
                    refreshToken = "refresh_tok_valid",
                    userId = userId,
                    email = email,
                    expiresAtEpochMs = nowEpochMs + 3_600_000L
                )
            )
        }

        override suspend fun refreshSession(refreshToken: String): Result<CloudAuthSession> =
            Result.failure(CloudAuthException(CloudAuthError.SessionExpired, "Session expired"))

        override suspend fun signOut(accessToken: String): Result<Unit> {
            signOutCalls.incrementAndGet()
            signOutGate?.await()
            return signOutResult
        }
    }

    private class FakeBootstrapProvider : MerchantBootstrapProvider {
        var profile: VerifiedMerchantProfile = VerifiedMerchantProfile(
            merchantId = "merchant_1",
            shopName = "Test Store",
            preferredLanguage = "ENGLISH",
            accountStatus = MerchantAccountStatus.ACTIVE,
            lastSyncSeq = 0L
        )
        override suspend fun bootstrapMerchant(
            accessToken: String,
            shopName: String,
            preferredLanguage: String
        ): Result<VerifiedMerchantProfile> = Result.success(profile)
    }

    private class InMemoryMetadataStore(initial: SyncMetadata = SyncMetadata()) : SyncMetadataStore {
        var metadata: SyncMetadata = initial
        val bindCalls = AtomicInteger(0)
        var bindGate: CompletableDeferred<Unit>? = null

        override suspend fun getSyncMetadata(): SyncMetadata = metadata
        override suspend fun bindFirstMerchant(merchantId: String, accountStatus: String, verifiedEpochMs: Long) {
            bindCalls.incrementAndGet()
            bindGate?.await()
            metadata = metadata.copy(
                linkedMerchantId = merchantId,
                merchantAccountStatus = accountStatus,
                lastVerifiedEpochMs = verifiedEpochMs,
                syncBlockedReason = null
            )
        }
        override suspend fun updateVerifiedMerchantStatus(accountStatus: String, verifiedEpochMs: Long) {
            metadata = metadata.copy(
                merchantAccountStatus = accountStatus,
                lastVerifiedEpochMs = verifiedEpochMs
            )
        }
        override suspend fun markSyncBlocked(reason: String?) {
            metadata = metadata.copy(syncBlockedReason = reason)
        }
    }

    private class FakeLedgerRepo : LedgerRepository {
        val accountsFlow = MutableStateFlow<List<LedgerAccount>>(emptyList())
        val syncQueueFlow = MutableStateFlow<List<SyncQueueEntry>>(emptyList())
        val syncMetaFlow = MutableStateFlow(SyncMetadata())
        var nextPushSummary = SyncBatchSummary(
            backendConfigured = true,
            isOffline = false,
            attemptedCount = 0,
            acknowledgedCount = 0,
            duplicateAcknowledgedCount = 0,
            failedRetryableCount = 0,
            remainingPendingCount = 0,
            message = "Up to date"
        )
        override val isPullSyncConfigured: Boolean = false
        override fun observeAllAccounts(): Flow<List<LedgerAccount>> = accountsFlow
        override fun observeTransactionsForAccount(accountId: String): Flow<List<LedgerTransaction>> = MutableStateFlow(emptyList())
        override fun observeAllTransactions(): Flow<List<LedgerTransaction>> = MutableStateFlow(emptyList())
        override fun observeAuditLogsForAccount(accountId: String): Flow<List<AuditLogEntry>> = MutableStateFlow(emptyList())
        override fun observeSyncQueue(): Flow<List<SyncQueueEntry>> = syncQueueFlow
        override fun observeSyncMetadata(): Flow<SyncMetadata> = syncMetaFlow
        override suspend fun getAccountById(accountId: String): LedgerAccount? = null
        override suspend fun findAccountByNameFuzzy(query: String): LedgerAccount? = null
        override suspend fun createAccount(name: String, phoneNumber: String, accountType: AccountType, openingBalancePaise: Long, villageOrNotes: String): Result<LedgerAccount> = Result.failure(UnsupportedOperationException())
        override suspend fun recordConfirmedTransaction(accountId: String, idempotencyKey: String, type: TransactionType, amountPaise: Long, itemDescription: String, transactionDateEpochMs: Long, isBackdated: Boolean, voiceTranscript: String?): Result<LedgerTransaction> = Result.failure(UnsupportedOperationException())
        override suspend fun recordTransactionCorrection(originalTransactionId: String, newType: TransactionType, newAmountPaise: Long, newItemDescription: String, correctionReason: String): Result<LedgerTransaction> = Result.failure(UnsupportedOperationException())
        override suspend fun syncPendingQueue(): Result<SyncBatchSummary> = syncPendingQueue(SyncTriggerMode.MANUAL)
        override suspend fun syncPendingQueue(triggerMode: SyncTriggerMode): Result<SyncBatchSummary> = Result.success(nextPushSummary)
        override suspend fun pullCloudUpdates(): Result<SyncPullSummary> = Result.success(
            SyncPullSummary(backendConfigured = false, isOffline = false, message = "Not configured")
        )
        override suspend fun processPendingSyncQueue(): Result<Int> = Result.success(0)
        override suspend fun seedDevelopmentDemoData(isDebugBuild: Boolean): Result<Int> = Result.failure(UnsupportedOperationException())
    }

    private class FakeVoice : VoiceIntentInterpreter {
        override suspend fun interpretVoiceCommand(
            transcript: String,
            existingAccounts: List<LedgerAccount>,
            currentAccount: LedgerAccount?,
            language: AppLanguage,
            nowEpochMs: Long
        ) = VoiceInterpretationResult.ClarificationNeeded(transcript, "Clarify")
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
}
