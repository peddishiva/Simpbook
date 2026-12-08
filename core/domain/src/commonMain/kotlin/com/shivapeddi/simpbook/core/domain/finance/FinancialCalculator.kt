package com.shivapeddi.simpbook.core.domain.finance

import com.shivapeddi.simpbook.core.domain.model.AccountBalanceSummary
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionPayment
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.UdhaarPaymentSummary
import kotlin.math.abs

/**
 * Pure, deterministic Kotlin Multiplatform financial engine for Simpbook.
 *
 * Mandatory Financial Data Integrity Rules Enforced:
 * 1. All INR amounts are represented strictly as 64-bit integer paise (1 INR = 100 paise).
 * 2. No floating-point (`Double` or `Float`) arithmetic is ever used for money storage or balance calculation.
 * 3. AI is strictly prohibited from calculating balances; all totals and running balances are computed here.
 * 4. Reversed transactions (superseded by an audit correction entry) remain in the ledger history for
 *    visual transparency and auditability, while the correction entry carries the updated active amount.
 * 5. Active Udhaar payments (`transaction_payments` where `!isUndone`) are counted once alongside
 *    standalone `PAYMENT_RECEIVED` entries so balances are never double-counted.
 */
object FinancialCalculator {

    const val PAISE_PER_RUPEE = 100L
    const val MAX_SINGLE_TRANSACTION_PAISE = 100_00_00_000L // 1 Crore INR in paise safety cap

    /**
     * Converts a user-entered rupee string (e.g. "500", "500.50", "1,250.75") into exact integer paise.
     * Uses pure integer string parsing (no floating-point and no JVM-only BigDecimal) to guarantee
     * zero precision loss across Android and iOS targets.
     *
     * @return Exact paise as [Long], or `null` if the input is malformed, negative, has > 2 decimal digits,
     *         or overflows 64-bit signed integer paise.
     */
    fun parseRupeesToPaise(rupeesInput: String): Long? {
        val rawCleaned = rupeesInput
            .replace("₹", "")
            .replace(",", "")
            .replace(" ", "")
            .trim()
        if (rawCleaned.isEmpty()) return null
        if (rawCleaned.startsWith("-")) return null

        val unsigned = if (rawCleaned.startsWith("+")) rawCleaned.drop(1) else rawCleaned
        if (unsigned.isEmpty()) return null

        val dotIndex = unsigned.indexOf('.')
        if (dotIndex != -1 && unsigned.indexOf('.', startIndex = dotIndex + 1) != -1) {
            return null // More than one decimal point
        }

        val wholePartRaw = if (dotIndex == -1) unsigned else unsigned.substring(0, dotIndex)
        val fracPartRaw = if (dotIndex == -1) "" else unsigned.substring(dotIndex + 1)

        // Must have at least one ASCII digit overall (rejects "." or "+")
        if (wholePartRaw.isEmpty() && fracPartRaw.isEmpty()) return null
        if (!wholePartRaw.all { it in '0'..'9' }) return null
        if (!fracPartRaw.all { it in '0'..'9' }) return null
        if (fracPartRaw.length > 2) return null

        val paiseComponent = when (fracPartRaw.length) {
            0 -> 0L
            1 -> (fracPartRaw[0] - '0') * 10L
            2 -> ((fracPartRaw[0] - '0') * 10L) + (fracPartRaw[1] - '0')
            else -> return null
        }

        val normalizedWhole = wholePartRaw.trimStart('0').ifEmpty { "0" }
        val wholeRupees = normalizedWhole.toLongOrNull() ?: return null
        val maxRupees = (Long.MAX_VALUE - paiseComponent) / PAISE_PER_RUPEE
        if (wholeRupees > maxRupees) return null

        return (wholeRupees * PAISE_PER_RUPEE) + paiseComponent
    }

    /**
     * Converts integer rupees and optional integer paise directly to total paise.
     */
    fun rupeesToPaise(rupees: Long, paise: Int = 0): Long {
        require(rupees >= 0) { "Rupees must be non-negative" }
        require(paise in 0..99) { "Paise component must be between 0 and 99" }
        return (rupees * PAISE_PER_RUPEE) + paise.toLong()
    }

