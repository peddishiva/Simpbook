package com.shivapeddi.simpbook.core.domain

import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import com.shivapeddi.simpbook.core.domain.voice.OfflineVoiceCommandParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pure Kotlin Multiplatform domain test suite verifying shared financial calculations,
 * INR integer-paise parsing/formatting, transaction validation, chronological vs
 * reverse-chronological ordering, and offline voice intent parsing in `:core:domain`.
 */
class FinancialDomainTest {

    private val customer = LedgerAccount(
        id = "acc_cust_1",
        pageNumber = 1,
        name = "Ravi Kumar",
        phoneNumber = "9848012345",
        accountType = AccountType.CUSTOMER,
        openingBalancePaise = 250_00L,
        villageOrNotes = "Main Road",
        createdAtEpochMs = 1_700_000_000_000L,
        updatedAtEpochMs = 1_700_000_000_000L
    )

    private val supplier = LedgerAccount(
        id = "acc_supp_1",
        pageNumber = 2,
        name = "Ravi Traders",
        phoneNumber = "9849098765",
        accountType = AccountType.SUPPLIER,
        openingBalancePaise = 1000_00L,
        villageOrNotes = "Mandi Market",
        createdAtEpochMs = 1_700_000_000_000L,
        updatedAtEpochMs = 1_700_000_000_000L
    )

    @Test
    fun parseRupeesToPaiseHandlesExactIntegerArithmeticAndEdgeCases() {
        assertEquals(0L, FinancialCalculator.parseRupeesToPaise("0"))
        assertEquals(0L, FinancialCalculator.parseRupeesToPaise("0.00"))
        assertEquals(500_00L, FinancialCalculator.parseRupeesToPaise("500"))
        assertEquals(500_50L, FinancialCalculator.parseRupeesToPaise("500.5"))
        assertEquals(500_05L, FinancialCalculator.parseRupeesToPaise("500.05"))
        assertEquals(50L, FinancialCalculator.parseRupeesToPaise(".50"))
        assertEquals(500_00L, FinancialCalculator.parseRupeesToPaise("500."))
        assertEquals(125000_75L, FinancialCalculator.parseRupeesToPaise("₹1,25,000.75"))
        assertEquals(19_99L, FinancialCalculator.parseRupeesToPaise("19.99"))
        assertEquals(100_00L, FinancialCalculator.parseRupeesToPaise("+100"))
        assertEquals(500_25L, FinancialCalculator.parseRupeesToPaise("00000000000000000000500.25"))

        assertNull(FinancialCalculator.parseRupeesToPaise(""))
        assertNull(FinancialCalculator.parseRupeesToPaise("   "))
        assertNull(FinancialCalculator.parseRupeesToPaise("."))
        assertNull(FinancialCalculator.parseRupeesToPaise("-100"))
        assertNull(FinancialCalculator.parseRupeesToPaise("12.345"))
        assertNull(FinancialCalculator.parseRupeesToPaise("12.300"))
        assertNull(FinancialCalculator.parseRupeesToPaise("12.3.4"))
        assertNull(FinancialCalculator.parseRupeesToPaise("abc"))
        assertNull(FinancialCalculator.parseRupeesToPaise("999999999999999999999"))
    }

    @Test
    fun formatPaiseToInrFormatsIndianCommasSignsAndPaisePaddingAccurately() {
        assertEquals("₹0", FinancialCalculator.formatPaiseToInr(0L))
        assertEquals("₹500", FinancialCalculator.formatPaiseToInr(500_00L))
        assertEquals("₹10.05", FinancialCalculator.formatPaiseToInr(10_05L))
        assertEquals("₹5,000", FinancialCalculator.formatPaiseToInr(5000_00L))
        assertEquals("₹1,25,000", FinancialCalculator.formatPaiseToInr(125000_00L))
        assertEquals("₹1,00,00,000", FinancialCalculator.formatPaiseToInr(100_00_00_000L))
        assertEquals("-₹250.50", FinancialCalculator.formatPaiseToInr(-250_50L))
        assertEquals("+₹250", FinancialCalculator.formatPaiseToInr(250_00L, showSign = true))
        assertEquals("1,25,000", FinancialCalculator.formatPaiseToInr(125000_00L, includeSymbol = false))
    }

    @Test
    fun customerAndSupplierBalancesAndRunningBalancesAreDeterministic() {
        val suppPurchase = LedgerTransaction(
            id = "s_1",
            idempotencyKey = "idem_s1",
            accountId = supplier.id,
            type = TransactionType.SUPPLIER_PURCHASE,
            amountPaise = 5000_00L,
            itemDescription = "Rice Bags",
            transactionDateEpochMs = 1_700_000_100_000L,
            createdAtEpochMs = 1_700_000_100_000L,
            isBackdated = false
        )
        val suppPayment = LedgerTransaction(
            id = "s_2",
            idempotencyKey = "idem_s2",
            accountId = supplier.id,
            type = TransactionType.SUPPLIER_PAYMENT,
            amountPaise = 2500_00L,
            itemDescription = "UPI Settlement",
            transactionDateEpochMs = 1_700_000_200_000L,
            createdAtEpochMs = 1_700_000_200_000L,
            isBackdated = false
        )

        val summary = FinancialCalculator.calculateAccountBalance(supplier, listOf(suppPurchase, suppPayment))
        assertEquals(1000_00L, summary.openingBalancePaise)
        assertEquals(5000_00L, summary.totalAdditionsPaise)
        assertEquals(2500_00L, summary.totalReductionsPaise)
        assertEquals(3500_00L, summary.netBalancePaise)
        assertEquals(2, summary.activeTransactionCount)

        val running = FinancialCalculator.calculateRunningBalances(
            openingBalancePaise = supplier.openingBalancePaise,
            chronologicalTransactions = listOf(suppPurchase, suppPayment)
        )
        assertEquals(6000_00L, running["s_1"])
        assertEquals(3500_00L, running["s_2"])
    }

