package com.shivapeddi.simpbook.core.domain.voice

import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import kotlin.time.Clock

/**
 * Deterministic pure-KMP offline natural-language rule parser for Indian Kirana voice commands
 * across English, Hindi (Roman & Devanagari), and Telugu (Roman & Telugu script).
 *
 * Used whenever the device is offline or when local low-latency fallback is required.
 * Enforces all Financial Data Integrity rules:
 * - Never writes to the database.
 * - Never guesses if amount or intent is ambiguous; returns [VoiceInterpretationResult.ClarificationNeeded].
 */
object OfflineVoiceCommandParser {

    // Regex matching amounts like "500", "5,000", "340.50", "Rs 200", "₹1500"
    private val AMOUNT_REGEX = Regex(
        """(?:₹|rs\.?|inr)?\s*(\d{1,3}(?:,\d{2,3})+|\d+)(?:\.(\d{1,2}))?""",
        RegexOption.IGNORE_CASE
    )

    private val BALANCE_QUERY_KEYWORDS = listOf(
        "how much", "balance", "owe", "owes", "kitna", "baaki", "baki", "hisaab", "hisab",
        "लेना है", "देना है", "बाकी", "हिसाब", "कितना",
        "entha", "baki", "lekka", "ఇవ్వాలి", "బాకీ", "ఎంత", "లెక్క"
    )

    private val SUPPLIER_KEYWORDS = listOf(
        "traders", "supplier", "agency", "agencies", "wholesale", "mandi", "distributor",
        "kharida", "khareed", "bought", "purchased", "maal",
        "खरीदा", "खरीद", "व्यापारी", "सप्लायर", "मंडी",
        "కొన్నాను", "కొనుగోలు", "సప్లయర్", "సరుకు"
    )

    private val PAYMENT_KEYWORDS = listOf(
        "paid", "jama", "received", "gave cash", "payment", "returned", "settled", "pay",
        "जमा", "दिया", "दिए", "भुगतान", "पेमेंट", "मिला", "दिये",
        "ఇచ్చాడు", "ఇచ్చారు", "ఇచ్చాను", "జమ", "చెల్లింపు", "కట్టాడు", "కట్టారు",
        "ichadu", "icharu", "kattadu"
    )

    private val CREDIT_KEYWORDS = listOf(
        "udhaar", "udhar", "credit", "likho", "khata", "account mein", "naam", "baaki likho", "add",
        "उधार", "लिखो", "खाते में", "नामे", "खाता", "बाकी लिखो",
        "అప్పు", "ఉధార్", "ఖాతాలో", "రాయి", "రాసుకో", "బాకీ",
        "appu", "rayi", "khata lo"
    )

    private val YESTERDAY_KEYWORDS = listOf(
        "yesterday", "kal", "कल", "ninna", "నిన్న"
    )

