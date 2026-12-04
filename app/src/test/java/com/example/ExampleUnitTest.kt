package com.example

import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import com.shivapeddi.simpbook.core.domain.voice.OfflineVoiceCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying Simpbook's mandatory Financial Data Integrity rules (Section 7)
 * and Multilingual Voice Command Interpretation (Section 3 & Section 8).
 */
class ExampleUnitTest {

    private val sampleCustomer = LedgerAccount(
        id = "acc_ravi",
        pageNumber = 1,
        name = "Ravi Kumar",
        phoneNumber = "9848012345",
        accountType = AccountType.CUSTOMER,
        openingBalancePaise = FinancialCalculator.rupeesToPaise(250), // 25,000 paise
        villageOrNotes = "Gandhi Nagar",
        createdAtEpochMs = 1_700_000_000_000L,
        updatedAtEpochMs = 1_700_000_000_000L
    )

    private val sampleSupplier = LedgerAccount(
        id = "acc_traders",
        pageNumber = 2,
        name = "Ravi Traders",
        phoneNumber = "9849098765",
        accountType = AccountType.SUPPLIER,
        openingBalancePaise = 0L,
        villageOrNotes = "Grain Market",
        createdAtEpochMs = 1_700_000_000_000L,
        updatedAtEpochMs = 1_700_000_000_000L
    )

    @Test
    fun `rupees to paise conversion uses exact integer arithmetic without floating point drift`() {
        assertEquals(500_00L, FinancialCalculator.parseRupeesToPaise("500"))
        assertEquals(340_50L, FinancialCalculator.parseRupeesToPaise("340.50"))
        assertEquals(1250_75L, FinancialCalculator.parseRupeesToPaise("₹1,250.75"))
        assertEquals(19_99L, FinancialCalculator.parseRupeesToPaise("19.99"))
        assertNull(FinancialCalculator.parseRupeesToPaise("-100"))
        assertNull(FinancialCalculator.parseRupeesToPaise("12.345"))
        assertNull(FinancialCalculator.parseRupeesToPaise("abc"))
    }

    @Test
    fun `indian number formatting formats thousands, lakhs, and paise accurately`() {
        assertEquals("₹500", FinancialCalculator.formatPaiseToInr(500_00L))
        assertEquals("₹5,000", FinancialCalculator.formatPaiseToInr(5000_00L))
        assertEquals("₹1,25,000", FinancialCalculator.formatPaiseToInr(125000_00L))
        assertEquals("₹340.50", FinancialCalculator.formatPaiseToInr(340_50L))
    }

    @Test
    fun `deterministic customer balance calculation with opening balance, udhaar, jama, and audit correction`() {
        val tx1 = LedgerTransaction(
            id = "tx_1",
            idempotencyKey = "idem_1",
            accountId = sampleCustomer.id,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 500_00L, // +₹500 Udhaar (will be reversed by correction)
            itemDescription = "Atta & Dal",
            transactionDateEpochMs = 1_700_000_100_000L,
            createdAtEpochMs = 1_700_000_100_000L,
            isBackdated = false,
            isReversedByCorrection = true
        )
        val tx1Corrected = LedgerTransaction(
            id = "tx_1_corr",
            idempotencyKey = "idem_1_corr",
            accountId = sampleCustomer.id,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 450_00L, // +₹450 Corrected Udhaar
            itemDescription = "Atta & Dal (Correction)",
            transactionDateEpochMs = 1_700_000_100_000L,
            createdAtEpochMs = 1_700_000_150_000L,
            isBackdated = false,
            correctsTransactionId = "tx_1",
            correctionReason = "Discount applied"
        )
        val tx2 = LedgerTransaction(
            id = "tx_2",
            idempotencyKey = "idem_2",
            accountId = sampleCustomer.id,
            type = TransactionType.PAYMENT_RECEIVED,
            amountPaise = 200_00L, // -₹200 Jama
            itemDescription = "Cash Jama",
            transactionDateEpochMs = 1_700_000_200_000L,
            createdAtEpochMs = 1_700_000_200_000L,
            isBackdated = false
        )

        val summary = FinancialCalculator.calculateAccountBalance(
            account = sampleCustomer,
            transactions = listOf(tx1, tx1Corrected, tx2)
        )

        // Opening ₹250 + Active Udhaar ₹450 - Jama ₹200 = Net ₹500 (50,000 paise)
        assertEquals(250_00L, summary.openingBalancePaise)
        assertEquals(450_00L, summary.totalAdditionsPaise)
        assertEquals(200_00L, summary.totalReductionsPaise)
        assertEquals(500_00L, summary.netBalancePaise)
        assertEquals(2, summary.activeTransactionCount)
        assertEquals(1, summary.correctionCount)

        val running = FinancialCalculator.calculateRunningBalances(
            openingBalancePaise = sampleCustomer.openingBalancePaise,
            chronologicalTransactions = listOf(tx1, tx1Corrected, tx2)
        )
        assertEquals(250_00L, running["tx_1"]) // Reversed entry does not alter running balance
        assertEquals(700_00L, running["tx_1_corr"])
        assertEquals(500_00L, running["tx_2"])
    }

