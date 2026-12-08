package com.shivapeddi.simpbook.composeapp.ledger

import androidx.compose.runtime.Immutable

@Immutable
enum class LedgerLanguage(
    val code: String,
    val shortBadge: String,
    val nativeLabel: String,
    val sampleVoiceHint: String
) {
    ENGLISH(
        code = "en",
        shortBadge = "EN",
        nativeLabel = "English",
        sampleVoiceHint = "\"Ravi paid 200 rupees\" or \"Ravi 500 udhaar\""
    ),
    HINDI(
        code = "hi",
        shortBadge = "हिं",
        nativeLabel = "हिंदी",
        sampleVoiceHint = "\"रवि के खाते में 500 रुपये उधार लिखो\""
    ),
    TELUGU(
        code = "te",
        shortBadge = "తె",
        nativeLabel = "తెలుగు",
        sampleVoiceHint = "\"రవి ఖాతాలో 500 రూపాయలు అప్పు రాయి\""
    )
}

@Immutable
enum class LedgerAccountType {
    CUSTOMER,
    SUPPLIER
}

@Immutable
enum class LedgerTransactionType(val increasesBalance: Boolean) {
    CREDIT_GIVEN(true),
    PAYMENT_RECEIVED(false),
    SUPPLIER_PURCHASE(true),
    SUPPLIER_PAYMENT(false)
}

@Immutable
enum class LedgerSyncStatus {
    PENDING,
    SYNCED,
    FAILED,
    CONFLICT
}

/**
 * Overall truthful synchronization state surfaced in the Sync UI without inventing SYNCED status
 * until cloud data is persisted locally and positive sync evidence is verified.
 */
@Immutable
enum class LedgerCloudSyncState(val label: String) {
    PENDING("Pending"),
    SYNCING("Syncing"),
    SYNCED("Synced"),
    CONFLICT("Conflict"),
    FAILED("Failed"),
    OFFLINE("Offline")
}

/**
 * Individual product/line item inside an expanded transaction record.
 */
@Immutable
data class TransactionLineItem(
    val index: Int,
    val name: String,
    val quantity: String = "",
    val pricePaise: Long? = null,
    val formattedPrice: String? = null
)

/**
 * Editable draft item used when creating itemized transactions in the Manual Entry sheet.
 */
@Immutable
data class DraftLineItem(
    val id: String,
    val name: String = "",
    val quantity: String = "",
    val priceRupeesInput: String = ""
)

@Immutable
enum class LedgerThemeMode {
    LIGHT,
    DARK
}

@Immutable
enum class OfflineVoicePackStatusUi {
    NOT_DOWNLOADED,
    DOWNLOADING,
    INSTALLED,
    ERROR
}

@Immutable
data class OfflineVoicePackUiState(
    val language: LedgerLanguage,
    val approxSizeMb: Int,
    val status: OfflineVoicePackStatusUi = OfflineVoicePackStatusUi.NOT_DOWNLOADED,
    val progressPercent: Int = 0,
    val errorMessage: String? = null
)

@Immutable
data class TransactionPaymentRecordUi(
    val id: String,
    val udhaarTransactionId: String,
    val amountPaise: Long,
    val formattedAmount: String,
    val formattedPaidDate: String,
    val note: String = "",
    val isUndone: Boolean = false,
    val formattedUndoneDate: String? = null,
    val undoReason: String? = null
)

/**
 * Presentation model for a single chronological ledger transaction line.
 * All monetary amounts come directly from the deterministic integer-paise domain engine.
 */
@Immutable
data class TransactionRecordUi(
    val id: String,
    val accountId: String,
    val type: LedgerTransactionType,
    val typeShortLabel: String,
    val typeFullLabel: String,
    val amountPaise: Long,
    val formattedAmount: String,
    val runningBalancePaise: Long,
    val formattedRunningBalance: String,
    val formattedDate: String,
    val rawDescription: String,
    val categoryTitle: String,
    val collapsedDescription: String,
    val items: List<TransactionLineItem>,
    val isBackdated: Boolean,
    val isReversedByCorrection: Boolean,
    val isCorrectionEntry: Boolean,
    val correctionReason: String?,
    val voiceTranscript: String?,
    val syncStatus: LedgerSyncStatus,
    val transactionDateEpochMs: Long = 0L,
    val paidAmountPaise: Long = 0L,
    val formattedPaidAmount: String = "₹0",
    val remainingBalancePaise: Long = amountPaise,
    val formattedRemainingBalance: String = formattedAmount,
    val isFullyPaid: Boolean = false,
    val isPartiallyPaid: Boolean = false,
    val payments: List<TransactionPaymentRecordUi> = emptyList()
)