    fun parseCommand(
        rawTranscript: String,
        existingAccounts: List<LedgerAccount>,
        currentAccount: LedgerAccount?,
        language: AppLanguage,
        nowEpochMs: Long = Clock.System.now().toEpochMilliseconds()
    ): VoiceInterpretationResult {
        val cleaned = rawTranscript.trim()
        if (cleaned.isEmpty()) {
            return VoiceInterpretationResult.ClarificationNeeded(
                rawTranscript = rawTranscript,
                questionToAskUser = localizedClarification(
                    language = language,
                    en = "I couldn't hear a command. Please speak the customer/supplier name and amount.",
                    hi = "आवाज़ स्पष्ट नहीं थी। कृपया ग्राहक/व्यापारी का नाम और रकम बोलें।",
                    te = "మాట స్పష్టంగా వినిపించలేదు. దయచేసి పేరు మరియు మొత్తం చెప్పండి."
                )
            )
        }

        val lower = cleaned.lowercase()
        val matchedAccount = matchExistingAccount(lower, existingAccounts)
        val extractedAmountPaise = extractAmountPaise(cleaned)

        // Check if this is a balance inquiry (e.g., "How much does Ravi owe me?")
        val isBalanceQuery = BALANCE_QUERY_KEYWORDS.any { kw -> lower.contains(kw) } &&
            extractedAmountPaise == null
        if (isBalanceQuery) {
            val targetAccount = matchedAccount ?: currentAccount
            val guessedName = targetAccount?.name ?: extractCandidateName(cleaned) ?: "Customer"
            return VoiceInterpretationResult.BalanceInquiry(
                rawTranscript = cleaned,
                matchedAccount = targetAccount,
                queriedName = guessedName
            )
        }

        // For a financial entry, an explicit amount is mandatory
        if (extractedAmountPaise == null || extractedAmountPaise <= 0L) {
            return VoiceInterpretationResult.ClarificationNeeded(
                rawTranscript = cleaned,
                questionToAskUser = localizedClarification(
                    language = language,
                    en = "How many rupees should I write for ${matchedAccount?.name ?: "this entry"}? Please specify the exact amount.",
                    hi = "${matchedAccount?.name ?: "इस खाते"} में कितने रुपये लिखने हैं? कृपया रकम स्पष्ट करें।",
                    te = "${matchedAccount?.name ?: "ఈ ఖాతా"}లో ఎన్ని రూపాయలు రాయాలి? దయచేసి మొత్తం చెప్పండి."
                ),
                partialAccountName = matchedAccount?.name
            )
        }

        val isSupplierContext = matchedAccount?.accountType == AccountType.SUPPLIER ||
            SUPPLIER_KEYWORDS.any { kw -> lower.contains(kw) }

        val hasPaymentKeyword = PAYMENT_KEYWORDS.any { kw -> lower.contains(kw) }
        val hasCreditKeyword = CREDIT_KEYWORDS.any { kw -> lower.contains(kw) }
        val hasPurchaseKeyword = listOf("kharida", "khareed", "bought", "purchased", "खरीदा", "కొన్నాను", "సరుకు").any {
            lower.contains(it)
        }

        // Determine transaction type deterministically
        val resolvedAccountType = matchedAccount?.accountType
            ?: if (isSupplierContext) AccountType.SUPPLIER else (currentAccount?.accountType ?: AccountType.CUSTOMER)

        val resolvedTxType: TransactionType? = when (resolvedAccountType) {
            AccountType.SUPPLIER -> {
                when {
                    hasPurchaseKeyword -> TransactionType.SUPPLIER_PURCHASE
                    hasPaymentKeyword -> TransactionType.SUPPLIER_PAYMENT
                    hasCreditKeyword -> TransactionType.SUPPLIER_PURCHASE
                    else -> null
                }
            }
            AccountType.CUSTOMER -> {
                when {
                    hasPaymentKeyword && !hasCreditKeyword -> TransactionType.PAYMENT_RECEIVED
                    hasCreditKeyword -> TransactionType.CREDIT_GIVEN
                    else -> null
                }
            }
        }

        if (resolvedTxType == null) {
            return VoiceInterpretationResult.ClarificationNeeded(
                rawTranscript = cleaned,
                questionToAskUser = localizedClarification(
                    language = language,
                    en = "Is ${FinancialCalculator.formatPaiseToInr(extractedAmountPaise)} an Udhaar (credit) entry or a Jama (payment)?",
                    hi = "क्या ${FinancialCalculator.formatPaiseToInr(extractedAmountPaise)} उधार (नामे) है या जमा (भुगतान)?",
                    te = "${FinancialCalculator.formatPaiseToInr(extractedAmountPaise)} అప్పు (ఉధార్) నా లేక జమ (చెల్లింపు) నా?"
                ),
                partialAccountName = matchedAccount?.name ?: currentAccount?.name,
                partialAmountPaise = extractedAmountPaise
            )
        }

        val targetAccount = matchedAccount ?: currentAccount
        val suggestedName = targetAccount?.name ?: extractCandidateName(cleaned) ?: "New Account"

        val isYesterday = YESTERDAY_KEYWORDS.any { kw -> lower.contains(kw) }
        val txDate = if (isYesterday) nowEpochMs - 24 * 60 * 60 * 1000L else nowEpochMs

        val itemDesc = extractItemDescription(cleaned, resolvedTxType)
        val formattedInr = FinancialCalculator.formatPaiseToInr(extractedAmountPaise)

        val spokenPrompt = buildSpokenConfirmation(
            language = language,
            accountName = suggestedName,
            txType = resolvedTxType,
            formattedAmount = formattedInr
        )

        return VoiceInterpretationResult.TransactionProposal(
            rawTranscript = cleaned,
            matchedAccount = targetAccount,
            suggestedAccountName = suggestedName,
            suggestedAccountType = resolvedAccountType,
            transactionType = resolvedTxType,
            amountPaise = extractedAmountPaise,
            itemDescription = itemDesc,
            transactionDateEpochMs = txDate,
            isBackdated = isYesterday,
            confidenceNote = "Parsed via Offline Bahi Khata Rule Engine",
            spokenConfirmationPrompt = spokenPrompt,
            parsedOffline = true
        )
    }

