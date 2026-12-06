package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme
import com.shivapeddi.simpbook.composeapp.ledger.FeedbackBannerUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountPageUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCallbacks
import com.shivapeddi.simpbook.composeapp.ledger.LedgerOverlayUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerScreenUiState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncStatus
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi
import com.shivapeddi.simpbook.composeapp.screen.SimpbookLedgerRoot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w800dp-h360dp-land")
class SimpbookLandscapeLayoutRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val samplePage = LedgerAccountPageUi(
        id = "acc_land",
        pageNumber = 1,
        name = "Ravi Audit",
        phoneNumber = "",
        villageOrNotes = "",
        accountType = LedgerAccountType.CUSTOMER,
        openingBalancePaise = 0L,
        formattedOpeningBalance = "₹0",
        formattedCreatedDate = "06 Dec 2026",
        netBalancePaise = 40_000L,
        formattedNetBalanceAbs = "₹400",
        balanceStatusLabel = "Customer Owes You (Baaki / Udhaar)",
        formattedTotalAdditions = "₹600",
        formattedTotalReductions = "₹200",
        activeTransactionCount = 2,
        transactions = listOf(
            TransactionRecordUi(
                id = "tx_land_1",
                accountId = "acc_land",
                type = LedgerTransactionType.PAYMENT_RECEIVED,
                typeShortLabel = "JAMA",
                typeFullLabel = "Payment Received (Jama)",
                amountPaise = 20_000L,
                formattedAmount = "₹200",
                runningBalancePaise = 40_000L,
                formattedRunningBalance = "₹400",
                formattedDate = "06 Dec 2026",
                rawDescription = "Cash Jama",
                categoryTitle = "Cash Jama",
                collapsedDescription = "Cash Jama",
                items = emptyList(),
                isBackdated = false,
                isReversedByCorrection = false,
                isCorrectionEntry = false,
                correctionReason = null,
                voiceTranscript = null,
                syncStatus = LedgerSyncStatus.PENDING
            ),
            TransactionRecordUi(
                id = "tx_land_2",
                accountId = "acc_land",
                type = LedgerTransactionType.CREDIT_GIVEN,
                typeShortLabel = "UDHAAR",
                typeFullLabel = "Credit Given (Udhaar)",
                amountPaise = 60_000L,
                formattedAmount = "₹600",
                runningBalancePaise = 60_000L,
                formattedRunningBalance = "₹600",
                formattedDate = "06 Dec 2026",
                rawDescription = "Dal and Oil",
                categoryTitle = "Dal and Oil",
                collapsedDescription = "Dal and Oil",
                items = emptyList(),
                isBackdated = false,
                isReversedByCorrection = false,
                isCorrectionEntry = false,
                correctionReason = null,
                voiceTranscript = null,
                syncStatus = LedgerSyncStatus.PENDING
            )
        )
    )

    @Test
    fun landscapeLedgerAllowsScrollingToTransactionsInsteadOfSqueezingListToZeroHeight() {
        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        pages = listOf(samplePage),
                        currentPageIndex = 0,
                        feedbackBanner = FeedbackBannerUi("Balance", "Ravi owes ₹400")
                    ),
                    callbacks = LedgerCallbacks()
                )
            }
        }

        val listNode = composeRule.onNodeWithTag("ledger_transactions_list_acc_land")
        listNode.assertIsDisplayed()
        listNode.performScrollToKey("tx_land_1")
        composeRule.onNodeWithText("Cash Jama").assertIsDisplayed()
        listNode.performScrollToKey("tx_land_2")
        composeRule.onNodeWithText("Dal and Oil").assertIsDisplayed()
    }

    @Test
    fun landscapeCreateAccountDialogScrollsToCreateAccountSubmitButton() {
        var submitted = false
        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        pages = emptyList(),
                        activeOverlay = LedgerOverlayUi.CreateAccount(prefilledName = "Kiran")
                    ),
                    callbacks = LedgerCallbacks(
                        onCreateAccount = { _, _, _, _, _ -> submitted = true }
                    )
                )
            }
        }

        composeRule.onNodeWithTag("create_account_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("create_account_submit_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertTrue(submitted)
    }

    @Test
    fun landscapeMerchantSettingsDialogScrollsToSaveAndDemoButtons() {
        var saved = false
        composeRule.setContent {
            SimpbookDesignTheme {
                SimpbookLedgerRoot(
                    uiState = LedgerScreenUiState(
                        isLoading = false,
                        shopName = "Test Store",
                        pages = emptyList(),
                        isPinEnabled = true,
                        isDebugBuild = true,
                        activeOverlay = LedgerOverlayUi.Settings
                    ),
                    callbacks = LedgerCallbacks(
                        onSaveMerchantSettings = { _, _ -> saved = true }
                    )
                )
            }
        }

        composeRule.onNodeWithTag("merchant_settings_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("save_pin_settings_button")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertTrue(saved)

        composeRule.onNodeWithTag("load_dev_demo_data_button")
            .performScrollTo()
            .assertIsDisplayed()
    }
}
