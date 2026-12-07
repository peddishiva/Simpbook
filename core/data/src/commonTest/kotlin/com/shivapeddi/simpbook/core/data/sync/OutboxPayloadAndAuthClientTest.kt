package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthSession
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.RemoteSyncAckResult
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OutboxPayloadAndAuthClientTest {

    private val testConfig = SupabaseConfig(
        projectUrl = "https://devproject.supabase.co/",
        publishableKey = "sb_publishable_test_client_key_1234567890"
    )

    @Test
    fun v2OutboxPayloadsAreByteStableRoundTripAndExcludeLocalOnlyPii() {
        val accountPayload = AccountOutboxPayloadV2(
            id = "acc_1",
            idempotencyKey = "acc_create_acc_1",
            pageNumber = 1,
            name = "Ravi Kumar",
            accountType = "CUSTOMER",
            openingBalancePaise = 25_000L,
            villageOrNotes = "Gandhi Nagar",
            createdAtEpochMs = 1_765_000_000_000L,
            updatedAtEpochMs = 1_765_000_000_000L
        )
        val encodedAcc1 = OutboxPayloadCodec.encodeAccount(accountPayload)
        val encodedAcc2 = OutboxPayloadCodec.encodeAccount(accountPayload)
        assertEquals(encodedAcc1, encodedAcc2)
        assertTrue(OutboxPayloadCodec.isCurrentSchemaVersion(encodedAcc1))
        assertFalse(encodedAcc1.contains("phoneNumber", ignoreCase = true))
        assertEquals(accountPayload, OutboxPayloadCodec.decodeAccount(encodedAcc1).getOrThrow())

        val txPayload = TransactionOutboxPayloadV2(
            id = "tx_1",
            accountId = "acc_1",
            idempotencyKey = "idem_tx_1",
            type = "CREDIT_GIVEN",
            amountPaise = 50_000L,
            itemDescription = "Atta 10kg",
            transactionDateEpochMs = 1_765_000_000_000L,
            createdAtEpochMs = 1_765_000_001_000L,
            isBackdated = false,
            auditLogId = "audit_1",
            auditSummary = "Recorded UDHAAR of ₹500 (Atta 10kg)"
        )
        val encodedTx1 = OutboxPayloadCodec.encodeTransaction(txPayload)
        val encodedTx2 = OutboxPayloadCodec.encodeTransaction(txPayload)
        assertEquals(encodedTx1, encodedTx2)
        assertFalse(encodedTx1.contains("voiceTranscript", ignoreCase = true))
        assertEquals(txPayload, OutboxPayloadCodec.decodeTransaction(encodedTx1).getOrThrow())

        val corrPayload = CorrectionOutboxPayloadV2(
            correctionId = "tx_corr_1",
            originalTransactionId = "tx_1",
            accountId = "acc_1",
            idempotencyKey = "corr_tx_1",
            newType = "CREDIT_GIVEN",
            newAmountPaise = 45_000L,
            newItemDescription = "Atta 9kg (Correction)",
            correctionReason = "Weight adjustment",
            transactionDateEpochMs = 1_765_000_000_000L,
            createdAtEpochMs = 1_765_000_050_000L,
            isBackdated = false,
            auditLogId = "audit_corr_1",
            auditSummary = "Corrected entry from ₹500 to ₹450"
        )
        val encodedCorr1 = OutboxPayloadCodec.encodeCorrection(corrPayload)
        val encodedCorr2 = OutboxPayloadCodec.encodeCorrection(corrPayload)
        assertEquals(encodedCorr1, encodedCorr2)
        assertEquals("tx_1", OutboxPayloadCodec.extractOriginalTransactionIdOrNull(encodedCorr1))
        assertEquals(corrPayload, OutboxPayloadCodec.decodeCorrection(encodedCorr1).getOrThrow())

        // Legacy v1 correction payload compatibility
        assertEquals(
            "tx_legacy_orig",
            OutboxPayloadCodec.extractOriginalTransactionIdOrNull("""{"correctsTransactionId":"tx_legacy_orig"}""")
        )
        assertFalse(OutboxPayloadCodec.isCurrentSchemaVersion("""{"id":"acc_1"}"""))
    }

    @Test
    fun v2OutboxPayloadsEnforcePhase3ABoundsAndIntegrityChecks() {
        assertFailsWith<IllegalArgumentException> {
            AccountOutboxPayloadV2(
                id = "acc_1",
                idempotencyKey = "acc_create_1",
                pageNumber = 1,
                name = "Ravi",
                accountType = "CUSTOMER",
                openingBalancePaise = OutboxPayloadCodec.MAX_OPENING_BALANCE_PAISE + 1L,
                createdAtEpochMs = 1000L,
                updatedAtEpochMs = 1000L
            )
        }
        assertFailsWith<IllegalArgumentException> {
            TransactionOutboxPayloadV2(
                id = "tx_1",
                accountId = "acc_1",
                idempotencyKey = "idem_1",
                type = "CREDIT_GIVEN",
                amountPaise = 0L,
                itemDescription = "Sugar",
                transactionDateEpochMs = 1000L,
                createdAtEpochMs = 1000L,
                isBackdated = false,
                auditLogId = "a1",
                auditSummary = "summary"
            )
        }
        assertFailsWith<IllegalArgumentException> {
            CorrectionOutboxPayloadV2(
                correctionId = "tx_same",
                originalTransactionId = "tx_same",
                accountId = "acc_1",
                idempotencyKey = "corr_same",
                newType = "CREDIT_GIVEN",
                newAmountPaise = 100L,
                newItemDescription = "Sugar",
                correctionReason = "Fix",
                transactionDateEpochMs = 1000L,
                createdAtEpochMs = 1000L,
                isBackdated = false,
                auditLogId = "a1",
                auditSummary = "summary"
            )
        }
    }

    @Test
    fun supabaseConfigEnforcesHttpsAndRejectsServiceRoleOrSecretKeys() {
        assertEquals("https://devproject.supabase.co", testConfig.normalizedProjectUrl)
        assertFalse(testConfig.toString().contains("sb_publishable_test_client_key_1234567890"))
        assertTrue(testConfig.toString().contains("[REDACTED]"))

        // Reject plaintext HTTP
        assertTrue(SupabaseConfig.validate("http://devproject.supabase.co", "sb_publishable_valid_key_123456").isFailure)
        // Reject placeholders
        assertTrue(SupabaseConfig.validate("https://your-project.supabase.co", "sb_publishable_valid_key_123456").isFailure)
        assertTrue(SupabaseConfig.validate("https://devproject.supabase.co", "YOUR_SUPABASE_PUBLISHABLE_KEY").isFailure)
        // Reject sb_secret_ keys
        assertTrue(SupabaseConfig.validate("https://devproject.supabase.co", "sb_secret_do_not_ship_on_client_12345").isFailure)
        // Reject JWT carrying `"role":"service_role"` (base64url of `{"role":"service_role"}` = `eyJyb2xlIjoic2VydmljZV9yb2xlIn0`)
        val serviceRoleJwt = "eyJhbGciOiJIUzI1NiJ9.eyJyb2xlIjoic2VydmljZV9yb2xlIn0.signature123456"
        assertTrue(SupabaseConfig.validate("https://devproject.supabase.co", serviceRoleJwt).isFailure)
        // Accept JWT carrying `"role":"anon"` (`eyJyb2xlIjoiYW5vbiJ9`)
        val anonJwt = "eyJhbGciOiJIUzI1NiJ9.eyJyb2xlIjoiYW5vbiJ9.signature123456"
        assertTrue(SupabaseConfig.validate("https://devproject.supabase.co", anonJwt).isSuccess)
    }

    @Test
    fun postgrestErrorParserMapsPhase3ASqlStatesAndAuthErrorsDeterministically() {
        val conflict40903 = SupabasePostgrestErrorParser.parse(
            409,
            """{"code":"40903","message":"IDEMPOTENCY_KEY_REUSE_MISMATCH: payload differs"}"""
        )
        assertTrue(conflict40903 is SupabaseClassifiedError.PermanentConflict)
        val conflictAck = conflict40903.toSyncAckResult()
        assertTrue(conflictAck is RemoteSyncAckResult.PermanentConflict)
        assertEquals("40903", conflictAck.errorCode)

        val inactive = SupabasePostgrestErrorParser.parse(
            403,
            """{"code":"42501","message":"MERCHANT_NOT_ACTIVE: account is pending deletion"}"""
        )
        assertTrue(inactive is SupabaseClassifiedError.MerchantNotActive)
        val inactiveAck = inactive.toSyncAckResult() as RemoteSyncAckResult.RetryableFailure
        assertEquals(SyncFailureReason.MERCHANT_NOT_ACTIVE, inactiveAck.reason)

        val auth28000 = SupabasePostgrestErrorParser.parse(
            401,
            """{"code":"28000","message":"JWT expired"}"""
        )
        assertTrue(auth28000 is SupabaseClassifiedError.AuthenticationRequired)
        assertEquals(CloudAuthError.SessionExpired, auth28000.toCloudAuthError())

        val otpExpired = SupabasePostgrestErrorParser.parse(
            403,
            """{"error_code":"otp_expired","msg":"Token has expired or is invalid"}"""
        )
        assertTrue(otpExpired is SupabaseClassifiedError.InvalidOtp)
        assertEquals(CloudAuthError.InvalidOtp, otpExpired.toCloudAuthError())

        // Live GoTrue v2 returns numeric HTTP status in `code` alongside semantic `error_code`.
        val goTrueOtpExpiredWithNumericCode = SupabasePostgrestErrorParser.parse(
            403,
            """{"code":403,"error_code":"otp_expired","msg":"Email link is invalid or has expired"}"""
        )
        assertTrue(goTrueOtpExpiredWithNumericCode is SupabaseClassifiedError.InvalidOtp)
        assertEquals("otp_expired", goTrueOtpExpiredWithNumericCode.errorCode)
        assertEquals(CloudAuthError.InvalidOtp, goTrueOtpExpiredWithNumericCode.toCloudAuthError())

        val goTrueRefreshNotFound = SupabasePostgrestErrorParser.parse(
            400,
            """{"code":400,"error_code":"refresh_token_not_found","msg":"Invalid Refresh Token: Refresh Token Not Found"}"""
        )
        assertTrue(goTrueRefreshNotFound is SupabaseClassifiedError.AuthenticationRequired)
        assertEquals("refresh_token_not_found", goTrueRefreshNotFound.errorCode)
        assertEquals(CloudAuthError.SessionExpired, goTrueRefreshNotFound.toCloudAuthError())

        val goTrueRefreshAlreadyUsed = SupabasePostgrestErrorParser.parse(
            400,
            """{"code":400,"error_code":"refresh_token_already_used","msg":"Invalid Refresh Token: Already Used"}"""
        )
        assertTrue(goTrueRefreshAlreadyUsed is SupabaseClassifiedError.AuthenticationRequired)
        assertEquals(CloudAuthError.SessionExpired, goTrueRefreshAlreadyUsed.toCloudAuthError())

        val server503 = SupabasePostgrestErrorParser.parse(503, """{"message":"Service Unavailable"}""")
        assertTrue(server503 is SupabaseClassifiedError.TransientServerError)
        assertEquals(
            SyncFailureReason.SERVER_ERROR,
            (server503.toSyncAckResult() as RemoteSyncAckResult.RetryableFailure).reason
        )
    }

    @Test
    fun supabaseAuthClientHandlesOtpVerifyRefreshLogoutAndValidation() = runTest {
        val capturedUrls = mutableListOf<String>()
        val capturedBodies = mutableListOf<String>()
        val capturedAuthHeaders = mutableListOf<String?>()

        val engine = MockEngine { request ->
            capturedUrls += request.url.toString()
            capturedBodies += request.body.toByteArray().decodeToString()
            capturedAuthHeaders += request.headers[HttpHeaders.Authorization]
            assertEquals(testConfig.publishableKey, request.headers["apikey"])

            when {
                request.url.encodedPath.endsWith("/auth/v1/otp") -> {
                    respond(
                        content = """{}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    )
                }
                request.url.encodedPath.endsWith("/auth/v1/verify") -> {
                    val reqText = request.body.toByteArray().decodeToString()
                    if (reqText.contains("\"token\":\"000000\"")) {
                        respond(
                            content = """{"error_code":"otp_expired","msg":"Token has expired or is invalid"}""",
                            status = HttpStatusCode.Forbidden,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                        )
                    } else {
                        respond(
                            content = """{
                                "access_token": "jwt_access_v1",
                                "refresh_token": "rt_refresh_v1",
                                "expires_in": 3600,
                                "expires_at": 1765003600,
                                "token_type": "bearer",
                                "user": {"id": "11111111-1111-1111-1111-111111111111", "email": "kirana@example.com"}
                            }""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                        )
                    }
                }
                request.url.encodedPath.endsWith("/auth/v1/token") -> {
                    respond(
                        content = """{
                            "access_token": "jwt_access_v2",
                            "refresh_token": "rt_refresh_v2",
                            "expires_in": 3600,
                            "token_type": "bearer",
                            "user": {"id": "11111111-1111-1111-1111-111111111111", "email": "kirana@example.com"}
                        }""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    )
                }
                request.url.encodedPath.endsWith("/auth/v1/logout") -> {
                    respond(content = "", status = HttpStatusCode.NoContent)
                }
                else -> error("Unexpected request: ${request.url}")
            }
        }

        val client = SupabaseAuthClient(
            config = testConfig,
            httpClient = HttpClient(engine),
            clockEpochMs = { 1_765_000_000_000L }
        )

        // Local validation rejects bad email/OTP before hitting network
        val badEmail = client.sendEmailOtp("not-an-email")
        assertTrue(badEmail.isFailure)
        assertEquals(CloudAuthError.InvalidEmail, (badEmail.exceptionOrNull() as CloudAuthException).error)
        assertTrue(capturedUrls.isEmpty())

        val badOtp = client.verifyEmailOtp("kirana@example.com", "12a")
        assertTrue(badOtp.isFailure)
        assertEquals(CloudAuthError.InvalidOtp, (badOtp.exceptionOrNull() as CloudAuthException).error)
        assertTrue(capturedUrls.isEmpty())

        // Valid send OTP
        assertTrue(client.sendEmailOtp("  Kirana@Example.com ").isSuccess)
        assertEquals("https://devproject.supabase.co/auth/v1/otp", capturedUrls.last())
        assertTrue(capturedBodies.last().contains("\"email\":\"kirana@example.com\""))

        // Server invalid OTP error maps to CloudAuthError.InvalidOtp
        val expiredOtp = client.verifyEmailOtp("kirana@example.com", "000000")
        assertTrue(expiredOtp.isFailure)
        assertEquals(CloudAuthError.InvalidOtp, (expiredOtp.exceptionOrNull() as CloudAuthException).error)

        // Valid verify OTP
        val session = client.verifyEmailOtp("kirana@example.com", "123456").getOrThrow()
        assertEquals("jwt_access_v1", session.accessToken)
        assertEquals("rt_refresh_v1", session.refreshToken)
        assertEquals("11111111-1111-1111-1111-111111111111", session.userId)
        assertEquals(1_765_003_600_000L, session.expiresAtEpochMs)

        // Refresh rotation
        val refreshed = client.refreshSession("rt_refresh_v1").getOrThrow()
        assertEquals("jwt_access_v2", refreshed.accessToken)
        assertEquals("rt_refresh_v2", refreshed.refreshToken)
        assertEquals(1_765_003_600_000L, refreshed.expiresAtEpochMs)

        // Sign out sends Bearer header
        assertTrue(client.signOut("jwt_access_v2").isSuccess)
        assertEquals("Bearer jwt_access_v2", capturedAuthHeaders.last())
    }

    @Test
    fun supabaseMerchantBootstrapClientParsesArrayAndObjectResponsesAndHandlesErrors() = runTest {
        var callCount = 0
        val engine = MockEngine { request ->
            callCount++
            assertEquals("https://devproject.supabase.co/rest/v1/rpc/rpc_bootstrap_merchant", request.url.toString())
            assertEquals(testConfig.publishableKey, request.headers["apikey"])
            assertEquals("Bearer jwt_valid_token", request.headers[HttpHeaders.Authorization])

            val reqBody = request.body.toByteArray().decodeToString()
            assertTrue(reqBody.contains("\"p_shop_name\":\"Sri Lakshmi Kirana\""))
            assertTrue(reqBody.contains("\"p_preferred_language\":\"TELUGU\""))

            when (callCount) {
                1 -> respond(
                    content = """[{
                        "merchant_id": "11111111-1111-1111-1111-111111111111",
                        "shop_name": "Sri Lakshmi Kirana",
                        "preferred_language": "TELUGU",
                        "account_status": "ACTIVE",
                        "last_sync_seq": 42
                    }]""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                2 -> respond(
                    content = """{
                        "merchant_id": "11111111-1111-1111-1111-111111111111",
                        "shop_name": "Sri Lakshmi Kirana",
                        "preferred_language": "TELUGU",
                        "account_status": "PENDING_DELETION",
                        "last_sync_seq": 43
                    }""",
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
                else -> respond(
                    content = """{"code":"28000","message":"JWT expired"}""",
                    status = HttpStatusCode.Unauthorized,
                    headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
            }
        }

        val client = SupabaseMerchantBootstrapClient(
            config = testConfig,
            httpClient = HttpClient(engine)
        )

        assertEquals("ENGLISH", SupabaseMerchantBootstrapClient.normalizeLanguage("en"))
        assertEquals("HINDI", SupabaseMerchantBootstrapClient.normalizeLanguage("hi"))
        assertEquals("TELUGU", SupabaseMerchantBootstrapClient.normalizeLanguage("te"))
        assertEquals("HINDI", SupabaseMerchantBootstrapClient.normalizeLanguage("HINDI"))
        assertEquals("ENGLISH", SupabaseMerchantBootstrapClient.normalizeLanguage("unknown"))

        val profile1 = client.bootstrapMerchant(
            accessToken = "jwt_valid_token",
            shopName = "Sri Lakshmi Kirana",
            preferredLanguage = "TE"
        ).getOrThrow()
        assertEquals("11111111-1111-1111-1111-111111111111", profile1.merchantId)
        assertEquals("TELUGU", profile1.preferredLanguage)
        assertEquals(MerchantAccountStatus.ACTIVE, profile1.accountStatus)
        assertEquals(42L, profile1.lastSyncSeq)

        val profile2 = client.bootstrapMerchant(
            accessToken = "jwt_valid_token",
            shopName = "Sri Lakshmi Kirana",
            preferredLanguage = "telugu"
        ).getOrThrow()
        assertEquals(MerchantAccountStatus.PENDING_DELETION, profile2.accountStatus)
        assertEquals(43L, profile2.lastSyncSeq)

        val unauthorized = client.bootstrapMerchant(
            accessToken = "jwt_valid_token",
            shopName = "Sri Lakshmi Kirana",
            preferredLanguage = "te"
        )
        assertTrue(unauthorized.isFailure)
        assertEquals(CloudAuthError.SessionExpired, (unauthorized.exceptionOrNull() as CloudAuthException).error)

        // CloudSessionPayloadCodec round-trip check
        val session = CloudAuthSession(
            accessToken = "acc_tok",
            refreshToken = "ref_tok",
            userId = "u_1",
            email = "u@example.com",
            expiresAtEpochMs = 1_765_003_600_000L
        )
        val encoded = CloudSessionPayloadCodec.encodeToBytes(session)
        assertEquals(session, CloudSessionPayloadCodec.decodeFromBytesOrNull(encoded))
        assertNotNull(encoded)
    }
}
