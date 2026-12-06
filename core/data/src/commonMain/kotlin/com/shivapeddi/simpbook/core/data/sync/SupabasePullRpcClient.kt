package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudAccount
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudAuditLog
import com.shivapeddi.simpbook.core.domain.sync.PulledCloudTransaction
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray

/**
 * Validated page payload returned by one of the three Phase 3A keyset-paginated pull RPCs.
 */
sealed interface SupabasePullPageOutcome<out T> {
    data class Page<T>(
        val rows: List<T>,
        val upperBoundSeq: Long?
    ) : SupabasePullPageOutcome<T>

    data class HttpError(
        val error: SupabaseClassifiedError
    ) : SupabasePullPageOutcome<Nothing>

    data class InvalidPayload(
        val message: String
    ) : SupabasePullPageOutcome<Nothing>

    data class TransportFailure(
        val isTimeout: Boolean,
        val isOffline: Boolean,
        val message: String,
        val cause: Throwable? = null
    ) : SupabasePullPageOutcome<Nothing>
}

/**
 * Pure KMP execution contract for the three Phase 3A authenticated keyset-paginated pull RPCs:
 * - `public.rpc_pull_accounts`
 * - `public.rpc_pull_transactions`
 * - `public.rpc_pull_audit_logs`
 */
interface SupabasePullRpcExecutor {
    suspend fun pullAccountsPage(
        accessToken: String,
        cursorSeq: Long,
        cursorId: String,
        upperBoundSeq: Long?,
        pageSize: Int = DEFAULT_PAGE_SIZE
    ): SupabasePullPageOutcome<PulledCloudAccount>

    suspend fun pullTransactionsPage(
        accessToken: String,
        cursorSeq: Long,
        cursorId: String,
        upperBoundSeq: Long?,
        pageSize: Int = DEFAULT_PAGE_SIZE
    ): SupabasePullPageOutcome<PulledCloudTransaction>

    suspend fun pullAuditLogsPage(
        accessToken: String,
        cursorSeq: Long,
        cursorId: String,
        upperBoundSeq: Long?,
        pageSize: Int = DEFAULT_PAGE_SIZE
    ): SupabasePullPageOutcome<PulledCloudAuditLog>

    companion object {
        const val DEFAULT_PAGE_SIZE: Int = 200
        const val MAX_PAGE_SIZE: Int = 500
    }
}

/**
 * Pure KMP Ktor RPC client invoking Phase 3A commit-ordered keyset pagination pull RPCs.
 *
 * Security & correctness invariants:
 * - Authenticates strictly via the user's Supabase JWT + client publishable `apikey`.
 * - Enforces strictly monotonic `(sync_seq, id)` progression vs requested cursor.
 * - Enforces all integer-paise bounds and entity invariants matching Phase 3A SQL constraints.
 */
