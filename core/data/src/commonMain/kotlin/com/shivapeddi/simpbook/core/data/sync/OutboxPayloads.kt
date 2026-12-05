package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Versioned, immutable, byte-stable outbox payload for `public.rpc_sync_create_account`.
 *
 * Security & privacy invariants:
 * - Strictly excludes `phoneNumber` (local-only PII; never uploaded to cloud).
 * - Snapshots [updatedAtEpochMs] at creation time (`== createdAtEpochMs`) so subsequent local
 *   transaction activity never mutates the queued creation payload and never triggers
 *   Phase 3A SQLSTATE `40903` (`IDEMPOTENCY_KEY_REUSE_MISMATCH`) on retry.
 */
@Serializable
data class AccountOutboxPayloadV2(
    val schemaVersion: Int = OutboxPayloadCodec.CURRENT_SCHEMA_VERSION,
    val id: String,
    val idempotencyKey: String,
    val pageNumber: Int,
    val name: String,
    val accountType: String,
    val openingBalancePaise: Long,
    val villageOrNotes: String = "",
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
) {
    init {
        require(schemaVersion == OutboxPayloadCodec.CURRENT_SCHEMA_VERSION) {
            "Unsupported account outbox schemaVersion: $schemaVersion"
        }
        require(id.isNotBlank()) { "Account id cannot be blank." }
        require(idempotencyKey.isNotBlank()) { "Account idempotencyKey cannot be blank." }
        require(pageNumber >= 1) { "Account pageNumber must be >= 1." }
        require(name.isNotBlank()) { "Account name cannot be blank." }
        require(AccountType.entries.any { it.name == accountType }) {
            "Unsupported accountType: $accountType"
        }
        require(openingBalancePaise in 0L..OutboxPayloadCodec.MAX_OPENING_BALANCE_PAISE) {
            "openingBalancePaise out of Phase 3A bounds: $openingBalancePaise"
        }
        require(createdAtEpochMs > 0L) { "createdAtEpochMs must be positive." }
        require(updatedAtEpochMs >= createdAtEpochMs) {
            "updatedAtEpochMs must be >= createdAtEpochMs."
        }
    }
}

/**
 * Versioned, immutable, byte-stable outbox payload for `public.rpc_sync_record_transaction`.
 *
 * Privacy & accounting invariants:
 * - Strictly excludes `voiceTranscript` (local-only voice data; never uploaded to cloud).
 * - Preserves integer [amountPaise] strictly in Phase 3A bounds (`1..1_000_000_000`).
 * - Embeds the paired [auditLogId] and [auditSummary] created atomically in local Room.
 */
@Serializable
data class TransactionOutboxPayloadV2(
    val schemaVersion: Int = OutboxPayloadCodec.CURRENT_SCHEMA_VERSION,
    val id: String,
    val accountId: String,
    val idempotencyKey: String,
    val type: String,
    val amountPaise: Long,
    val itemDescription: String,
    val transactionDateEpochMs: Long,
    val createdAtEpochMs: Long,
    val isBackdated: Boolean,
    val auditLogId: String,
    val auditSummary: String
) {
    init {
        require(schemaVersion == OutboxPayloadCodec.CURRENT_SCHEMA_VERSION) {
            "Unsupported transaction outbox schemaVersion: $schemaVersion"
        }
        require(id.isNotBlank()) { "Transaction id cannot be blank." }
        require(accountId.isNotBlank()) { "Transaction accountId cannot be blank." }
        require(idempotencyKey.isNotBlank()) { "Transaction idempotencyKey cannot be blank." }
        require(TransactionType.entries.any { it.name == type }) {
            "Unsupported transaction type: $type"
        }
        require(amountPaise in OutboxPayloadCodec.MIN_TRANSACTION_AMOUNT_PAISE..OutboxPayloadCodec.MAX_TRANSACTION_AMOUNT_PAISE) {
            "amountPaise out of Phase 3A bounds: $amountPaise"
        }
        require(itemDescription.isNotBlank()) { "itemDescription cannot be blank." }
        require(transactionDateEpochMs > 0L) { "transactionDateEpochMs must be positive." }
        require(createdAtEpochMs > 0L) { "createdAtEpochMs must be positive." }
        require(auditLogId.isNotBlank()) { "auditLogId cannot be blank." }
        require(auditSummary.isNotBlank()) { "auditSummary cannot be blank." }
    }
}

/**
 * Versioned, immutable, byte-stable outbox payload for `public.rpc_sync_record_correction`.
 *
 * Accounting & audit invariants:
 * - Matches all 13 parameters of `public.rpc_sync_record_correction`.
 * - Carries explicit [correctionReason], [auditLogId], and [auditSummary].
 * - Strictly excludes `voiceTranscript` and `phoneNumber`.
 */
