package com.shivapeddi.simpbook.core.domain

import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncUploadRequest
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncStateMachine
import com.shivapeddi.simpbook.core.domain.sync.UnconfiguredRemoteSyncGateway
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncStateMachineTest {

    private fun sampleRequest(attempt: Int = 1) = RemoteSyncUploadRequest(
        queueEntryId = "sync_1",
        entityType = "TRANSACTION",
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
            serverReceiptId = "srv_rcpt_991",
            serverTimestampEpochMs = 1_760_000_050_000L,
            wasDuplicate = false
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
                entityId = "tx_WRONG",
                idempotencyKey = "idem_1001",
                serverReceiptId = "srv_rcpt_1",
                serverTimestampEpochMs = 1_760_000_050_000L
            ),
            RemoteSyncAckResult.Acknowledged(
                entityId = "tx_1001",
                idempotencyKey = "idem_WRONG",
                serverReceiptId = "srv_rcpt_1",
                serverTimestampEpochMs = 1_760_000_050_000L
            ),
            RemoteSyncAckResult.Acknowledged(
                entityId = "tx_1001",
                idempotencyKey = "idem_1001",
                serverReceiptId = "srv_rcpt_1",
                serverTimestampEpochMs = 0L // Invalid timestamp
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
    fun retryableFailuresIncrementRetryCountAndHaltOnAuthFailure() {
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
        assertFalse(timeoutTransition.shouldHaltBatch)
        assertEquals(SyncFailureReason.TIMEOUT, timeoutTransition.failureReason)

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
    }
}
