package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode

/**
 * Result of evaluating whether a queued sync item is eligible for upload in the current pass.
 */
enum class RetryEligibility {
    ELIGIBLE,
    BACKOFF_DEFERRED,
    AUTOMATIC_CAP_REACHED
}

/**
 * Pure KMP deterministic exponential backoff and 20-attempt automatic retry cap policy.
 *
 * Guarantees:
 * - Computed strictly from existing Room v3 columns (`retryCount`, `lastAttemptEpochMs`)
 *   with zero Room schema changes.
 * - Automatic background retries stop after [MAX_AUTOMATIC_RETRY_ATTEMPTS] (20) while leaving
 *   the item in [SyncStatus.FAILED] (never deleted, never converted to CONFLICT).
 * - [SyncTriggerMode.MANUAL] explicitly bypasses both the backoff cooldown and the 20-attempt cap.
 */
object SyncBackoffPolicy {
    const val MAX_AUTOMATIC_RETRY_ATTEMPTS: Int = 20

    private val BACKOFF_SCHEDULE_MS: LongArray = longArrayOf(
        0L,         // retryCount == 0 (first attempt)
        5_000L,     // retryCount == 1 -> 5s
        15_000L,    // retryCount == 2 -> 15s
        45_000L,    // retryCount == 3 -> 45s
        120_000L,   // retryCount == 4 -> 2m
        300_000L,   // retryCount == 5 -> 5m
        900_000L    // retryCount >= 6 -> 15m ceiling
    )

    fun backoffDelayMs(retryCount: Int): Long {
        if (retryCount <= 0) return 0L
        val idx = retryCount.coerceAtMost(BACKOFF_SCHEDULE_MS.lastIndex)
        return BACKOFF_SCHEDULE_MS[idx]
    }

    fun evaluate(
        status: SyncStatus,
        retryCount: Int,
        lastAttemptEpochMs: Long?,
        nowEpochMs: Long,
        triggerMode: SyncTriggerMode
    ): RetryEligibility {
        if (triggerMode == SyncTriggerMode.MANUAL) {
            return RetryEligibility.ELIGIBLE
        }
        val safeRetries = retryCount.coerceAtLeast(0)
        if (status == SyncStatus.PENDING && safeRetries == 0) {
            return RetryEligibility.ELIGIBLE
        }
        if (safeRetries >= MAX_AUTOMATIC_RETRY_ATTEMPTS) {
            return RetryEligibility.AUTOMATIC_CAP_REACHED
        }
        if (lastAttemptEpochMs != null) {
            val nextEligibleAt = lastAttemptEpochMs + backoffDelayMs(safeRetries)
            if (nowEpochMs < nextEligibleAt) {
                return RetryEligibility.BACKOFF_DEFERRED
            }
        }
        return RetryEligibility.ELIGIBLE
    }
}
