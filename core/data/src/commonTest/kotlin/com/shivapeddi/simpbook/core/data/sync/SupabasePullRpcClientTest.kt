package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.TransactionType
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
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SupabasePullRpcClientTest {

    private val testConfig = SupabaseConfig(
        projectUrl = "https://devproject.supabase.co/",
        publishableKey = "sb_publishable_test_client_key_1234567890"
    )

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun pullRpcsSendExactKeysetParamsHeadersAndDecodeAuthoritativeRows() = runTest {
        val capturedUrls = mutableListOf<String>()
        val capturedBodies = mutableListOf<String>()
        val receiptAcc = "11111111-1111-4111-8111-111111111111"
        val receiptTx = "22222222-2222-4222-8222-222222222222"

        val engine = MockEngine { req ->
            capturedUrls += req.url.toString()
            capturedBodies += req.body.toByteArray().decodeToString()
            assertEquals(testConfig.publishableKey, req.headers["apikey"])
            assertEquals("Bearer jwt_pull_token", req.headers[HttpHeaders.Authorization])

            when {
                req.url.encodedPath.endsWith("/rpc/rpc_pull_accounts") -> respond(
                    content = """[{
                        "id":"acc_1",
                        "idempotency_key":"acc_create_acc_1",
                        "page_number":3,
                        "name":"Mohan Kirana",
                        "account_type":"CUSTOMER",
                        "opening_balance_paise":12500,
                        "village_or_notes":"Market Yard",
                        "created_at_epoch_ms":1765000000000,
                        "updated_at_epoch_ms":1765000000000,
                        "sync_seq":11,
                        "server_receipt_id":"$receiptAcc",
                        "upper_bound_seq":15
                    }]""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                req.url.encodedPath.endsWith("/rpc/rpc_pull_transactions") -> respond(
                    content = """[{
                        "id":"tx_1",
                        "account_id":"acc_1",
                        "idempotency_key":"idem_tx_1",
                        "type":"CREDIT_GIVEN",
                        "amount_paise":49550,
                        "item_description":"Toor Dal 5kg",
                        "transaction_date_epoch_ms":1765000010000,
                        "created_at_epoch_ms":1765000015000,
                        "is_backdated":true,
                        "corrects_transaction_id":null,
                        "correction_reason":null,
                        "is_reversed_by_correction":false,
                        "sync_seq":12,
                        "server_receipt_id":"$receiptTx",
                        "upper_bound_seq":15
                    }]""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                else -> respond(
                    content = """[{
                        "id":"audit_1",
                        "account_id":"acc_1",
                        "transaction_id":"tx_1",
                        "action_type":"CREATED",
                        "summary":"Recorded Udhaar ₹495.50",
                        "previous_amount_paise":null,
                        "new_amount_paise":49550,
                        "timestamp_epoch_ms":1765000015000,
                        "sync_seq":12,
                        "upper_bound_seq":15
                    }]""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
            }
        }

        val client = SupabasePullRpcClient(testConfig, HttpClient(engine) { expectSuccess = false })

        val accPage = client.pullAccountsPage("jwt_pull_token", cursorSeq = 10L, cursorId = "", upperBoundSeq = null, pageSize = 50)
        val txPage = client.pullTransactionsPage("jwt_pull_token", cursorSeq = 10L, cursorId = "", upperBoundSeq = 15L, pageSize = 50)
        val auditPage = client.pullAuditLogsPage("jwt_pull_token", cursorSeq = 10L, cursorId = "", upperBoundSeq = 15L, pageSize = 50)

        assertTrue(accPage is SupabasePullPageOutcome.Page)
        assertEquals(15L, accPage.upperBoundSeq)
        assertEquals(3, accPage.rows.single().pageNumber)
        assertEquals(AccountType.CUSTOMER, accPage.rows.single().accountType)
        assertEquals(12_500L, accPage.rows.single().openingBalancePaise)

        assertTrue(txPage is SupabasePullPageOutcome.Page)
        assertEquals(TransactionType.CREDIT_GIVEN, txPage.rows.single().type)
        assertEquals(49_550L, txPage.rows.single().amountPaise)
        assertTrue(txPage.rows.single().isBackdated)

        assertTrue(auditPage is SupabasePullPageOutcome.Page)
        assertEquals("CREATED", auditPage.rows.single().actionType)
        assertEquals(49_550L, auditPage.rows.single().newAmountPaise)

        val accReq = json.parseToJsonElement(capturedBodies[0]).jsonObject
        assertEquals(10L, accReq["p_cursor_seq"]!!.jsonPrimitive.longOrNull)
        assertEquals("", accReq["p_cursor_id"]!!.jsonPrimitive.content)
        assertEquals(jsonNullSafe(), accReq["p_upper_bound_seq"]!!)
        assertEquals(50, accReq["p_page_size"]!!.jsonPrimitive.int)

        val txReq = json.parseToJsonElement(capturedBodies[1]).jsonObject
        assertEquals(15L, txReq["p_upper_bound_seq"]!!.jsonPrimitive.longOrNull)
        assertEquals(listOf(
            "https://devproject.supabase.co/rest/v1/rpc/rpc_pull_accounts",
            "https://devproject.supabase.co/rest/v1/rpc/rpc_pull_transactions",
            "https://devproject.supabase.co/rest/v1/rpc/rpc_pull_audit_logs"
        ), capturedUrls)
    }

    @Test
    fun pullRpcsHandleEmptyArrayResponsesSafely() = runTest {
        val engine = MockEngine {
            respond(
                content = "[]",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val client = SupabasePullRpcClient(testConfig, HttpClient(engine) { expectSuccess = false })

        val res = client.pullTransactionsPage("jwt_token", cursorSeq = 25L, cursorId = "", upperBoundSeq = 25L)
        assertTrue(res is SupabasePullPageOutcome.Page)
        assertTrue(res.rows.isEmpty())
        assertEquals(null, res.upperBoundSeq)
    }

    @Test
    fun pullRpcsRejectNonMonotonicCursorsAndInvalidFinancialBounds() = runTest {
        val validUuid = "11111111-1111-4111-8111-111111111111"
        val nonMonotonicEngine = MockEngine {
            respond(
                content = """[{
                    "id":"acc_1",
                    "idempotency_key":"k1",
                    "page_number":1,
                    "name":"A",
                    "account_type":"CUSTOMER",
                    "opening_balance_paise":0,
                    "village_or_notes":"",
                    "created_at_epoch_ms":1000,
                    "updated_at_epoch_ms":1000,
                    "sync_seq":10,
                    "server_receipt_id":"$validUuid",
                    "upper_bound_seq":12
                }]""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val client1 = SupabasePullRpcClient(testConfig, HttpClient(nonMonotonicEngine) { expectSuccess = false })
        val nonMonotonicRes = client1.pullAccountsPage("jwt", cursorSeq = 10L, cursorId = "acc_1", upperBoundSeq = 12L)
        assertTrue(nonMonotonicRes is SupabasePullPageOutcome.InvalidPayload)

        val reversedCorrectionEngine = MockEngine {
            respond(
                content = """[{
                    "id":"tx_corr_1",
                    "account_id":"acc_1",
                    "idempotency_key":"corr_tx_0",
                    "type":"CREDIT_GIVEN",
                    "amount_paise":1000,
                    "item_description":"Invalid",
                    "transaction_date_epoch_ms":1000,
                    "created_at_epoch_ms":2000,
                    "is_backdated":false,
                    "corrects_transaction_id":"tx_0",
                    "correction_reason":"Fixed",
                    "is_reversed_by_correction":true,
                    "sync_seq":11,
                    "server_receipt_id":"$validUuid",
                    "upper_bound_seq":11
                }]""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val client2 = SupabasePullRpcClient(testConfig, HttpClient(reversedCorrectionEngine) { expectSuccess = false })
        val badCorrection = client2.pullTransactionsPage("jwt", cursorSeq = 0L, cursorId = "", upperBoundSeq = 11L)
        assertTrue(badCorrection is SupabasePullPageOutcome.InvalidPayload)
    }

    @Test
    fun pullRpcsClassifyHttpAuthErrorsAndTimeoutsCorrectly() = runTest {
        val authEngine = MockEngine {
            respond(
                content = """{"code":"28000","message":"UNAUTHENTICATED"}""",
                status = HttpStatusCode.Unauthorized,
                headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val authClient = SupabasePullRpcClient(testConfig, HttpClient(authEngine) { expectSuccess = false })
        val authOut = authClient.pullAccountsPage("jwt", 0L, "", null)
        assertTrue(authOut is SupabasePullPageOutcome.HttpError)
        assertTrue(authOut.error is SupabaseClassifiedError.AuthenticationRequired)

        val timeoutEngine = MockEngine {
            throw SocketTimeoutException("Read timed out during pull")
        }
        val timeoutClient = SupabasePullRpcClient(testConfig, HttpClient(timeoutEngine) { expectSuccess = false })
        val timeoutOut = timeoutClient.pullAuditLogsPage("jwt", 0L, "", null)
        assertTrue(timeoutOut is SupabasePullPageOutcome.TransportFailure)
        assertTrue(timeoutOut.isTimeout)
        assertFalse(timeoutOut.isOffline)
    }

    private fun jsonNullSafe() = kotlinx.serialization.json.JsonNull
}
