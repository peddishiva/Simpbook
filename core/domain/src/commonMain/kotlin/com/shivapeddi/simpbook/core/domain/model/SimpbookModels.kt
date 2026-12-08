package com.shivapeddi.simpbook.core.domain.model

/**
 * Supported interface and voice languages for Simpbook merchants.
 */
enum class AppLanguage(
    val code: String,
    val bcp47Tag: String,
    val displayName: String,
    val nativeName: String,
    val sampleVoiceHint: String
) {
    ENGLISH(
        code = "en",
        bcp47Tag = "en-IN",
        displayName = "English",
        nativeName = "English",
        sampleVoiceHint = "\"Ravi paid 200 rupees\" or \"Ravi ki account mein 500 udhaar likho\""
    ),
    HINDI(
        code = "hi",
        bcp47Tag = "hi-IN",
        displayName = "Hindi",
        nativeName = "हिंदी",
        sampleVoiceHint = "\"रवि के खाते में 500 रुपये उधार लिखो\" या \"रवि ने 200 रुपये जमा किए\""
    ),
    TELUGU(
        code = "te",
        bcp47Tag = "te-IN",
        displayName = "Telugu",
        nativeName = "తెలుగు",
        sampleVoiceHint = "\"రవి ఖాతాలో 500 రూపాయలు అప్పు రాయి\" లేదా \"రవి 200 రూపాయలు ఇచ్చాడు\""
    );

    companion object {
        fun fromCode(code: String): AppLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: ENGLISH
    }
}

/**
 * User-selectable visual appearance mode persisted in app preferences.
 */
enum class AppThemeMode(val code: String) {
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromCode(code: String?): AppThemeMode =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: LIGHT
    }
}

/**
 * Type of ledger account in the Bahi Khata.
 * Each account gets a dedicated permanent page number.
 */
enum class AccountType(val labelEn: String, val labelHi: String, val labelTe: String) {
    CUSTOMER(
        labelEn = "Customer (ग्राहक)",
        labelHi = "ग्राहक (Customer)",
        labelTe = "కస్టమర్ (Customer)"
    ),
    SUPPLIER(
        labelEn = "Supplier (व्यापारी)",
        labelHi = "सप्लायर / व्यापारी",
        labelTe = "సప్లయర్ (Supplier)"
    );

    fun localizedLabel(language: AppLanguage): String = when (language) {
        AppLanguage.ENGLISH -> labelEn
        AppLanguage.HINDI -> labelHi
        AppLanguage.TELUGU -> labelTe
    }
}

/**
 * Explicit ledger entry types following Indian Kirana bookkeeping conventions:
 * - CREDIT_GIVEN (Udhaar / Naam): Shopkeeper gave goods on credit to a Customer. Increases customer receivable.
 * - PAYMENT_RECEIVED (Jama): Customer paid cash/UPI to shopkeeper. Decreases customer receivable.
 * - SUPPLIER_PURCHASE (Khareed / Maal Aaya): Shopkeeper bought goods on credit from a Supplier. Increases supplier payable.
 * - SUPPLIER_PAYMENT (Bhugtan): Shopkeeper paid money to a Supplier. Decreases supplier payable.
 */
enum class TransactionType(
    val labelEn: String,
    val labelHi: String,
    val labelTe: String,
    val traditionalTerm: String,
    val increasesBalance: Boolean
) {
    CREDIT_GIVEN(
        labelEn = "Credit Given (Udhaar)",
        labelHi = "उधार दिया (नामे)",
        labelTe = "అప్పు ఇచ్చారు (ఉధార్)",
        traditionalTerm = "UDHAAR / नामे",
        increasesBalance = true
    ),
    PAYMENT_RECEIVED(
        labelEn = "Payment Received (Jama)",
        labelHi = "जमा मिला (भुगतान)",
        labelTe = "జమ అయింది (చెల్లింపు)",
        traditionalTerm = "JAMA / जमा",
        increasesBalance = false
    ),
    SUPPLIER_PURCHASE(
        labelEn = "Credit Purchase (Khareed)",
        labelHi = "माल खरीदा (उधार खरीद)",
        labelTe = "సరుకు కొనుగోలు (అప్పు)",
        traditionalTerm = "KHAREED / खरीद",
        increasesBalance = true
    ),
    SUPPLIER_PAYMENT(
        labelEn = "Paid to Supplier (Bhugtan)",
        labelHi = "व्यापारी को भुगतान",
        labelTe = "సప్లయర్‌కు చెల్లింపు",
        traditionalTerm = "BHUGTAN / भुगतान",
        increasesBalance = false
    );

    fun localizedLabel(language: AppLanguage): String = when (language) {
        AppLanguage.ENGLISH -> labelEn
        AppLanguage.HINDI -> labelHi
        AppLanguage.TELUGU -> labelTe
    }
}