    /**
     * Formats integer paise into Indian numbering format (Lakhs / Crores, e.g., "₹1,25,000" or "₹500.50").
     * Omits ".00" when exact whole rupees for clean notebook readability, or includes paise when non-zero.
     */
    fun formatPaiseToInr(paise: Long, includeSymbol: Boolean = true, showSign: Boolean = false): String {
        val isNegative = paise < 0L
        val absPaise = if (paise == Long.MIN_VALUE) Long.MAX_VALUE else abs(paise)
        val wholeRupees = absPaise / PAISE_PER_RUPEE
        val remainderPaise = (absPaise % PAISE_PER_RUPEE).toInt()

        val formattedWhole = formatIndianCommas(wholeRupees)
        val decimals = if (remainderPaise > 0) {
            ".${remainderPaise.toString().padStart(2, '0')}"
        } else {
            ""
        }

        val prefix = buildString {
            if (isNegative) append("-")
            else if (showSign && paise > 0L) append("+")
            if (includeSymbol) append("₹")
        }
        return "$prefix$formattedWhole$decimals"
    }

    /**
     * Formats a non-negative integer using the Indian numbering system (last 3 digits, then groups of 2).
     * Example: 125000 -> "1,25,000", 5000 -> "5,000", 500 -> "500".
     */
    fun formatIndianCommas(number: Long): String {
        val safeNumber = if (number == Long.MIN_VALUE) Long.MAX_VALUE else abs(number)
        val str = safeNumber.toString()
        if (str.length <= 3) return str
        val lastThree = str.takeLast(3)
        val remaining = str.dropLast(3)
        val groupedRemaining = remaining
            .reversed()
            .chunked(2)
            .joinToString(",")
            .reversed()
        return "$groupedRemaining,$lastThree"
    }

    /**
     * Calculates the signed effect of a transaction on its account's net balance.
     *
     * Accounting Rules:
     * - For a CUSTOMER account (Receivable perspective):
     *   - [TransactionType.CREDIT_GIVEN] (Udhaar): +amountPaise (Customer owes more)
     *   - [TransactionType.PAYMENT_RECEIVED] (Jama): -amountPaise (Customer owes less)
     * - For a SUPPLIER account (Payable perspective):
     *   - [TransactionType.SUPPLIER_PURCHASE] (Khareed): +amountPaise (Shopkeeper owes supplier more)
     *   - [TransactionType.SUPPLIER_PAYMENT] (Bhugtan): -amountPaise (Shopkeeper owes supplier less)
     */
    fun signedDeltaPaise(transaction: LedgerTransaction): Long {
        if (transaction.isReversedByCorrection) return 0L
        return if (transaction.type.increasesBalance) {
            transaction.amountPaise
        } else {
            -transaction.amountPaise
        }
    }

    /**
     * Computes deterministic payment progress for a single customer Udhaar (`CREDIT_GIVEN`) transaction.
     * Undone payments remain in [UdhaarPaymentSummary.payments] for full audit history but do not
     * reduce [UdhaarPaymentSummary.remainingBalancePaise].
     */
    fun calculateUdhaarPaymentSummary(
        transaction: LedgerTransaction,
        payments: List<TransactionPayment>
    ): UdhaarPaymentSummary {
        val matching = payments
            .filter { it.udhaarTransactionId == transaction.id }
            .sortedWith(
                compareByDescending<TransactionPayment> { it.paidAtEpochMs }
                    .thenByDescending { it.createdAtEpochMs }
                    .thenByDescending { it.id }
            )
        if (transaction.type != TransactionType.CREDIT_GIVEN || transaction.isReversedByCorrection) {
            return UdhaarPaymentSummary(
                udhaarTransactionId = transaction.id,
                originalAmountPaise = transaction.amountPaise,
                paidAmountPaise = 0L,
                remainingBalancePaise = transaction.amountPaise,
                activePaymentCount = 0,
                totalPaymentHistoryCount = matching.size,
                payments = matching
            )
        }
        var paidPaise = 0L
        var activeCount = 0
        for (payment in matching) {
            if (!payment.isUndone && payment.amountPaise > 0L) {
                paidPaise += payment.amountPaise
                activeCount++
            }
        }
        val remaining = (transaction.amountPaise - paidPaise).coerceAtLeast(0L)
        return UdhaarPaymentSummary(
            udhaarTransactionId = transaction.id,
            originalAmountPaise = transaction.amountPaise,
            paidAmountPaise = paidPaise,
            remainingBalancePaise = remaining,
            activePaymentCount = activeCount,
            totalPaymentHistoryCount = matching.size,
            payments = matching
        )
    }

