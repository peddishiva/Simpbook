package com.example.ui.adapter

import com.example.core.platform.speech.OfflineVoicePackStatus
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.viewmodel.CloudAuthFlowStep
import com.example.ui.viewmodel.CloudAuthNoticeType
import com.example.ui.viewmodel.NotebookOverlay
import com.example.ui.viewmodel.SimpbookUiState
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.AppThemeMode
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionPayment
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.SyncConflictDetailCodec
import com.shivapeddi.simpbook.composeapp.ledger.CloudAccountUiState
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthNoticeKind
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStatusKind
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStep
import com.shivapeddi.simpbook.composeapp.ledger.FeedbackBannerUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountPageUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAuditLogUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCloudSyncState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerOverlayUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerScreenUiState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncItemUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncStatus
import com.shivapeddi.simpbook.composeapp.ledger.LedgerThemeMode
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import com.shivapeddi.simpbook.composeapp.ledger.OfflineVoicePackStatusUi
import com.shivapeddi.simpbook.composeapp.ledger.OfflineVoicePackUiState
import com.shivapeddi.simpbook.composeapp.ledger.TransactionItemParser
import com.shivapeddi.simpbook.composeapp.ledger.TransactionPaymentRecordUi
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi
import com.shivapeddi.simpbook.composeapp.ledger.VoiceListeningUiState
import com.shivapeddi.simpbook.composeapp.ledger.VoiceProposalUi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Pure presentation mapper bridging existing Android :app domain/ViewModel state
 * (Room + FinancialCalculator + GeminiVoiceInterpreter + PinSecurityManager)
 * into the shared Compose Multiplatform [LedgerScreenUiState] in :composeApp/commonMain.
 */
object SimpbookUiStateMapper {

