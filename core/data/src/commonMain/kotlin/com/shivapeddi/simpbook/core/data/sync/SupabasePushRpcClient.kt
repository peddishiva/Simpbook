package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.sync.CloudAuthProvider
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import io.ktor.client.HttpClient
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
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
import kotlinx.serialization.json.JsonObject

/**
 * Structured wire outcome returned by [SupabasePushRpcExecutor] for a single Phase 3A push RPC.
 */
sealed interface SupabasePushRpcOutcome {
    data class Acknowledged(
        val ack: RemoteSyncAckResult.Acknowledged
    ) : SupabasePushRpcOutcome

    data class HttpError(
        val error: SupabaseClassifiedError
    ) : SupabasePushRpcOutcome

    data class InvalidAcknowledgement(
        val message: String
    ) : SupabasePushRpcOutcome

    data class TransportFailure(
        val isTimeout: Boolean,
        val isOffline: Boolean,
        val message: String,
        val cause: Throwable? = null
    ) : SupabasePushRpcOutcome
}

/**
 * Pure KMP execution contract for the three Phase 3A authenticated push RPCs.
 * Allows higher-level modules (such as `:app`) to orchestrate push sync and run
 * deterministic JVM tests without depending directly on Ktor client internals.
 */
interface SupabasePushRpcExecutor {
    suspend fun pushAccount(
        accessToken: String,
        payload: AccountOutboxPayloadV2
    ): SupabasePushRpcOutcome

    suspend fun pushTransaction(
        accessToken: String,
        payload: TransactionOutboxPayloadV2
    ): SupabasePushRpcOutcome

    suspend fun pushCorrection(
        accessToken: String,
        payload: CorrectionOutboxPayloadV2
    ): SupabasePushRpcOutcome
}

/**
 * Pure KMP Ktor RPC client invoking the three Phase 3A authenticated push RPCs:
 * - `public.rpc_sync_create_account`
 * - `public.rpc_sync_record_transaction`
 * - `public.rpc_sync_record_correction`
 *
 * Security & privacy invariants:
 * - Authenticates strictly via the user's Supabase JWT (`Authorization: Bearer <accessToken>`)
 *   paired with the client publishable `apikey`.
 * - Never sends `merchant_id`, `phone_number`, or `voice_transcript`.
 * - Validates every server acknowledgement strictly (entityId, idempotencyKey, RFC 4122 UUID
 *   `server_receipt_id`, positive `server_timestamp_epoch_ms`, positive `sync_seq`, and
 *   `resolved_page_number >= 1` for accounts) before returning [SupabasePushRpcOutcome.Acknowledged].
 */
