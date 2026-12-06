package com.shivapeddi.simpbook.core.domain

import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncUploadRequest
import com.shivapeddi.simpbook.core.domain.sync.SyncConflictDetailCodec
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncStateMachine
import com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemoteSyncGateway
import com.shivapeddi.simpbook.core.domain.sync.VerifiedMerchantProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncStateMachineTest {

    private val validUuid = "11111111-1111-4111-8111-111111111111"

    private fun sampleRequest(
        attempt: Int = 1,
        entityType: String = "TRANSACTION"
    ) = RemoteSyncUploadRequest(
        queueEntryId = "sync_1",
        entityType = entityType,
        entityId = "tx_1001",
        idempotencyKey = "idem_1001",
        payloadJson = """{"id":"tx_1001","amountPaise":50000}""",
        attemptNumber = attempt,
        createdAtEpochMs = 1_760_000_000_000L
    )

    @Test
    fun validAcknowledgementTransitionsPendingAndFailedToSynced() {
        val request = sampleRequest(attempt = 2)
        val validAck = RemoteSyncAckResult.Acknowledged(
            entityId = "tx_1001",
            idempotencyKey = "idem_1001",
            serverReceiptId = validUuid,
            serverTimestampEpochMs = 1_760_000_050_000L,
            wasDuplicate = false,
            serverSyncSeq = 14L
        )

        val fromPending = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.PENDING,
            currentRetryCount = 0,
            result = validAck
        )
        assertEquals(SyncStatus.SYNCED, fromPending.newStatus)
        assertEquals(0, fromPending.newRetryCount)
        assertTrue(fromPending.shouldPersistUpdate)
        assertTrue(fromPending.wasAcknowledged)
        assertFalse(fromPending.wasDuplicateAck)
        assertFalse(fromPending.shouldHaltBatch)
        assertNull(fromPending.failureReason)

        val dupAck = validAck.copy(wasDuplicate = true)
        val fromFailed = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.FAILED,
            currentRetryCount = 1,
            result = dupAck
        )
        assertEquals(SyncStatus.SYNCED, fromFailed.newStatus)
        assertEquals(1, fromFailed.newRetryCount)
        assertTrue(fromFailed.wasAcknowledged)
        assertTrue(fromFailed.wasDuplicateAck)
    }

    @Test
    fun invalidOrMismatchedAcknowledgementNeverMarksSynced() {
        val request = sampleRequest()

        val invalidCases = listOf(
            RemoteSyncAckResult.Acknowledged(
                entityId = "tx_1001",
                idempotencyKey = "idem_1001",
                serverReceiptId = "   ", // Blank receipt
                serverTimestampEpochMs = 1_760_000_050_000L
            ),
            RemoteSyncAckResult.Acknowledged(
                entityId = "tx_1001",
                idempotencyKey = "idem_1001",
                serverReceiptId = "not-a-valid-uuid", // Non-UUID receipt
                serverTimestampEpochMs = 1_760_000_050_000L
            ),
            RemoteSyncAckResult.Acknowledged(
                entityId = "tx_WRONG",
                idempotencyKey = "idem_1001",
                serverReceiptId = validUuid,
                serverTimestampEpochMs = 1_760_000_050_000L
            ),
            RemoteSyncAckResult.Acknowledged(
                entityId = "tx_1001",
                idempotencyKey = "idem_WRONG",
                serverReceiptId = validUuid,
                serverTimestampEpochMs = 1_760_000_050_000L
            ),
            RemoteSyncAckResult.Acknowledged(
                entityId = "tx_1001",
                idempotencyKey = "idem_1001",
                serverReceiptId = validUuid,
                serverTimestampEpochMs = 0L // Invalid timestamp
            ),
            RemoteSyncAckResult.Acknowledged(
                entityId = "tx_1001",
                idempotencyKey = "idem_1001",
                serverReceiptId = validUuid,
                serverTimestampEpochMs = 1_760_000_050_000L,
                serverSyncSeq = 0L // Non-positive sync_seq
            )
        )

        for (badAck in invalidCases) {
            val transition = SyncStateMachine.evaluateOutcome(
                request = request,
                currentStatus = SyncStatus.PENDING,
                currentRetryCount = 0,
                result = badAck
            )
            assertEquals(SyncStatus.FAILED, transition.newStatus)
            assertEquals(1, transition.newRetryCount)
            assertTrue(transition.shouldPersistUpdate)
            assertFalse(transition.wasAcknowledged)
            assertEquals(SyncFailureReason.INVALID_ACKNOWLEDGEMENT, transition.failureReason)
        }

        // Account acknowledgement with invalid resolvedPageNumber < 1 must be rejected
        val accountRequest = sampleRequest(entityType = "ACCOUNT")
        val badPageAck = RemoteSyncAckResult.Acknowledged(
            entityId = "tx_1001",
            idempotencyKey = "idem_1001",
            serverReceiptId = validUuid,
            serverTimestampEpochMs = 1_760_000_050_000L,
            serverSyncSeq = 1L,
            resolvedPageNumber = 0
        )
        assertFalse(badPageAck.isValidFor(accountRequest))
    }

    @Test
    fun offlineAndUnconfiguredNeverMarkSyncedAndPreservePendingOrFailedState() {
        val request = sampleRequest()
        val gateway = UnconfiguredRemoteSyncGateway()
        assertFalse(gateway.isConfigured)

        val unconfiguredFromPending = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.PENDING,
            currentRetryCount = 0,
            result = RemoteSyncAckResult.BackendNotConfigured()
        )
        assertEquals(SyncStatus.PENDING, unconfiguredFromPending.newStatus)
        assertEquals(0, unconfiguredFromPending.newRetryCount)
        assertFalse(unconfiguredFromPending.shouldPersistUpdate)
        assertTrue(unconfiguredFromPending.shouldHaltBatch)
        assertFalse(unconfiguredFromPending.wasAcknowledged)

        val offlineFromFailed = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.FAILED,
            currentRetryCount = 2,
            result = RemoteSyncAckResult.Offline()
        )
        assertEquals(SyncStatus.FAILED, offlineFromFailed.newStatus)
        assertEquals(2, offlineFromFailed.newRetryCount)
        assertFalse(offlineFromFailed.shouldPersistUpdate)
        assertTrue(offlineFromFailed.shouldHaltBatch)
        assertEquals(SyncFailureReason.OFFLINE_OR_NETWORK, offlineFromFailed.failureReason)
    }

    @Test
    fun retryableFailuresIncrementRetryCountAndHaltOnTimeoutAuthForbiddenOrInactiveMerchant() {
        val request = sampleRequest()

        val timeoutTransition = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.PENDING,
            currentRetryCount = 0,
            result = RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.TIMEOUT,
                message = "Request timed out"
            )
        )
        assertEquals(SyncStatus.FAILED, timeoutTransition.newStatus)
        assertEquals(1, timeoutTransition.newRetryCount)
        assertTrue(timeoutTransition.shouldPersistUpdate)
        assertTrue(timeoutTransition.shouldHaltBatch)
        assertEquals(SyncFailureReason.TIMEOUT, timeoutTransition.failureReason)

        val forbiddenTransition = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.PENDING,
            currentRetryCount = 0,
            result = RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.AUTHORIZATION_FORBIDDEN,
                message = "HTTP 403 Forbidden"
            )
        )
        assertEquals(SyncStatus.FAILED, forbiddenTransition.newStatus)
        assertEquals(1, forbiddenTransition.newRetryCount)
        assertTrue(forbiddenTransition.shouldHaltBatch)
        assertEquals(SyncFailureReason.AUTHORIZATION_FORBIDDEN, forbiddenTransition.failureReason)

        val clockSkewTransition = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.PENDING,
            currentRetryCount = 0,
            result = RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.CLOCK_SKEW,
                message = "INVALID_TRANSACTION_DATE"
            )
        )
        assertEquals(SyncStatus.FAILED, clockSkewTransition.newStatus)
        assertEquals(1, clockSkewTransition.newRetryCount)
        assertFalse(clockSkewTransition.shouldHaltBatch)
        assertEquals(SyncFailureReason.CLOCK_SKEW, clockSkewTransition.failureReason)

        val authTransition = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.FAILED,
            currentRetryCount = 1,
            result = RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.AUTHENTICATION_REQUIRED,
                message = "HTTP 401 Unauthorized"
            )
        )
        assertEquals(SyncStatus.FAILED, authTransition.newStatus)
        assertEquals(2, authTransition.newRetryCount)
        assertTrue(authTransition.shouldPersistUpdate)
        assertTrue(authTransition.shouldHaltBatch)
        assertEquals(SyncFailureReason.AUTHENTICATION_REQUIRED, authTransition.failureReason)

        val inactiveTransition = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.PENDING,
            currentRetryCount = 0,
            result = RemoteSyncAckResult.RetryableFailure(
                reason = SyncFailureReason.MERCHANT_NOT_ACTIVE,
                message = "Merchant account is PENDING_DELETION"
            )
        )
        assertEquals(SyncStatus.FAILED, inactiveTransition.newStatus)
        assertTrue(inactiveTransition.shouldHaltBatch)
        assertEquals(SyncFailureReason.MERCHANT_NOT_ACTIVE, inactiveTransition.failureReason)
    }

    @Test
    fun permanentConflictQuarantinesItemAndConflictCodecRoundTripsWinningCorrectionId() {
        val request = sampleRequest()

        val conflict = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.PENDING,
            currentRetryCount = 0,
            result = RemoteSyncAckResult.PermanentConflict(
                errorCode = "40901",
                message = "CONFLICT_ALREADY_CORRECTED",
                detail = "tx_corr_remote_winner_99"
            )
        )
        assertEquals(SyncStatus.CONFLICT, conflict.newStatus)
        assertEquals(1, conflict.newRetryCount)
        assertTrue(conflict.shouldPersistUpdate)
        assertFalse(conflict.shouldHaltBatch)
        assertFalse(conflict.wasAcknowledged)
        assertEquals(SyncFailureReason.PERMANENT_CONFLICT, conflict.failureReason)

        val encoded = SyncConflictDetailCodec.encode(
            errorCode = "40901",
            message = "CONFLICT_ALREADY_CORRECTED",
            winningCorrectionId = "tx_corr_remote_winner_99"
        )
        val decoded = SyncConflictDetailCodec.decode(encoded)
        assertNotNull(decoded)
        assertEquals("40901", decoded.errorCode)
        assertEquals("CONFLICT_ALREADY_CORRECTED", decoded.message)
        assertEquals("tx_corr_remote_winner_99", decoded.winningCorrectionId)

        val blocked = SyncStateMachine.evaluateOutcome(
            request = request,
            currentStatus = SyncStatus.PENDING,
            currentRetryCount = 0,
            result = RemoteSyncAckResult.OwnershipBlocked("Merchant mismatch")
        )
        assertEquals(SyncStatus.PENDING, blocked.newStatus)
        assertEquals(0, blocked.newRetryCount)
        assertFalse(blocked.shouldPersistUpdate)
        assertTrue(blocked.shouldHaltBatch)
        assertFalse(blocked.wasAcknowledged)
        assertEquals(SyncFailureReason.MERCHANT_OWNERSHIP_BLOCKED, blocked.failureReason)
    }

    @Test
    fun financialCalculatorFlagsAccountRequiringAuthoritativeReconciliationOnConflictedCorrection() {
        val account = LedgerAccount(
            id = "acc_1",
            pageNumber = 1,
            name = "Ravi Kumar",
            phoneNumber = "",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 10_000L,
            villageOrNotes = "",
            createdAtEpochMs = 1_765_000_000_000L,
            updatedAtEpochMs = 1_765_000_000_000L
        )
        val originalTx = LedgerTransaction(
            id = "tx_orig",
            idempotencyKey = "idem_orig",
            accountId = "acc_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 50_000L,
            itemDescription = "Atta",
            transactionDateEpochMs = 1_765_000_000_000L,
            createdAtEpochMs = 1_765_000_000_000L,
            isBackdated = false,
            isReversedByCorrection = true,
            syncStatus = SyncStatus.PENDING
        )
        val healthyCorrection = LedgerTransaction(
            id = "tx_corr_ok",
            idempotencyKey = "corr_tx_orig",
            accountId = "acc_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 45_000L,
            itemDescription = "Atta (Correction)",
            transactionDateEpochMs = 1_765_000_000_000L,
            createdAtEpochMs = 1_765_000_010_000L,
            isBackdated = false,
            correctsTransactionId = "tx_orig",
            correctionReason = "Weight fix",
            syncStatus = SyncStatus.SYNCED
        )

        val healthySummary = FinancialCalculator.calculateAccountBalance(
            account,
            listOf(originalTx, healthyCorrection)
        )
        assertEquals(55_000L, healthySummary.netBalancePaise)
        assertEquals(0, healthySummary.unresolvedConflictCount)
        assertEquals(0, healthySummary.unresolvedCorrectionConflictCount)
        assertFalse(healthySummary.requiresAuthoritativeReconciliation)
        assertTrue(healthySummary.isBalanceAuthoritative)

        val conflictedCorrection = healthyCorrection.copy(syncStatus = SyncStatus.CONFLICT)
        val conflictedSummary = FinancialCalculator.calculateAccountBalance(
            account,
            listOf(originalTx, conflictedCorrection)
        )
        assertEquals(55_000L, conflictedSummary.netBalancePaise)
        assertEquals(1, conflictedSummary.unresolvedConflictCount)
        assertEquals(1, conflictedSummary.unresolvedCorrectionConflictCount)
        assertTrue(conflictedSummary.requiresAuthoritativeReconciliation)
        assertFalse(conflictedSummary.isBalanceAuthoritative)
    }

    @Test
    fun cloudSessionRedactsTokensAndOwnershipStateAllowsSyncOnlyForActiveVerifiedMatch() {
        val session = CloudAuthSession(
            accessToken = "super_secret_access_jwt_12345",
            refreshToken = "super_secret_refresh_token_67890",
            userId = "00000000-0000-0000-0000-000000000001",
            email = "merchant@example.com",
            expiresAtEpochMs = 1_765_003_600_000L
        )
        val rendered = session.toString()
        assertFalse(rendered.contains("super_secret_access_jwt_12345"))
        assertFalse(rendered.contains("super_secret_refresh_token_67890"))
        assertTrue(rendered.contains("[REDACTED]"))
        assertTrue(session.isExpiredOrExpiringSoon(nowEpochMs = 1_765_003_550_000L))
        assertFalse(session.isExpiredOrExpiringSoon(nowEpochMs = 1_765_000_000_000L))

        val activeProfile = VerifiedMerchantProfile(
            merchantId = "m_1",
            shopName = "Sri Lakshmi Kirana",
            preferredLanguage = "ENGLISH",
            accountStatus = MerchantAccountStatus.ACTIVE,
            lastSyncSeq = 0L
        )
        val pendingDeleteProfile = activeProfile.copy(accountStatus = MerchantAccountStatus.PENDING_DELETION)

        assertFalse(MerchantOwnershipState.Unauthenticated.isSyncAllowed)
        assertFalse(MerchantOwnershipState.AuthenticatedUnverified("m_1", "a@b.com").isSyncAllowed)
        assertFalse(MerchantOwnershipState.RequiresFirstBindConfirmation(activeProfile, "a@b.com").isSyncAllowed)
        assertFalse(MerchantOwnershipState.MerchantMismatch("m_old", "m_new", "a@b.com").isSyncAllowed)
        assertFalse(MerchantOwnershipState.VerifiedMatch(pendingDeleteProfile, "a@b.com").isSyncAllowed)
        assertTrue(MerchantOwnershipState.VerifiedMatch(activeProfile, "a@b.com").isSyncAllowed)
    }

    @Test
    fun extractWinningCorrectionIdHandlesKeyValueAndBarePhase3ADetailToken() {
        assertEquals(
            "tx_corr_remote_1",
            SyncConflictDetailCodec.extractWinningCorrectionId("winning_correction_id=tx_corr_remote_1")
        )
        assertEquals(
            "tx_corr_remote_2",
            SyncConflictDetailCodec.extractWinningCorrectionId("tx_corr_remote_2")
        )
        assertEquals(null, SyncConflictDetailCodec.extractWinningCorrectionId("   "))

        val unconfiguredPull = com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemotePullGateway()
        assertFalse(unconfiguredPull.isConfigured)
    }
}