    @Test
    fun `voice parser accurately interprets all 5 specification commands and ambiguous queries`() {
        val accounts = listOf(sampleCustomer, sampleSupplier)

        // 1. "Ravi ki account mein 500 rupees udhaar likho."
        val cmd1 = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "Ravi ki account mein 500 rupees udhaar likho.",
            existingAccounts = accounts,
            currentAccount = sampleCustomer,
            language = AppLanguage.ENGLISH
        )
        assertTrue(cmd1 is VoiceInterpretationResult.TransactionProposal)
        val prop1 = cmd1 as VoiceInterpretationResult.TransactionProposal
        assertEquals("acc_ravi", prop1.matchedAccount?.id)
        assertEquals(TransactionType.CREDIT_GIVEN, prop1.transactionType)
        assertEquals(500_00L, prop1.amountPaise)

        // 2. "Ravi paid 200 rupees."
        val cmd2 = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "Ravi paid 200 rupees.",
            existingAccounts = accounts,
            currentAccount = sampleCustomer,
            language = AppLanguage.ENGLISH
        )
        assertTrue(cmd2 is VoiceInterpretationResult.TransactionProposal)
        val prop2 = cmd2 as VoiceInterpretationResult.TransactionProposal
        assertEquals("acc_ravi", prop2.matchedAccount?.id)
        assertEquals(TransactionType.PAYMENT_RECEIVED, prop2.transactionType)
        assertEquals(200_00L, prop2.amountPaise)

        // 3. "Ravi Traders se 5000 rupees ka rice kharida."
        val cmd3 = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "Ravi Traders se 5000 rupees ka rice kharida.",
            existingAccounts = accounts,
            currentAccount = sampleCustomer,
            language = AppLanguage.HINDI
        )
        assertTrue(cmd3 is VoiceInterpretationResult.TransactionProposal)
        val prop3 = cmd3 as VoiceInterpretationResult.TransactionProposal
        assertEquals("acc_traders", prop3.matchedAccount?.id)
        assertEquals(TransactionType.SUPPLIER_PURCHASE, prop3.transactionType)
        assertEquals(5000_00L, prop3.amountPaise)

        // 4. "Paid Ravi Traders 2000 rupees."
        val cmd4 = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "Paid Ravi Traders 2000 rupees.",
            existingAccounts = accounts,
            currentAccount = sampleSupplier,
            language = AppLanguage.ENGLISH
        )
        assertTrue(cmd4 is VoiceInterpretationResult.TransactionProposal)
        val prop4 = cmd4 as VoiceInterpretationResult.TransactionProposal
        assertEquals("acc_traders", prop4.matchedAccount?.id)
        assertEquals(TransactionType.SUPPLIER_PAYMENT, prop4.transactionType)
        assertEquals(2000_00L, prop4.amountPaise)

        // 5. "How much does Ravi owe me?"
        val cmd5 = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "How much does Ravi owe me?",
            existingAccounts = accounts,
            currentAccount = sampleCustomer,
            language = AppLanguage.ENGLISH
        )
        assertTrue(cmd5 is VoiceInterpretationResult.BalanceInquiry)
        val inquiry = cmd5 as VoiceInterpretationResult.BalanceInquiry
        assertEquals("acc_ravi", inquiry.matchedAccount?.id)

        // 6. Ambiguous command without amount asks for clarification instead of guessing
        val cmd6 = OfflineVoiceCommandParser.parseCommand(
            rawTranscript = "Ravi ki account mein udhaar likho",
            existingAccounts = accounts,
            currentAccount = sampleCustomer,
            language = AppLanguage.ENGLISH
        )
        assertTrue(cmd6 is VoiceInterpretationResult.ClarificationNeeded)
    }
}