    @Test
    fun validateTransactionEnforcesLimitsDatesAndAccountTypeCompatibility() {
        val now = 1_764_633_600_000L

        assertTrue(
            FinancialCalculator.validateTransaction(
                account = customer,
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 500_00L,
                transactionDateEpochMs = now,
                nowEpochMs = now
            ) is FinancialCalculator.ValidationResult.Valid
        )

        assertTrue(
            FinancialCalculator.validateTransaction(
                account = customer,
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 0L,
                transactionDateEpochMs = now,
                nowEpochMs = now
            ) is FinancialCalculator.ValidationResult.Invalid
        )

        assertTrue(
            FinancialCalculator.validateTransaction(
                account = customer,
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = FinancialCalculator.MAX_SINGLE_TRANSACTION_PAISE + 1L,
                transactionDateEpochMs = now,
                nowEpochMs = now
            ) is FinancialCalculator.ValidationResult.Invalid
        )

        assertTrue(
            FinancialCalculator.validateTransaction(
                account = customer,
                type = TransactionType.SUPPLIER_PURCHASE,
                amountPaise = 500_00L,
                transactionDateEpochMs = now,
                nowEpochMs = now
            ) is FinancialCalculator.ValidationResult.Invalid
        )

        assertTrue(
            FinancialCalculator.validateTransaction(
                account = supplier,
                type = TransactionType.PAYMENT_RECEIVED,
                amountPaise = 500_00L,
                transactionDateEpochMs = now,
                nowEpochMs = now
            ) is FinancialCalculator.ValidationResult.Invalid
        )

        // Future beyond 5-minute clock drift rejected
        assertTrue(
            FinancialCalculator.validateTransaction(
                account = customer,
                type = TransactionType.CREDIT_GIVEN,
                amountPaise = 500_00L,
                transactionDateEpochMs = now + 10 * 60 * 1000L,
                nowEpochMs = now
            ) is FinancialCalculator.ValidationResult.Invalid
        )
    }

    @Test
    fun sortReverseChronologicalPlacesNewestFirstWithoutChangingChronologicalRunningBalances() {
        val txOldest = LedgerTransaction(
            id = "tx_1",
            idempotencyKey = "k1",
            accountId = customer.id,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 300_00L,
            itemDescription = "Day 1 Sugar",
            transactionDateEpochMs = 1_700_000_100_000L,
            createdAtEpochMs = 1_700_000_100_000L,
            isBackdated = false
        )
        val txSameDateLaterCreated = LedgerTransaction(
            id = "tx_2",
            idempotencyKey = "k2",
            accountId = customer.id,
            type = TransactionType.PAYMENT_RECEIVED,
            amountPaise = 100_00L,
            itemDescription = "Day 1 Cash",
            transactionDateEpochMs = 1_700_000_100_000L,
            createdAtEpochMs = 1_700_000_200_000L,
            isBackdated = false
        )
        val txNewest = LedgerTransaction(
            id = "tx_3",
            idempotencyKey = "k3",
            accountId = customer.id,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 500_00L,
            itemDescription = "Day 2 Oil",
            transactionDateEpochMs = 1_700_086_400_000L,
            createdAtEpochMs = 1_700_086_400_000L,
            isBackdated = false
        )

        val scrambled = listOf(txSameDateLaterCreated, txNewest, txOldest)
        val chronological = FinancialCalculator.sortChronological(scrambled)
        val reverseChronological = FinancialCalculator.sortReverseChronological(scrambled)

        assertEquals(listOf("tx_1", "tx_2", "tx_3"), chronological.map { it.id })
        assertEquals(listOf("tx_3", "tx_2", "tx_1"), reverseChronological.map { it.id })

        val running = FinancialCalculator.calculateRunningBalances(customer.openingBalancePaise, chronological)
        assertEquals(550_00L, running["tx_1"]) // 250 + 300
        assertEquals(450_00L, running["tx_2"]) // 550 - 100
        assertEquals(950_00L, running["tx_3"]) // 450 + 500
    }

    @Test
    fun offlineVoiceParserHandlesMultilingualCommandsAndBackdatedYesterday() {
        val now = 1_764_633_600_000L
        val accounts = listOf(customer, supplier)

        val yesterdayCmd = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "Ravi kal 450 rupees udhaar likho",
            existingAccounts = accounts,
            currentAccount = customer,
            language = AppLanguage.HINDI,
            nowEpochMs = now
        )
        assertTrue(yesterdayCmd is VoiceInterpretationResult.TransactionProposal)
        assertEquals(450_00L, yesterdayCmd.amountPaise)
        assertEquals(TransactionType.CREDIT_GIVEN, yesterdayCmd.transactionType)
        assertTrue(yesterdayCmd.isBackdated)
        assertEquals(now - 24 * 60 * 60 * 1000L, yesterdayCmd.transactionDateEpochMs)

        val teluguCmd = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "Ravi 300 రూపాయలు ఇచ్చాడు",
            existingAccounts = accounts,
            currentAccount = customer,
            language = AppLanguage.TELUGU,
            nowEpochMs = now
        )
        assertTrue(teluguCmd is VoiceInterpretationResult.TransactionProposal)
        assertEquals(300_00L, teluguCmd.amountPaise)
        assertEquals(TransactionType.PAYMENT_RECEIVED, teluguCmd.transactionType)
    }
}