class SupabasePushRpcClient(
    private val config: SupabaseConfig,
    private val httpClient: HttpClient
) : SupabasePushRpcExecutor {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override suspend fun pushAccount(
        accessToken: String,
        payload: AccountOutboxPayloadV2
    ): SupabasePushRpcOutcome {
        val body = json.encodeToString(
            SyncCreateAccountRequestDto(
                id = payload.id,
                idempotencyKey = payload.idempotencyKey,
                pageNumber = payload.pageNumber,
                name = payload.name,
                accountType = payload.accountType,
                openingBalancePaise = payload.openingBalancePaise,
                villageOrNotes = payload.villageOrNotes,
                createdAtEpochMs = payload.createdAtEpochMs,
                updatedAtEpochMs = payload.updatedAtEpochMs
            )
        )
        return executePushRpc(
            rpcName = RPC_SYNC_CREATE_ACCOUNT,
            accessToken = accessToken,
            requestBodyJson = body,
            expectedEntityId = payload.id,
            expectedIdempotencyKey = payload.idempotencyKey,
            requireResolvedPageNumber = true
        )
    }

    override suspend fun pushTransaction(
        accessToken: String,
        payload: TransactionOutboxPayloadV2
    ): SupabasePushRpcOutcome {
        val body = json.encodeToString(
            SyncRecordTransactionRequestDto(
                id = payload.id,
                accountId = payload.accountId,
                idempotencyKey = payload.idempotencyKey,
                type = payload.type,
                amountPaise = payload.amountPaise,
                itemDescription = payload.itemDescription,
                transactionDateEpochMs = payload.transactionDateEpochMs,
                createdAtEpochMs = payload.createdAtEpochMs,
                isBackdated = payload.isBackdated,
                auditLogId = payload.auditLogId,
                auditSummary = payload.auditSummary
            )
        )
        return executePushRpc(
            rpcName = RPC_SYNC_RECORD_TRANSACTION,
            accessToken = accessToken,
            requestBodyJson = body,
            expectedEntityId = payload.id,
            expectedIdempotencyKey = payload.idempotencyKey,
            requireResolvedPageNumber = false
        )
    }

    override suspend fun pushCorrection(
        accessToken: String,
        payload: CorrectionOutboxPayloadV2
    ): SupabasePushRpcOutcome {
        val body = json.encodeToString(
            SyncRecordCorrectionRequestDto(
                correctionId = payload.correctionId,
                originalTransactionId = payload.originalTransactionId,
                accountId = payload.accountId,
                idempotencyKey = payload.idempotencyKey,
                newType = payload.newType,
                newAmountPaise = payload.newAmountPaise,
                newItemDescription = payload.newItemDescription,
                correctionReason = payload.correctionReason,
                transactionDateEpochMs = payload.transactionDateEpochMs,
                createdAtEpochMs = payload.createdAtEpochMs,
                isBackdated = payload.isBackdated,
                auditLogId = payload.auditLogId,
                auditSummary = payload.auditSummary
            )
        )
        return executePushRpc(
            rpcName = RPC_SYNC_RECORD_CORRECTION,
            accessToken = accessToken,
            requestBodyJson = body,
            expectedEntityId = payload.correctionId,
            expectedIdempotencyKey = payload.idempotencyKey,
            requireResolvedPageNumber = false
        )
    }

    private suspend fun executePushRpc(
        rpcName: String,
        accessToken: String,
        requestBodyJson: String,
        expectedEntityId: String,
        expectedIdempotencyKey: String,
        requireResolvedPageNumber: Boolean
    ): SupabasePushRpcOutcome {
        val cleanToken = accessToken.trim()
        if (cleanToken.isEmpty()) {
            return SupabasePushRpcOutcome.HttpError(
                SupabaseClassifiedError.AuthenticationRequired(
                    httpStatus = 401,
                    errorCode = "28000",
                    message = "Authenticated access token is required for push synchronization."
                )
            )
        }

        return try {
            val response = httpClient.post(config.rpcUrl(rpcName)) {
                header("apikey", config.publishableKey)
                header(HttpHeaders.Authorization, "Bearer $cleanToken")
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                setBody(requestBodyJson)
            }
            val bodyText = response.bodyAsText()
            if (!response.status.isSuccess()) {
                val classified = SupabasePostgrestErrorParser.parse(response.status.value, bodyText)
                return SupabasePushRpcOutcome.HttpError(classified)
            }
            parseAndValidateAck(
                rpcName = rpcName,
                bodyText = bodyText,
                expectedEntityId = expectedEntityId,
                expectedIdempotencyKey = expectedIdempotencyKey,
                requireResolvedPageNumber = requireResolvedPageNumber
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: HttpRequestTimeoutException) {
            SupabasePushRpcOutcome.TransportFailure(
                isTimeout = true,
                isOffline = false,
                message = e.message ?: "Push sync request timed out.",
                cause = e
            )
        } catch (e: ConnectTimeoutException) {
            SupabasePushRpcOutcome.TransportFailure(
                isTimeout = true,
                isOffline = false,
                message = e.message ?: "Push sync connection timed out.",
                cause = e
            )
        } catch (e: SocketTimeoutException) {
            SupabasePushRpcOutcome.TransportFailure(
                isTimeout = true,
                isOffline = false,
                message = e.message ?: "Push sync socket timed out.",
                cause = e
            )
        } catch (e: Exception) {
            classifyTransportException(e)
        }
    }

    private fun parseAndValidateAck(
        rpcName: String,
        bodyText: String,
        expectedEntityId: String,
        expectedIdempotencyKey: String,
        requireResolvedPageNumber: Boolean
    ): SupabasePushRpcOutcome {
        val element = runCatching { json.parseToJsonElement(bodyText) }.getOrNull()
            ?: return SupabasePushRpcOutcome.InvalidAcknowledgement(
                "$rpcName returned non-JSON acknowledgement payload."
            )

        val rowElement = when (element) {
            is JsonArray -> {
                if (element.size != 1) {
                    return SupabasePushRpcOutcome.InvalidAcknowledgement(
                        "$rpcName returned ${element.size} acknowledgement rows; expected exactly 1."
                    )
                }
                element[0]
            }
            is JsonObject -> element
            else -> return SupabasePushRpcOutcome.InvalidAcknowledgement(
                "$rpcName returned unexpected JSON shape."
            )
        }

        val dto = runCatching {
            json.decodeFromJsonElement(PushAckResponseDto.serializer(), rowElement)
        }.getOrNull() ?: return SupabasePushRpcOutcome.InvalidAcknowledgement(
            "$rpcName acknowledgement row could not be decoded."
        )

        val entityId = dto.entityId?.trim().orEmpty()
        val idempotencyKey = dto.idempotencyKey?.trim().orEmpty()
        val receiptId = dto.serverReceiptId?.trim().orEmpty()
        val serverTimestamp = dto.serverTimestampEpochMs
        val syncSeq = dto.syncSeq
        val wasDuplicate = dto.wasDuplicate
        val resolvedPage = dto.resolvedPageNumber

        if (entityId != expectedEntityId) {
            return SupabasePushRpcOutcome.InvalidAcknowledgement(
                "$rpcName receipt entity_id mismatch."
            )
        }
        if (idempotencyKey != expectedIdempotencyKey) {
            return SupabasePushRpcOutcome.InvalidAcknowledgement(
                "$rpcName receipt idempotency_key mismatch."
            )
        }
        if (!RemoteSyncAckResult.isValidUuid(receiptId)) {
            return SupabasePushRpcOutcome.InvalidAcknowledgement(
                "$rpcName returned missing or non-UUID server_receipt_id."
            )
        }
        if (serverTimestamp == null || serverTimestamp <= 0L) {
            return SupabasePushRpcOutcome.InvalidAcknowledgement(
                "$rpcName returned missing or non-positive server_timestamp_epoch_ms."
            )
        }
        if (syncSeq == null || syncSeq <= 0L) {
            return SupabasePushRpcOutcome.InvalidAcknowledgement(
                "$rpcName returned missing or non-positive sync_seq."
            )
        }
        if (wasDuplicate == null) {
            return SupabasePushRpcOutcome.InvalidAcknowledgement(
                "$rpcName returned missing was_duplicate flag."
            )
        }
        if (requireResolvedPageNumber && (resolvedPage == null || resolvedPage < 1)) {
            return SupabasePushRpcOutcome.InvalidAcknowledgement(
                "$rpcName returned missing or invalid resolved_page_number."
            )
        }

        return SupabasePushRpcOutcome.Acknowledged(
            RemoteSyncAckResult.Acknowledged(
                entityId = entityId,
                idempotencyKey = idempotencyKey,
                serverReceiptId = receiptId,
                serverTimestampEpochMs = serverTimestamp,
                wasDuplicate = wasDuplicate,
                serverSyncSeq = syncSeq,
                resolvedPageNumber = if (requireResolvedPageNumber) resolvedPage else null
            )
        )
    }

    private fun classifyTransportException(e: Exception): SupabasePushRpcOutcome.TransportFailure {
        val chainNames = buildList {
            var cursor: Throwable? = e
            var depth = 0
            while (cursor != null && depth < 6) {
                add(cursor::class.simpleName.orEmpty().lowercase())
                cursor = cursor.cause
                depth++
            }
        }
        val lowerMsg = e.message.orEmpty().lowercase()
        val isTimeout = chainNames.any { it.contains("timeout") } || lowerMsg.contains("timed out")
        val isOffline = !isTimeout && (
            chainNames.any {
                it.contains("unknownhost") ||
                    it.contains("noroutetohost") ||
                    it.contains("connectexception") ||
                    it.contains("unresolvedaddress")
            } ||
                lowerMsg.contains("unable to resolve host") ||
                lowerMsg.contains("network is unreachable") ||
                lowerMsg.contains("failed to connect")
            )
        return SupabasePushRpcOutcome.TransportFailure(
            isTimeout = isTimeout,
            isOffline = isOffline,
            message = e.message ?: "Network failure during push synchronization.",
            cause = e
        )
    }

    @Serializable
    private data class SyncCreateAccountRequestDto(
        @SerialName("p_id") val id: String,
        @SerialName("p_idempotency_key") val idempotencyKey: String,
        @SerialName("p_page_number") val pageNumber: Int,
        @SerialName("p_name") val name: String,
        @SerialName("p_account_type") val accountType: String,
        @SerialName("p_opening_balance_paise") val openingBalancePaise: Long,
        @SerialName("p_village_or_notes") val villageOrNotes: String,
        @SerialName("p_created_at_epoch_ms") val createdAtEpochMs: Long,
        @SerialName("p_updated_at_epoch_ms") val updatedAtEpochMs: Long
    )

    @Serializable
    private data class SyncRecordTransactionRequestDto(
        @SerialName("p_id") val id: String,
        @SerialName("p_account_id") val accountId: String,
        @SerialName("p_idempotency_key") val idempotencyKey: String,
        @SerialName("p_type") val type: String,
        @SerialName("p_amount_paise") val amountPaise: Long,
        @SerialName("p_item_description") val itemDescription: String,
        @SerialName("p_transaction_date_epoch_ms") val transactionDateEpochMs: Long,
        @SerialName("p_created_at_epoch_ms") val createdAtEpochMs: Long,
        @SerialName("p_is_backdated") val isBackdated: Boolean,
        @SerialName("p_audit_log_id") val auditLogId: String,
        @SerialName("p_audit_summary") val auditSummary: String
    )

    @Serializable
    private data class SyncRecordCorrectionRequestDto(
        @SerialName("p_correction_id") val correctionId: String,
        @SerialName("p_original_transaction_id") val originalTransactionId: String,
        @SerialName("p_account_id") val accountId: String,
        @SerialName("p_idempotency_key") val idempotencyKey: String,
        @SerialName("p_new_type") val newType: String,
        @SerialName("p_new_amount_paise") val newAmountPaise: Long,
        @SerialName("p_new_item_description") val newItemDescription: String,
        @SerialName("p_correction_reason") val correctionReason: String,
        @SerialName("p_transaction_date_epoch_ms") val transactionDateEpochMs: Long,
        @SerialName("p_created_at_epoch_ms") val createdAtEpochMs: Long,
        @SerialName("p_is_backdated") val isBackdated: Boolean,
        @SerialName("p_audit_log_id") val auditLogId: String,
        @SerialName("p_audit_summary") val auditSummary: String
    )

    @Serializable
    private data class PushAckResponseDto(
        @SerialName("entity_id") val entityId: String? = null,
        @SerialName("idempotency_key") val idempotencyKey: String? = null,
        @SerialName("server_receipt_id") val serverReceiptId: String? = null,
        @SerialName("server_timestamp_epoch_ms") val serverTimestampEpochMs: Long? = null,
        @SerialName("was_duplicate") val wasDuplicate: Boolean? = null,
        @SerialName("resolved_page_number") val resolvedPageNumber: Int? = null,
        @SerialName("sync_seq") val syncSeq: Long? = null
    )

    companion object {
        const val RPC_SYNC_CREATE_ACCOUNT = "rpc_sync_create_account"
        const val RPC_SYNC_RECORD_TRANSACTION = "rpc_sync_record_transaction"
        const val RPC_SYNC_RECORD_CORRECTION = "rpc_sync_record_correction"
    }
}

/**
 * Encapsulates Ktor [HttpClient] lifecycle and all three Phase 3A/3B Supabase clients
 * (`authClient`, `bootstrapClient`, `pushRpcClient`) inside `:core:data` with hardened
 * timeouts and zero token/header logging.
 */
class SupabaseSyncClientBundle private constructor(
    private val httpClient: HttpClient,
    val authClient: CloudAuthProvider,
    val bootstrapClient: MerchantBootstrapProvider,
    val pushRpcClient: SupabasePushRpcExecutor
) {
    fun close() {
        httpClient.close()
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_SOCKET_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_REQUEST_TIMEOUT_MS: Long = 20_000L

        fun create(
            config: SupabaseConfig,
            connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
            socketTimeoutMs: Long = DEFAULT_SOCKET_TIMEOUT_MS,
            requestTimeoutMs: Long = DEFAULT_REQUEST_TIMEOUT_MS
        ): SupabaseSyncClientBundle {
            val client = HttpClient {
                expectSuccess = false
                install(HttpTimeout) {
                    connectTimeoutMillis = connectTimeoutMs
                    socketTimeoutMillis = socketTimeoutMs
                    requestTimeoutMillis = requestTimeoutMs
                }
            }
            return SupabaseSyncClientBundle(
                httpClient = client,
                authClient = SupabaseAuthClient(config = config, httpClient = client),
                bootstrapClient = SupabaseMerchantBootstrapClient(config = config, httpClient = client),
                pushRpcClient = SupabasePushRpcClient(config = config, httpClient = client)
            )
        }
    }
}
