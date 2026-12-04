package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.local.SimpbookDatabase
import com.example.core.data.repository.LedgerRepositoryImpl
import com.example.core.domain.finance.FinancialCalculator
import com.example.core.domain.model.AccountType
import com.example.core.domain.model.TransactionType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private lateinit var database: SimpbookDatabase
    private lateinit var repository: LedgerRepositoryImpl

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, SimpbookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = LedgerRepositoryImpl(database.simpbookDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `verify app_name string resource and atomic Room ledger transactions with idempotency and audit trail`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Simpbook", context.getString(R.string.app_name))

        // 1. Create a Customer Account with permanent page #1 and ₹100 opening balance
        val createdAcc = repository.createAccount(
            name = "Suresh Kirana Buyer",
            phoneNumber = "9000011111",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = FinancialCalculator.rupeesToPaise(100),
            villageOrNotes = "Main Bazaar"
        ).getOrThrow()

        assertEquals(1, createdAcc.pageNumber)

        // 2. Record a confirmed Udhaar transaction of ₹500
        val now = System.currentTimeMillis()
        val tx1 = repository.recordConfirmedTransaction(
            accountId = createdAcc.id,
            idempotencyKey = "unique_key_1001",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = FinancialCalculator.rupeesToPaise(500),
            itemDescription = "Rice & Oil",
            transactionDateEpochMs = now,
            isBackdated = false,
            voiceTranscript = "Suresh ki account mein 500 rupees udhaar likho"
        ).getOrThrow()

        // 3. Verify idempotency protection prevents duplicate transaction when re-submitted with same key
        repository.recordConfirmedTransaction(
            accountId = createdAcc.id,
            idempotencyKey = "unique_key_1001",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = FinancialCalculator.rupeesToPaise(500),
            itemDescription = "Rice & Oil",
            transactionDateEpochMs = now,
            isBackdated = false,
            voiceTranscript = "Suresh ki account mein 500 rupees udhaar likho"
        ).getOrThrow()

        val txsAfterDuplicateAttempt = repository.observeTransactionsForAccount(createdAcc.id).first()
        assertEquals(1, txsAfterDuplicateAttempt.size)

        // 4. Correct the ₹500 entry to ₹400 with mandatory reason and verify audit trail preservation
        repository.recordTransactionCorrection(
            originalTransactionId = tx1.id,
            newType = TransactionType.CREDIT_GIVEN,
            newAmountPaise = FinancialCalculator.rupeesToPaise(400),
            newItemDescription = "Rice & Oil",
            correctionReason = "Returned 1 oil packet"
        ).getOrThrow()

        val allTxs = repository.observeTransactionsForAccount(createdAcc.id).first()
        assertEquals(2, allTxs.size)
        assertTrue(allTxs.first { it.id == tx1.id }.isReversedByCorrection)

        val balance = FinancialCalculator.calculateAccountBalance(createdAcc, allTxs)
        // ₹100 opening + ₹400 corrected udhaar = ₹500 (50,000 paise)
        assertEquals(500_00L, balance.netBalancePaise)

        val auditLogs = repository.observeAuditLogsForAccount(createdAcc.id).first()
        assertEquals(2, auditLogs.size) // 1 CREATED + 1 CORRECTED
    }
}