    /**
     * Deterministically orders transactions chronologically (oldest to newest) for running balance calculation.
     */
    fun sortChronological(transactions: List<LedgerTransaction>): List<LedgerTransaction> =
        transactions.sortedWith(
            compareBy<LedgerTransaction> { it.transactionDateEpochMs }
                .thenBy { it.createdAtEpochMs }
                .thenBy { it.id }
        )

    /**
     * Deterministically orders transactions in reverse chronological order (newest first) for UI display,
     * so every newly added record appears at the top of the ledger page, pushing older records downward.
     */
    fun sortReverseChronological(transactions: List<LedgerTransaction>): List<LedgerTransaction> =
        transactions.sortedWith(
            compareByDescending<LedgerTransaction> { it.transactionDateEpochMs }
                .thenByDescending { it.createdAtEpochMs }
                .thenByDescending { it.id }
        )

    /**
     * Deterministically computes the complete [AccountBalanceSummary] for a [LedgerAccount]
     * given its complete list of [LedgerTransaction] entries and any linked [udhaarPayments].
     *
     * For [AccountType.CUSTOMER] accounts, active (`!isUndone`) payments linked to active
     * [TransactionType.CREDIT_GIVEN] entries reduce the receivable once (zero double-counting).
     * [AccountType.SUPPLIER] accounting is strictly unaffected by [udhaarPayments].
     */
    fun calculateAccountBalance(
        account: LedgerAccount,
        transactions: List<LedgerTransaction>,
        udhaarPayments: List<TransactionPayment> = emptyList()
    ): AccountBalanceSummary {
        var additionsPaise = 0L
        var reductionsPaise = 0L
        var activeCount = 0
        var correctionCount = 0
        var unresolvedConflictCount = 0
        var unresolvedCorrectionConflictCount = 0
        val activeCustomerUdhaarIds = if (account.accountType == AccountType.CUSTOMER && udhaarPayments.isNotEmpty()) {
            HashSet<String>()
        } else {
            null
        }

        for (tx in transactions) {
            if (tx.correctsTransactionId != null) {
                correctionCount++
            }
            if (tx.syncStatus == SyncStatus.CONFLICT) {
                unresolvedConflictCount++
                if (tx.correctsTransactionId != null) {
                    unresolvedCorrectionConflictCount++
                }
            }
            if (!tx.isReversedByCorrection) {
                activeCount++
                if (tx.type.increasesBalance) {
                    additionsPaise += tx.amountPaise
                    if (activeCustomerUdhaarIds != null && tx.type == TransactionType.CREDIT_GIVEN) {
                        activeCustomerUdhaarIds.add(tx.id)
                    }
                } else {
                    reductionsPaise += tx.amountPaise
                }
            }
        }

        if (activeCustomerUdhaarIds != null && activeCustomerUdhaarIds.isNotEmpty()) {
            for (payment in udhaarPayments) {
                if (!payment.isUndone &&
                    payment.amountPaise > 0L &&
                    payment.udhaarTransactionId in activeCustomerUdhaarIds
                ) {
                    reductionsPaise += payment.amountPaise
                }
            }
        }

        val netBalancePaise = account.openingBalancePaise + additionsPaise - reductionsPaise

        return AccountBalanceSummary(
            accountId = account.id,
            accountType = account.accountType,
            openingBalancePaise = account.openingBalancePaise,
            totalAdditionsPaise = additionsPaise,
            totalReductionsPaise = reductionsPaise,
            netBalancePaise = netBalancePaise,
            activeTransactionCount = activeCount,
            correctionCount = correctionCount,
            unresolvedConflictCount = unresolvedConflictCount,
            unresolvedCorrectionConflictCount = unresolvedCorrectionConflictCount
        )
    }