/**
 * Presentation model for one dedicated Customer or Supplier ruled ledger page.
 */
@Immutable
data class LedgerAccountPageUi(
    val id: String,
    val pageNumber: Int,
    val name: String,
    val phoneNumber: String,
    val villageOrNotes: String,
    val accountType: LedgerAccountType,
    val openingBalancePaise: Long,
    val formattedOpeningBalance: String,
    val formattedCreatedDate: String,
    val netBalancePaise: Long,
    val formattedNetBalanceAbs: String,
    val balanceStatusLabel: String,
    val formattedTotalAdditions: String,
    val formattedTotalReductions: String,
    val activeTransactionCount: Int,
    val transactions: List<TransactionRecordUi>,
    val requiresReconciliation: Boolean = false
)

@Immutable
data class LedgerAuditLogUi(
    val id: String,
    val actionType: String,
    val summary: String,
    val formattedTimestamp: String
)

@Immutable
data class LedgerSyncItemUi(
    val id: String,
    val entityType: String,
    val idempotencyKey: String,
    val payloadPreview: String,
    val status: LedgerSyncStatus,
    val statusLabel: String,
    val statusDetail: String? = null,
    val isReconciled: Boolean = false
)

@Immutable
sealed interface VoiceListeningUiState {
    data object Idle : VoiceListeningUiState
    data class Listening(val partialTranscript: String) : VoiceListeningUiState
    data object Processing : VoiceListeningUiState
}

@Immutable
data class VoiceProposalUi(
    val rawTranscript: String,
    val matchedAccountId: String?,
    val suggestedAccountName: String,
    val suggestedAccountType: LedgerAccountType,
    val transactionType: LedgerTransactionType,
    val amountPaise: Long,
    val initialAmountRupeesText: String,
    val itemDescription: String,
    val transactionDateEpochMs: Long,
    val isBackdated: Boolean,
    val confidenceNote: String,
    val spokenConfirmationPrompt: String,
    val idempotencyKey: String
)

@Immutable
data class FeedbackBannerUi(
    val title: String,
    val body: String,
    val isWarningOrError: Boolean = false,
    val actionLabel: String? = null
)

@Immutable
enum class CloudAuthStep {
    EMAIL_ENTRY,
    OTP_VERIFICATION,
    FIRST_BIND_CONFIRMATION
}

@Immutable
enum class CloudAuthStatusKind {
    NOT_CONFIGURED,
    SIGNED_OUT,
    AUTHENTICATED_UNVERIFIED,
    AWAITING_BIND_CONFIRMATION,
    BOUND_AND_READY,
    SESSION_EXPIRED,
    MERCHANT_MISMATCH,
    MERCHANT_INACTIVE,
    AUTHORIZATION_FAILED,
    SYNC_BLOCKED
}

@Immutable
enum class CloudAuthNoticeKind {
    NONE,
    OTP_SENT,
    LEDGER_BOUND,
    SIGN_OUT_COMPLETED,
    INVALID_EMAIL,
    INVALID_OR_EXPIRED_OTP,
    OFFLINE_NETWORK,
    SESSION_EXPIRED,
    MERCHANT_MISMATCH,
    MERCHANT_INACTIVE,
    AUTHORIZATION_FAILED,
    NOT_CONFIGURED,
    GENERIC_ERROR
}

/**
 * Presentation model for Phase 3B-4 Cloud Authentication & Account Status.
 *
 * Security invariant: NEVER contains OTP codes, access tokens, refresh tokens, or service keys.
 */
