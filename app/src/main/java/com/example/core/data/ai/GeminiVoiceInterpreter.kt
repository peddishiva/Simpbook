package com.example.core.data.ai

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import com.shivapeddi.simpbook.core.domain.voice.OfflineVoiceCommandParser
import com.shivapeddi.simpbook.core.domain.voice.VoiceIntentInterpreter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiVoiceInterpreter"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

/**
 * Gemini AI voice & natural language intent extractor using Firebase AI Logic (`Firebase.ai`)
 * and App Check attestation (zero API keys exposed in mobile source code).
 *
 * Architectural & Financial Integrity Constraints:
 * 1. Gemini ONLY extracts intent, target customer/supplier name, transaction type, integer rupees/paise,
 *    item description, or clarifying questions.
 * 2. Gemini NEVER calculates account balances and NEVER writes transactions to the database.
 * 3. Every extracted transaction is returned as a [VoiceInterpretationResult.TransactionProposal]
 *    which requires explicit merchant confirmation in the UI before saving.
 * 4. If the device is offline or the cloud model is unreachable, falls back gracefully to
 *    [OfflineVoiceCommandParser] while clearly labeling the parser source.
 */
class GeminiVoiceInterpreter(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isFirebaseConfigured: () -> Boolean = {
        try {
            FirebaseApp.getInstance()
            true
        } catch (_: IllegalStateException) {
            false
        }
    },
    private val isOffline: () -> Boolean = { false },
    private val remoteJsonFetcher: (suspend (String) -> String)? = null
) : VoiceIntentInterpreter {

    private val intentSchema = Schema.obj(
        properties = mapOf(
            "intentType" to Schema.enumeration(
                values = listOf("RECORD_TRANSACTION", "BALANCE_INQUIRY", "CLARIFICATION_NEEDED"),
                description = "Whether the user wants to record a transaction, ask an account balance, or the command is ambiguous"
            ),
            "accountName" to Schema.string(
                description = "Extracted customer or supplier name, or empty string if not mentioned"
            ),
            "accountType" to Schema.enumeration(
                values = listOf("CUSTOMER", "SUPPLIER"),
                description = "CUSTOMER for individual buyers/udhaar/jama; SUPPLIER for wholesale traders/merchants from whom goods are bought"
            ),
            "transactionType" to Schema.enumeration(
                values = listOf("CREDIT_GIVEN", "PAYMENT_RECEIVED", "SUPPLIER_PURCHASE", "SUPPLIER_PAYMENT", "NONE"),
                description = "CREDIT_GIVEN (udhaar given to customer), PAYMENT_RECEIVED (customer paid jama), SUPPLIER_PURCHASE (bought goods from supplier on credit), SUPPLIER_PAYMENT (paid money to supplier)"
            ),
            "amountRupeesString" to Schema.string(
                description = "Exact numeric rupee amount spoken as a plain decimal string like '500' or '340.50', or '0' if not mentioned"
            ),
            "itemDescription" to Schema.string(
                description = "Brief description of items/goods or payment method mentioned (e.g. 'Rice 50kg', 'Cash Jama')"
            ),
            "isYesterdayOrBackdated" to Schema.boolean(
                description = "True if the speaker mentioned yesterday / kal / ninna"
            ),
            "clarificationQuestion" to Schema.string(
                description = "If intentType is CLARIFICATION_NEEDED, the polite question to ask the shopkeeper in their chosen language"
            ),
            "spokenSummary" to Schema.string(
                description = "A short 1-sentence confirmation prompt in the user's selected language (English, Hindi, or Telugu) asking the merchant to confirm before writing in the Bahi Khata"
            )
        )
    )

    private val systemPrompt = content {
        text(
            """
            You are Simpbook's voice bookkeeping assistant for Indian Kirana shopkeepers.
            You understand English, Hindi (Devanagari & Hinglish), and Telugu (Telugu script & Romanized Telugu).
            Rules:
            1. NEVER calculate account balances yourself. If the user asks "How much does Ravi owe me?" or "Ravi ka kitna baaki hai?", set intentType = "BALANCE_INQUIRY" and accountName = "Ravi".
            2. Distinguish carefully between CUSTOMER and SUPPLIER commands:
               - "Ravi ki account mein 500 rupees udhaar likho" -> CUSTOMER, CREDIT_GIVEN, amountRupeesString="500"
               - "Ravi paid 200 rupees" -> CUSTOMER, PAYMENT_RECEIVED, amountRupeesString="200"
               - "Ravi Traders se 5000 rupees ka rice kharida" -> SUPPLIER, SUPPLIER_PURCHASE, amountRupeesString="5000", itemDescription="Rice"
               - "Paid Ravi Traders 2000 rupees" -> SUPPLIER, SUPPLIER_PAYMENT, amountRupeesString="2000"
            3. If the amount is missing or the command is ambiguous, set intentType = "CLARIFICATION_NEEDED" and provide a helpful clarificationQuestion in the merchant's selected language.
            """.trimIndent()
        )
    }

    private fun buildModelConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = intentSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = buildModelConfig(ThinkingLevel.LOW),
            systemInstruction = systemPrompt
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = buildModelConfig(ThinkingLevel.MINIMAL),
            systemInstruction = systemPrompt
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    /**
     * Interprets a spoken or typed command using Gemini AI Logic (`generateContentStream`)
     * with split-timeout failover (`gemini-4-hydrogen` -> `gemini-3.5-flash-lite`),
     * and falls back to [OfflineVoiceCommandParser] when offline.
     */
    override suspend fun interpretVoiceCommand(
        transcript: String,
        existingAccounts: List<LedgerAccount>,
        currentAccount: LedgerAccount?,
        language: AppLanguage,
        nowEpochMs: Long
    ): VoiceInterpretationResult = withContext(ioDispatcher) {
        if (isOffline()) {
            Log.i(TAG, "Device is offline; routing directly to OfflineVoiceCommandParser")
            return@withContext OfflineVoiceCommandParser.parseCommand(
                rawTranscript = transcript,
                existingAccounts = existingAccounts,
                currentAccount = currentAccount,
                language = language,
                nowEpochMs = nowEpochMs
            )
        }

        if (!isFirebaseConfigured()) {
            Log.i(TAG, "FirebaseApp is not configured; using offline rule parser")
            return@withContext OfflineVoiceCommandParser.parseCommand(
                rawTranscript = transcript,
                existingAccounts = existingAccounts,
                currentAccount = currentAccount,
                language = language,
                nowEpochMs = nowEpochMs
            )
        }

        val knownAccountsContext = existingAccounts.joinToString("; ") {
            "Page #${it.pageNumber}: ${it.name} (${it.accountType.name})"
        }
        val prompt = """
            Merchant Selected Language: ${language.displayName} (${language.nativeName})
            Currently Open Notebook Page: ${currentAccount?.let { "${it.name} (${it.accountType.name})" } ?: "None"}
            Known Accounts in Bahi Khata: [$knownAccountsContext]
            Spoken Command: "$transcript"
        """.trimIndent()

        try {
            val jsonString = remoteJsonFetcher?.invoke(prompt) ?: runWithFallback { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString()
            }

            if (jsonString.isBlank()) {
                Log.w(TAG, "Gemini returned empty JSON; using offline rule parser")
                return@withContext OfflineVoiceCommandParser.parseCommand(
                    rawTranscript = transcript,
                    existingAccounts = existingAccounts,
                    currentAccount = currentAccount,
                    language = language,
                    nowEpochMs = nowEpochMs
                )
            }

            parseStructuredJsonResponse(
                jsonString = jsonString,
                rawTranscript = transcript,
                existingAccounts = existingAccounts,
                currentAccount = currentAccount,
                language = language,
                nowEpochMs = nowEpochMs
            )
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) {
                Log.w(TAG, "Gemini timed out; falling back to offline rule parser", e)
                OfflineVoiceCommandParser.parseCommand(
                    rawTranscript = transcript,
                    existingAccounts = existingAccounts,
                    currentAccount = currentAccount,
                    language = language,
                    nowEpochMs = nowEpochMs
                )
            } else {
                throw e
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gemini AI interpretation failed; falling back to offline rule parser", e)
            OfflineVoiceCommandParser.parseCommand(
                rawTranscript = transcript,
                existingAccounts = existingAccounts,
                currentAccount = currentAccount,
                language = language,
                nowEpochMs = nowEpochMs
            )
        }
    }

    private fun parseStructuredJsonResponse(
        jsonString: String,
        rawTranscript: String,
        existingAccounts: List<LedgerAccount>,
        currentAccount: LedgerAccount?,
        language: AppLanguage,
        nowEpochMs: Long
    ): VoiceInterpretationResult {
        val json = JSONObject(jsonString)
        val intentType = json.optString("intentType", "CLARIFICATION_NEEDED")
        val extractedName = json.optString("accountName", "").trim()
        val accountTypeStr = json.optString("accountType", "CUSTOMER")
        val txTypeStr = json.optString("transactionType", "NONE")
        val amountStr = json.optString("amountRupeesString", "0").trim()
        val itemDesc = json.optString("itemDescription", "").trim()
        val isBackdated = json.optBoolean("isYesterdayOrBackdated", false)
        val clarificationQ = json.optString("clarificationQuestion", "").trim()
        val spokenSummary = json.optString("spokenSummary", "").trim()

        val matchedAccount = findBestAccountMatch(extractedName, existingAccounts) ?: currentAccount

        if (intentType == "BALANCE_INQUIRY") {
            return VoiceInterpretationResult.BalanceInquiry(
                rawTranscript = rawTranscript,
                matchedAccount = matchedAccount,
                queriedName = matchedAccount?.name ?: extractedName.ifEmpty { "Account" }
            )
        }

        val amountPaise = FinancialCalculator.parseRupeesToPaise(amountStr) ?: 0L
        val txType = TransactionType.entries.firstOrNull { it.name == txTypeStr }

        if (intentType == "CLARIFICATION_NEEDED" || amountPaise <= 0L || txType == null) {
            val question = clarificationQ.ifEmpty {
                "Please confirm the exact amount in rupees and whether this is Udhaar (credit) or Jama (payment)."
            }
            return VoiceInterpretationResult.ClarificationNeeded(
                rawTranscript = rawTranscript,
                questionToAskUser = question,
                partialAccountName = matchedAccount?.name ?: extractedName.takeIf { it.isNotEmpty() },
                partialAmountPaise = amountPaise.takeIf { it > 0L }
            )
        }

        // Align account type and transaction type if matched to an existing account
        val finalAccountType = matchedAccount?.accountType
            ?: AccountType.entries.firstOrNull { it.name == accountTypeStr }
            ?: AccountType.CUSTOMER

        val alignedTxType = alignTransactionTypeWithAccount(finalAccountType, txType)
        val targetName = matchedAccount?.name ?: extractedName.ifEmpty { "New Customer" }
        val txDate = if (isBackdated) nowEpochMs - 24 * 60 * 60 * 1000L else nowEpochMs
        val formattedInr = FinancialCalculator.formatPaiseToInr(amountPaise)

        val finalSpokenPrompt = spokenSummary.ifEmpty {
            OfflineVoiceCommandParser.buildSpokenConfirmation(
                language = language,
                accountName = targetName,
                txType = alignedTxType,
                formattedAmount = formattedInr
            )
        }

        return VoiceInterpretationResult.TransactionProposal(
            rawTranscript = rawTranscript,
            matchedAccount = matchedAccount,
            suggestedAccountName = targetName,
            suggestedAccountType = finalAccountType,
            transactionType = alignedTxType,
            amountPaise = amountPaise,
            itemDescription = itemDesc.ifEmpty { alignedTxType.traditionalTerm },
            transactionDateEpochMs = txDate,
            isBackdated = isBackdated,
            confidenceNote = "Interpreted by Gemini AI (Verified Integer Paise)",
            spokenConfirmationPrompt = finalSpokenPrompt,
            parsedOffline = false
        )
    }

    private fun findBestAccountMatch(
        extractedName: String,
        accounts: List<LedgerAccount>
    ): LedgerAccount? {
        val q = extractedName.trim().lowercase()
        if (q.isEmpty()) return null
        accounts.firstOrNull { it.name.lowercase() == q }?.let { return it }
        val sorted = accounts.sortedByDescending { it.name.length }
        sorted.firstOrNull { it.name.lowercase().contains(q) || q.contains(it.name.lowercase()) }?.let {
            return it
        }
        val firstToken = q.split(" ").firstOrNull().orEmpty()
        if (firstToken.length >= 3) {
            sorted.firstOrNull { it.name.lowercase().split(" ").contains(firstToken) }?.let {
                return it
            }
        }
        return null
    }

    private fun alignTransactionTypeWithAccount(
        accountType: AccountType,
        proposedType: TransactionType
    ): TransactionType {
        return when (accountType) {
            AccountType.CUSTOMER -> when (proposedType) {
                TransactionType.SUPPLIER_PURCHASE -> TransactionType.CREDIT_GIVEN
                TransactionType.SUPPLIER_PAYMENT -> TransactionType.PAYMENT_RECEIVED
                else -> proposedType
            }
            AccountType.SUPPLIER -> when (proposedType) {
                TransactionType.CREDIT_GIVEN -> TransactionType.SUPPLIER_PURCHASE
                TransactionType.PAYMENT_RECEIVED -> TransactionType.SUPPLIER_PAYMENT
                else -> proposedType
            }
        }
    }
}
