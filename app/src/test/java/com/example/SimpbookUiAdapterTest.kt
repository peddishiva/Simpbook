package com.example

import com.example.ui.adapter.SimpbookUiStateMapper
import com.example.ui.viewmodel.SimpbookUiState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.TransactionItemParser
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the Android presenter adapter mapping shared `:core:domain` state
 * into the shared Compose Multiplatform UI models:
 * - Preserves deterministic integer-paise balances and running totals.
 * - Displays transactions in reverse chronological order (newest first) so newly
 *   added records appear at the top of the ledger, pushing older records downward.
 * - Preserves search matching across itemized transactions in newest-first order.
 */
class SimpbookUiAdapterTest {

    private fun sampleAccount() = LedgerAccount(
        id = "acc_1",
        pageNumber = 1,
        name = "Ravi Kumar",
        phoneNumber = "9848012345",
        accountType = AccountType.CUSTOMER,
        openingBalancePaise = 250_00L,
        villageOrNotes = "Gandhi Nagar",
        createdAtEpochMs = 1_764_547_200_000L, // 01 Dec 2025
        updatedAtEpochMs = 1_764_633_600_000L
    )

    @Test
    fun `maps domain ledger accounts, 23-item transactions, and FinancialCalculator balances accurately`() {
        val account = sampleAccount()

        val itemLines = buildString {
            append("Groceries")
            for (i in 1..23) {
                append("\n$i. Product $i — 1 kg — ₹26")
            }
        }
        val tx = LedgerTransaction(
            id = "tx_grocery_23",
            idempotencyKey = "idem_grocery_23",
            accountId = account.id,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 599_00L,
            itemDescription = itemLines,
            transactionDateEpochMs = 1_764_633_600_000L,
            createdAtEpochMs = 1_764_633_600_000L,
            isBackdated = false
        )

        val summary = FinancialCalculator.calculateAccountBalance(account, listOf(tx))
        val running = FinancialCalculator.calculateRunningBalances(account.openingBalancePaise, listOf(tx))

        val uiState = SimpbookUiState(
            isLoading = false,
            shopName = "Sri Lakshmi Kirana",
            language = AppLanguage.TELUGU,
            accounts = listOf(account),
            currentPageIndex = 0,
            transactionsByAccount = mapOf(account.id to listOf(tx)),
            balancesByAccount = mapOf(account.id to summary),
            runningBalancesByAccount = mapOf(account.id to running)
        )

        val shared = SimpbookUiStateMapper.mapToSharedUiState(uiState)

        assertEquals(LedgerLanguage.TELUGU, shared.language)
        assertEquals(1, shared.pages.size)
        val page = shared.pages.first()
        assertEquals("Ravi Kumar", page.name)
        assertEquals(849_00L, page.netBalancePaise) // ₹250 opening + ₹599 credit
        assertEquals("₹849", page.formattedNetBalanceAbs)

        assertEquals(1, page.transactions.size)
        val mappedTx = page.transactions.first()
        assertEquals("₹599", mappedTx.formattedAmount)
        assertEquals("Groceries · 23 items", mappedTx.collapsedDescription)
        assertEquals(23, mappedTx.items.size)
        assertTrue(TransactionItemParser.matchesSearch(mappedTx, "Product 23"))
        assertTrue(TransactionItemParser.matchesSearch(mappedTx, "₹599"))
    }

    @Test
    fun `maps transactions in reverse chronological order with newly added record at top and chronological running balances preserved`() {
        val account = sampleAccount()

        val txDay1 = LedgerTransaction(
            id = "tx_day1",
            idempotencyKey = "idem_day1",
            accountId = account.id,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 400_00L, // Running: 250 + 400 = 650
            itemDescription = "Sugar 2 kg",
            transactionDateEpochMs = 1_764_547_200_000L,
            createdAtEpochMs = 1_764_547_200_000L,
            isBackdated = false
        )
        val txDay2First = LedgerTransaction(
            id = "tx_day2_first",
            idempotencyKey = "idem_day2_first",
            accountId = account.id,
            type = TransactionType.PAYMENT_RECEIVED,
            amountPaise = 150_00L, // Running: 650 - 150 = 500
            itemDescription = "Cash Jama",
            transactionDateEpochMs = 1_764_633_600_000L,
            createdAtEpochMs = 1_764_633_600_000L,
            isBackdated = false
        )
        val txDay2SameDateNewer = LedgerTransaction(
            id = "tx_day2_newer",
            idempotencyKey = "idem_day2_newer",
            accountId = account.id,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 200_00L, // Running: 500 + 200 = 700
            itemDescription = "Sugar 5 kg",
            transactionDateEpochMs = 1_764_633_600_000L,
            createdAtEpochMs = 1_764_633_700_000L,
            isBackdated = false
        )
        val txBrandNew = LedgerTransaction(
            id = "tx_brand_new",
            idempotencyKey = "idem_brand_new",
            accountId = account.id,
            type = TransactionType.CREDIT_GIVEN,
            amountPaise = 300_00L, // Running: 700 + 300 = 1000
            itemDescription = "Oil 2 litre",
            transactionDateEpochMs = 1_764_720_000_000L,
            createdAtEpochMs = 1_764_720_000_000L,
            isBackdated = false
        )

        // Room/ViewModel calculates running balances chronologically (oldest -> newest)
        val chronological = listOf(txDay1, txDay2First, txDay2SameDateNewer, txBrandNew)
        val summary = FinancialCalculator.calculateAccountBalance(account, chronological)
        val running = FinancialCalculator.calculateRunningBalances(account.openingBalancePaise, chronological)

        val uiState = SimpbookUiState(
            isLoading = false,
            shopName = "Sri Lakshmi Kirana",
            language = AppLanguage.ENGLISH,
            accounts = listOf(account),
            currentPageIndex = 0,
            transactionsByAccount = mapOf(account.id to chronological),
            balancesByAccount = mapOf(account.id to summary),
            runningBalancesByAccount = mapOf(account.id to running)
        )

        val page = SimpbookUiStateMapper.mapToSharedUiState(uiState).pages.first()

        // Account totals remain strictly unchanged
        assertEquals(1000_00L, page.netBalancePaise)
        assertEquals("₹1,000", page.formattedNetBalanceAbs)

        // UI list order is strictly newest first (reverse chronological)
        assertEquals(
            listOf("tx_brand_new", "tx_day2_newer", "tx_day2_first", "tx_day1"),
            page.transactions.map { it.id }
        )

        // Each record preserves its exact chronological running balance
        assertEquals(1000_00L, page.transactions[0].runningBalancePaise)
        assertEquals(700_00L, page.transactions[1].runningBalancePaise)
        assertEquals(500_00L, page.transactions[2].runningBalancePaise)
        assertEquals(650_00L, page.transactions[3].runningBalancePaise)

        // Search preserves newest-first ordering across matched records
        val sugarMatches = page.transactions.filter { TransactionItemParser.matchesSearch(it, "Sugar") }
        assertEquals(listOf("tx_day2_newer", "tx_day1"), sugarMatches.map { it.id })
    }
}