@Immutable
data class CloudAccountUiState(
    val isBackendConfigured: Boolean = false,
    val statusKind: CloudAuthStatusKind = CloudAuthStatusKind.NOT_CONFIGURED,
    val isSignedIn: Boolean = false,
    val isSyncAvailable: Boolean = false,
    val isSyncBlocked: Boolean = false,
    val authenticatedEmail: String? = null,
    val isLedgerBound: Boolean = false,
    val merchantAccountStatus: String? = null,
    val formattedLastSyncTime: String? = null,
    val syncBlockedReason: String? = null,
    val step: CloudAuthStep = CloudAuthStep.EMAIL_ENTRY,
    val pendingOtpEmail: String = "",
    val pendingBindShopName: String? = null,
    val isRequestingOtp: Boolean = false,
    val isVerifyingOtp: Boolean = false,
    val isConfirmingBinding: Boolean = false,
    val isSigningOut: Boolean = false,
    val isVerifyingOwnership: Boolean = false,
    val noticeKind: CloudAuthNoticeKind = CloudAuthNoticeKind.NONE,
    val noticeDetail: String? = null,
    val isNoticeError: Boolean = false
) {
    val isBusy: Boolean
        get() = isRequestingOtp || isVerifyingOtp || isConfirmingBinding || isSigningOut || isVerifyingOwnership
}

@Immutable
sealed interface LedgerOverlayUi {
    data object None : LedgerOverlayUi
    data object AccountDirectory : LedgerOverlayUi
    data class CreateAccount(
        val prefilledName: String = "",
        val prefilledType: LedgerAccountType = LedgerAccountType.CUSTOMER
    ) : LedgerOverlayUi
    data class ManualEntry(
        val accountId: String,
        val defaultType: LedgerTransactionType
    ) : LedgerOverlayUi
    data class ConfirmVoiceProposal(
        val proposal: VoiceProposalUi
    ) : LedgerOverlayUi
    data class CorrectEntry(
        val accountId: String,
        val transaction: TransactionRecordUi
    ) : LedgerOverlayUi
    data class EditEntry(
        val accountId: String,
        val transaction: TransactionRecordUi
    ) : LedgerOverlayUi
    data class RecordPayment(
        val accountId: String,
        val transaction: TransactionRecordUi,
        val defaultPaidAtEpochMs: Long = 0L
    ) : LedgerOverlayUi
    data class UndoPayment(
        val accountId: String,
        val transaction: TransactionRecordUi,
        val payment: TransactionPaymentRecordUi
    ) : LedgerOverlayUi
    data class AuditHistory(
        val accountId: String,
        val accountName: String,
        val pageNumber: Int
    ) : LedgerOverlayUi
    data object SyncQueue : LedgerOverlayUi
    data object Settings : LedgerOverlayUi
    data object CloudAuth : LedgerOverlayUi
}

