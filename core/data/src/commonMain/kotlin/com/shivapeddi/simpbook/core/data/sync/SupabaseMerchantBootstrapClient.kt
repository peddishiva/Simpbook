package com.shivapeddi.simpbook.core.data.sync

import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantBootstrapProvider
import com.shivapeddi.simpbook.core.domain.sync.VerifiedMerchantProfile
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
import kotlinx.serialization.json.JsonObject

/**
 * Ktor-based client calling Phase 3A RPC `public.rpc_bootstrap_merchant`.
 *
 * Security invariants:
 * - Authenticates strictly via the user's Supabase JWT (`Authorization: Bearer <accessToken>`)
 *   paired with the client publishable `apikey`.
 * - Never sends a client-supplied merchant id; the server derives identity solely from `auth.uid()`.
 */
class SupabaseMerchantBootstrapClient(
    private val config: SupabaseConfig,
    private val httpClient: HttpClient
) : MerchantBootstrapProvider {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override suspend fun bootstrapMerchant(
        accessToken: String,
        shopName: String,
        preferredLanguage: String
    ): Result<VerifiedMerchantProfile> {
        val cleanAccessToken = accessToken.trim()
        if (cleanAccessToken.isEmpty()) {
            return Result.failure(
                CloudAuthException(
                    error = CloudAuthError.SessionExpired,
                    message = "Authenticated access token is required for merchant bootstrap."
                )
            )
        }

        val safeShopName = shopName.trim().ifEmpty { DEFAULT_SHOP_NAME }.take(MAX_SHOP_NAME_LENGTH)
        val safeLanguage = normalizeLanguage(preferredLanguage)

        return try {
            val response = httpClient.post(config.rpcUrl(RPC_BOOTSTRAP_MERCHANT)) {
                header("apikey", config.publishableKey)
                header(HttpHeaders.Authorization, "Bearer $cleanAccessToken")
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                setBody(
                    json.encodeToString(
                        BootstrapMerchantRequestDto(
                            shopName = safeShopName,
                            preferredLanguage = safeLanguage
                        )
                    )
                )
            }
            val bodyText = response.bodyAsText()
            if (!response.status.isSuccess()) {
                val classified = SupabasePostgrestErrorParser.parse(response.status.value, bodyText)
                return Result.failure(
                    CloudAuthException(
                        error = classified.toCloudAuthError(),
                        message = classified.message
                    )
                )
            }

            Result.success(parseBootstrapResponse(bodyText))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: CloudAuthException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(
                CloudAuthException(
                    error = CloudAuthError.NetworkFailure,
                    message = e.message ?: "Network failure during merchant bootstrap.",
                    cause = e
                )
            )
        }
    }

    private fun parseBootstrapResponse(bodyText: String): VerifiedMerchantProfile {
        val element = try {
            json.parseToJsonElement(bodyText)
        } catch (e: Exception) {
            throw CloudAuthException(
                error = CloudAuthError.ServerError(httpStatus = 200, errorCode = "INVALID_BOOTSTRAP_PAYLOAD"),
                message = "Merchant bootstrap response was not valid JSON.",
                cause = e
            )
        }

        val rowElement = when (element) {
            is JsonArray -> {
                if (element.size != 1) {
                    throw CloudAuthException(
                        error = CloudAuthError.ServerError(httpStatus = 200, errorCode = "UNEXPECTED_BOOTSTRAP_ROW_COUNT"),
                        message = "Expected exactly one merchant profile row from rpc_bootstrap_merchant, got ${element.size}."
                    )
                }
                element[0]
            }
            is JsonObject -> element
            else -> throw CloudAuthException(
                error = CloudAuthError.ServerError(httpStatus = 200, errorCode = "INVALID_BOOTSTRAP_PAYLOAD"),
                message = "Unexpected JSON shape returned by rpc_bootstrap_merchant."
            )
        }

        val dto = try {
            json.decodeFromJsonElement(BootstrapMerchantResponseDto.serializer(), rowElement)
        } catch (e: Exception) {
            throw CloudAuthException(
                error = CloudAuthError.ServerError(httpStatus = 200, errorCode = "INVALID_BOOTSTRAP_ROW"),
                message = "Merchant bootstrap row could not be decoded.",
                cause = e
            )
        }

        val merchantId = dto.merchantId?.trim().orEmpty()
        val status = dto.accountStatus?.let { MerchantAccountStatus.fromWireValue(it) }
        val lastSyncSeq = dto.lastSyncSeq

        if (merchantId.isEmpty() || status == null || lastSyncSeq == null || lastSyncSeq < 0L) {
            throw CloudAuthException(
                error = CloudAuthError.ServerError(httpStatus = 200, errorCode = "INCOMPLETE_BOOTSTRAP_PROFILE"),
                message = "Merchant bootstrap response was missing required verified fields."
            )
        }

        return VerifiedMerchantProfile(
            merchantId = merchantId,
            shopName = dto.shopName?.trim()?.ifEmpty { DEFAULT_SHOP_NAME } ?: DEFAULT_SHOP_NAME,
            preferredLanguage = normalizeLanguage(dto.preferredLanguage ?: DEFAULT_LANGUAGE),
            accountStatus = status,
            lastSyncSeq = lastSyncSeq
        )
    }

    @Serializable
    private data class BootstrapMerchantRequestDto(
        @SerialName("p_shop_name") val shopName: String,
        @SerialName("p_preferred_language") val preferredLanguage: String
    )

    @Serializable
    private data class BootstrapMerchantResponseDto(
        @SerialName("merchant_id") val merchantId: String? = null,
        @SerialName("shop_name") val shopName: String? = null,
        @SerialName("preferred_language") val preferredLanguage: String? = null,
        @SerialName("account_status") val accountStatus: String? = null,
        @SerialName("last_sync_seq") val lastSyncSeq: Long? = null
    )

    companion object {
        const val RPC_BOOTSTRAP_MERCHANT = "rpc_bootstrap_merchant"
        private const val DEFAULT_SHOP_NAME = "My Kirana Bahi Khata"
        private const val DEFAULT_LANGUAGE = "ENGLISH"
        private const val MAX_SHOP_NAME_LENGTH = 120

        /**
         * Normalizes app language codes (`en`, `hi`, `te`) or enum names (`ENGLISH`, `HINDI`, `TELUGU`)
         * to the exact values enforced by Phase 3A `ledger.merchants.chk_merchants_language`.
         */
        fun normalizeLanguage(languageCode: String): String = when (languageCode.trim().uppercase()) {
            "EN", "ENGLISH" -> "ENGLISH"
            "HI", "HINDI" -> "HINDI"
            "TE", "TELUGU" -> "TELUGU"
            else -> DEFAULT_LANGUAGE
        }
    }
}
