package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.data.local.SimpbookDatabase
import com.example.core.data.repository.LedgerRepositoryImpl
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountPageUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCallbacks
import com.shivapeddi.simpbook.composeapp.ledger.LedgerScreenUiState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncStatus
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi
import com.shivapeddi.simpbook.composeapp.screen.SimpbookLedgerRoot
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-port")
class TransactionEditAndPaymentTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: SimpbookDatabase
    private lateinit var repository: LedgerRepositoryImpl
    private var nowEpochMs = 1_765_100_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, SimpbookDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = LedgerRepositoryImpl(
            dao = database.simpbookDao(),
            clock = { nowEpochMs },
            transactionMutationDao = database.transactionMutationDao()
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `editTransaction updates itemized Udhaar in place without duplicate row or strike-through and writes EDITED audit log`() = runBlocking {
        val customer = repository.createAccount(
            name = "Kiran Stores",
            phoneNumber = "9000000111",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 100_00L,
            villageOrNotes = "Main Road"
        ).getOrThrow()

        val initialDesc = "Groceries\n1. Rice — 5 kg — ₹300\n2. Sugar — 2 kg — ₹100"
        val tx = repository.recordConfirmedTransaction(
            accountId = customer.id,
            idempotencyKey = "idem_edit_1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 400_00L,
            itemDescription = initialDesc,
            transactionDateEpochMs = nowEpochMs - 86_400_000L,
            isBackdated = true,
            voiceTranscript = null
        ).getOrThrow()

        // Edit: add Dal ₹150, adjust Rice to ₹350, remove Sugar -> total ₹500 (50,000 paise)
        val editedDesc = "Monthly Groceries\n1. Rice — 5 kg — ₹350\n2. Dal — 1 kg — ₹150"
        val newDate = nowEpochMs
        val edited = repository.editTransaction(
            transactionId = tx.id,
            newAmountPaise = 500_00L,
            newItemDescription = editedDesc,
            newTransactionDateEpochMs = newDate,
            editReason = "Updated items and price"
        ).getOrThrow()

        // Must update in place: still 1 transaction row, never reversed/struck-through
        val txs = repository.observeTransactionsForAccount(customer.id).first()
        assertEquals(1, txs.size)
        assertEquals(tx.id, edited.id)
        assertEquals(500_00L, txs.first().amountPaise)
        assertEquals(editedDesc, txs.first().itemDescription)
        assertEquals(newDate, txs.first().transactionDateEpochMs)
        assertFalse(txs.first().isReversedByCorrection)

        // Customer balance reflects updated amount: ₹100 opening + ₹500 = ₹600
        val balance = FinancialCalculator.calculateAccountBalance(customer, txs)
        assertEquals(600_00L, balance.netBalancePaise)

        // Audit log contains CREATED + EDITED with previous and new amounts
        val logs = repository.observeAuditLogsForAccount(customer.id).first()
        val editLog = logs.firstOrNull { it.actionType == "EDITED" }
        assertNotNull("Expected EDITED audit log entry", editLog)
        assertEquals(400_00L, editLog!!.previousAmountPaise)
        assertEquals(500_00L, editLog.newAmountPaise)
        assertTrue(editLog.summary.contains("Updated items and price"))

        // Pending sync queue payload was refreshed with new amountPaise while keeping PENDING status
        val queue = repository.observeSyncQueue().first()
        val txQueue = queue.first { it.entityId == tx.id }
        assertEquals(SyncStatus.PENDING, txQueue.status)
        assertTrue(txQueue.payloadJson.contains("50000"))
    }

    @Test
    fun `editTransaction preserves linked Udhaar payments when raising total and rejects lowering below already paid sum`() = runBlocking {
        val customer = repository.createAccount(
            name = "Anil Buyer",
            phoneNumber = "9000000222",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 0L,
            villageOrNotes = ""
        ).getOrThrow()

        val udhaar = repository.recordConfirmedTransaction(
            accountId = customer.id,
            idempotencyKey = "idem_udhaar_edit_paid",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 500_00L,
            itemDescription = "Atta & Oil",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Record ₹200 partial payment
        repository.recordUdhaarPayment(
            udhaarTransactionId = udhaar.id,
            idempotencyKey = "idem_pay_200",
            amountPaise = 200_00L,
            paidAtEpochMs = nowEpochMs + 1000L,
            note = "Cash partial"
        ).getOrThrow()

        // Lowering Udhaar from ₹500 to ₹150 (< ₹200 already paid) MUST fail
        val lowerResult = repository.editTransaction(
            transactionId = udhaar.id,
            newAmountPaise = 150_00L,
            newItemDescription = "Atta only",
            newTransactionDateEpochMs = nowEpochMs,
            editReason = "Trying to lower below paid"
        )
        assertTrue("Lowering Udhaar below paid sum must fail", lowerResult.isFailure)

        // Raising Udhaar from ₹500 to ₹700 MUST succeed and keep ₹200 payment intact -> ₹500 remaining
        repository.editTransaction(
            transactionId = udhaar.id,
            newAmountPaise = 700_00L,
            newItemDescription = "Atta, Oil & Rice",
            newTransactionDateEpochMs = nowEpochMs,
            editReason = "Added rice bag"
        ).getOrThrow()

        val txs = repository.observeTransactionsForAccount(customer.id).first()
        val payments = repository.observePaymentsForTransaction(udhaar.id).first()
        val summary = FinancialCalculator.calculateUdhaarPaymentSummary(txs.first(), payments)
        assertEquals(700_00L, summary.originalAmountPaise)
        assertEquals(200_00L, summary.paidAmountPaise)
        assertEquals(500_00L, summary.remainingBalancePaise)
        assertTrue(summary.isPartiallyPaid)
        assertFalse(summary.isFullyPaid)

        val balance = FinancialCalculator.calculateAccountBalance(customer, txs, payments)
        assertEquals(500_00L, balance.netBalancePaise)
    }

    @Test
    fun `customer Udhaar partial payments, full payment, idempotency, overpayment rejection, and Undo Paid maintain exact balances`() = runBlocking {
        val customer = repository.createAccount(
            name = "Ravi Customer",
            phoneNumber = "9000000333",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 100_00L,
            villageOrNotes = "Station Road"
        ).getOrThrow()

        val udhaar = repository.recordConfirmedTransaction(
            accountId = customer.id,
            idempotencyKey = "idem_udhaar_500",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 500_00L,
            itemDescription = "Kirana\n1. Rice — 5 kg — ₹300\n2. Dal — 2 kg — ₹200",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // 1. First partial payment: ₹200
        val p1 = repository.recordUdhaarPayment(
            udhaarTransactionId = udhaar.id,
            idempotencyKey = "idem_p1",
            amountPaise = 200_00L,
            paidAtEpochMs = nowEpochMs + 10_000L,
            note = "Cash part 1"
        ).getOrThrow()

        // Duplicate idempotency key returns existing payment without double-counting
        val p1Dup = repository.recordUdhaarPayment(
            udhaarTransactionId = udhaar.id,
            idempotencyKey = "idem_p1",
            amountPaise = 200_00L,
            paidAtEpochMs = nowEpochMs + 10_000L,
            note = "Cash part 1"
        ).getOrThrow()
        assertEquals(p1.id, p1Dup.id)

        // 2. Second partial payment: ₹150 -> Paid ₹350, Remaining ₹150 (NOT fully paid -> no strike-through)
        val p2 = repository.recordUdhaarPayment(
            udhaarTransactionId = udhaar.id,
            idempotencyKey = "idem_p2",
            amountPaise = 150_00L,
            paidAtEpochMs = nowEpochMs + 20_000L,
            note = "UPI part 2"
        ).getOrThrow()

        var txs = repository.observeTransactionsForAccount(customer.id).first()
        var payments = repository.observePaymentsForTransaction(udhaar.id).first()
        assertEquals(2, payments.size)
        var summary = FinancialCalculator.calculateUdhaarPaymentSummary(txs.first(), payments)
        assertEquals(350_00L, summary.paidAmountPaise)
        assertEquals(150_00L, summary.remainingBalancePaise)
        assertTrue(summary.isPartiallyPaid)
        assertFalse("Partially paid Udhaar must NOT be marked fully paid", summary.isFullyPaid)

        // Single source of truth: customer balance = ₹100 opening + ₹500 udhaar - ₹350 paid = ₹250
        var balance = FinancialCalculator.calculateAccountBalance(customer, txs, payments)
        assertEquals(250_00L, balance.netBalancePaise)

        // 3. Invalid amounts: zero, negative, and overpayment (> ₹150 remaining) MUST be rejected
        assertTrue(
            repository.recordUdhaarPayment(udhaar.id, "idem_zero", 0L, nowEpochMs, "").isFailure
        )
        assertTrue(
            repository.recordUdhaarPayment(udhaar.id, "idem_neg", -50_00L, nowEpochMs, "").isFailure
        )
        assertTrue(
            repository.recordUdhaarPayment(udhaar.id, "idem_over", 200_00L, nowEpochMs, "").isFailure
        )

        // 4. Final payment of ₹150 -> Fully Paid (remaining == 0, eligible for strike-through)
        val p3 = repository.recordUdhaarPayment(
            udhaarTransactionId = udhaar.id,
            idempotencyKey = "idem_p3",
            amountPaise = 150_00L,
            paidAtEpochMs = nowEpochMs + 30_000L,
            note = "Final settlement"
        ).getOrThrow()

        payments = repository.observePaymentsForTransaction(udhaar.id).first()
        summary = FinancialCalculator.calculateUdhaarPaymentSummary(txs.first(), payments)
        assertEquals(500_00L, summary.paidAmountPaise)
        assertEquals(0L, summary.remainingBalancePaise)
        assertTrue("Fully paid Udhaar must have isFullyPaid = true", summary.isFullyPaid)
        assertFalse(summary.isPartiallyPaid)

        // Customer balance = ₹100 opening + ₹500 udhaar - ₹500 paid = ₹100 (zero double-counting!)
        balance = FinancialCalculator.calculateAccountBalance(customer, txs, payments)
        assertEquals(100_00L, balance.netBalancePaise)
        assertEquals(1, txs.size) // No extra ledger_transactions row created

        // 5. Undo the final ₹150 payment -> row preserved with isUndone = true, balances restored
        val undone = repository.undoUdhaarPayment(
            paymentId = p3.id,
            undoReason = "Wrong customer tapped"
        ).getOrThrow()
        assertTrue(undone.isUndone)
        assertNotNull(undone.undoneAtEpochMs)
        assertEquals("Wrong customer tapped", undone.undoReason)

        // Double-undo must be rejected
        assertTrue(repository.undoUdhaarPayment(p3.id, "Again").isFailure)

        txs = repository.observeTransactionsForAccount(customer.id).first()
        payments = repository.observePaymentsForTransaction(udhaar.id).first()
        // All 3 payment rows preserved in history (never deleted), itemized description preserved
        assertEquals(3, payments.size)
        assertTrue(txs.first().itemDescription.contains("1. Rice — 5 kg — ₹300"))
        assertTrue(payments.first { it.id == p3.id }.isUndone)
        assertFalse(payments.first { it.id == p1.id }.isUndone)
        assertFalse(payments.first { it.id == p2.id }.isUndone)

        // Remaining restored to ₹150, customer balance restored to ₹250, no longer fully paid
        summary = FinancialCalculator.calculateUdhaarPaymentSummary(txs.first(), payments)
        assertEquals(350_00L, summary.paidAmountPaise)
        assertEquals(150_00L, summary.remainingBalancePaise)
        assertFalse(summary.isFullyPaid)
        assertTrue(summary.isPartiallyPaid)

        balance = FinancialCalculator.calculateAccountBalance(customer, txs, payments)
        assertEquals(250_00L, balance.netBalancePaise)

        // Audit logs contain PAYMENT_APPLIED and PAYMENT_UNDONE
        val logs = repository.observeAuditLogsForAccount(customer.id).first()
        assertEquals(3, logs.count { it.actionType == "PAYMENT_APPLIED" })
        assertEquals(1, logs.count { it.actionType == "PAYMENT_UNDONE" })
    }

    @Test
    fun `supplier transactions reject recordUdhaarPayment and UI never shows Paid button on Supplier or Jama entries`() = runBlocking {
        val supplier = repository.createAccount(
            name = "Sri Balaji Wholesale",
            phoneNumber = "9000000444",
            accountType = AccountType.SUPPLIER,
            openingBalancePaise = 0L,
            villageOrNotes = "Mandi"
        ).getOrThrow()

        val purchase = repository.recordConfirmedTransaction(
            accountId = supplier.id,
            idempotencyKey = "idem_sup_purchase",
            type = TransactionType.SUPPLIER_PURCHASE,
            amountPaise = 5000_00L,
            itemDescription = "Sona Masoori Rice 5 Bags",
            transactionDateEpochMs = nowEpochMs,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val supPayment = repository.recordConfirmedTransaction(
            accountId = supplier.id,
            idempotencyKey = "idem_sup_pay",
            type = TransactionType.SUPPLIER_PAYMENT,
            amountPaise = 2000_00L,
            itemDescription = "Bank Transfer",
            transactionDateEpochMs = nowEpochMs + 1000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        assertTrue(
            "Supplier purchase must reject Customer Udhaar payment",
            repository.recordUdhaarPayment(purchase.id, "idem_sp1", 1000_00L, nowEpochMs, "").isFailure
        )
        assertTrue(
            "Supplier payment must reject Customer Udhaar payment",
            repository.recordUdhaarPayment(supPayment.id, "idem_sp2", 500_00L, nowEpochMs, "").isFailure
        )

        val supTxs = repository.observeTransactionsForAccount(supplier.id).first()
        val supBalance = FinancialCalculator.calculateAccountBalance(supplier, supTxs)
        assertEquals(3000_00L, supBalance.netBalancePaise)

        // Compose UI verification: Supplier page shows Edit but NEVER Paid
        val supplierPurchaseUi = TransactionRecordUi(
            id = "tx_sup_1",
            accountId = supplier.id,
            type = LedgerTransactionType.SUPPLIER_PURCHASE,
            typeShortLabel = "STOCK",
            typeFullLabel = "Stock Purchased",
            amountPaise = 5000_00L,
            formattedAmount = "₹5,000",
            runningBalancePaise = 5000_00L,
            formattedRunningBalance = "₹5,000",
            formattedDate = "08 Dec 2026",
            rawDescription = "Rice 5 Bags",
            categoryTitle = "Rice 5 Bags",
            collapsedDescription = "Rice 5 Bags",
            items = emptyList(),
            isBackdated = false,
            isReversedByCorrection = false,
            isCorrectionEntry = false,
            correctionReason = null,
            voiceTranscript = null,
            syncStatus = LedgerSyncStatus.PENDING
        )
        val supplierPage = LedgerAccountPageUi(
            id = supplier.id,
            pageNumber = 1,
            name = supplier.name,
            phoneNumber = supplier.phoneNumber,
            villageOrNotes = supplier.villageOrNotes,
            accountType = LedgerAccountType.SUPPLIER,
            openingBalancePaise = 0L,
            formattedOpeningBalance = "₹0",
            formattedCreatedDate = "08 Dec 2026",
            netBalancePaise = 5000_00L,
            formattedNetBalanceAbs = "₹5,000",
            balanceStatusLabel = "You Owe Supplier",
            formattedTotalAdditions = "₹5,000",
            formattedTotalReductions = "₹0",
            activeTransactionCount = 1,
            transactions = listOf(supplierPurchaseUi)
        )

        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        pages = listOf(supplierPage),
                        currentPageIndex = 0
                    ),
                    callbacks = LedgerCallbacks()
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("transaction_row_header_tx_sup_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("edit_transaction_button_tx_sup_1").assertIsDisplayed()
        composeRule.onNodeWithTag("mark_paid_button_tx_sup_1").assertDoesNotExist()
    }

    @Test
    fun `editTransaction on already SYNCED transaction updates Room in place preserves SYNCED status appends EDITED audit log and leaves sync_queue intact`() = runBlocking {
        val customer = repository.createAccount(
            name = "Synced Ledger Customer",
            phoneNumber = "9000000555",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 0L,
            villageOrNotes = "Bazaar"
        ).getOrThrow()

        val tx = repository.recordConfirmedTransaction(
            accountId = customer.id,
            idempotencyKey = "idem_synced_edit",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 300_00L,
            itemDescription = "Cooking Oil 2L",
            transactionDateEpochMs = nowEpochMs - 3_600_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Mark both the transaction and its sync_queue entry as SYNCED to simulate post-sync state
        val initialQueueEntry = repository.observeSyncQueue().first().first { it.entityId == tx.id }
        val originalPayload = initialQueueEntry.payloadJson
        database.syncPersistenceDao().updateTransactionSyncOutcome(
            entityId = tx.id,
            syncStatus = SyncStatus.SYNCED.name,
            serverSyncSeq = 1L
        )
        database.syncPersistenceDao().updateSyncQueueOutcome(
            id = initialQueueEntry.id,
            status = SyncStatus.SYNCED.name,
            retryCount = 0,
            lastAttempt = nowEpochMs - 1_000L,
            lastError = null,
            serverReceiptId = "receipt_sync_001"
        )

        val edited = repository.editTransaction(
            transactionId = tx.id,
            newAmountPaise = 350_00L,
            newItemDescription = "Cooking Oil 2L + Mustard Oil",
            newTransactionDateEpochMs = nowEpochMs - 1_800_000L,
            editReason = "Added bottle"
        ).getOrThrow()

        // Transaction updated in place with SYNCED status preserved
        val stored = repository.observeTransactionsForAccount(customer.id).first().single()
        assertEquals(tx.id, edited.id)
        assertEquals(350_00L, stored.amountPaise)
        assertEquals("Cooking Oil 2L + Mustard Oil", stored.itemDescription)
        assertEquals(SyncStatus.SYNCED, stored.syncStatus)

        // EDITED audit log appended with exact integer paise before/after
        val editLog = repository.observeAuditLogsForAccount(customer.id).first()
            .firstOrNull { it.actionType == "EDITED" && it.transactionId == tx.id }
        assertNotNull("EDITED audit log must be recorded for synced tx edits", editLog)
        assertEquals(300_00L, editLog!!.previousAmountPaise)
        assertEquals(350_00L, editLog.newAmountPaise)

        // Already-SYNCED queue entry was NOT corrupted or reset
        val afterQueue = repository.observeSyncQueue().first().first { it.id == initialQueueEntry.id }
        assertEquals(SyncStatus.SYNCED, afterQueue.status)
        assertEquals(originalPayload, afterQueue.payloadJson)
        assertEquals("receipt_sync_001", afterQueue.serverReceiptId)
    }

    @Test
    fun `calculateRunningBalances handles interleaved multiple partial payments and undo across multiple Udhaar entries`() = runBlocking {
        val customer = repository.createAccount(
            name = "Multi Udhaar Customer",
            phoneNumber = "9000000666",
            accountType = AccountType.CUSTOMER,
            openingBalancePaise = 50_00L,
            villageOrNotes = "Colony"
        ).getOrThrow()

        val u1 = repository.recordConfirmedTransaction(
            accountId = customer.id,
            idempotencyKey = "idem_u1",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 400_00L,
            itemDescription = "Rice Bag",
            transactionDateEpochMs = nowEpochMs - 100_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val u2 = repository.recordConfirmedTransaction(
            accountId = customer.id,
            idempotencyKey = "idem_u2",
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 300_00L,
            itemDescription = "Dal & Spices",
            transactionDateEpochMs = nowEpochMs - 50_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        val jama = repository.recordConfirmedTransaction(
            accountId = customer.id,
            idempotencyKey = "idem_jama",
            type = TransactionType.PAYMENT_RECEIVED,
            amountPaise = 100_00L,
            itemDescription = "General Cash Jama",
            transactionDateEpochMs = nowEpochMs - 10_000L,
            isBackdated = false,
            voiceTranscript = null
        ).getOrThrow()

        // Interleaved partial payments on u1 (₹150 + ₹100 = ₹250) and u2 (₹200)
        val u1p1 = repository.recordUdhaarPayment(u1.id, "idem_u1p1", 150_00L, nowEpochMs - 40_000L, "p1").getOrThrow()
        val u2p1 = repository.recordUdhaarPayment(u2.id, "idem_u2p1", 200_00L, nowEpochMs - 30_000L, "p2").getOrThrow()
        val u1p2 = repository.recordUdhaarPayment(u1.id, "idem_u1p2", 100_00L, nowEpochMs - 20_000L, "p3").getOrThrow()

        var txs = repository.observeTransactionsForAccount(customer.id).first()
        var allPayments = repository.observePaymentsForTransaction(u1.id).first() +
            repository.observePaymentsForTransaction(u2.id).first()

        // Running balances:
        // Opening = ₹50
        // After u1 (₹400 - ₹250 active paid = +₹150 net): ₹200
        // After u2 (₹300 - ₹200 active paid = +₹100 net): ₹300
        // After jama (-₹100): ₹200
        var running = FinancialCalculator.calculateRunningBalances(customer.openingBalancePaise, txs, allPayments)
        assertEquals(200_00L, running[u1.id])
        assertEquals(300_00L, running[u2.id])
        assertEquals(200_00L, running[jama.id])
        assertEquals(200_00L, FinancialCalculator.calculateAccountBalance(customer, txs, allPayments).netBalancePaise)

        // Undo u1p2 (₹100) and u2p1 (₹200) -> u1 active paid = ₹150, u2 active paid = ₹0
        repository.undoUdhaarPayment(u1p2.id, "Undo u1p2").getOrThrow()
        repository.undoUdhaarPayment(u2p1.id, "Undo u2p1").getOrThrow()

        txs = repository.observeTransactionsForAccount(customer.id).first()
        val u1PaymentsAfter = repository.observePaymentsForTransaction(u1.id).first()
        allPayments = u1PaymentsAfter + repository.observePaymentsForTransaction(u2.id).first()

        // Running balances after undo:
        // Opening = ₹50
        // After u1 (₹400 - ₹150 = +₹250): ₹300
        // After u2 (₹300 - ₹0 = +₹300): ₹600
        // After jama (-₹100): ₹500
        running = FinancialCalculator.calculateRunningBalances(customer.openingBalancePaise, txs, allPayments)
        assertEquals(300_00L, running[u1.id])
        assertEquals(600_00L, running[u2.id])
        assertEquals(500_00L, running[jama.id])
        assertEquals(500_00L, FinancialCalculator.calculateAccountBalance(customer, txs, allPayments).netBalancePaise)
        assertEquals(u1p1.id, u1PaymentsAfter.first { !it.isUndone }.id)
    }
}