    /**
     * Computes running balance after each transaction in chronological order (oldest to newest)
     * for displaying traditional ledger line-by-line running totals on the notebook page.
     *
     * Active payments applied to a customer Udhaar reduce that Udhaar's net contribution so the
     * running balance stays consistent with [calculateAccountBalance].
     *
     * @return Map of `transactionId` to running balance in paise after that entry.
     */
    fun calculateRunningBalances(
        openingBalancePaise: Long,
        chronologicalTransactions: List<LedgerTransaction>,
        udhaarPayments: List<TransactionPayment> = emptyList()
    ): Map<String, Long> {
        val activePaidByTxId: Map<String, Long> = if (udhaarPayments.isEmpty()) {
            emptyMap()
        } else {
            val sums = HashMap<String, Long>()
            for (payment in udhaarPayments) {
                if (!payment.isUndone && payment.amountPaise > 0L) {
                    sums[payment.udhaarTransactionId] =
                        (sums[payment.udhaarTransactionId] ?: 0L) + payment.amountPaise
                }
            }
            sums
        }

        val result = LinkedHashMap<String, Long>(chronologicalTransactions.size)
        var running = openingBalancePaise
        for (tx in chronologicalTransactions) {
            if (!tx.isReversedByCorrection) {
                running += signedDeltaPaise(tx)
                if (tx.type == TransactionType.CREDIT_GIVEN) {
                    val paidOnTx = activePaidByTxId[tx.id] ?: 0L
                    if (paidOnTx > 0L) {
                        running -= paidOnTx
                    }
                }
            }
            result[tx.id] = running
        }
        return result
    }

    /**
     * Validates a proposed transaction before it can be confirmed or written to the database.
     */
    fun validateTransaction(
        account: LedgerAccount,
        type: TransactionType,
        amountPaise: Long,
        transactionDateEpochMs: Long,
        nowEpochMs: Long
    ): ValidationResult {
        if (amountPaise <= 0L) {
            return ValidationResult.Invalid("Amount must be greater than ₹0.")
        }
        if (amountPaise > MAX_SINGLE_TRANSACTION_PAISE) {
            return ValidationResult.Invalid("Amount exceeds single entry safety limit (₹1,00,00,000).")
        }
        // Prevent future-dated entries beyond a 5-minute clock drift tolerance
        if (transactionDateEpochMs > nowEpochMs + 5 * 60 * 1000L) {
            return ValidationResult.Invalid("Transaction date cannot be in the future.")
        }
        // Prevent backdating prior to 10 years ago
        val tenYearsMs = 10L * 365 * 24 * 60 * 60 * 1000L
        if (transactionDateEpochMs < nowEpochMs - tenYearsMs) {
            return ValidationResult.Invalid("Backdated entry cannot be older than 10 years.")
        }
        // Validate account type compatibility
        val validForCustomer = type == TransactionType.CREDIT_GIVEN || type == TransactionType.PAYMENT_RECEIVED
        val validForSupplier = type == TransactionType.SUPPLIER_PURCHASE || type == TransactionType.SUPPLIER_PAYMENT
        if (account.accountType == AccountType.CUSTOMER && !validForCustomer) {
            return ValidationResult.Invalid("Supplier transaction type cannot be posted to a Customer page.")
        }
        if (account.accountType == AccountType.SUPPLIER && !validForSupplier) {
            return ValidationResult.Invalid("Customer transaction type cannot be posted to a Supplier page.")
        }

        return ValidationResult.Valid
    }

    sealed interface ValidationResult {
        data object Valid : ValidationResult
        data class Invalid(val reason: String) : ValidationResult
    }
}
