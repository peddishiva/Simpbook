package com.example.core.data.sync

import com.shivapeddi.simpbook.core.data.sync.SupabaseClassifiedError
import com.shivapeddi.simpbook.core.data.sync.SupabasePullPageOutcome
import com.shivapeddi.simpbook.core.data.sync.SupabasePullRpcExecutor
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudAccount
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudAuditLog
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudTransaction
import com.shivapeddi.simpbook.core.domain.sync.RemotePullGateway
import com.shivapeddi.simpbook.core.domain.sync.RemotePullResult
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadataStore
import kotlinx.coroutines.delay

/**
 * Production Phase 3B-3 [RemotePullGateway] connecting local Room ledger state to Phase 3A
 * keyset-paginated pull RPCs (`rpc_pull_accounts`, `rpc_pull_transactions`, `rpc_pull_audit_logs`).
 *
 * Security & reliability guarantees:
 * 1. **Fail-Closed Ownership Gate:** Requires `VerifiedMatch` with `ACTIVE` status and matching
 *    `sync_metadata.linkedMerchantId` before sending any network pull RPC.
 * 2. **Unified Snapshot Pagination:** Loops `(sync_seq, id)` across all three RPCs with a shared
 *    `upper_bound_seq`; if later RPCs observe a newer committed `upper_bound_seq` referencing accounts
 *    not yet downloaded, earlier entities are cleanly caught up to the same upper bound.
 * 3. **Bounded Transient Retry:** Retries temporary network/timeout/`5xx`/`429` page failures up
 *    to [maxTransientRetries] times without advancing any durable Room cursor on failure.
 * 4. **Merchant Validation:** Rejects any incoming row whose optional `merchantId` disagrees with
 *    the verified merchant and blocks sync without mutating local ledger records.
 */