@Serializable
data class CorrectionOutboxPayloadV2(
    val schemaVersion: Int = OutboxPayloadCodec.CURRENT_SCHEMA_VERSION,
    val correctionId: String,
    val originalTransactionId: String,
    val accountId: String,
    val idempotencyKey: String,
    val newType: String,
    val newAmountPaise: Long,
    val newItemDescription: String,
    val correctionReason: String,
    val transactionDateEpochMs: Long,
    val createdAtEpochMs: Long,
    val isBackdated: Boolean,
    val auditLogId: String,
    val auditSummary: String
) {
    init {
        require(schemaVersion == OutboxPayloadCodec.CURRENT_SCHEMA_VERSION) {
            "Unsupported correction outbox schemaVersion: $schemaVersion"
        }
        require(correctionId.isNotBlank()) { "correctionId cannot be blank." }
        require(originalTransactionId.isNotBlank()) { "originalTransactionId cannot be blank." }
        require(correctionId != originalTransactionId) {
            "correctionId cannot equal originalTransactionId."
        }
        require(accountId.isNotBlank()) { "accountId cannot be blank." }
        require(idempotencyKey.isNotBlank()) { "idempotencyKey cannot be blank." }
        require(TransactionType.entries.any { it.name == newType }) {
            "Unsupported correction transaction type: $newType"
        }
        require(newAmountPaise in OutboxPayloadCodec.MIN_TRANSACTION_AMOUNT_PAISE..OutboxPayloadCodec.MAX_TRANSACTION_AMOUNT_PAISE) {
            "newAmountPaise out of Phase 3A bounds: $newAmountPaise"
        }
        require(newItemDescription.isNotBlank()) { "newItemDescription cannot be blank." }
        require(correctionReason.isNotBlank()) { "correctionReason cannot be blank." }
        require(transactionDateEpochMs > 0L) { "transactionDateEpochMs must be positive." }
        require(createdAtEpochMs > 0L) { "createdAtEpochMs must be positive." }
        require(auditLogId.isNotBlank()) { "auditLogId cannot be blank." }
        require(auditSummary.isNotBlank()) { "auditSummary cannot be blank." }
    }
}

/**
 * Canonical, deterministic serializer/deserializer for Simpbook v2 outbox payloads.
 */
object OutboxPayloadCodec {
    const val CURRENT_SCHEMA_VERSION: Int = 2

    /** Phase 3A SQL check constraint: `opening_balance_paise BETWEEN 0 AND 100000000000` (Rs 100 crore). */
    const val MAX_OPENING_BALANCE_PAISE: Long = 100_000_000_000L

    /** Phase 3A SQL check constraint: `amount_paise BETWEEN 1 AND 1000000000` (Rs 1 crore). */
    const val MIN_TRANSACTION_AMOUNT_PAISE: Long = 1L
    const val MAX_TRANSACTION_AMOUNT_PAISE: Long = 1_000_000_000L

    @OptIn(ExperimentalSerializationApi::class)
    private val canonicalJson: Json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = false
        prettyPrint = false
    }

    private val lenientInspectJson: Json = Json {
        ignoreUnknownKeys = true
    }

    fun encodeAccount(payload: AccountOutboxPayloadV2): String =
        canonicalJson.encodeToString(payload)

    fun decodeAccount(payloadJson: String): Result<AccountOutboxPayloadV2> =
        runCatching { canonicalJson.decodeFromString<AccountOutboxPayloadV2>(payloadJson) }

    fun encodeTransaction(payload: TransactionOutboxPayloadV2): String =
        canonicalJson.encodeToString(payload)

    fun decodeTransaction(payloadJson: String): Result<TransactionOutboxPayloadV2> =
        runCatching { canonicalJson.decodeFromString<TransactionOutboxPayloadV2>(payloadJson) }

    fun encodeCorrection(payload: CorrectionOutboxPayloadV2): String =
        canonicalJson.encodeToString(payload)

    fun decodeCorrection(payloadJson: String): Result<CorrectionOutboxPayloadV2> =
        runCatching { canonicalJson.decodeFromString<CorrectionOutboxPayloadV2>(payloadJson) }

    /**
     * Returns `true` when [payloadJson] is a JSON object with `schemaVersion == 2`.
     */
    fun isCurrentSchemaVersion(payloadJson: String): Boolean {
        val obj = runCatching {
            lenientInspectJson.parseToJsonElement(payloadJson) as? JsonObject
        }.getOrNull() ?: return false
        return obj["schemaVersion"]?.jsonPrimitive?.intOrNull == CURRENT_SCHEMA_VERSION
    }

    /**
     * Extracts the corrected original transaction id from either a v2 payload (`originalTransactionId`)
     * or a legacy v1 payload (`correctsTransactionId`).
     */
    fun extractOriginalTransactionIdOrNull(payloadJson: String): String? {
        val obj = runCatching {
            lenientInspectJson.parseToJsonElement(payloadJson) as? JsonObject
        }.getOrNull() ?: return null
        val v2 = obj["originalTransactionId"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        if (v2 != null) return v2
        return obj["correctsTransactionId"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
    }
}