/**
 * Synchronization state for offline-first local database entries.
 */
enum class SyncStatus(val label: String) {
    PENDING("Pending Sync"),
    SYNCED("Backed Up"),
    FAILED("Retry Queued"),
    CONFLICT("Sync Conflict")
}

/**
 * Represents a permanent page in the digital Bahi Khata notebook.
 *
 * Financial Rule: [openingBalancePaise] is stored strictly as integer paise (1 INR = 100 paise).
 * Positive openingBalancePaise means:
 * - For CUSTOMER: Customer initially owes the shopkeeper (Receivable).
 * - For SUPPLIER: Shopkeeper initially owes the supplier (Payable).
 */
data class LedgerAccount(
    val id: String,
    val pageNumber: Int,
    val name: String,
    val phoneNumber: String,
    val accountType: AccountType,
    val openingBalancePaise: Long,
    val villageOrNotes: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val syncStatus: SyncStatus = SyncStatus.PENDING,
    val idempotencyKey: String = ""
)

/**
 * Represents an immutable financial transaction line written on a Bahi Khata page.
 *
 * Financial Integrity Rules:
 * - [amountPaise] is a positive integer in paise (> 0). Never floating-point.
 * - Never silently overwritten or deleted.
 * - If corrected, a new compensating/correction entry is created referencing [correctsTransactionId],
 *   and the original entry's [isReversedByCorrection] flag is marked via database transaction while
 *   keeping the full historical record visible on the ledger page.
 */
data class LedgerTransaction(
    val id: String,
    val idempotencyKey: String,
    val accountId: String,
    val type: TransactionType,
    val amountPaise: Long,
    val itemDescription: String,
    val transactionDateEpochMs: Long,
    val createdAtEpochMs: Long,
    val isBackdated: Boolean,
    val correctsTransactionId: String? = null,
    val correctionReason: String? = null,
    val isReversedByCorrection: Boolean = false,
    val voiceTranscript: String? = null,
    val syncStatus: SyncStatus = SyncStatus.PENDING
)

/**
 * Payment recorded directly against a specific customer Udhaar (`CREDIT_GIVEN`) transaction.
 * Supports full payments, multiple partial payments, and auditable undo (`isUndone = true`)
 * without ever deleting history or double-counting balances.
 */
data class TransactionPayment(
    val id: String,
    val udhaarTransactionId: String,
    val accountId: String,
    val idempotencyKey: String,
    val amountPaise: Long,
    val paidAtEpochMs: Long,
    val createdAtEpochMs: Long,
    val note: String,
    val isUndone: Boolean = false,
    val undoneAtEpochMs: Long? = null,
    val undoReason: String? = null
)

/**
 * Deterministic payment settlement summary for a single customer Udhaar transaction.
 */
data class UdhaarPaymentSummary(
    val udhaarTransactionId: String,
    val originalAmountPaise: Long,
    val paidAmountPaise: Long,
    val remainingBalancePaise: Long,
    val activePaymentCount: Int,
    val totalPaymentHistoryCount: Int,
    val payments: List<TransactionPayment>
) {
    val isFullyPaid: Boolean
        get() = originalAmountPaise > 0L && remainingBalancePaise == 0L

    val isPartiallyPaid: Boolean
        get() = paidAmountPaise > 0L && remainingBalancePaise > 0L
}

/**
 * Deterministic balance summary calculated exclusively by
 * [com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator].
 */
