package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.adapter.SimpbookUiStateMapper
import com.example.ui.adapter.toDomain
import com.example.ui.viewmodel.CloudAuthFlowStep
import com.example.ui.viewmodel.NotebookOverlay
import com.example.ui.viewmodel.SimpbookUiState
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCallbacks
import com.shivapeddi.simpbook.composeapp.ledger.LedgerOverlayUi
import com.shivapeddi.simpbook.composeapp.screen.SimpbookLedgerRoot
import java.util.UUID

/**
 * Thin Android host screen connecting the existing [SimpbookViewModel] (Room + FinancialCalculator
 * + GeminiVoiceInterpreter + AndroidSpeechService + PinSecurityManager) to the shared
 * Compose Multiplatform [SimpbookLedgerRoot] inside `:composeApp/commonMain`.
 *
 * Handles strictly Android-specific concerns:
 * - Runtime `RECORD_AUDIO` permission request for `SpeechRecognizer`.
 * - System `BackHandler` to dismiss active ledger overlays cleanly.
 */
@Composable
fun SimpbookNotebookScreen(
    uiState: SimpbookUiState,
    viewModel: SimpbookViewModel
) {
    val context = LocalContext.current

    // Handle Android system back gesture when any modal overlay is active
    BackHandler(enabled = uiState.activeOverlay != NotebookOverlay.None) {
        if (uiState.activeOverlay == NotebookOverlay.CloudAuthSheet) {
            when (uiState.cloudAuthFlow.step) {
                CloudAuthFlowStep.OTP_VERIFICATION -> viewModel.editCloudAuthEmail()
                CloudAuthFlowStep.FIRST_BIND_CONFIRMATION -> viewModel.cancelCloudFirstTimeBinding()
                CloudAuthFlowStep.EMAIL_ENTRY -> viewModel.closeOverlay()
            }
        } else {
            viewModel.closeOverlay()
        }
    }

    // Runtime RECORD_AUDIO permission launcher for native Android SpeechRecognizer
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            viewModel.startMicrophoneListening()
        } else {
            viewModel.interpretSpokenOrTypedCommand("")
        }
    }

    val requestOrToggleMic: () -> Unit = {
        if (uiState.speechListenState is SpeechListenState.Listening) {
            viewModel.stopMicrophoneListening()
        } else {
            val hasPermission = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasPermission) {
                viewModel.startMicrophoneListening()
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val sharedUiState = remember(uiState) {
        SimpbookUiStateMapper.mapToSharedUiState(uiState)
    }

    val callbacks = remember(uiState, viewModel) {
        LedgerCallbacks(
            onSelectPage = viewModel::selectPage,
            onJumpToAccount = viewModel::jumpToAccount,
            onSelectLanguage = { lang -> viewModel.setLanguage(lang.toDomain()) },
            onToggleVoiceResponse = viewModel::setVoiceResponseEnabled,
            onOpenOverlay = { overlay ->
                when (overlay) {
                    LedgerOverlayUi.None -> viewModel.closeOverlay()
                    LedgerOverlayUi.AccountDirectory -> viewModel.openOverlay(NotebookOverlay.IndexDirectory)
                    is LedgerOverlayUi.CreateAccount -> viewModel.openOverlay(
                        NotebookOverlay.CreateAccount(
                            prefilledName = overlay.prefilledName,
                            prefilledType = overlay.prefilledType.toDomain()
                        )
                    )
                    is LedgerOverlayUi.ManualEntry -> {
                        val acc = uiState.accounts.firstOrNull { it.id == overlay.accountId }
                        if (acc != null) {
                            viewModel.openOverlay(
                                NotebookOverlay.ManualEntry(
                                    account = acc,
                                    defaultType = overlay.defaultType.toDomain()
                                )
                            )
                        }
                    }
                    is LedgerOverlayUi.CorrectEntry -> {
                        val acc = uiState.accounts.firstOrNull { it.id == overlay.accountId }
                        val origTx = uiState.transactionsByAccount[overlay.accountId]
                            ?.firstOrNull { it.id == overlay.transaction.id }
                        if (acc != null && origTx != null) {
                            viewModel.openOverlay(
                                NotebookOverlay.CorrectEntry(
                                    account = acc,
                                    originalTransaction = origTx
                                )
                            )
                        }
                    }
                    is LedgerOverlayUi.AuditHistory -> {
                        val acc = uiState.accounts.firstOrNull { it.id == overlay.accountId }
                        if (acc != null) {
                            viewModel.openOverlay(NotebookOverlay.AuditHistorySheet(account = acc))
                        }
                    }
                    LedgerOverlayUi.SyncQueue -> viewModel.openOverlay(NotebookOverlay.SyncAndBackupSheet)
                    LedgerOverlayUi.Settings -> viewModel.openOverlay(NotebookOverlay.PinSettingsSheet)
                    LedgerOverlayUi.CloudAuth -> viewModel.openCloudAuthFlow()
                    is LedgerOverlayUi.ConfirmVoiceProposal -> {
                        // Voice proposals are opened by the ViewModel interpreter pipeline
                    }
                }
            },
            onCloseOverlay = viewModel::closeOverlay,
            onDismissBanner = viewModel::dismissBanner,
            onDirectorySearchChange = viewModel::updateSearchQuery,
            onDirectoryFilterChange = { filter -> viewModel.updateAccountTypeFilter(filter?.toDomain()) },
            onMicTap = requestOrToggleMic,
            onSubmitVoiceText = viewModel::interpretSpokenOrTypedCommand,
            onConfirmVoiceProposal = { selectedAccountId, newName, newType, txType, paise, desc, txDate, isBackdated, idemKey, transcript ->
                val resolvedAccount = selectedAccountId?.let { id ->
                    uiState.accounts.firstOrNull { it.id == id }
                }
                viewModel.confirmAndSaveProposedTransaction(
                    existingAccount = resolvedAccount,
                    newAccountName = newName,
                    newAccountType = newType.toDomain(),
                    transactionType = txType.toDomain(),
                    amountPaise = paise,
                    itemDescription = desc,
                    transactionDateEpochMs = txDate,
                    isBackdated = isBackdated,
                    idempotencyKey = idemKey,
                    voiceTranscript = transcript
                )
            },
            onConfirmManualTransaction = { accountId, txType, amountPaise, description, isYesterday ->
                val targetAccount = uiState.accounts.firstOrNull { it.id == accountId } ?: return@LedgerCallbacks
                val now = System.currentTimeMillis()
                val txDate = if (isYesterday) now - 24 * 60 * 60 * 1000L else now
                viewModel.confirmAndSaveProposedTransaction(
                    existingAccount = targetAccount,
                    newAccountName = targetAccount.name,
                    newAccountType = targetAccount.accountType,
                    transactionType = txType.toDomain(),
                    amountPaise = amountPaise,
                    itemDescription = description,
                    transactionDateEpochMs = txDate,
                    isBackdated = isYesterday,
                    idempotencyKey = "manual_${UUID.randomUUID()}",
                    voiceTranscript = null
                )
            },
            onCreateAccount = { name, phone, type, openingRupees, notes ->
                viewModel.createNewAccount(
                    name = name,
                    phoneNumber = phone,
                    accountType = type.toDomain(),
                    openingBalanceRupeesInput = openingRupees,
                    villageOrNotes = notes
                )
            },
            onSubmitCorrection = { origId, newType, newAmountRupees, newDesc, reason ->
                viewModel.submitTransactionCorrection(
                    originalTransactionId = origId,
                    newType = newType.toDomain(),
                    newAmountRupeesInput = newAmountRupees,
                    newItemDescription = newDesc,
                    correctionReason = reason
                )
            },
            onTriggerSyncNow = viewModel::triggerSyncNow,
            onSaveMerchantSettings = viewModel::configureMerchantPin,
            onDisablePin = viewModel::disableMerchantPin,
            onLockNow = viewModel::lockNotebookNow,
            onUnlockWithPin = viewModel::unlockWithPin,
            onLoadDevDemoData = viewModel::loadDevelopmentDemoData,
            onOpenCloudAuth = viewModel::openCloudAuthFlow,
            onRequestCloudOtp = viewModel::requestCloudEmailOtp,
            onVerifyCloudOtp = viewModel::verifyCloudEmailOtp,
            onEditCloudAuthEmail = viewModel::editCloudAuthEmail,
            onConfirmFirstTimeBinding = viewModel::confirmCloudFirstTimeBinding,
            onCancelFirstTimeBinding = viewModel::cancelCloudFirstTimeBinding,
            onRetryCloudVerification = viewModel::retryCloudOwnershipVerification,
            onSignOutCloud = viewModel::signOutCloudSync,
            onDismissCloudAuthNotice = viewModel::dismissCloudAuthNotice
        )
    }

    SimpbookLedgerRoot(
        uiState = sharedUiState,
        callbacks = callbacks
    )
}