@Immutable
data class LedgerScreenUiState(
    val isLoading: Boolean = true,
    val shopName: String = "",
    val language: LedgerLanguage = LedgerLanguage.ENGLISH,
    val themeMode: LedgerThemeMode = LedgerThemeMode.LIGHT,
    val offlineVoicePacks: List<OfflineVoicePackUiState> = emptyList(),
    val isPinEnabled: Boolean = false,
    val isPinLocked: Boolean = false,
    val isVoiceResponseEnabled: Boolean = true,
    val pages: List<LedgerAccountPageUi> = emptyList(),
    val currentPageIndex: Int = 0,
    val directorySearchQuery: String = "",
    val directoryFilterType: LedgerAccountType? = null,
    val activeAuditLogs: List<LedgerAuditLogUi> = emptyList(),
    val syncQueue: List<LedgerSyncItemUi> = emptyList(),
    val pendingSyncCount: Int = 0,
    val voiceState: VoiceListeningUiState = VoiceListeningUiState.Idle,
    val feedbackBanner: FeedbackBannerUi? = null,
    val activeOverlay: LedgerOverlayUi = LedgerOverlayUi.None,
    val isDebugBuild: Boolean = false,
    val cloudSyncState: LedgerCloudSyncState = LedgerCloudSyncState.PENDING,
    val isSyncing: Boolean = false,
    val cloudAccount: CloudAccountUiState = CloudAccountUiState(),
    val commandTrayOpenRequestId: Int = 0
) {
    val currentPage: LedgerAccountPageUi?
        get() = pages.getOrNull(currentPageIndex.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
}

/**
 * Callback bridge connecting the shared Compose Multiplatform UI to the host platform ViewModel.
 */
@Immutable
data class LedgerCallbacks(
    val onSelectPage: (Int) -> Unit = {},
    val onJumpToAccount: (String) -> Unit = {},
    val onSelectLanguage: (LedgerLanguage) -> Unit = {},
    val onSelectThemeMode: (LedgerThemeMode) -> Unit = {},
    val onDownloadOfflineVoicePack: (LedgerLanguage) -> Unit = {},
    val onDeleteOfflineVoicePack: (LedgerLanguage) -> Unit = {},
    val onToggleVoiceResponse: (Boolean) -> Unit = {},
    val onOpenOverlay: (LedgerOverlayUi) -> Unit = {},
    val onCloseOverlay: () -> Unit = {},
    val onDismissBanner: () -> Unit = {},
    val onBannerAction: () -> Unit = {},
    val onDirectorySearchChange: (String) -> Unit = {},
    val onDirectoryFilterChange: (LedgerAccountType?) -> Unit = {},
    val onMicTap: () -> Unit = {},
    val onSubmitVoiceText: (String) -> Unit = {},
    val onConfirmVoiceProposal: (
        selectedAccountId: String?,
        newAccountName: String,
        newAccountType: LedgerAccountType,
        transactionType: LedgerTransactionType,
        amountPaise: Long,
        itemDescription: String,
        transactionDateEpochMs: Long,
        isBackdated: Boolean,
        idempotencyKey: String,
        voiceTranscript: String
    ) -> Unit = { _, _, _, _, _, _, _, _, _, _ -> },
    val onConfirmManualTransaction: (
        accountId: String,
        transactionType: LedgerTransactionType,
        amountPaise: Long,
        itemDescription: String,
        isBackdatedYesterday: Boolean
    ) -> Unit = { _, _, _, _, _ -> },
    val onCreateAccount: (
        name: String,
        phone: String,
        type: LedgerAccountType,
        openingBalanceRupees: String,
        notes: String
    ) -> Unit = { _, _, _, _, _ -> },
    val onSubmitCorrection: (
        originalTransactionId: String,
        newType: LedgerTransactionType,
        newAmountRupees: String,
        newDescription: String,
        reason: String
    ) -> Unit = { _, _, _, _, _ -> },
    val onEditTransaction: (
        transactionId: String,
        newType: LedgerTransactionType,
        newAmountPaise: Long,
        newDescription: String,
        newDateEpochMs: Long,
        editReason: String
    ) -> Unit = { _, _, _, _, _, _ -> },
    val onRecordUdhaarPayment: (
        udhaarTransactionId: String,
        amountPaise: Long,
        paidAtEpochMs: Long,
        note: String
    ) -> Unit = { _, _, _, _ -> },
    val onUndoUdhaarPayment: (
        paymentId: String,
        undoReason: String
    ) -> Unit = { _, _ -> },
    val onTriggerSyncNow: () -> Unit = {},
    val onSaveMerchantSettings: (newPin: String, shopName: String) -> Unit = { _, _ -> },
    val onDisablePin: () -> Unit = {},
    val onLockNow: () -> Unit = {},
    val onUnlockWithPin: (enteredPin: String, onError: (String) -> Unit) -> Unit = { _, _ -> },
    val onLoadDevDemoData: () -> Unit = {},
    val onOpenCloudAuth: () -> Unit = {},
    val onRequestCloudOtp: (email: String) -> Unit = {},
    val onVerifyCloudOtp: (otpCode: String) -> Unit = {},
    val onEditCloudAuthEmail: () -> Unit = {},
    val onConfirmFirstTimeBinding: () -> Unit = {},
    val onCancelFirstTimeBinding: () -> Unit = {},
    val onRetryCloudVerification: () -> Unit = {},
    val onSignOutCloud: () -> Unit = {},
    val onDismissCloudAuthNotice: () -> Unit = {}
)
