package com.shivapeddi.simpbook.composeapp

import androidx.compose.runtime.remember
import androidx.compose.ui.window.ComposeUIViewController
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesignTheme
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCallbacks
import com.shivapeddi.simpbook.composeapp.ledger.LedgerScreenUiState
import com.shivapeddi.simpbook.composeapp.screen.SimpbookLedgerRoot
import platform.UIKit.UIViewController

/**
 * Shared iOS framework entry point bridge for :composeApp (iosMain).
 * Renders the shared Compose Multiplatform [SimpbookLedgerRoot] inside [SimpbookDesignTheme].
 * Full iOS repository, speech, and Keychain platform bindings will be connected in Step 6.
 */
fun MainViewController(
    uiState: LedgerScreenUiState = LedgerScreenUiState(isLoading = false, shopName = "Simpbook"),
    callbacks: LedgerCallbacks = LedgerCallbacks()
): UIViewController = ComposeUIViewController {
    SimpbookDesignTheme {
        val state = remember(uiState) { uiState }
        SimpbookLedgerRoot(
            uiState = state,
            callbacks = callbacks
        )
    }
}