    fun mapToSharedUiState(state: SimpbookUiState): LedgerScreenUiState {
        val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.ENGLISH)
        val timestampFormat = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.ENGLISH)
        val sharedLanguage = state.language.toShared()

        val pages = state.accounts.map { account ->
            // Display newest transactions first (reverse chronological) while keeping
            // each record's chronologically calculated runningBalancePaise intact.
            val txs = FinancialCalculator.sortReverseChronological(
                state.transactionsByAccount[account.id].orEmpty()
            )
            val summary = state.balancesByAccount[account.id]
            val runningMap = state.runningBalancesByAccount[account.id].orEmpty()

            val mappedTxs = txs.map { tx ->
                mapTransaction(
                    tx = tx,
                    runningBalancePaise = runningMap[tx.id] ?: 0L,
                    payments = state.paymentsByTransaction[tx.id].orEmpty(),
                    language = state.language,
                    dateFormat = dateFormat
                )
            }

            val netPaise = summary?.netBalancePaise ?: account.openingBalancePaise
            val totalAdditions = summary?.totalAdditionsPaise ?: 0L
            val totalReductions = summary?.totalReductionsPaise ?: 0L

            LedgerAccountPageUi(
                id = account.id,
                pageNumber = account.pageNumber,
                name = account.name,
                phoneNumber = account.phoneNumber,
                villageOrNotes = account.villageOrNotes,
                accountType = account.accountType.toShared(),
                openingBalancePaise = account.openingBalancePaise,
                formattedOpeningBalance = FinancialCalculator.formatPaiseToInr(account.openingBalancePaise),
                formattedCreatedDate = dateFormat.format(Date(account.createdAtEpochMs)),
                netBalancePaise = netPaise,
                formattedNetBalanceAbs = FinancialCalculator.formatPaiseToInr(abs(netPaise)),
                balanceStatusLabel = summary?.statusLabel(state.language) ?: "",
                formattedTotalAdditions = FinancialCalculator.formatPaiseToInr(totalAdditions),
                formattedTotalReductions = FinancialCalculator.formatPaiseToInr(totalReductions),
                activeTransactionCount = summary?.activeTransactionCount ?: 0,
                transactions = mappedTxs,
                requiresReconciliation = summary?.requiresAuthoritativeReconciliation ?: false
            )
        }

        val voiceUiState = when {
            state.isInterpretingVoice -> VoiceListeningUiState.Processing
            state.speechListenState is SpeechListenState.Listening -> {
                VoiceListeningUiState.Listening(state.speechListenState.partialText)
            }
            else -> VoiceListeningUiState.Idle
        }

        val mappedOverlay = when (val overlay = state.activeOverlay) {
            NotebookOverlay.None -> LedgerOverlayUi.None
            NotebookOverlay.IndexDirectory -> LedgerOverlayUi.AccountDirectory
            is NotebookOverlay.CreateAccount -> LedgerOverlayUi.CreateAccount(
                prefilledName = overlay.prefilledName,
                prefilledType = overlay.prefilledType.toShared()
            )
            is NotebookOverlay.ManualEntry -> LedgerOverlayUi.ManualEntry(
                accountId = overlay.account.id,
                defaultType = overlay.defaultType.toShared()
            )
            is NotebookOverlay.ConfirmVoiceProposal -> {
                val whole = overlay.proposal.amountPaise / 100L
                val rem = (overlay.proposal.amountPaise % 100L).toInt()
                val rupeesStr = if (rem > 0) "$whole.${rem.toString().padStart(2, '0')}" else whole.toString()
                LedgerOverlayUi.ConfirmVoiceProposal(
                    proposal = VoiceProposalUi(
                        rawTranscript = overlay.proposal.rawTranscript,
                        matchedAccountId = overlay.resolvedAccount?.id ?: overlay.proposal.matchedAccount?.id,
                        suggestedAccountName = overlay.proposal.suggestedAccountName,
                        suggestedAccountType = overlay.proposal.suggestedAccountType.toShared(),
                        transactionType = overlay.proposal.transactionType.toShared(),
                        amountPaise = overlay.proposal.amountPaise,
                        initialAmountRupeesText = rupeesStr,
                        itemDescription = overlay.proposal.itemDescription,
                        transactionDateEpochMs = overlay.proposal.transactionDateEpochMs,
                        isBackdated = overlay.proposal.isBackdated,
                        confidenceNote = overlay.proposal.confidenceNote,
                        spokenConfirmationPrompt = overlay.proposal.spokenConfirmationPrompt,
                        idempotencyKey = overlay.idempotencyKey
                    )
                )
            }
            is NotebookOverlay.CorrectEntry -> {
                val running = state.runningBalancesByAccount[overlay.account.id]
                    ?.get(overlay.originalTransaction.id) ?: 0L
                LedgerOverlayUi.CorrectEntry(
                    accountId = overlay.account.id,
                    transaction = mapTransaction(
                        tx = overlay.originalTransaction,
                        runningBalancePaise = running,
                        payments = state.paymentsByTransaction[overlay.originalTransaction.id].orEmpty(),
                        language = state.language,
                        dateFormat = dateFormat
                    )
                )
            }
            is NotebookOverlay.EditEntry -> {
                val running = state.runningBalancesByAccount[overlay.account.id]
                    ?.get(overlay.transaction.id) ?: 0L
                LedgerOverlayUi.EditEntry(
                    accountId = overlay.account.id,
                    transaction = mapTransaction(
                        tx = overlay.transaction,
                        runningBalancePaise = running,
                        payments = state.paymentsByTransaction[overlay.transaction.id].orEmpty(),
                        language = state.language,
                        dateFormat = dateFormat
                    )
                )
            }
            is NotebookOverlay.RecordPayment -> {
                val running = state.runningBalancesByAccount[overlay.account.id]
                    ?.get(overlay.udhaarTransaction.id) ?: 0L
                LedgerOverlayUi.RecordPayment(
                    accountId = overlay.account.id,
                    transaction = mapTransaction(
                        tx = overlay.udhaarTransaction,
                        runningBalancePaise = running,
                        payments = state.paymentsByTransaction[overlay.udhaarTransaction.id].orEmpty(),
                        language = state.language,
                        dateFormat = dateFormat
                    ),
                    defaultPaidAtEpochMs = overlay.defaultPaidAtEpochMs
                )
            }
            is NotebookOverlay.UndoPayment -> {
                val running = state.runningBalancesByAccount[overlay.account.id]
                    ?.get(overlay.udhaarTransaction.id) ?: 0L
                LedgerOverlayUi.UndoPayment(
                    accountId = overlay.account.id,
                    transaction = mapTransaction(
                        tx = overlay.udhaarTransaction,
                        runningBalancePaise = running,
                        payments = state.paymentsByTransaction[overlay.udhaarTransaction.id].orEmpty(),
                        language = state.language,
                        dateFormat = dateFormat
                    ),
                    payment = mapPayment(overlay.payment, dateFormat)
                )
            }
            is NotebookOverlay.AuditHistorySheet -> LedgerOverlayUi.AuditHistory(
                accountId = overlay.account.id,
                accountName = overlay.account.name,
                pageNumber = overlay.account.pageNumber
            )
            NotebookOverlay.SyncAndBackupSheet -> LedgerOverlayUi.SyncQueue
            NotebookOverlay.PinSettingsSheet -> LedgerOverlayUi.Settings
            NotebookOverlay.CloudAuthSheet -> LedgerOverlayUi.CloudAuth
        }

        val mappedAuditLogs = state.activeAccountAuditLogs.map { log ->
            LedgerAuditLogUi(
                id = log.id,
                actionType = log.actionType,
                summary = log.summary,
                formattedTimestamp = timestampFormat.format(Date(log.timestampEpochMs))
            )
        }

        val mappedSyncQueue = state.syncQueue.map { entry ->
            val lastError = entry.lastError
            val decodedConflict = if (entry.status == SyncStatus.CONFLICT) {
                SyncConflictDetailCodec.decode(lastError)
            } else {
                null
            }
            val detailText = when {
                decodedConflict != null -> {
                    val winnerNote = decodedConflict.winningCorrectionId
                        ?.let { " · Cloud winner: $it" }
                        .orEmpty()
                    "${decodedConflict.errorCode}: ${decodedConflict.message}$winnerNote"
                }
                lastError?.startsWith("RECONCILED|") == true ->
                    lastError.removePrefix("RECONCILED|").trim()
                entry.status == SyncStatus.FAILED -> lastError
                else -> null
            }
            val sharedSyncStatus = entry.status.toShared()
            val isReconciled = lastError?.startsWith("RECONCILED|") == true &&
                entry.status == SyncStatus.SYNCED
            LedgerSyncItemUi(
                id = entry.id,
                entityType = entry.entityType,
                idempotencyKey = entry.idempotencyKey,
                payloadPreview = entry.payloadJson,
                status = sharedSyncStatus,
                statusLabel = LedgerStrings.syncItemStatusLabel(
                    status = sharedSyncStatus,
                    isReconciled = isReconciled,
                    language = sharedLanguage
                ),
                statusDetail = detailText,
                isReconciled = isReconciled
            )
        }

        val allTransactions = state.transactionsByAccount.values.flatten()
        val hasConflict = state.syncQueue.any { it.status == SyncStatus.CONFLICT } ||
            state.accounts.any { it.syncStatus == SyncStatus.CONFLICT } ||
            allTransactions.any { it.syncStatus == SyncStatus.CONFLICT } ||
            state.balancesByAccount.values.any { it.requiresAuthoritativeReconciliation }
        val hasFailed = state.syncQueue.any { it.status == SyncStatus.FAILED } ||
            state.accounts.any { it.syncStatus == SyncStatus.FAILED } ||
            allTransactions.any { it.syncStatus == SyncStatus.FAILED }
        val hasPending = state.syncQueue.any { it.status == SyncStatus.PENDING } ||
            state.accounts.any { it.syncStatus == SyncStatus.PENDING } ||
            allTransactions.any { it.syncStatus == SyncStatus.PENDING }

        val overallSyncState = when {
            state.isSyncing -> LedgerCloudSyncState.SYNCING
            hasConflict -> LedgerCloudSyncState.CONFLICT
            state.isCloudOffline -> LedgerCloudSyncState.OFFLINE
            hasFailed -> LedgerCloudSyncState.FAILED
            hasPending -> LedgerCloudSyncState.PENDING
            state.isCloudSyncConfigured && state.hasVerifiedCloudSyncEvidence -> LedgerCloudSyncState.SYNCED
            else -> LedgerCloudSyncState.PENDING
        }

        val mappedCloudAccount = mapCloudAccount(state, timestampFormat)
        val mappedVoicePacks = AppLanguage.entries.mapNotNull { lang ->
            val info = state.offlineVoicePacks[lang] ?: return@mapNotNull null
            OfflineVoicePackUiState(
                language = lang.toShared(),
                approxSizeMb = info.approxSizeMb,
                status = when (info.status) {
                    OfflineVoicePackStatus.NOT_DOWNLOADED -> OfflineVoicePackStatusUi.NOT_DOWNLOADED
                    OfflineVoicePackStatus.DOWNLOADING -> OfflineVoicePackStatusUi.DOWNLOADING
                    OfflineVoicePackStatus.INSTALLED -> OfflineVoicePackStatusUi.INSTALLED
                    OfflineVoicePackStatus.ERROR -> OfflineVoicePackStatusUi.ERROR
                },
                progressPercent = info.progressPercent,
                errorMessage = info.errorMessage
            )
        }

        return LedgerScreenUiState(
            isLoading = state.isLoading,
            shopName = state.shopName,
            language = sharedLanguage,
            themeMode = state.themeMode.toShared(),
            offlineVoicePacks = mappedVoicePacks,
            isPinEnabled = state.isPinEnabled,
            isPinLocked = state.isPinLocked,
            isVoiceResponseEnabled = state.isVoiceResponseEnabled,
            pages = pages,
            currentPageIndex = state.currentPageIndex,
            directorySearchQuery = state.searchQuery,
            directoryFilterType = state.filterAccountType?.toShared(),
            activeAuditLogs = mappedAuditLogs,
            syncQueue = mappedSyncQueue,
            pendingSyncCount = state.pendingSyncCount,
            voiceState = voiceUiState,
            feedbackBanner = state.assistantBanner?.let { banner ->
                FeedbackBannerUi(
                    title = banner.title,
                    body = banner.body,
                    isWarningOrError = banner.isClarificationOrError,
                    actionLabel = banner.actionLabel
                )
            },
            commandTrayOpenRequestId = state.commandTrayOpenRequestId,
            activeOverlay = mappedOverlay,
            isDebugBuild = state.isDebugBuild,
            cloudSyncState = overallSyncState,
            isSyncing = state.isSyncing,
            cloudAccount = mappedCloudAccount
        )
    }

    private fun mapCloudAccount(
        state: SimpbookUiState,
        timestampFormat: SimpleDateFormat
    ): CloudAccountUiState {
        val ownership = state.cloudOwnershipState
        val meta = state.syncMetadata
        val flow = state.cloudAuthFlow
        val blockedReason = meta.syncBlockedReason?.takeIf { it.isNotBlank() }

        val statusKind = when {
            !state.isCloudSyncConfigured -> CloudAuthStatusKind.NOT_CONFIGURED
            ownership is MerchantOwnershipState.MerchantMismatch ||
                blockedReason == "MERCHANT_MISMATCH" -> CloudAuthStatusKind.MERCHANT_MISMATCH
            (ownership is MerchantOwnershipState.VerifiedMatch && !ownership.isSyncAllowed) ||
                (ownership is MerchantOwnershipState.RequiresFirstBindConfirmation &&
                    ownership.verifiedMerchant.accountStatus != MerchantAccountStatus.ACTIVE) ||
                (blockedReason?.startsWith("MERCHANT_") == true) -> CloudAuthStatusKind.MERCHANT_INACTIVE
            blockedReason != null -> CloudAuthStatusKind.SYNC_BLOCKED
            flow.noticeType == CloudAuthNoticeType.SESSION_EXPIRED &&
                ownership is MerchantOwnershipState.Unauthenticated -> CloudAuthStatusKind.SESSION_EXPIRED
            flow.noticeType == CloudAuthNoticeType.AUTHORIZATION_FAILED -> CloudAuthStatusKind.AUTHORIZATION_FAILED
            ownership is MerchantOwnershipState.RequiresFirstBindConfirmation ->
                CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION
            ownership is MerchantOwnershipState.VerifiedMatch -> CloudAuthStatusKind.BOUND_AND_READY
            ownership is MerchantOwnershipState.AuthenticatedUnverified ->
                CloudAuthStatusKind.AUTHENTICATED_UNVERIFIED
            else -> CloudAuthStatusKind.SIGNED_OUT
        }

        val email = when (ownership) {
            is MerchantOwnershipState.VerifiedMatch -> ownership.email
            is MerchantOwnershipState.RequiresFirstBindConfirmation -> ownership.email
            is MerchantOwnershipState.AuthenticatedUnverified -> ownership.email
            is MerchantOwnershipState.MerchantMismatch -> ownership.email
            MerchantOwnershipState.Unauthenticated -> null
        }

        val isSignedIn = ownership !is MerchantOwnershipState.Unauthenticated
        val isSyncBlocked = blockedReason != null ||
            statusKind == CloudAuthStatusKind.MERCHANT_MISMATCH ||
            statusKind == CloudAuthStatusKind.MERCHANT_INACTIVE ||
            statusKind == CloudAuthStatusKind.AUTHORIZATION_FAILED ||
            statusKind == CloudAuthStatusKind.SYNC_BLOCKED
        val isSyncAvailable = state.isCloudSyncConfigured && !isSyncBlocked && ownership.isSyncAllowed
        val lastSyncEpoch = listOfNotNull(meta.lastPushEpochMs, meta.lastPullEpochMs).maxOrNull()

        return CloudAccountUiState(
            isBackendConfigured = state.isCloudSyncConfigured,
            statusKind = statusKind,
            isSignedIn = isSignedIn,
            isSyncAvailable = isSyncAvailable,
            isSyncBlocked = isSyncBlocked,
            authenticatedEmail = email,
            isLedgerBound = !meta.linkedMerchantId.isNullOrBlank(),
            merchantAccountStatus = when (ownership) {
                is MerchantOwnershipState.VerifiedMatch -> ownership.verifiedMerchant.accountStatus.name
                is MerchantOwnershipState.RequiresFirstBindConfirmation -> ownership.verifiedMerchant.accountStatus.name
                else -> meta.merchantAccountStatus
            },
            formattedLastSyncTime = lastSyncEpoch?.let { timestampFormat.format(Date(it)) },
            syncBlockedReason = blockedReason,
            step = when (flow.step) {
                CloudAuthFlowStep.EMAIL_ENTRY -> CloudAuthStep.EMAIL_ENTRY
                CloudAuthFlowStep.OTP_VERIFICATION -> CloudAuthStep.OTP_VERIFICATION
                CloudAuthFlowStep.FIRST_BIND_CONFIRMATION -> CloudAuthStep.FIRST_BIND_CONFIRMATION
            },
            pendingOtpEmail = flow.pendingEmail,
            pendingBindShopName = (ownership as? MerchantOwnershipState.RequiresFirstBindConfirmation)
                ?.verifiedMerchant?.shopName,
            isRequestingOtp = flow.isRequestingOtp,
            isVerifyingOtp = flow.isVerifyingOtp,
            isConfirmingBinding = flow.isConfirmingBinding,
            isSigningOut = flow.isSigningOut,
            isVerifyingOwnership = flow.isVerifyingOwnership,
            noticeKind = when (flow.noticeType) {
                CloudAuthNoticeType.NONE -> CloudAuthNoticeKind.NONE
                CloudAuthNoticeType.OTP_SENT -> CloudAuthNoticeKind.OTP_SENT
                CloudAuthNoticeType.LEDGER_BOUND -> CloudAuthNoticeKind.LEDGER_BOUND
                CloudAuthNoticeType.SIGN_OUT_COMPLETED -> CloudAuthNoticeKind.SIGN_OUT_COMPLETED
                CloudAuthNoticeType.INVALID_EMAIL -> CloudAuthNoticeKind.INVALID_EMAIL
                CloudAuthNoticeType.INVALID_OR_EXPIRED_OTP -> CloudAuthNoticeKind.INVALID_OR_EXPIRED_OTP
                CloudAuthNoticeType.OFFLINE_NETWORK -> CloudAuthNoticeKind.OFFLINE_NETWORK
                CloudAuthNoticeType.SESSION_EXPIRED -> CloudAuthNoticeKind.SESSION_EXPIRED
                CloudAuthNoticeType.MERCHANT_MISMATCH -> CloudAuthNoticeKind.MERCHANT_MISMATCH
                CloudAuthNoticeType.MERCHANT_INACTIVE -> CloudAuthNoticeKind.MERCHANT_INACTIVE
                CloudAuthNoticeType.AUTHORIZATION_FAILED -> CloudAuthNoticeKind.AUTHORIZATION_FAILED
                CloudAuthNoticeType.NOT_CONFIGURED -> CloudAuthNoticeKind.NOT_CONFIGURED
                CloudAuthNoticeType.GENERIC_ERROR -> CloudAuthNoticeKind.GENERIC_ERROR
            },
            noticeDetail = flow.noticeDetail,
            isNoticeError = flow.isNoticeError
        )
    }

    private fun mapPayment(
        payment: TransactionPayment,
        dateFormat: SimpleDateFormat
    ): TransactionPaymentRecordUi = TransactionPaymentRecordUi(
        id = payment.id,
        udhaarTransactionId = payment.udhaarTransactionId,
        amountPaise = payment.amountPaise,
        formattedAmount = FinancialCalculator.formatPaiseToInr(payment.amountPaise),
        formattedPaidDate = dateFormat.format(Date(payment.paidAtEpochMs)),
        note = payment.note,
        isUndone = payment.isUndone,
        formattedUndoneDate = payment.undoneAtEpochMs?.let { dateFormat.format(Date(it)) },
        undoReason = payment.undoReason
    )

    private fun mapTransaction(
        tx: LedgerTransaction,
        runningBalancePaise: Long,
        payments: List<TransactionPayment>,
        language: AppLanguage,
        dateFormat: SimpleDateFormat
    ): TransactionRecordUi {
        val parsed = TransactionItemParser.parse(tx.itemDescription)
        val paymentSummary = if (tx.type == TransactionType.CREDIT_GIVEN && !tx.isReversedByCorrection) {
            FinancialCalculator.calculateUdhaarPaymentSummary(tx, payments)
        } else {
            null
        }
        val paidPaise = paymentSummary?.paidAmountPaise ?: 0L
        val remainingPaise = paymentSummary?.remainingBalancePaise ?: tx.amountPaise
        val mappedPayments = payments
            .sortedByDescending { it.paidAtEpochMs }
            .map { mapPayment(it, dateFormat) }

        return TransactionRecordUi(
            id = tx.id,
            accountId = tx.accountId,
            type = tx.type.toShared(),
            typeShortLabel = tx.type.traditionalTerm,
            typeFullLabel = tx.type.localizedLabel(language),
            amountPaise = tx.amountPaise,
            formattedAmount = FinancialCalculator.formatPaiseToInr(tx.amountPaise),
            runningBalancePaise = runningBalancePaise,
            formattedRunningBalance = FinancialCalculator.formatPaiseToInr(abs(runningBalancePaise)),
            formattedDate = dateFormat.format(Date(tx.transactionDateEpochMs)),
            rawDescription = tx.itemDescription,
            categoryTitle = parsed.categoryTitle,
            collapsedDescription = parsed.collapsedDescription,
            items = parsed.items,
            isBackdated = tx.isBackdated,
            isReversedByCorrection = tx.isReversedByCorrection,
            isCorrectionEntry = tx.correctsTransactionId != null,
            correctionReason = tx.correctionReason,
            voiceTranscript = tx.voiceTranscript,
            syncStatus = tx.syncStatus.toShared(),
            transactionDateEpochMs = tx.transactionDateEpochMs,
            paidAmountPaise = paidPaise,
            formattedPaidAmount = FinancialCalculator.formatPaiseToInr(paidPaise),
            remainingBalancePaise = remainingPaise,
            formattedRemainingBalance = FinancialCalculator.formatPaiseToInr(remainingPaise),
            isFullyPaid = paymentSummary?.isFullyPaid ?: false,
            isPartiallyPaid = paymentSummary?.isPartiallyPaid ?: false,
            payments = mappedPayments
        )
    }
}

