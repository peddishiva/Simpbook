package com.example.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.core.platform.speech.MicrophonePermissionAction
import com.example.core.platform.speech.MicrophonePermissionDenialOutcome
import com.example.core.platform.speech.MicrophonePermissionEvaluator
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.adapter.SimpbookUiStateMapper
import com.example.ui.adapter.toDomain
import com.example.ui.viewmodel.BannerActionType
import com.example.ui.viewmodel.CloudAuthFlowStep
import com.example.ui.viewmodel.NotebookOverlay
import com.example.ui.viewmodel.SimpbookUiState
import com.example.ui.viewmodel.SimpbookViewModel
import com.shivapeddi.simpbook.composeapp.components.LedgerLocalCalendarOps
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCallbacks
import com.shivapeddi.simpbook.composeapp.ledger.LedgerOverlayUi
import com.shivapeddi.simpbook.composeapp.screen.SimpbookLedgerRoot
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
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

    // Preserves the pre-request permission history across configuration changes / Activity recreation
    // while the Android permission dialog is open.
    var pendingRequestWasPreviouslyRequested by rememberSaveable { mutableStateOf(false) }

    // Runtime RECORD_AUDIO permission launcher for native Android SpeechRecognizer
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        val wasRequestedBefore = pendingRequestWasPreviouslyRequested
        val shouldShowRationaleAfterDenial = !isGranted && (
            context.findActivity()?.let { activity ->
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.RECORD_AUDIO
                )
            } ?: false
        )
        // Persist mic_permission_requested = true ONLY after the permission callback returns,
        // regardless of grant or denial, so interrupted dialogs are never misclassified.
        viewModel.markMicPermissionRequested()
        if (isGranted) {
            viewModel.startMicrophoneListening()
        } else {
            val outcome = MicrophonePermissionEvaluator.evaluateDenial(
                wasRequestedBefore = wasRequestedBefore,
                shouldShowRationaleAfterDenial = shouldShowRationaleAfterDenial
            )
            viewModel.onMicrophonePermissionDenied(outcome)
        }
    }

    val requestOrToggleMic: () -> Unit = {
        if (uiState.speechListenState is SpeechListenState.Listening) {
            viewModel.stopMicrophoneListening()
        } else {
            val isGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val shouldShowRationale = context.findActivity()?.let { activity ->
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.RECORD_AUDIO
                )
            } ?: false

            when (
                MicrophonePermissionEvaluator.evaluatePreRequest(
                    isGranted = isGranted,
                    hasRequestedBefore = uiState.hasRequestedMicPermission,
                    shouldShowRationale = shouldShowRationale
                )
            ) {
                MicrophonePermissionAction.START_LISTENING -> {
                    viewModel.startMicrophoneListening()
                }
                MicrophonePermissionAction.REQUEST_PERMISSION -> {
                    val wasRequestedBefore = uiState.hasRequestedMicPermission
                    pendingRequestWasPreviouslyRequested = wasRequestedBefore
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
                MicrophonePermissionAction.SHOW_PERMANENTLY_DENIED_GUIDANCE -> {
                    viewModel.onMicrophonePermissionDenied(
                        MicrophonePermissionDenialOutcome.PERMANENTLY_DENIED
                    )
                }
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
            onSelectThemeMode = { mode -> viewModel.setThemeMode(mode.toDomain()) },
            onDownloadOfflineVoicePack = { lang -> viewModel.downloadOfflineVoicePack(lang.toDomain()) },
            onDeleteOfflineVoicePack = { lang -> viewModel.deleteOfflineVoicePack(lang.toDomain()) },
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
                    is LedgerOverlayUi.EditEntry -> {
                        val acc = uiState.accounts.firstOrNull { it.id == overlay.accountId }
                        val tx = uiState.transactionsByAccount[overlay.accountId]
                            ?.firstOrNull { it.id == overlay.transaction.id }
                        if (acc != null && tx != null) {
                            viewModel.openOverlay(
                                NotebookOverlay.EditEntry(
                                    account = acc,
                                    transaction = tx
                                )
                            )
                        }
                    }
                    is LedgerOverlayUi.RecordPayment -> {
                        val acc = uiState.accounts.firstOrNull { it.id == overlay.accountId }
                        val tx = uiState.transactionsByAccount[overlay.accountId]
                            ?.firstOrNull { it.id == overlay.transaction.id }
                        if (acc != null && tx != null) {
                            viewModel.openOverlay(
                                NotebookOverlay.RecordPayment(
                                    account = acc,
                                    udhaarTransaction = tx,
                                    defaultPaidAtEpochMs = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                    is LedgerOverlayUi.UndoPayment -> {
                        val acc = uiState.accounts.firstOrNull { it.id == overlay.accountId }
                        val tx = uiState.transactionsByAccount[overlay.accountId]
                            ?.firstOrNull { it.id == overlay.transaction.id }
                        val payment = uiState.paymentsByTransaction[overlay.transaction.id]
                            ?.firstOrNull { it.id == overlay.payment.id }
                        if (acc != null && tx != null && payment != null) {
                            viewModel.openOverlay(
                                NotebookOverlay.UndoPayment(
                                    account = acc,
                                    udhaarTransaction = tx,
                                    payment = payment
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
            onBannerAction = {
                when (uiState.assistantBanner?.actionType) {
                    BannerActionType.OPEN_LEDGER_SETTINGS -> {
                        viewModel.openOverlay(NotebookOverlay.PinSettingsSheet)
                    }
                    BannerActionType.OPEN_APP_SETTINGS,
                    BannerActionType.NONE,
                    null -> {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        ).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(intent) }
                    }
                }
            },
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
            onEditTransaction = { txId, newType, newAmountPaise, newDesc, newDateEpochMs, editReason ->
                viewModel.editTransaction(
                    transactionId = txId,
                    newType = newType.toDomain(),
                    newAmountPaise = newAmountPaise,
                    newItemDescription = newDesc,
                    newTransactionDateEpochMs = newDateEpochMs,
                    editReason = editReason
                )
            },
            onRecordUdhaarPayment = { udhaarTxId, amountPaise, paidAtEpochMs, note ->
                viewModel.recordUdhaarPayment(
                    udhaarTransactionId = udhaarTxId,
                    amountPaise = amountPaise,
                    paidAtEpochMs = paidAtEpochMs,
                    note = note
                )
            },
            onUndoUdhaarPayment = { paymentId, undoReason ->
                viewModel.undoUdhaarPayment(
                    paymentId = paymentId,
                    undoReason = undoReason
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

    val calendarOps = remember {
        createAndroidLocalCalendarOps()
    }

    SimpbookLedgerRoot(
        uiState = sharedUiState,
        callbacks = callbacks,
        calendarOps = calendarOps
    )
}

internal fun createAndroidLocalCalendarOps(
    nowProvider: () -> Long = { System.currentTimeMillis() },
    timeZoneProvider: () -> TimeZone = { TimeZone.getDefault() },
    localeProvider: () -> Locale = { Locale.getDefault() }
): LedgerLocalCalendarOps = LedgerLocalCalendarOps(
    formatDate = { epochMs ->
        if (epochMs <= 0L) "" else {
            SimpleDateFormat("dd MMM yyyy", localeProvider()).apply {
                timeZone = timeZoneProvider()
            }.format(Date(epochMs))
        }
    },
    isNextLocalDayAllowed = { selectedEpochMs ->
        isNextLocalCalendarDayAllowed(
            selectedEpochMs = selectedEpochMs,
            nowEpochMs = nowProvider(),
            timeZone = timeZoneProvider()
        )
    },
    shiftLocalDays = { epochMs, deltaDays ->
        shiftLocalCalendarDays(
            epochMs = epochMs,
            deltaDays = deltaDays,
            nowEpochMs = nowProvider(),
            timeZone = timeZoneProvider()
        )
    }
)

/**
 * Compares the local calendar date `(YEAR, DAY_OF_YEAR)` of [selectedEpochMs] against today's
 * local calendar date in [timeZone] (never raw epoch-millisecond subtraction).
 */
internal fun isNextLocalCalendarDayAllowed(
    selectedEpochMs: Long,
    nowEpochMs: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault()
): Boolean {
    val selectedCal = Calendar.getInstance(timeZone).apply { timeInMillis = selectedEpochMs }
    val todayCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowEpochMs }
    val selectedYear = selectedCal.get(Calendar.YEAR)
    val todayYear = todayCal.get(Calendar.YEAR)
    if (selectedYear != todayYear) {
        return selectedYear < todayYear
    }
    return selectedCal.get(Calendar.DAY_OF_YEAR) < todayCal.get(Calendar.DAY_OF_YEAR)
}

/**
 * Shifts [epochMs] by [deltaDays] in the device's local calendar, clamping forward steps onto
 * today's timestamp if the same-time-of-day on today's local date would slightly exceed [nowEpochMs].
 */
internal fun shiftLocalCalendarDays(
    epochMs: Long,
    deltaDays: Int,
    nowEpochMs: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault()
): Long {
    val cal = Calendar.getInstance(timeZone).apply {
        timeInMillis = epochMs
        add(Calendar.DAY_OF_MONTH, deltaDays)
    }
    val shifted = cal.timeInMillis
    return if (deltaDays > 0 && shifted > nowEpochMs) {
        nowEpochMs
    } else {
        shifted
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