    private fun matchExistingAccount(
        lowerTranscript: String,
        accounts: List<LedgerAccount>
    ): LedgerAccount? {
        // Sort by longest name first so "Ravi Traders" matches before "Ravi Kumar" when user says "Ravi Traders"
        val sorted = accounts.sortedByDescending { it.name.length }
        for (acc in sorted) {
            if (lowerTranscript.contains(acc.name.lowercase())) {
                return acc
            }
        }
        // Fallback: match first name token (at least 3 chars) if unique or best match
        for (acc in sorted) {
            val firstToken = acc.name.lowercase().split(" ").firstOrNull().orEmpty()
            if (firstToken.length >= 3 && lowerTranscript.contains(firstToken)) {
                val mentionsTraders = lowerTranscript.contains("trader") || lowerTranscript.contains("agency")
                if (mentionsTraders && acc.accountType == AccountType.SUPPLIER) {
                    return acc
                }
                if (!mentionsTraders && acc.accountType == AccountType.CUSTOMER) {
                    return acc
                }
            }
        }
        return sorted.firstOrNull { acc ->
            val firstToken = acc.name.lowercase().split(" ").firstOrNull().orEmpty()
            firstToken.length >= 3 && lowerTranscript.contains(firstToken)
        }
    }

    private fun extractAmountPaise(text: String): Long? {
        val normalizedDigits = SpokenNumberParser.normalizeIndicDigits(text)
        val match = AMOUNT_REGEX.find(normalizedDigits)
        if (match != null) {
            val wholeStr = match.groupValues[1].replace(",", "")
            val decimalStr = match.groupValues.getOrNull(2).orEmpty()
            val combined = if (decimalStr.isNotEmpty()) "$wholeStr.$decimalStr" else wholeStr
            FinancialCalculator.parseRupeesToPaise(combined)?.let { return it }
        }
        return SpokenNumberParser.extractAmountPaise(normalizedDigits)
    }

    private fun extractCandidateName(text: String): String? {
        val tokens = text.split(" ")
            .map { it.trim(',', '.', '?', '!', '।') }
            .filter { it.length >= 2 && !it.all { ch -> ch.isDigit() } }
        val stopWords = setOf(
            "paid", "rupees", "account", "mein", "udhaar", "udhar", "likho", "jama", "add",
            "how", "much", "does", "owe", "kharida", "from", "for", "gave", "received",
            "उधार", "लिखो", "खाते", "में", "जमा", "दिया", "रुपये", "रुपए",
            "అప్పు", "రాయి", "ఖాతాలో", "ఇచ్చాడు", "రూపాయలు", "జమ", "appu", "rayi"
        )
        val candidate = tokens.firstOrNull { token ->
            val lower = token.lowercase()
            lower !in stopWords && lower !in SpokenNumberParser.ALL_NUMBER_AND_CURRENCY_WORDS
        }
        return candidate?.replaceFirstChar { it.uppercase() }
    }

    private fun extractItemDescription(text: String, type: TransactionType): String {
        val lower = text.lowercase()
        val commonItems = listOf(
            "rice" to "Rice (चावल / బియ్యం)",
            "atta" to "Wheat Flour / Atta",
            "dal" to "Toor / Moong Dal",
            "oil" to "Cooking Oil",
            "sugar" to "Sugar (चीनी / చక్కెర)",
            "milk" to "Milk & Dairy",
            "spices" to "Kirana Spices",
            "cash" to "Cash Counter Entry",
            "upi" to "UPI Payment"
        )
        val matchedItems = commonItems.filter { (kw, _) -> lower.contains(kw) }.map { it.second }
        if (matchedItems.isNotEmpty()) {
            return matchedItems.joinToString(", ")
        }
        return when (type) {
            TransactionType.CREDIT_GIVEN -> "Kirana Goods on Udhaar"
            TransactionType.PAYMENT_RECEIVED -> "Cash / Jama Received"
            TransactionType.SUPPLIER_PURCHASE -> "Wholesale Stock Purchase"
            TransactionType.SUPPLIER_PAYMENT -> "Supplier Payment Settlement"
        }
    }

    fun buildSpokenConfirmation(
        language: AppLanguage,
        accountName: String,
        txType: TransactionType,
        formattedAmount: String
    ): String = when (language) {
        AppLanguage.ENGLISH -> "Ready to write $formattedAmount as ${txType.labelEn} in $accountName's page. Please confirm to save."
        AppLanguage.HINDI -> "$accountName के खाते में $formattedAmount ${txType.labelHi} लिखने के लिए तैयार है। सेव करने के लिए पुष्टि करें।"
        AppLanguage.TELUGU -> "$accountName ఖాతాలో $formattedAmount ${txType.labelTe} రాయడానికి సిద్ధంగా ఉంది. సేవ్ చేయడానికి నిర్ధారించండి."
    }

    private fun localizedClarification(
        language: AppLanguage,
        en: String,
        hi: String,
        te: String
    ): String = when (language) {
        AppLanguage.ENGLISH -> en
        AppLanguage.HINDI -> hi
        AppLanguage.TELUGU -> te
    }
}