class SupabasePullRpcClient(
    private val config: SupabaseConfig,
    private val httpClient: HttpClient
) : SupabasePullRpcExecutor {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override suspend fun pullAccountsPage(
        accessToken: String,
        cursorSeq: Long,
        cursorId: String,
        upperBoundSeq: Long?,
        pageSize: Int
    ): SupabasePullPageOutcome<PulledCloudAccount> {
        return executePullRpc(
            rpcName = RPC_PULL_ACCOUNTS,
            accessToken = accessToken,
            cursorSeq = cursorSeq,
            cursorId = cursorId,
            upperBoundSeq = upperBoundSeq,
            pageSize = pageSize
        ) { elements, safeCursorSeq, safeCursorId, requestedUpper ->
            decodeAccountsPage(elements, safeCursorSeq, safeCursorId, requestedUpper)
        }
    }

    override suspend fun pullTransactionsPage(
        accessToken: String,
        cursorSeq: Long,
        cursorId: String,
        upperBoundSeq: Long?,
        pageSize: Int
    ): SupabasePullPageOutcome<PulledCloudTransaction> {
        return executePullRpc(
            rpcName = RPC_PULL_TRANSACTIONS,
            accessToken = accessToken,
            cursorSeq = cursorSeq,
            cursorId = cursorId,
            upperBoundSeq = upperBoundSeq,
            pageSize = pageSize
        ) { elements, safeCursorSeq, safeCursorId, requestedUpper ->
            decodeTransactionsPage(elements, safeCursorSeq, safeCursorId, requestedUpper)
        }
    }

    override suspend fun pullAuditLogsPage(
        accessToken: String,
        cursorSeq: Long,
        cursorId: String,
        upperBoundSeq: Long?,
        pageSize: Int
    ): SupabasePullPageOutcome<PulledCloudAuditLog> {
        return executePullRpc(
            rpcName = RPC_PULL_AUDIT_LOGS,
            accessToken = accessToken,
            cursorSeq = cursorSeq,
            cursorId = cursorId,
            upperBoundSeq = upperBoundSeq,
            pageSize = pageSize
        ) { elements, safeCursorSeq, safeCursorId, requestedUpper ->
            decodeAuditLogsPage(elements, safeCursorSeq, safeCursorId, requestedUpper)
        }
    }

    private suspend fun <T> executePullRpc(
        rpcName: String,
        accessToken: String,
        cursorSeq: Long,
        cursorId: String,
        upperBoundSeq: Long?,
        pageSize: Int,
        decoder: (
            elements: JsonArray,
            safeCursorSeq: Long,
            safeCursorId: String,
            requestedUpper: Long?
        ) -> SupabasePullPageOutcome<T>
    ): SupabasePullPageOutcome<T> {
        val cleanToken = accessToken.trim()
        if (cleanToken.isEmpty()) {
            return SupabasePullPageOutcome.HttpError(
                SupabaseClassifiedError.AuthenticationRequired(
                    httpStatus = 401,
                    errorCode = "28000",
                    message = "Authenticated access token is required for cloud pull synchronization."
                )
            )
        }

        val safeCursorSeq = cursorSeq.coerceAtLeast(0L)
        val safeCursorId = cursorId
        val safeUpper = upperBoundSeq?.coerceAtLeast(0L)
        val safePageSize = pageSize.coerceIn(1, SupabasePullRpcExecutor.MAX_PAGE_SIZE)

        val requestJson = json.encodeToString(
            PullRequestDto(
                cursorSeq = safeCursorSeq,
                cursorId = safeCursorId,
                upperBoundSeq = safeUpper,
                pageSize = safePageSize
            )
        )

        return try {
            val response = httpClient.post(config.rpcUrl(rpcName)) {
                header("apikey", config.publishableKey)
                header(HttpHeaders.Authorization, "Bearer $cleanToken")
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                setBody(requestJson)
            }
            val bodyText = response.bodyAsText()
            if (!response.status.isSuccess()) {
                return SupabasePullPageOutcome.HttpError(
                    SupabasePostgrestErrorParser.parse(response.status.value, bodyText)
                )
            }
            val parsedArray = runCatching { json.parseToJsonElement(bodyText) as? JsonArray }.getOrNull()
                ?: return SupabasePullPageOutcome.InvalidPayload(
                    "$rpcName returned non-array pull response payload."
                )
            decoder(parsedArray, safeCursorSeq, safeCursorId, safeUpper)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val transport = classifySupabaseTransportException(
                error = e,
                defaultMessage = "Network failure during cloud pull synchronization."
            )
            SupabasePullPageOutcome.TransportFailure(
                isTimeout = transport.isTimeout,
                isOffline = transport.isOffline,
                message = transport.message,
                cause = transport.cause
            )
        }
    }

    private fun decodeAccountsPage(
        elements: JsonArray,
        cursorSeq: Long,
        cursorId: String,
        requestedUpper: Long?
    ): SupabasePullPageOutcome<PulledCloudAccount> {
        val out = ArrayList<PulledCloudAccount>(elements.size)
        var prevSeq = cursorSeq
        var prevId = cursorId
        var pageUpper: Long? = null

        for (el in elements) {
            val dto = runCatching {
                json.decodeFromJsonElement(PulledAccountDto.serializer(), el)
            }.getOrNull() ?: return SupabasePullPageOutcome.InvalidPayload(
                "$RPC_PULL_ACCOUNTS row could not be decoded."
            )

            val id = dto.id?.trim().orEmpty()
            val idem = dto.idempotencyKey?.trim().orEmpty()
            val name = dto.name?.trim().orEmpty()
            val accountType = dto.accountType?.let { raw ->
                AccountType.entries.firstOrNull { it.name == raw.trim() }
            }
            val pageNumber = dto.pageNumber
            val openingPaise = dto.openingBalancePaise
            val createdMs = dto.createdAtEpochMs
            val updatedMs = dto.updatedAtEpochMs
            val syncSeq = dto.syncSeq
            val receiptId = dto.serverReceiptId?.trim().orEmpty()
            val rowUpper = dto.upperBoundSeq

            if (id.isEmpty() || idem.isEmpty() || name.isEmpty() || accountType == null ||
                pageNumber == null || pageNumber < 1 ||
                openingPaise == null || openingPaise !in 0L..OutboxPayloadCodec.MAX_OPENING_BALANCE_PAISE ||
                createdMs == null || createdMs <= 0L ||
                updatedMs == null || updatedMs < createdMs ||
                syncSeq == null || syncSeq <= 0L ||
                !RemoteSyncAckResult.isValidUuid(receiptId) ||
                rowUpper == null || rowUpper < syncSeq ||
                (requestedUpper != null && rowUpper > requestedUpper)
            ) {
                return SupabasePullPageOutcome.InvalidPayload(
                    "$RPC_PULL_ACCOUNTS row '$id' failed integrity validation."
                )
            }
            if (!isStrictlyAfter(syncSeq, id, prevSeq, prevId)) {
                return SupabasePullPageOutcome.InvalidPayload(
                    "$RPC_PULL_ACCOUNTS violated keyset ordering at ($syncSeq, $id)."
                )
            }
            if (pageUpper == null) {
                pageUpper = rowUpper
            } else if (pageUpper != rowUpper) {
                return SupabasePullPageOutcome.InvalidPayload(
                    "$RPC_PULL_ACCOUNTS returned inconsistent upper_bound_seq within page."
                )
            }
            prevSeq = syncSeq
            prevId = id

            out += PulledCloudAccount(
                id = id,
                idempotencyKey = idem,
                pageNumber = pageNumber,
                name = name,
                accountType = accountType,
                openingBalancePaise = openingPaise,
                villageOrNotes = dto.villageOrNotes?.trim().orEmpty(),
                createdAtEpochMs = createdMs,
                updatedAtEpochMs = updatedMs,
                syncSeq = syncSeq,
                serverReceiptId = receiptId,
                upperBoundSeq = rowUpper,
                merchantId = dto.merchantId?.trim()?.takeIf { it.isNotEmpty() }
            )
        }
        return SupabasePullPageOutcome.Page(rows = out, upperBoundSeq = pageUpper)
    }

    private fun decodeTransactionsPage(
        elements: JsonArray,
        cursorSeq: Long,
        cursorId: String,
        requestedUpper: Long?
    ): SupabasePullPageOutcome<PulledCloudTransaction> {
        val out = ArrayList<PulledCloudTransaction>(elements.size)
        var prevSeq = cursorSeq
        var prevId = cursorId
        var pageUpper: Long? = null

        for (el in elements) {
            val dto = runCatching {
                json.decodeFromJsonElement(PulledTransactionDto.serializer(), el)
            }.getOrNull() ?: return SupabasePullPageOutcome.InvalidPayload(
                "$RPC_PULL_TRANSACTIONS row could not be decoded."
            )

            val id = dto.id?.trim().orEmpty()
            val accountId = dto.accountId?.trim().orEmpty()
            val idem = dto.idempotencyKey?.trim().orEmpty()
            val txType = dto.type?.let { raw ->
                TransactionType.entries.firstOrNull { it.name == raw.trim() }
            }
            val amountPaise = dto.amountPaise
            val description = dto.itemDescription?.trim().orEmpty()
            val txDateMs = dto.transactionDateEpochMs
            val createdMs = dto.createdAtEpochMs
            val isBackdated = dto.isBackdated
            val correctsTxId = dto.correctsTransactionId?.trim()?.takeIf { it.isNotEmpty() }
            val correctionReason = dto.correctionReason?.trim()?.takeIf { it.isNotEmpty() }
            val isReversed = dto.isReversedByCorrection
            val syncSeq = dto.syncSeq
            val receiptId = dto.serverReceiptId?.trim().orEmpty()
            val rowUpper = dto.upperBoundSeq

            val validCorrectionShape = if (correctsTxId == null) {
                correctionReason == null
            } else {
                correctsTxId != id && correctionReason != null && isReversed == false
            }

            if (id.isEmpty() || accountId.isEmpty() || idem.isEmpty() || txType == null ||
                amountPaise == null ||
                amountPaise !in OutboxPayloadCodec.MIN_TRANSACTION_AMOUNT_PAISE..OutboxPayloadCodec.MAX_TRANSACTION_AMOUNT_PAISE ||
                description.isEmpty() ||
                txDateMs == null || txDateMs <= 0L ||
                createdMs == null || createdMs <= 0L ||
                isBackdated == null || isReversed == null || !validCorrectionShape ||
                syncSeq == null || syncSeq <= 0L ||
                !RemoteSyncAckResult.isValidUuid(receiptId) ||
                rowUpper == null || rowUpper < syncSeq ||
                (requestedUpper != null && rowUpper > requestedUpper)
            ) {
                return SupabasePullPageOutcome.InvalidPayload(
                    "$RPC_PULL_TRANSACTIONS row '$id' failed integrity validation."
                )
            }
            if (!isStrictlyAfter(syncSeq, id, prevSeq, prevId)) {
                return SupabasePullPageOutcome.InvalidPayload(
                    "$RPC_PULL_TRANSACTIONS violated keyset ordering at ($syncSeq, $id)."
                )
            }
            if (pageUpper == null) {
                pageUpper = rowUpper
            } else if (pageUpper != rowUpper) {
                return SupabasePullPageOutcome.InvalidPayload(
                    "$RPC_PULL_TRANSACTIONS returned inconsistent upper_bound_seq within page."
                )
            }
            prevSeq = syncSeq
            prevId = id

            out += PulledCloudTransaction(
                id = id,
                accountId = accountId,
                idempotencyKey = idem,
                type = txType,
                amountPaise = amountPaise,
                itemDescription = description,
                transactionDateEpochMs = txDateMs,
                createdAtEpochMs = createdMs,
                isBackdated = isBackdated,
                correctsTransactionId = correctsTxId,
                correctionReason = correctionReason,
                isReversedByCorrection = isReversed,
                syncSeq = syncSeq,
                serverReceiptId = receiptId,
                upperBoundSeq = rowUpper,
                merchantId = dto.merchantId?.trim()?.takeIf { it.isNotEmpty() }
            )
        }
        return SupabasePullPageOutcome.Page(rows = out, upperBoundSeq = pageUpper)
    }

    private fun decodeAuditLogsPage(
        elements: JsonArray,
        cursorSeq: Long,
        cursorId: String,
        requestedUpper: Long?
    ): SupabasePullPageOutcome<PulledCloudAuditLog> {
        val out = ArrayList<PulledCloudAuditLog>(elements.size)
        var prevSeq = cursorSeq
        var prevId = cursorId
        var pageUpper: Long? = null

        for (el in elements) {
            val dto = runCatching {
                json.decodeFromJsonElement(PulledAuditLogDto.serializer(), el)
            }.getOrNull() ?: return SupabasePullPageOutcome.InvalidPayload(
                "$RPC_PULL_AUDIT_LOGS row could not be decoded."
            )

            val id = dto.id?.trim().orEmpty()
            val accountId = dto.accountId?.trim().orEmpty()
            val transactionId = dto.transactionId?.trim().orEmpty()
            val actionType = dto.actionType?.trim().orEmpty()
            val summary = dto.summary?.trim().orEmpty()
            val prevAmount = dto.previousAmountPaise
            val newAmount = dto.newAmountPaise
            val timestampMs = dto.timestampEpochMs
            val syncSeq = dto.syncSeq
            val rowUpper = dto.upperBoundSeq

            val validActionAmounts = when (actionType) {
                "CREATED" -> prevAmount == null
                "CORRECTED" -> prevAmount != null &&
                    prevAmount in OutboxPayloadCodec.MIN_TRANSACTION_AMOUNT_PAISE..OutboxPayloadCodec.MAX_TRANSACTION_AMOUNT_PAISE
                else -> false
            }

            if (id.isEmpty() || accountId.isEmpty() || transactionId.isEmpty() || summary.isEmpty() ||
                !validActionAmounts ||
                newAmount == null ||
                newAmount !in OutboxPayloadCodec.MIN_TRANSACTION_AMOUNT_PAISE..OutboxPayloadCodec.MAX_TRANSACTION_AMOUNT_PAISE ||
                timestampMs == null || timestampMs <= 0L ||
                syncSeq == null || syncSeq <= 0L ||
                rowUpper == null || rowUpper < syncSeq ||
                (requestedUpper != null && rowUpper > requestedUpper)
            ) {
                return SupabasePullPageOutcome.InvalidPayload(
                    "$RPC_PULL_AUDIT_LOGS row '$id' failed integrity validation."
                )
            }
            if (!isStrictlyAfter(syncSeq, id, prevSeq, prevId)) {
                return SupabasePullPageOutcome.InvalidPayload(
                    "$RPC_PULL_AUDIT_LOGS violated keyset ordering at ($syncSeq, $id)."
                )
            }
            if (pageUpper == null) {
                pageUpper = rowUpper
            } else if (pageUpper != rowUpper) {
                return SupabasePullPageOutcome.InvalidPayload(
                    "$RPC_PULL_AUDIT_LOGS returned inconsistent upper_bound_seq within page."
                )
            }
            prevSeq = syncSeq
            prevId = id

            out += PulledCloudAuditLog(
                id = id,
                accountId = accountId,
                transactionId = transactionId,
                actionType = actionType,
                summary = summary,
                previousAmountPaise = prevAmount,
                newAmountPaise = newAmount,
                timestampEpochMs = timestampMs,
                syncSeq = syncSeq,
                upperBoundSeq = rowUpper,
                merchantId = dto.merchantId?.trim()?.takeIf { it.isNotEmpty() }
            )
        }
        return SupabasePullPageOutcome.Page(rows = out, upperBoundSeq = pageUpper)
    }

    private fun isStrictlyAfter(seq: Long, id: String, prevSeq: Long, prevId: String): Boolean =
        seq > prevSeq || (seq == prevSeq && id > prevId)

    @Serializable
    private data class PullRequestDto(
        @SerialName("p_cursor_seq") val cursorSeq: Long,
        @SerialName("p_cursor_id") val cursorId: String,
        @SerialName("p_upper_bound_seq") val upperBoundSeq: Long?,
        @SerialName("p_page_size") val pageSize: Int
    )

    @Serializable
    private data class PulledAccountDto(
        val id: String? = null,
        @SerialName("idempotency_key") val idempotencyKey: String? = null,
        @SerialName("page_number") val pageNumber: Int? = null,
        val name: String? = null,
        @SerialName("account_type") val accountType: String? = null,
        @SerialName("opening_balance_paise") val openingBalancePaise: Long? = null,
        @SerialName("village_or_notes") val villageOrNotes: String? = null,
        @SerialName("created_at_epoch_ms") val createdAtEpochMs: Long? = null,
        @SerialName("updated_at_epoch_ms") val updatedAtEpochMs: Long? = null,
        @SerialName("sync_seq") val syncSeq: Long? = null,
        @SerialName("server_receipt_id") val serverReceiptId: String? = null,
        @SerialName("upper_bound_seq") val upperBoundSeq: Long? = null,
        @SerialName("merchant_id") val merchantId: String? = null
    )

    @Serializable
    private data class PulledTransactionDto(
        val id: String? = null,
        @SerialName("account_id") val accountId: String? = null,
        @SerialName("idempotency_key") val idempotencyKey: String? = null,
        val type: String? = null,
        @SerialName("amount_paise") val amountPaise: Long? = null,
        @SerialName("item_description") val itemDescription: String? = null,
        @SerialName("transaction_date_epoch_ms") val transactionDateEpochMs: Long? = null,
        @SerialName("created_at_epoch_ms") val createdAtEpochMs: Long? = null,
        @SerialName("is_backdated") val isBackdated: Boolean? = null,
        @SerialName("corrects_transaction_id") val correctsTransactionId: String? = null,
        @SerialName("correction_reason") val correctionReason: String? = null,
        @SerialName("is_reversed_by_correction") val isReversedByCorrection: Boolean? = null,
        @SerialName("sync_seq") val syncSeq: Long? = null,
        @SerialName("server_receipt_id") val serverReceiptId: String? = null,
        @SerialName("upper_bound_seq") val upperBoundSeq: Long? = null,
        @SerialName("merchant_id") val merchantId: String? = null
    )

    @Serializable
    private data class PulledAuditLogDto(
        val id: String? = null,
        @SerialName("account_id") val accountId: String? = null,
        @SerialName("transaction_id") val transactionId: String? = null,
        @SerialName("action_type") val actionType: String? = null,
        val summary: String? = null,
        @SerialName("previous_amount_paise") val previousAmountPaise: Long? = null,
        @SerialName("new_amount_paise") val newAmountPaise: Long? = null,
        @SerialName("timestamp_epoch_ms") val timestampEpochMs: Long? = null,
        @SerialName("sync_seq") val syncSeq: Long? = null,
        @SerialName("upper_bound_seq") val upperBoundSeq: Long? = null,
        @SerialName("merchant_id") val merchantId: String? = null
    )

    companion object {
        const val RPC_PULL_ACCOUNTS = "rpc_pull_accounts"
        const val RPC_PULL_TRANSACTIONS = "rpc_pull_transactions"
        const val RPC_PULL_AUDIT_LOGS = "rpc_pull_audit_logs"
    }
}