fun AppThemeMode.toShared(): LedgerThemeMode = when (this) {
    AppThemeMode.LIGHT -> LedgerThemeMode.LIGHT
    AppThemeMode.DARK -> LedgerThemeMode.DARK
}

fun LedgerThemeMode.toDomain(): AppThemeMode = when (this) {
    LedgerThemeMode.LIGHT -> AppThemeMode.LIGHT
    LedgerThemeMode.DARK -> AppThemeMode.DARK
}

fun AppLanguage.toShared(): LedgerLanguage = when (this) {
    AppLanguage.ENGLISH -> LedgerLanguage.ENGLISH
    AppLanguage.HINDI -> LedgerLanguage.HINDI
    AppLanguage.TELUGU -> LedgerLanguage.TELUGU
}

fun LedgerLanguage.toDomain(): AppLanguage = when (this) {
    LedgerLanguage.ENGLISH -> AppLanguage.ENGLISH
    LedgerLanguage.HINDI -> AppLanguage.HINDI
    LedgerLanguage.TELUGU -> AppLanguage.TELUGU
}

fun AccountType.toShared(): LedgerAccountType = when (this) {
    AccountType.CUSTOMER -> LedgerAccountType.CUSTOMER
    AccountType.SUPPLIER -> LedgerAccountType.SUPPLIER
}