data class AccountBalanceSummary(
    val accountId: String,
    val accountType: AccountType,
    val openingBalancePaise: Long,
    val totalAdditionsPaise: Long,   // Udhaar given (Customer) or Goods purchased (Supplier)
    val totalReductionsPaise: Long,  // Payments received (Customer) or Payments made (Supplier)
    val netBalancePaise: Long,       // Positive = Customer owes shop / Shop owes supplier
    val activeTransactionCount: Int,
    val correctionCount: Int,
    val unresolvedConflictCount: Int = 0,
    val unresolvedCorrectionConflictCount: Int = 0
) {
    /**
     * True when at least one transaction or correction on this account is quarantined in
     * [SyncStatus.CONFLICT] (e.g., SQLSTATE `40901` losing local correction) and awaits
     * authoritative pull reconciliation in Phase 3B-3.
     */
    val requiresAuthoritativeReconciliation: Boolean
        get() = unresolvedCorrectionConflictCount > 0 || unresolvedConflictCount > 0

    /**
     * False whenever [requiresAuthoritativeReconciliation] is true so callers never treat
     * a locally preserved conflicting balance as server-authoritative.
     */
    val isBalanceAuthoritative: Boolean
        get() = !requiresAuthoritativeReconciliation
    /**
     * Human-readable accounting status in English, Hindi, or Telugu.
     */
    fun statusLabel(language: AppLanguage): String {
        if (netBalancePaise == 0L) {
            return when (language) {
                AppLanguage.ENGLISH -> "Settled (Hisaab Barabar)"
                AppLanguage.HINDI -> "हिसाब बराबर (Settled)"
                AppLanguage.TELUGU -> "లెక్క సరిపోయింది (Settled)"
            }
        }
        return when (accountType) {
            AccountType.CUSTOMER -> {
                if (netBalancePaise > 0L) {
                    when (language) {
                        AppLanguage.ENGLISH -> "Customer Owes You (Baaki / Udhaar)"
                        AppLanguage.HINDI -> "ग्राहक से लेना है (बाकी उधार)"
                        AppLanguage.TELUGU -> "కస్టమర్ ఇవ్వాలి (బాకీ)"
                    }
                } else {
                    when (language) {
                        AppLanguage.ENGLISH -> "Advance Received (Jama Advance)"
                        AppLanguage.HINDI -> "ग्राहक का एडवांस जमा है"
                        AppLanguage.TELUGU -> "కస్టమర్ అడ్వాన్స్ జమ"
                    }
                }
            }
            AccountType.SUPPLIER -> {
                if (netBalancePaise > 0L) {
                    when (language) {
                        AppLanguage.ENGLISH -> "You Owe Supplier (Dena Hai)"
                        AppLanguage.HINDI -> "व्यापारी को देना है (बाकी)"
                        AppLanguage.TELUGU -> "సప్లయర్‌కు ఇవ్వాలి (బాకీ)"
                    }
                } else {
                    when (language) {
                        AppLanguage.ENGLISH -> "Advance Paid to Supplier"
                        AppLanguage.HINDI -> "व्यापारी को एडवांस दिया है"
                        AppLanguage.TELUGU -> "సప్లయర్‌కు అడ్వాన్స్ ఇచ్చారు"
                    }
                }
            }
        }
    }
}

/**
 * Audit trail entry recording creation or correction of financial records.
 */
data class AuditLogEntry(
    val id: String,
    val accountId: String,
    val transactionId: String,
    val actionType: String, // CREATED, CORRECTED
    val summary: String,
    val previousAmountPaise: Long?,
    val newAmountPaise: Long,
    val timestampEpochMs: Long
)

/**
 * Offline synchronization queue item for reliable retry and cloud backup.
 */
data class SyncQueueEntry(
    val id: String,
    val entityType: String, // ACCOUNT, TRANSACTION, TRANSACTION_CORRECTION
    val entityId: String,
    val idempotencyKey: String,
    val payloadJson: String,
    val status: SyncStatus,
    val retryCount: Int,
    val lastAttemptEpochMs: Long?,
    val createdAtEpochMs: Long,
    val lastError: String? = null,
    val serverReceiptId: String? = null
)

/**
 * Result of interpreting a voice or text command via AI or offline rule fallback.
 * NOTE: AI NEVER calculates account balances or writes directly to the database.
 */
sealed interface VoiceInterpretationResult {
    /**
     * AI/Parser extracted a candidate financial transaction that MUST be previewed
     * and explicitly confirmed by the user before saving.
     */
    data class TransactionProposal(
        val rawTranscript: String,
        val matchedAccount: LedgerAccount?,
        val suggestedAccountName: String,
        val suggestedAccountType: AccountType,
        val transactionType: TransactionType,
        val amountPaise: Long,
        val itemDescription: String,
        val transactionDateEpochMs: Long,
        val isBackdated: Boolean,
        val confidenceNote: String,
        val spokenConfirmationPrompt: String,
        val parsedOffline: Boolean = false
    ) : VoiceInterpretationResult

    /**
     * User asked a balance inquiry (e.g., "How much does Ravi owe me?").
     * The actual balance is computed deterministically in Kotlin, NEVER by AI.
     */
    data class BalanceInquiry(
        val rawTranscript: String,
        val matchedAccount: LedgerAccount?,
        val queriedName: String
    ) : VoiceInterpretationResult

    /**
     * Command was ambiguous (e.g., missing amount, unclear customer vs supplier, or unknown action).
     * Assistant asks a clarifying question instead of guessing.
     */
    data class ClarificationNeeded(
        val rawTranscript: String,
        val questionToAskUser: String,
        val partialAccountName: String? = null,
        val partialAmountPaise: Long? = null
    ) : VoiceInterpretationResult
}