class AuthenticatedSupabasePullGateway(
    private val cloudAuthManager: CloudAuthManager,
    private val syncMetadataStore: SyncMetadataStore,
    private val pullRpcExecutor: SupabasePullRpcExecutor,
    private val connectivityChecker: () -> Boolean = { true },
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val pageSize: Int = SupabasePullRpcExecutor.DEFAULT_PAGE_SIZE,
    private val maxTransientRetries: Int = DEFAULT_MAX_TRANSIENT_RETRIES,
    private val retryDelayMs: suspend (attempt: Int) -> Unit = { attempt ->
        delay(DEFAULT_RETRY_BASE_DELAY_MS * attempt)
    }
) : RemotePullGateway {

    override val isConfigured: Boolean = true

    override suspend fun pullUpdates(afterSyncSeq: Long): RemotePullResult {
        val safeAfterSeq = afterSyncSeq.coerceAtLeast(0L)

        // 1. Strict merchant ownership preflight (0 RPCs if blocked)
        val ownership = CloudSyncAuthPreflight.verifyOwnershipPreflight(
            cloudAuthManager = cloudAuthManager,
            syncMetadataStore = syncMetadataStore,
            actionLabel = "cloud pull synchronization"
        )
        val expectedMerchantId = when (ownership) {
            is CloudSyncAuthPreflight.OwnershipCheckResult.Blocked ->
                return RemotePullResult.OwnershipBlocked(ownership.reason)
            is CloudSyncAuthPreflight.OwnershipCheckResult.Allowed ->
                ownership.matched.verifiedMerchant.merchantId
        }

        // 2. Connectivity preflight (0 RPCs if offline)
        if (!connectivityChecker()) {
            return RemotePullResult.Offline(
                reason = "Device is offline. Cloud pull will resume when connectivity returns."
            )
        }

        // 3. Acquire valid JWT
        var activeToken = cloudAuthManager.getValidAccessToken(forceRefresh = false).getOrElse { err ->
            return CloudSyncAuthPreflight.mapAuthFailure(err).toPullResult()
        }

        var pinnedUpper: Long? = null

        // 4. Pull accounts first (parents)
        val accountsFetch = pullAllPages(
            initialToken = activeToken,
            startCursorSeq = safeAfterSeq,
            initialUpperBound = pinnedUpper,
            expectedMerchantId = expectedMerchantId,
            extractSeq = { it.syncSeq },
            extractId = { it.id },
            extractMerchantId = { it.merchantId },
            pageFetcher = { token, cSeq, cId, upper ->
                pullRpcExecutor.pullAccountsPage(token, cSeq, cId, upper, pageSize)
            }
        )
        val accountsResult = when (accountsFetch) {
            is TablePullResult.Failure -> return accountsFetch.failure
            is TablePullResult.Success -> {
                activeToken = accountsFetch.latestToken
                if (accountsFetch.upperBoundSeq != null) {
                    pinnedUpper = accountsFetch.upperBoundSeq
                }
                accountsFetch.rows
            }
        }

        // 5. Pull transactions using unified upper bound when known
        val txFetch = pullAllPages(
            initialToken = activeToken,
            startCursorSeq = safeAfterSeq,
            initialUpperBound = pinnedUpper,
            expectedMerchantId = expectedMerchantId,
            extractSeq = { it.syncSeq },
            extractId = { it.id },
            extractMerchantId = { it.merchantId },
            pageFetcher = { token, cSeq, cId, upper ->
                pullRpcExecutor.pullTransactionsPage(token, cSeq, cId, upper, pageSize)
            }
        )
        val txResult = when (txFetch) {
            is TablePullResult.Failure -> return txFetch.failure
            is TablePullResult.Success -> {
                activeToken = txFetch.latestToken
                val currentUpper = pinnedUpper
                if (txFetch.upperBoundSeq != null &&
                    (currentUpper == null || txFetch.upperBoundSeq > currentUpper)
                ) {
                    pinnedUpper = txFetch.upperBoundSeq
                }
                txFetch.rows
            }
        }

        // Catch-up guard: if accounts returned empty earlier (no upper bound known) and a concurrent
        // commit arrived before transactions ran, catch up accounts to pinnedUpper.
        val allAccounts = LinkedHashMap<String, PulledCloudAccount>(accountsResult.size)
        for (acc in accountsResult) {
            allAccounts[acc.id] = acc
        }
        var accountsUpperBound: Long? = accountsFetch.upperBoundSeq
        if (accountsUpperBound == null &&
            pinnedUpper != null &&
            txResult.any { !allAccounts.containsKey(it.accountId) }
        ) {
            val catchUpAccounts = pullAllPages(
                initialToken = activeToken,
                startCursorSeq = safeAfterSeq,
                initialUpperBound = pinnedUpper,
                expectedMerchantId = expectedMerchantId,
                extractSeq = { it.syncSeq },
                extractId = { it.id },
                extractMerchantId = { it.merchantId },
                pageFetcher = { token, cSeq, cId, upper ->
                    pullRpcExecutor.pullAccountsPage(token, cSeq, cId, upper, pageSize)
                }
            )
            when (catchUpAccounts) {
                is TablePullResult.Failure -> return catchUpAccounts.failure
                is TablePullResult.Success -> {
                    activeToken = catchUpAccounts.latestToken
                    accountsUpperBound = pinnedUpper
                    for (acc in catchUpAccounts.rows) {
                        allAccounts[acc.id] = acc
                    }
                }
            }
        }

        val allTransactions = LinkedHashMap<String, PulledCloudTransaction>(txResult.size)
        for (tx in txResult) {
            allTransactions[tx.id] = tx
        }
        var transactionsUpperBound: Long? = txFetch.upperBoundSeq

        // 6. Pull audit logs under same unified upper bound
        val auditFetch = pullAllPages(
            initialToken = activeToken,
            startCursorSeq = safeAfterSeq,
            initialUpperBound = pinnedUpper,
            expectedMerchantId = expectedMerchantId,
            extractSeq = { it.syncSeq },
            extractId = { it.id },
            extractMerchantId = { it.merchantId },
            pageFetcher = { token, cSeq, cId, upper ->
                pullRpcExecutor.pullAuditLogsPage(token, cSeq, cId, upper, pageSize)
            }
        )
        val auditResult = when (auditFetch) {
            is TablePullResult.Failure -> return auditFetch.failure
            is TablePullResult.Success -> {
                activeToken = auditFetch.latestToken
                val currentUpper = pinnedUpper
                if (auditFetch.upperBoundSeq != null &&
                    (currentUpper == null || auditFetch.upperBoundSeq > currentUpper)
                ) {
                    pinnedUpper = auditFetch.upperBoundSeq
                }
                auditFetch.rows
            }
        }

        // Symmetric catch-up guard: if accounts and/or transactions returned empty (or an older upper
        // bound) before audit logs saw a concurrent commit at pinnedUpper, catch up transactions
        // first and then accounts pinned to the exact same pinnedUpper so parent references stay intact.
        val postAuditUpper = pinnedUpper
        if (postAuditUpper != null &&
            (transactionsUpperBound == null || postAuditUpper > transactionsUpperBound) &&
            auditResult.any { !allTransactions.containsKey(it.transactionId) }
        ) {
            val catchUpTxs = pullAllPages(
                initialToken = activeToken,
                startCursorSeq = safeAfterSeq,
                initialUpperBound = postAuditUpper,
                expectedMerchantId = expectedMerchantId,
                extractSeq = { it.syncSeq },
                extractId = { it.id },
                extractMerchantId = { it.merchantId },
                pageFetcher = { token, cSeq, cId, upper ->
                    pullRpcExecutor.pullTransactionsPage(token, cSeq, cId, upper, pageSize)
                }
            )
            when (catchUpTxs) {
                is TablePullResult.Failure -> return catchUpTxs.failure
                is TablePullResult.Success -> {
                    activeToken = catchUpTxs.latestToken
                    transactionsUpperBound = postAuditUpper
                    for (tx in catchUpTxs.rows) {
                        allTransactions[tx.id] = tx
                    }
                }
            }
        }

        if (postAuditUpper != null &&
            (accountsUpperBound == null || postAuditUpper > accountsUpperBound) &&
            (auditResult.any { !allAccounts.containsKey(it.accountId) } ||
                allTransactions.values.any { !allAccounts.containsKey(it.accountId) })
        ) {
            val catchUpAccounts = pullAllPages(
                initialToken = activeToken,
                startCursorSeq = safeAfterSeq,
                initialUpperBound = postAuditUpper,
                expectedMerchantId = expectedMerchantId,
                extractSeq = { it.syncSeq },
                extractId = { it.id },
                extractMerchantId = { it.merchantId },
                pageFetcher = { token, cSeq, cId, upper ->
                    pullRpcExecutor.pullAccountsPage(token, cSeq, cId, upper, pageSize)
                }
            )
            when (catchUpAccounts) {
                is TablePullResult.Failure -> return catchUpAccounts.failure
                is TablePullResult.Success -> {
                    activeToken = catchUpAccounts.latestToken
                    accountsUpperBound = postAuditUpper
                    for (acc in catchUpAccounts.rows) {
                        allAccounts[acc.id] = acc
                    }
                }
            }
        }

        val finalAccounts = allAccounts.values.toList()
        val finalTransactions = allTransactions.values.toList()
        val maxRowSeq = maxOf(
            safeAfterSeq,
            finalAccounts.maxOfOrNull { it.syncSeq } ?: 0L,
            finalTransactions.maxOfOrNull { it.syncSeq } ?: 0L,
            auditResult.maxOfOrNull { it.syncSeq } ?: 0L
        )
        val effectiveUpper = maxOf(safeAfterSeq, pinnedUpper ?: maxRowSeq)

        return RemotePullResult.Success(
            expectedMerchantId = expectedMerchantId,
            accounts = finalAccounts,
            transactions = finalTransactions,
            auditLogs = auditResult,
            nextCursorSyncSeq = maxOf(safeAfterSeq, effectiveUpper, maxRowSeq),
            upperBoundSyncSeq = effectiveUpper,
            fetchedAtEpochMs = clockEpochMs()
        )
    }

    private sealed interface TablePullResult<out T> {
        data class Success<T>(
            val rows: List<T>,
            val upperBoundSeq: Long?,
            val latestToken: String
        ) : TablePullResult<T>

        data class Failure(
            val failure: RemotePullResult
        ) : TablePullResult<Nothing>
    }

    private suspend fun <T> pullAllPages(
        initialToken: String,
        startCursorSeq: Long,
        initialUpperBound: Long?,
        expectedMerchantId: String,
        extractSeq: (T) -> Long,
        extractId: (T) -> String,
        extractMerchantId: (T) -> String?,
        pageFetcher: suspend (
            token: String,
            cursorSeq: Long,
            cursorId: String,
            upperBoundSeq: Long?
        ) -> SupabasePullPageOutcome<T>
    ): TablePullResult<T> {
        var token = initialToken
        var cursorSeq = startCursorSeq
        var cursorId = ""
        var upperBound = initialUpperBound
        val accumulated = mutableListOf<T>()

        while (true) {
            when (val pageRes = fetchSinglePageWithRetry(token, cursorSeq, cursorId, upperBound, pageFetcher)) {
                is PageStepResult.Failure -> return TablePullResult.Failure(pageRes.failure)
                is PageStepResult.Success -> {
                    token = pageRes.latestToken
                    val page = pageRes.page
                    if (upperBound == null && page.upperBoundSeq != null) {
                        upperBound = page.upperBoundSeq
                    }

                    for (row in page.rows) {
                        val rowMerchant = extractMerchantId(row)
                        if (rowMerchant != null && rowMerchant != expectedMerchantId) {
                            syncMetadataStore.markSyncBlocked("MERCHANT_MISMATCH")
                            return TablePullResult.Failure(
                                RemotePullResult.OwnershipBlocked(
                                    "Cloud pull rejected cross-tenant record for merchant '$rowMerchant'."
                                )
                            )
                        }
                    }

                    accumulated.addAll(page.rows)
                    if (page.rows.isEmpty() || page.rows.size < pageSize) {
                        break
                    }
                    val lastRow = page.rows.last()
                    cursorSeq = extractSeq(lastRow)
                    cursorId = extractId(lastRow)
                }
            }
        }

        return TablePullResult.Success(
            rows = accumulated,
            upperBoundSeq = upperBound,
            latestToken = token
        )
    }

    private sealed interface PageStepResult<out T> {
        data class Success<T>(
            val page: SupabasePullPageOutcome.Page<T>,
            val latestToken: String
        ) : PageStepResult<T>

        data class Failure(
            val failure: RemotePullResult
        ) : PageStepResult<Nothing>
    }

    private suspend fun <T> fetchSinglePageWithRetry(
        initialToken: String,
        cursorSeq: Long,
        cursorId: String,
        upperBoundSeq: Long?,
        pageFetcher: suspend (String, Long, String, Long?) -> SupabasePullPageOutcome<T>
    ): PageStepResult<T> {
        var token = initialToken
        var allowAuthRecovery = true
        var transientAttempt = 0

        while (true) {
            if (!connectivityChecker()) {
                return PageStepResult.Failure(
                    RemotePullResult.Offline("Device went offline during cloud pull.")
                )
            }

            when (val outcome = pageFetcher(token, cursorSeq, cursorId, upperBoundSeq)) {
                is SupabasePullPageOutcome.Page -> return PageStepResult.Success(outcome, token)

                is SupabasePullPageOutcome.InvalidPayload -> {
                    return PageStepResult.Failure(
                        RemotePullResult.RetryableFailure(
                            reason = SyncFailureReason.INVALID_ACKNOWLEDGEMENT,
                            message = outcome.message
                        )
                    )
                }

                is SupabasePullPageOutcome.TransportFailure -> {
                    if (outcome.isOffline && !connectivityChecker()) {
                        return PageStepResult.Failure(RemotePullResult.Offline(outcome.message))
                    }
                    if (transientAttempt < maxTransientRetries) {
                        transientAttempt++
                        retryDelayMs(transientAttempt)
                        continue
                    }
                    return PageStepResult.Failure(
                        if (outcome.isOffline && !outcome.isTimeout) {
                            RemotePullResult.Offline(outcome.message)
                        } else {
                            RemotePullResult.RetryableFailure(
                                reason = if (outcome.isTimeout) SyncFailureReason.TIMEOUT else SyncFailureReason.OFFLINE_OR_NETWORK,
                                message = outcome.message
                            )
                        }
                    )
                }

                is SupabasePullPageOutcome.HttpError -> {
                    val err = outcome.error
                    when (err) {
                        is SupabaseClassifiedError.AuthenticationRequired -> {
                            val recovered = CloudSyncAuthPreflight.recoverFromAuthenticationRequired(
                                error = err,
                                cloudAuthManager = cloudAuthManager,
                                syncMetadataStore = syncMetadataStore,
                                allowRecoveryRetry = allowAuthRecovery,
                                onFailure = { authFail -> PageStepResult.Failure(authFail.toPullResult()) },
                                onReadyToReplay = { freshToken ->
                                    token = freshToken
                                    allowAuthRecovery = false
                                    null
                                }
                            )
                            if (recovered != null) return recovered
                        }

                        is SupabaseClassifiedError.MerchantNotActive -> {
                            val outcomeFail = CloudSyncAuthPreflight.handleMerchantNotActive(
                                error = err,
                                cloudAuthManager = cloudAuthManager,
                                syncMetadataStore = syncMetadataStore,
                                allowRecoveryRetry = allowAuthRecovery
                            )
                            return PageStepResult.Failure(outcomeFail.toPullResult())
                        }

                        is SupabaseClassifiedError.AmbiguousAuthOrMerchant -> {
                            val recovered = CloudSyncAuthPreflight.resolveAmbiguous28000(
                                error = err,
                                cloudAuthManager = cloudAuthManager,
                                syncMetadataStore = syncMetadataStore,
                                allowRecoveryRetry = allowAuthRecovery,
                                onFailure = { authFail -> PageStepResult.Failure(authFail.toPullResult()) },
                                onReadyToReplay = { freshToken ->
                                    token = freshToken
                                    allowAuthRecovery = false
                                    null
                                }
                            )
                            if (recovered != null) return recovered
                        }

                        is SupabaseClassifiedError.Forbidden -> {
                            return PageStepResult.Failure(
                                RemotePullResult.RetryableFailure(
                                    reason = SyncFailureReason.AUTHORIZATION_FORBIDDEN,
                                    message = err.message
                                )
                            )
                        }

                        is SupabaseClassifiedError.RateLimited,
                        is SupabaseClassifiedError.TransientServerError -> {
                            if (transientAttempt < maxTransientRetries) {
                                transientAttempt++
                                retryDelayMs(transientAttempt)
                                continue
                            }
                            return PageStepResult.Failure(
                                RemotePullResult.RetryableFailure(
                                    reason = SyncFailureReason.SERVER_ERROR,
                                    message = err.message
                                )
                            )
                        }

                        else -> {
                            return PageStepResult.Failure(
                                RemotePullResult.RetryableFailure(
                                    reason = SyncFailureReason.UNKNOWN_ERROR,
                                    message = err.message
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_TRANSIENT_RETRIES: Int = 2
        const val DEFAULT_RETRY_BASE_DELAY_MS: Long = 350L
    }
}