fun LedgerAccountType.toDomain(): AccountType = when (this) {
    LedgerAccountType.CUSTOMER -> AccountType.CUSTOMER
    LedgerAccountType.SUPPLIER -> AccountType.SUPPLIER
}

fun TransactionType.toShared(): LedgerTransactionType = when (this) {
    TransactionType.CREDIT_GIVEN -> LedgerTransactionType.CREDIT_GIVEN
    TransactionType.PAYMENT_RECEIVED -> LedgerTransactionType.PAYMENT_RECEIVED
    TransactionType.SUPPLIER_PURCHASE -> LedgerTransactionType.SUPPLIER_PURCHASE
    TransactionType.SUPPLIER_PAYMENT -> LedgerTransactionType.SUPPLIER_PAYMENT
}

fun LedgerTransactionType.toDomain(): TransactionType = when (this) {
    LedgerTransactionType.CREDIT_GIVEN -> TransactionType.CREDIT_GIVEN
    LedgerTransactionType.PAYMENT_RECEIVED -> TransactionType.PAYMENT_RECEIVED
    LedgerTransactionType.SUPPLIER_PURCHASE -> TransactionType.SUPPLIER_PURCHASE
    LedgerTransactionType.SUPPLIER_PAYMENT -> TransactionType.SUPPLIER_PAYMENT
}

fun SyncStatus.toShared(): LedgerSyncStatus = when (this) {
    SyncStatus.PENDING -> LedgerSyncStatus.PENDING
    SyncStatus.SYNCED -> LedgerSyncStatus.SYNCED
    SyncStatus.FAILED -> LedgerSyncStatus.FAILED
    SyncStatus.CONFLICT -> LedgerSyncStatus.CONFLICT
}
