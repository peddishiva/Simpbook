package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SupabasePushRpcClientTest {

    private val testConfig = SupabaseConfig(
        projectUrl = "https://devproject.supabase.co/",
        publishableKey = "sb_publishable_test_client_key_1234567890"
    )

    private val json = Json { ignoreUnknownKeys = false }

    private val sampleAccountPayload = AccountOutboxPayloadV2(
        id = "acc_101",
        idempotencyKey = "acc_create_acc_101",
        pageNumber = 4,
        name = "Ramesh Kirana",
        accountType = "CUSTOMER",
        openingBalancePaise = 25_050L,
        villageOrNotes = "Main Market",
        createdAtEpochMs = 1_765_000_000_000L,
        updatedAtEpochMs = 1_765_000_000_000L
    )

    private val sampleTxPayload = TransactionOutboxPayloadV2(
        id = "tx_201",
        accountId = "acc_101",
        idempotencyKey = "idem_tx_201",
        type = "CREDIT_GIVEN",
        amountPaise = 59_950L,
        itemDescription = "Atta 10kg & Oil",
        transactionDateEpochMs = 1_765_000_010_000L,
        createdAtEpochMs = 1_765_000_015_000L,
        isBackdated = true,
        auditLogId = "audit_201",
        auditSummary = "Recorded Udhaar of ₹599.50 (Atta 10kg & Oil) [Backdated Entry]"
    )

    private val sampleCorrectionPayload = CorrectionOutboxPayloadV2(
        correctionId = "tx_corr_301",
        originalTransactionId = "tx_201",
        accountId = "acc_101",
        idempotencyKey = "corr_tx_201",
        newType = "CREDIT_GIVEN",
        newAmountPaise = 54_950L,
        newItemDescription = "Atta 9kg & Oil (Correction)",
        correctionReason = "Weight recount",
        transactionDateEpochMs = 1_765_000_010_000L,
        createdAtEpochMs = 1_765_000_050_000L,
        isBackdated = true,
        auditLogId = "audit_corr_301",
        auditSummary = "Corrected entry from ₹599.50 to ₹549.50. Reason: Weight recount"
    )

    @Test
    fun pushRpcsSendExactPhase3AWireFieldsHeadersAndExcludePiiAndMerchantId() = runTest {
        val capturedUrls = mutableListOf<String>()
        val capturedBodies = mutableListOf<String>()

        val accReceipt = "11111111-1111-4111-8111-111111111111"
        val txReceipt = "22222222-2222-4222-8222-222222222222"
        val corrReceipt = "33333333-3333-4333-8333-333333333333"

        val engine = MockEngine { request ->
            capturedUrls += request.url.toString()
            capturedBodies += request.body.toByteArray().decodeToString()
            assertEquals(testConfig.publishableKey, request.headers["apikey"])
            assertEquals("Bearer jwt_merchant_token", request.headers[HttpHeaders.Authorization])

            when {
                request.url.encodedPath.endsWith("/rpc/rpc_sync_create_account") -> respond(
                    content = """[{
                        "entity_id": "acc_101",
                        "idempotency_key": "acc_create_acc_101",
                        "server_receipt_id": "$accReceipt",
                        "server_timestamp_epoch_ms": 1765000100000,
                        "was_duplicate": false,
                        "resolved_page_number": 7,
                        "sync_seq": 10
                    }]""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                request.url.encodedPath.endsWith("/rpc/rpc_sync_record_transaction") -> respond(
                    // Verify single-object PostgREST response shape works too
                    content = """{
                        "entity_id": "tx_201",
                        "idempotency_key": "idem_tx_201",
                        "server_receipt_id": "$txReceipt",
                        "server_timestamp_epoch_ms": 1765000101000,
                        "was_duplicate": true,
                        "sync_seq": 11
                    }""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                request.url.encodedPath.endsWith("/rpc/rpc_sync_record_correction") -> respond(
                    content = """[{
                        "entity_id": "tx_corr_301",
                        "idempotency_key": "corr_tx_201",
                        "server_receipt_id": "$corrReceipt",
                        "server_timestamp_epoch_ms": 1765000102000,
                        "was_duplicate": false,
                        "sync_seq": 12
                    }]""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                else -> error("Unexpected RPC URL: ${request.url}")
            }
        }

        val client = SupabasePushRpcClient(testConfig, HttpClient(engine))

        // 1. Account push
        val accOutcome = client.pushAccount("jwt_merchant_token", sampleAccountPayload)
        assertTrue(accOutcome is SupabasePushRpcOutcome.Acknowledged)
        assertEquals(accReceipt, accOutcome.ack.serverReceiptId)
        assertEquals(10L, accOutcome.ack.serverSyncSeq)
        assertEquals(7, accOutcome.ack.resolvedPageNumber)
        assertFalse(accOutcome.ack.wasDuplicate)

        // 2. Transaction push
        val txOutcome = client.pushTransaction("jwt_merchant_token", sampleTxPayload)
        assertTrue(txOutcome is SupabasePushRpcOutcome.Acknowledged)
        assertEquals(txReceipt, txOutcome.ack.serverReceiptId)
        assertEquals(11L, txOutcome.ack.serverSyncSeq)
        assertNull(txOutcome.ack.resolvedPageNumber)
        assertTrue(txOutcome.ack.wasDuplicate)

        // 3. Correction push
        val corrOutcome = client.pushCorrection("jwt_merchant_token", sampleCorrectionPayload)
        assertTrue(corrOutcome is SupabasePushRpcOutcome.Acknowledged)
        assertEquals(corrReceipt, corrOutcome.ack.serverReceiptId)
        assertEquals(12L, corrOutcome.ack.serverSyncSeq)
        assertNull(corrOutcome.ack.resolvedPageNumber)
        assertFalse(corrOutcome.ack.wasDuplicate)

        // Verify exact URLs
        assertEquals(
            listOf(
                "https://devproject.supabase.co/rest/v1/rpc/rpc_sync_create_account",
                "https://devproject.supabase.co/rest/v1/rpc/rpc_sync_record_transaction",
                "https://devproject.supabase.co/rest/v1/rpc/rpc_sync_record_correction"
            ),
            capturedUrls
        )

        // Verify exact account JSON keys, integer paise, and absence of PII / merchant_id
        val accObj = json.parseToJsonElement(capturedBodies[0]).jsonObject
        assertEquals(
            setOf(
                "p_id",
                "p_idempotency_key",
                "p_page_number",
                "p_name",
                "p_account_type",
                "p_opening_balance_paise",
                "p_village_or_notes",
                "p_created_at_epoch_ms",
                "p_updated_at_epoch_ms"
            ),
            accObj.keys
        )
        assertEquals(25_050L, accObj["p_opening_balance_paise"]!!.jsonPrimitive.long)
        assertEquals(4, accObj["p_page_number"]!!.jsonPrimitive.int)
        assertFalse(capturedBodies[0].contains("merchant_id", ignoreCase = true))
        assertFalse(capturedBodies[0].contains("phone", ignoreCase = true))

        // Verify exact transaction JSON keys and absence of voice_transcript / merchant_id
        val txObj = json.parseToJsonElement(capturedBodies[1]).jsonObject
        assertEquals(
            setOf(
                "p_id",
                "p_account_id",
                "p_idempotency_key",
                "p_type",
                "p_amount_paise",
                "p_item_description",
                "p_transaction_date_epoch_ms",
                "p_created_at_epoch_ms",
                "p_is_backdated",
                "p_audit_log_id",
                "p_audit_summary"
            ),
            txObj.keys
        )
        assertEquals(59_950L, txObj["p_amount_paise"]!!.jsonPrimitive.long)
        assertTrue(txObj["p_is_backdated"]!!.jsonPrimitive.boolean)
        assertFalse(capturedBodies[1].contains("voice_transcript", ignoreCase = true))
        assertFalse(capturedBodies[1].contains("merchant_id", ignoreCase = true))

        // Verify exact correction JSON keys and absence of voice_transcript / merchant_id
        val corrObj = json.parseToJsonElement(capturedBodies[2]).jsonObject
        assertEquals(
            setOf(
                "p_correction_id",
                "p_original_transaction_id",
                "p_account_id",
                "p_idempotency_key",
                "p_new_type",
                "p_new_amount_paise",
                "p_new_item_description",
                "p_correction_reason",
                "p_transaction_date_epoch_ms",
                "p_created_at_epoch_ms",
                "p_is_backdated",
                "p_audit_log_id",
                "p_audit_summary"
            ),
            corrObj.keys
        )
        assertEquals(54_950L, corrObj["p_new_amount_paise"]!!.jsonPrimitive.long)
        assertEquals("tx_201", corrObj["p_original_transaction_id"]!!.jsonPrimitive.content)
        assertFalse(capturedBodies[2].contains("merchant_id", ignoreCase = true))
    }

    @Test
    fun pushClientStrictlyRejectsMalformedOrMismatchedAcknowledgements() = runTest {
        val validUuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val invalidBodies = listOf(
            "not json at all",
            "[]", // empty array
            """[
                {"entity_id":"acc_101","idempotency_key":"acc_create_acc_101","server_receipt_id":"$validUuid","server_timestamp_epoch_ms":1000,"was_duplicate":false,"resolved_page_number":1,"sync_seq":1},
                {"entity_id":"acc_101","idempotency_key":"acc_create_acc_101","server_receipt_id":"$validUuid","server_timestamp_epoch_ms":1000,"was_duplicate":false,"resolved_page_number":1,"sync_seq":2}
            ]""", // 2 rows
            """[{"entity_id":"acc_WRONG","idempotency_key":"acc_create_acc_101","server_receipt_id":"$validUuid","server_timestamp_epoch_ms":1000,"was_duplicate":false,"resolved_page_number":1,"sync_seq":1}]""",
            """[{"entity_id":"acc_101","idempotency_key":"wrong_key","server_receipt_id":"$validUuid","server_timestamp_epoch_ms":1000,"was_duplicate":false,"resolved_page_number":1,"sync_seq":1}]""",
            """[{"entity_id":"acc_101","idempotency_key":"acc_create_acc_101","server_receipt_id":"not-a-uuid","server_timestamp_epoch_ms":1000,"was_duplicate":false,"resolved_page_number":1,"sync_seq":1}]""",
            """[{"entity_id":"acc_101","idempotency_key":"acc_create_acc_101","server_receipt_id":"$validUuid","server_timestamp_epoch_ms":0,"was_duplicate":false,"resolved_page_number":1,"sync_seq":1}]""",
            """[{"entity_id":"acc_101","idempotency_key":"acc_create_acc_101","server_receipt_id":"$validUuid","server_timestamp_epoch_ms":1000,"was_duplicate":false,"resolved_page_number":1,"sync_seq":0}]""",
            """[{"entity_id":"acc_101","idempotency_key":"acc_create_acc_101","server_receipt_id":"$validUuid","server_timestamp_epoch_ms":1000,"resolved_page_number":1,"sync_seq":1}]""", // missing was_duplicate
            """[{"entity_id":"acc_101","idempotency_key":"acc_create_acc_101","server_receipt_id":"$validUuid","server_timestamp_epoch_ms":1000,"was_duplicate":false,"resolved_page_number":0,"sync_seq":1}]""", // resolved_page_number < 1
            """[{"entity_id":"acc_101","idempotency_key":"acc_create_acc_101","server_receipt_id":"$validUuid","server_timestamp_epoch_ms":1000,"was_duplicate":false,"sync_seq":1}]""" // missing resolved_page_number on account
        )

        var idx = 0
        val engine = MockEngine {
            val body = invalidBodies[idx++]
            respond(
                content = body,
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val client = SupabasePushRpcClient(testConfig, HttpClient(engine))

        repeat(invalidBodies.size) { attempt ->
            val outcome = client.pushAccount("jwt_valid", sampleAccountPayload)
            assertTrue(
                outcome is SupabasePushRpcOutcome.InvalidAcknowledgement,
                "Expected InvalidAcknowledgement for case #$attempt but got $outcome"
            )
        }
    }

    @Test
    fun pushClientClassifiesTransportTimeoutsOfflineAndBlankToken() = runTest {
        var mode = 0
        val engine = MockEngine {
            when (mode) {
                0 -> throw SocketTimeoutException("Read timed out")
                1 -> throw RuntimeException("Unable to resolve host devproject.supabase.co")
                else -> throw IllegalStateException("Connection reset by peer")
            }
        }
        val client = SupabasePushRpcClient(testConfig, HttpClient(engine))

        // Blank access token fails before hitting network
        val blankAuth = client.pushTransaction("   ", sampleTxPayload)
        assertTrue(blankAuth is SupabasePushRpcOutcome.HttpError)
        assertTrue(blankAuth.error is SupabaseClassifiedError.AuthenticationRequired)

        // Timeout
        mode = 0
        val timeout = client.pushTransaction("jwt_valid", sampleTxPayload)
        assertTrue(timeout is SupabasePushRpcOutcome.TransportFailure)
        assertTrue(timeout.isTimeout)
        assertFalse(timeout.isOffline)

        // Offline DNS failure
        mode = 1
        val offline = client.pushTransaction("jwt_valid", sampleTxPayload)
        assertTrue(offline is SupabasePushRpcOutcome.TransportFailure)
        assertFalse(offline.isTimeout)
        assertTrue(offline.isOffline)

        // Generic transport reset
        mode = 2
        val reset = client.pushTransaction("jwt_valid", sampleTxPayload)
        assertTrue(reset is SupabasePushRpcOutcome.TransportFailure)
        assertFalse(reset.isTimeout)
        assertFalse(reset.isOffline)
    }

    @Test
    fun postgrestErrorParserCoversCompletePhase3B2SqlStateAndHttpMatrix() {
        // 1. 40901 with DETAIL preserving winning correction ID
        val err40901 = SupabasePostgrestErrorParser.parse(
            409,
            """{"code":"40901","message":"CONFLICT_ALREADY_CORRECTED","details":"winning_correction_id=tx_corr_winner_99"}"""
        )
        assertTrue(err40901 is SupabaseClassifiedError.PermanentConflict)
        assertEquals("40901", err40901.sqlState)
        assertEquals("winning_correction_id=tx_corr_winner_99", err40901.detail)
        val ack40901 = err40901.toSyncAckResult() as RemoteSyncAckResult.PermanentConflict
        assertEquals("winning_correction_id=tx_corr_winner_99", ack40901.detail)

        // 2. 40902 and 40903
        assertTrue(
            SupabasePostgrestErrorParser.parse(409, """{"code":"40902","message":"CONFLICT_CANNOT_CORRECT_CORRECTION"}""")
                is SupabaseClassifiedError.PermanentConflict
        )
        assertTrue(
            SupabasePostgrestErrorParser.parse(409, """{"code":"40903","message":"IDEMPOTENCY_KEY_REUSE_MISMATCH"}""")
                is SupabaseClassifiedError.PermanentConflict
        )

        // 3. 28000 disambiguation: ACTIVE_MERCHANT_NOT_FOUND vs UNAUTHENTICATED vs ambiguous
        val err28000Inactive = SupabasePostgrestErrorParser.parse(
            400,
            """{"code":"28000","message":"ACTIVE_MERCHANT_NOT_FOUND: Merchant profile missing or not active"}"""
        )
        assertTrue(err28000Inactive is SupabaseClassifiedError.MerchantNotActive)

        val err28000Unauth = SupabasePostgrestErrorParser.parse(
            401,
            """{"code":"28000","message":"UNAUTHENTICATED: auth.uid() is null"}"""
        )
        assertTrue(err28000Unauth is SupabaseClassifiedError.AuthenticationRequired)

        val err28000Ambiguous = SupabasePostgrestErrorParser.parse(
            400,
            """{"code":"28000","message":"invalid authorization specification"}"""
        )
        assertTrue(err28000Ambiguous is SupabaseClassifiedError.AmbiguousAuthOrMerchant)

        // 4. Generic HTTP 403 and non-merchant 42501 -> Forbidden (AUTHORIZATION_FORBIDDEN, NOT auth refresh)
        val http403 = SupabasePostgrestErrorParser.parse(
            403,
            """{"message":"Permission denied for schema public"}"""
        )
        assertTrue(http403 is SupabaseClassifiedError.Forbidden)
        assertEquals(
            SyncFailureReason.AUTHORIZATION_FORBIDDEN,
            (http403.toSyncAckResult() as RemoteSyncAckResult.RetryableFailure).reason
        )

        val pg42501 = SupabasePostgrestErrorParser.parse(
            403,
            """{"code":"42501","message":"new row violates row-level security policy"}"""
        )
        assertTrue(pg42501 is SupabaseClassifiedError.Forbidden)
        assertEquals(
            SyncFailureReason.AUTHORIZATION_FORBIDDEN,
            (pg42501.toSyncAckResult() as RemoteSyncAckResult.RetryableFailure).reason
        )

        // 5. Explicit PGRST301 JWT failure -> AuthenticationRequired
        val pgrst301 = SupabasePostgrestErrorParser.parse(
            401,
            """{"code":"PGRST301","message":"JWT expired"}"""
        )
        assertTrue(pgrst301 is SupabaseClassifiedError.AuthenticationRequired)

        // 6. P0002 -> DependencyMissing
        val p0002 = SupabasePostgrestErrorParser.parse(
            404,
            """{"code":"P0002","message":"ACCOUNT_NOT_FOUND"}"""
        )
        assertTrue(p0002 is SupabaseClassifiedError.DependencyMissing)
        assertEquals(
            SyncFailureReason.DEPENDENCY_MISSING,
            (p0002.toSyncAckResult() as RemoteSyncAckResult.RetryableFailure).reason
        )

        // 7. 22023 INVALID_TRANSACTION_DATE -> retryable ClockSkew; other 22023/23514/22P02/23502 -> ValidationError (PermanentConflict)
        val clockSkew = SupabasePostgrestErrorParser.parse(
            400,
            """{"code":"22023","message":"INVALID_TRANSACTION_DATE: transaction date too far in future"}"""
        )
        assertTrue(clockSkew is SupabaseClassifiedError.ClockSkew)
        assertEquals(
            SyncFailureReason.CLOCK_SKEW,
            (clockSkew.toSyncAckResult() as RemoteSyncAckResult.RetryableFailure).reason
        )

        for (sqlState in listOf("22023", "23514", "22P02", "23502")) {
            val validation = SupabasePostgrestErrorParser.parse(
                400,
                """{"code":"$sqlState","message":"INVALID_AMOUNT_PAISE"}"""
            )
            assertTrue(validation is SupabaseClassifiedError.ValidationError, "Expected ValidationError for $sqlState")
            assertTrue(validation.toSyncAckResult() is RemoteSyncAckResult.PermanentConflict)
        }

        // 8. Transient PG lock/serialization/timeout errors + 429 + 408 + 503
        for (transientCode in listOf("55P03", "40001", "40P01", "57014")) {
            val transient = SupabasePostgrestErrorParser.parse(
                500,
                """{"code":"$transientCode","message":"could not serialize access"}"""
            )
            assertTrue(transient is SupabaseClassifiedError.TransientServerError, "Expected TransientServerError for $transientCode")
        }
        assertTrue(SupabasePostgrestErrorParser.parse(429, """{"message":"Too many requests"}""") is SupabaseClassifiedError.RateLimited)
        assertTrue(SupabasePostgrestErrorParser.parse(408, """{"message":"Request timeout"}""") is SupabaseClassifiedError.TransientServerError)
        assertTrue(SupabasePostgrestErrorParser.parse(502, """{"message":"Bad gateway"}""") is SupabaseClassifiedError.TransientServerError)
    }

    @Test
    fun syncBackoffPolicyEnforcesScheduleCeiling20AttemptCapAndManualBypass() {
        assertEquals(0L, SyncBackoffPolicy.backoffDelayMs(0))
        assertEquals(5_000L, SyncBackoffPolicy.backoffDelayMs(1))
        assertEquals(15_000L, SyncBackoffPolicy.backoffDelayMs(2))
        assertEquals(45_000L, SyncBackoffPolicy.backoffDelayMs(3))
        assertEquals(120_000L, SyncBackoffPolicy.backoffDelayMs(4))
        assertEquals(300_000L, SyncBackoffPolicy.backoffDelayMs(5))
        assertEquals(900_000L, SyncBackoffPolicy.backoffDelayMs(6))
        assertEquals(900_000L, SyncBackoffPolicy.backoffDelayMs(19))

        val base = 1_765_000_000_000L

        // Fresh PENDING item is immediately eligible
        assertEquals(
            RetryEligibility.ELIGIBLE,
            SyncBackoffPolicy.evaluate(SyncStatus.PENDING, 0, null, base, SyncTriggerMode.AUTOMATIC)
        )

        // Failed once -> deferred during 5s window, eligible at +5s
        assertEquals(
            RetryEligibility.BACKOFF_DEFERRED,
            SyncBackoffPolicy.evaluate(SyncStatus.FAILED, 1, base, base + 4_999L, SyncTriggerMode.AUTOMATIC)
        )
        assertEquals(
            RetryEligibility.ELIGIBLE,
            SyncBackoffPolicy.evaluate(SyncStatus.FAILED, 1, base, base + 5_000L, SyncTriggerMode.AUTOMATIC)
        )

        // Manual trigger bypasses backoff cooldown
        assertEquals(
            RetryEligibility.ELIGIBLE,
            SyncBackoffPolicy.evaluate(SyncStatus.FAILED, 3, base, base + 1_000L, SyncTriggerMode.MANUAL)
        )

        // At 20 retries, AUTOMATIC returns AUTOMATIC_CAP_REACHED; MANUAL bypasses cap
        assertEquals(
            RetryEligibility.AUTOMATIC_CAP_REACHED,
            SyncBackoffPolicy.evaluate(
                SyncStatus.FAILED,
                SyncBackoffPolicy.MAX_AUTOMATIC_RETRY_ATTEMPTS,
                base,
                base + 3_600_000L,
                SyncTriggerMode.AUTOMATIC
            )
        )
        assertEquals(
            RetryEligibility.ELIGIBLE,
            SyncBackoffPolicy.evaluate(
                SyncStatus.FAILED,
                SyncBackoffPolicy.MAX_AUTOMATIC_RETRY_ATTEMPTS,
                base,
                base + 100L,
                SyncTriggerMode.MANUAL
            )
        )
    }
}
