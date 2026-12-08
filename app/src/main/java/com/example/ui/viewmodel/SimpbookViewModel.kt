package com.example.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.core.data.security.MerchantSecurityController
import com.example.core.data.sync.CloudAuthManager
import com.example.core.platform.speech.MicrophonePermissionDenialOutcome
import com.example.core.platform.speech.OfflineVoicePackInfo
import com.example.core.platform.speech.SpeechController
import com.example.core.platform.speech.SpeechErrorKind
import com.example.core.platform.speech.SpeechListenState
import com.example.ui.adapter.toShared
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountBalanceSummary
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.AppThemeMode
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.SyncStatus
import com.shivapeddi.simpbook.core.domain.model.TransactionPayment
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import com.shivapeddi.simpbook.core.domain.repository.LedgerRepository
import com.shivapeddi.simpbook.core.domain.security.PinVerificationResult
import com.shivapeddi.simpbook.core.data.sync.SupabaseAuthClient
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthError
import com.shivapeddi.simpbook.core.domain.sync.CloudAuthException
import com.shivapeddi.simpbook.core.domain.sync.MerchantAccountStatus
import com.shivapeddi.simpbook.core.domain.sync.MerchantOwnershipState
import com.shivapeddi.simpbook.core.domain.sync.SyncFailureReason
import com.shivapeddi.simpbook.core.domain.sync.SyncMetadata
import com.shivapeddi.simpbook.core.domain.sync.SyncPullSummary
import com.shivapeddi.simpbook.core.domain.sync.SyncTriggerMode
import com.shivapeddi.simpbook.core.domain.voice.VoiceIntentInterpreter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Overlay modal states for Simpbook so the single-page notebook experience remains uncluttered.
 */
sealed interface NotebookOverlay {
    data object None : NotebookOverlay
    data object IndexDirectory : NotebookOverlay
    data class CreateAccount(
        val prefilledName: String = "",
        val prefilledType: AccountType = AccountType.CUSTOMER
    ) : NotebookOverlay
    data class ManualEntry(
        val account: LedgerAccount,
        val defaultType: TransactionType
    ) : NotebookOverlay
    data class ConfirmVoiceProposal(
        val proposal: VoiceInterpretationResult.TransactionProposal,
        val resolvedAccount: LedgerAccount?,
        val idempotencyKey: String
    ) : NotebookOverlay
    data class CorrectEntry(
        val account: LedgerAccount,
        val originalTransaction: LedgerTransaction
    ) : NotebookOverlay
    data class EditEntry(
        val account: LedgerAccount,
        val transaction: LedgerTransaction
    ) : NotebookOverlay
    data class RecordPayment(
        val account: LedgerAccount,
        val udhaarTransaction: LedgerTransaction,
        val defaultPaidAtEpochMs: Long = System.currentTimeMillis()
    ) : NotebookOverlay
    data class UndoPayment(
        val account: LedgerAccount,
        val udhaarTransaction: LedgerTransaction,
        val payment: TransactionPayment
    ) : NotebookOverlay
    data class AuditHistorySheet(
        val account: LedgerAccount
    ) : NotebookOverlay
    data object SyncAndBackupSheet : NotebookOverlay
    data object PinSettingsSheet : NotebookOverlay
    data object CloudAuthSheet : NotebookOverlay
}

enum class CloudAuthFlowStep {
    EMAIL_ENTRY,
    OTP_VERIFICATION,
    FIRST_BIND_CONFIRMATION
}

enum class CloudAuthNoticeType {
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
 * Transient Cloud Authentication flow state owned by [SimpbookViewModel].
 *
 * Security invariant: NEVER stores OTP digits, access tokens, or refresh tokens.
 */
data class CloudAuthFlowState(
    val step: CloudAuthFlowStep = CloudAuthFlowStep.EMAIL_ENTRY,
    val pendingEmail: String = "",
    val isRequestingOtp: Boolean = false,
    val isVerifyingOtp: Boolean = false,
    val isConfirmingBinding: Boolean = false,
    val isSigningOut: Boolean = false,
    val isVerifyingOwnership: Boolean = false,
    val noticeType: CloudAuthNoticeType = CloudAuthNoticeType.NONE,
    val noticeDetail: String? = null,
    val isNoticeError: Boolean = false
)

enum class BannerActionType {
    NONE,
    OPEN_APP_SETTINGS,
    OPEN_LEDGER_SETTINGS
}

/**
 * Feedback banner shown at the top of the notebook page for spoken/text confirmations,
 * balance inquiry replies, or clarification questions.
 */
data class AssistantBannerMessage(
    val title: String,
    val body: String,
    val isClarificationOrError: Boolean = false,
    val actionLabel: String? = null,
    val actionType: BannerActionType = BannerActionType.NONE
)

data class SimpbookUiState(
    val isLoading: Boolean = true,
    val shopName: String = "Sri Lakshmi Kirana & General Store",
    val language: AppLanguage = AppLanguage.ENGLISH,
    val themeMode: AppThemeMode = AppThemeMode.LIGHT,
    val offlineVoicePacks: Map<AppLanguage, OfflineVoicePackInfo> = emptyMap(),
    val isPinEnabled: Boolean = false,
    val isPinLocked: Boolean = false,
    val isVoiceResponseEnabled: Boolean = true,
    val hasRequestedMicPermission: Boolean = false,
    val commandTrayOpenRequestId: Int = 0,
    val accounts: List<LedgerAccount> = emptyList(),
    val currentPageIndex: Int = 0,
    val transactionsByAccount: Map<String, List<LedgerTransaction>> = emptyMap(),
    val paymentsByTransaction: Map<String, List<TransactionPayment>> = emptyMap(),
    val balancesByAccount: Map<String, AccountBalanceSummary> = emptyMap(),
    val runningBalancesByAccount: Map<String, Map<String, Long>> = emptyMap(),
    val syncQueue: List<SyncQueueEntry> = emptyList(),
    val activeAccountAuditLogs: List<AuditLogEntry> = emptyList(),
    val speechListenState: SpeechListenState = SpeechListenState.Idle,
    val isInterpretingVoice: Boolean = false,
    val assistantBanner: AssistantBannerMessage? = null,
    val activeOverlay: NotebookOverlay = NotebookOverlay.None,
    val searchQuery: String = "",
    val filterAccountType: AccountType? = null,
    val isDebugBuild: Boolean = false,
    val isSyncing: Boolean = false,
    val isCloudOffline: Boolean = false,
    val isCloudSyncConfigured: Boolean = false,
    val hasVerifiedCloudSyncEvidence: Boolean = false,
    val syncMetadata: SyncMetadata = SyncMetadata(),
    val cloudOwnershipState: MerchantOwnershipState = MerchantOwnershipState.Unauthenticated,
    val cloudAuthFlow: CloudAuthFlowState = CloudAuthFlowState()
) {
    val currentAccount: LedgerAccount?
        get() = accounts.getOrNull(currentPageIndex.coerceIn(0, (accounts.size - 1).coerceAtLeast(0)))

    val currentAccountTransactions: List<LedgerTransaction>
        get() = currentAccount?.let { transactionsByAccount[it.id].orEmpty() }.orEmpty()

    val currentAccountBalance: AccountBalanceSummary?
        get() = currentAccount?.let { balancesByAccount[it.id] }

    val currentRunningBalances: Map<String, Long>
        get() = currentAccount?.let { runningBalancesByAccount[it.id].orEmpty() }.orEmpty()

    val pendingSyncCount: Int
        get() = syncQueue.count { it.status.name != "SYNCED" }
}

class SimpbookViewModel(
    private val repository: LedgerRepository,
    private val voiceInterpreter: VoiceIntentInterpreter,
    private val speechService: SpeechController,
    private val securityManager: MerchantSecurityController,
    private val isDebugBuild: Boolean = BuildConfig.DEBUG,
    private val cloudAuthManager: CloudAuthManager? = null,
    private val onCloseCloudRuntime: () -> Unit = {}
) : ViewModel() {

    val isCloudSyncConfigured: Boolean = cloudAuthManager != null

    val cloudOwnershipState: StateFlow<MerchantOwnershipState> =
        cloudAuthManager?.ownershipState
            ?: MutableStateFlow<MerchantOwnershipState>(MerchantOwnershipState.Unauthenticated).asStateFlow()

    private val _currentPageIndex = MutableStateFlow(0)
    private val _isPinUnlockedThisSession = MutableStateFlow(false)
    private val _isInterpretingVoice = MutableStateFlow(false)
    private val _assistantBanner = MutableStateFlow<AssistantBannerMessage?>(null)
    private val _activeOverlay = MutableStateFlow<NotebookOverlay>(NotebookOverlay.None)
    private val _searchQuery = MutableStateFlow("")
    private val _filterAccountType = MutableStateFlow<AccountType?>(null)
    private val _isSyncing = MutableStateFlow(false)
    private val _isCloudOffline = MutableStateFlow(false)
    private val _cloudAuthFlow = MutableStateFlow(CloudAuthFlowState())
    private val _commandTrayOpenRequestId = MutableStateFlow(0)
    private var voiceInterpretationJob: Job? = null
    private var voiceInterpretationSeq: Long = 0L
    private var manualSyncJob: Job? = null
    private var signOutJob: Job? = null
    private var otpRequestJob: Job? = null
    private var otpVerifyJob: Job? = null
    private var bindingConfirmJob: Job? = null
    private var ownershipVerifyJob: Job? = null

    private data class LedgerCoreSnapshot(
        val accounts: List<LedgerAccount>,
        val allTransactions: List<LedgerTransaction>,
        val allPayments: List<TransactionPayment>,
        val syncQueue: List<SyncQueueEntry>,
        val syncMetadata: SyncMetadata
    )

    private data class SyncSignalsSnapshot(
        val isSyncing: Boolean,
        val isCloudOffline: Boolean,
        val ownershipState: MerchantOwnershipState,
        val cloudAuthFlow: CloudAuthFlowState,
        val commandTrayOpenRequestId: Int
    )

    private data class MerchantPrefsSnapshot(
        val language: AppLanguage,
        val shopName: String,
        val isPinEnabled: Boolean,
        val isVoiceResponseEnabled: Boolean,
        val hasRequestedMicPermission: Boolean,
        val themeMode: AppThemeMode,
        val offlineVoicePacks: Map<AppLanguage, OfflineVoicePackInfo>
    )

    private val ledgerCoreFlow = combine(
        repository.observeAllAccounts(),
        repository.observeAllTransactions(),
        repository.observeAllTransactionPayments(),
        repository.observeSyncQueue(),
        repository.observeSyncMetadata()
    ) { accounts, transactions, payments, syncQueue, syncMetadata ->
        LedgerCoreSnapshot(accounts, transactions, payments, syncQueue, syncMetadata)
    }

    private val syncSignalsFlow = combine(
        _isSyncing,
        _isCloudOffline,
        cloudOwnershipState,
        _cloudAuthFlow,
        _commandTrayOpenRequestId
    ) { syncing, offline, ownership, authFlow, commandTrayReqId ->
        SyncSignalsSnapshot(syncing, offline, ownership, authFlow, commandTrayReqId)
    }

    private val merchantPrefsFlow = combine(
        securityManager.selectedLanguageFlow,
        securityManager.shopNameFlow,
        securityManager.isPinEnabledFlow,
        securityManager.isVoiceResponseEnabledFlow,
        securityManager.hasRequestedMicPermissionFlow,
        securityManager.themeModeFlow,
        speechService.offlinePackStates
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        MerchantPrefsSnapshot(
            language = values[0] as AppLanguage,
            shopName = values[1] as String,
            isPinEnabled = values[2] as Boolean,
            isVoiceResponseEnabled = values[3] as Boolean,
            hasRequestedMicPermission = values[4] as Boolean,
            themeMode = values[5] as AppThemeMode,
            offlineVoicePacks = values[6] as Map<AppLanguage, OfflineVoicePackInfo>
        )
    }

    /**
     * Declarative, lifecycle-bound audit log stream derived from [_activeOverlay].
     * Guarantees at most one upstream Room collector while [NotebookOverlay.AuditHistorySheet] is open,
     * immediately cancels the previous collector on account switch or overlay dismissal,
     * and pauses automatically when UI stops collecting.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val activeAuditLogsFlow: Flow<List<AuditLogEntry>> = _activeOverlay
        .map { overlay -> (overlay as? NotebookOverlay.AuditHistorySheet)?.account?.id }
        .distinctUntilChanged()
        .flatMapLatest { accountId ->
            if (accountId == null) {
                flowOf(emptyList())
            } else {
                repository.observeAuditLogsForAccount(accountId)
            }
        }

    val uiState: StateFlow<SimpbookUiState> = combine(
        ledgerCoreFlow,
        merchantPrefsFlow,
        _currentPageIndex,
        _isPinUnlockedThisSession,
        speechService.listenState,
        _isInterpretingVoice,
        _assistantBanner,
        _activeOverlay,
        _searchQuery,
        _filterAccountType,
        activeAuditLogsFlow,
        syncSignalsFlow
    ) { values ->
        val core = values[0] as LedgerCoreSnapshot
        val prefs = values[1] as MerchantPrefsSnapshot
        val rawPageIndex = values[2] as Int
        val pinUnlocked = values[3] as Boolean
        val speechState = values[4] as SpeechListenState
        val isInterpreting = values[5] as Boolean
        val banner = values[6] as AssistantBannerMessage?
        val overlay = values[7] as NotebookOverlay
        val search = values[8] as String
        val filterType = values[9] as AccountType?
        @Suppress("UNCHECKED_CAST")
        val auditLogs = values[10] as List<AuditLogEntry>
        val syncSignals = values[11] as SyncSignalsSnapshot

        val groupedTx = core.allTransactions.groupBy { it.accountId }
        val paymentsByAccount = core.allPayments.groupBy { it.accountId }
        val paymentsByTransaction = core.allPayments.groupBy { it.udhaarTransactionId }
        val balancesMap = LinkedHashMap<String, AccountBalanceSummary>(core.accounts.size)
        val runningBalancesMap = LinkedHashMap<String, Map<String, Long>>(core.accounts.size)

        for (account in core.accounts) {
            val accountTxs = FinancialCalculator.sortChronological(groupedTx[account.id].orEmpty())
            val accountPayments = paymentsByAccount[account.id].orEmpty()
            balancesMap[account.id] = FinancialCalculator.calculateAccountBalance(
                account = account,
                transactions = accountTxs,
                udhaarPayments = accountPayments
            )
            runningBalancesMap[account.id] = FinancialCalculator.calculateRunningBalances(
                openingBalancePaise = account.openingBalancePaise,
                chronologicalTransactions = accountTxs,
                udhaarPayments = accountPayments
            )
        }

        val isOwnershipBlockingSync = syncSignals.ownershipState is MerchantOwnershipState.MerchantMismatch ||
            syncSignals.ownershipState is MerchantOwnershipState.RequiresFirstBindConfirmation ||
            (syncSignals.ownershipState is MerchantOwnershipState.VerifiedMatch && !syncSignals.ownershipState.isSyncAllowed)
        val isAuthErrorBlockingSync = syncSignals.cloudAuthFlow.noticeType == CloudAuthNoticeType.SESSION_EXPIRED ||
            syncSignals.cloudAuthFlow.noticeType == CloudAuthNoticeType.MERCHANT_MISMATCH ||
            syncSignals.cloudAuthFlow.noticeType == CloudAuthNoticeType.MERCHANT_INACTIVE ||
            syncSignals.cloudAuthFlow.noticeType == CloudAuthNoticeType.AUTHORIZATION_FAILED
        val isSyncNotBlocked = core.syncMetadata.syncBlockedReason.isNullOrBlank() &&
            !isOwnershipBlockingSync &&
            !isAuthErrorBlockingSync
        val hasPositiveQueueEvidence = core.syncQueue.isNotEmpty() &&
            core.syncQueue.all { it.status == SyncStatus.SYNCED && !it.serverReceiptId.isNullOrBlank() }
        val hasPositiveMetadataEvidence = core.syncMetadata.linkedMerchantId != null &&
            (core.syncMetadata.lastPullSyncSeq > 0L ||
                core.syncMetadata.lastPullEpochMs != null ||
                core.syncMetadata.lastPushEpochMs != null)
        val verifiedSyncEvidence = isCloudSyncConfigured &&
            isSyncNotBlocked &&
            (hasPositiveQueueEvidence || hasPositiveMetadataEvidence)

        val safeIndex = if (core.accounts.isEmpty()) 0 else rawPageIndex.coerceIn(0, core.accounts.size - 1)

        SimpbookUiState(
            isLoading = false,
            shopName = prefs.shopName,
            language = prefs.language,
            themeMode = prefs.themeMode,
            offlineVoicePacks = prefs.offlineVoicePacks,
            isPinEnabled = prefs.isPinEnabled,
            isPinLocked = prefs.isPinEnabled && !pinUnlocked,
            isVoiceResponseEnabled = prefs.isVoiceResponseEnabled,
            hasRequestedMicPermission = prefs.hasRequestedMicPermission,
            commandTrayOpenRequestId = syncSignals.commandTrayOpenRequestId,
            accounts = core.accounts,
            currentPageIndex = safeIndex,
            transactionsByAccount = groupedTx,
            paymentsByTransaction = paymentsByTransaction,
            balancesByAccount = balancesMap,
            runningBalancesByAccount = runningBalancesMap,
            syncQueue = core.syncQueue,
            activeAccountAuditLogs = auditLogs,
            speechListenState = speechState,
            isInterpretingVoice = isInterpreting,
            assistantBanner = banner,
            activeOverlay = overlay,
            searchQuery = search,
            filterAccountType = filterType,
            isDebugBuild = isDebugBuild,
            isSyncing = syncSignals.isSyncing,
            isCloudOffline = syncSignals.isCloudOffline,
            isCloudSyncConfigured = isCloudSyncConfigured,
            hasVerifiedCloudSyncEvidence = verifiedSyncEvidence,
            syncMetadata = core.syncMetadata,
            cloudOwnershipState = syncSignals.ownershipState,
            cloudAuthFlow = syncSignals.cloudAuthFlow
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SimpbookUiState(
            isDebugBuild = isDebugBuild,
            themeMode = securityManager.getCachedInitialThemeMode()
        )
    )

    init {
        // Fresh installations intentionally start with an empty ledger (zero automatic demo seeding).
        // Automatically observe completed speech recognition transcripts
        viewModelScope.launch {
            speechService.listenState.collect { state ->
                when (state) {
                    is SpeechListenState.Completed -> {
                        speechService.resetState()
                        interpretSpokenOrTypedCommand(state.finalText)
                    }
                    is SpeechListenState.Error -> {
                        handleSpeechRecognitionError(state)
                    }
                    else -> {}
                }
            }
        }

        // Restore any persisted cloud session and observe merchant ownership changes safely.
        // Never triggers destructive local changes; mismatched sessions simply block cloud sync.
        if (cloudAuthManager != null) {
            viewModelScope.launch {
                cloudAuthManager.restoreSession()
            }
            viewModelScope.launch {
                cloudAuthManager.ownershipState.collect { ownership ->
                    if (ownership is MerchantOwnershipState.MerchantMismatch) {
                        _assistantBanner.value = AssistantBannerMessage(
                            title = "Cloud Sync Blocked — Account Mismatch",
                            body = "This ledger is linked to another merchant account. Local records are safe and unchanged; sign in with the linked account to sync.",
                            isClarificationOrError = true
                        )
                    }
                }
            }
        }
    }

    fun selectPage(index: Int) {
        val total = uiState.value.accounts.size
        if (total == 0) return
        _currentPageIndex.value = index.coerceIn(0, total - 1)
    }

    fun jumpToAccount(accountId: String) {
        val idx = uiState.value.accounts.indexOfFirst { it.id == accountId }
        if (idx >= 0) {
            _currentPageIndex.value = idx
            _activeOverlay.value = NotebookOverlay.None
        }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch {
            securityManager.setLanguage(language)
            speechService.setTtsLanguage(language)
        }
    }

    fun setVoiceResponseEnabled(enabled: Boolean) {
        viewModelScope.launch {
            securityManager.setVoiceResponseEnabled(enabled)
        }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            securityManager.setThemeMode(mode)
        }
    }

    fun downloadOfflineVoicePack(language: AppLanguage) {
        viewModelScope.launch {
            val activeLang = uiState.value.language.toShared()
            val result = speechService.downloadOfflineVoicePack(language)
            result.fold(
                onSuccess = {
                    _assistantBanner.value = AssistantBannerMessage(
                        title = LedgerStrings.voicePackReadyBannerTitle(
                            languageDisplayName = language.displayName,
                            language = activeLang
                        ),
                        body = LedgerStrings.voicePackReadyBannerBody(
                            languageNativeName = language.nativeName,
                            language = activeLang
                        ),
                        isClarificationOrError = false
                    )
                },
                onFailure = { err ->
                    _assistantBanner.value = AssistantBannerMessage(
                        title = LedgerStrings.voicePackDownloadFailedBannerTitle(activeLang),
                        body = if (activeLang == LedgerLanguage.ENGLISH) {
                            err.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: LedgerStrings.voicePackDownloadFailedFallbackBody(activeLang)
                        } else {
                            LedgerStrings.voicePackDownloadFailedFallbackBody(activeLang)
                        },
                        isClarificationOrError = true
                    )
                }
            )
        }
    }

    fun deleteOfflineVoicePack(language: AppLanguage) {
        viewModelScope.launch {
            val activeLang = uiState.value.language.toShared()
            val result = speechService.deleteOfflineVoicePack(language)
            result.onFailure { err ->
                _assistantBanner.value = AssistantBannerMessage(
                    title = LedgerStrings.voicePackRemoveFailedBannerTitle(activeLang),
                    body = if (activeLang == LedgerLanguage.ENGLISH) {
                        err.localizedMessage?.takeIf { it.isNotBlank() }
                            ?: LedgerStrings.voicePackRemoveFailedFallbackBody(activeLang)
                    } else {
                        LedgerStrings.voicePackRemoveFailedFallbackBody(activeLang)
                    },
                    isClarificationOrError = true
                )
            }
        }
    }

    fun openOverlay(overlay: NotebookOverlay) {
        // Clear stale banners from prior actions so newly opened modals never display outdated notices.
        _assistantBanner.value = null
        _activeOverlay.value = overlay
    }

    fun closeOverlay() {
        _activeOverlay.value = NotebookOverlay.None
    }

    fun dismissBanner() {
        _assistantBanner.value = null
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun updateAccountTypeFilter(type: AccountType?) {
        _filterAccountType.value = type
    }

    fun startMicrophoneListening() {
        _assistantBanner.value = null
        speechService.startListening(uiState.value.language)
    }

    fun stopMicrophoneListening() {
        speechService.stopListening()
    }

    /**
     * Persists that the runtime `RECORD_AUDIO` permission request has completed at least once.
     * Must be invoked ONLY after the Android permission callback returns so interrupted dialogs
     * are never misclassified as previous denials.
     */
    fun markMicPermissionRequested() {
        viewModelScope.launch {
            securityManager.markMicPermissionRequested()
        }
    }

    /**
     * Displays clear localized microphone permission guidance for first-time denial,
     * repeated denial, or permanent denial, attaches an Open Settings action when manual
     * recovery is needed, and automatically opens the offline command tray so typed commands
     * and manual entry remain immediately usable.
     */
    fun onMicrophonePermissionDenied(outcome: MicrophonePermissionDenialOutcome) {
        val lang = uiState.value.language.toShared()
        val (body, actionLabel) = when (outcome) {
            MicrophonePermissionDenialOutcome.FIRST_TIME_DENIAL ->
                LedgerStrings.micPermissionFirstDenialBody(lang) to null
            MicrophonePermissionDenialOutcome.REPEATED_DENIAL ->
                LedgerStrings.micPermissionRepeatedDenialBody(lang) to LedgerStrings.openSettingsLabel(lang)
            MicrophonePermissionDenialOutcome.PERMANENTLY_DENIED ->
                LedgerStrings.micPermissionPermanentDenialBody(lang) to LedgerStrings.openSettingsLabel(lang)
        }
        _assistantBanner.value = AssistantBannerMessage(
            title = LedgerStrings.micPermissionTitle(lang),
            body = body,
            isClarificationOrError = true,
            actionLabel = actionLabel,
            actionType = if (actionLabel != null) BannerActionType.OPEN_APP_SETTINGS else BannerActionType.NONE
        )
        _commandTrayOpenRequestId.value += 1
    }

    private fun handleSpeechRecognitionError(error: SpeechListenState.Error) {
        val lang = uiState.value.language.toShared()
        var shouldOpenCommandTray = false
        val banner = when (error.kind) {
            SpeechErrorKind.OFFLINE_OR_SERVICE_UNAVAILABLE -> {
                shouldOpenCommandTray = true
                AssistantBannerMessage(
                    title = LedgerStrings.speechOfflineTitle(lang),
                    body = LedgerStrings.speechOfflineBody(lang),
                    isClarificationOrError = true
                )
            }
            SpeechErrorKind.LANGUAGE_UNAVAILABLE -> {
                shouldOpenCommandTray = true
                AssistantBannerMessage(
                    title = LedgerStrings.speechLanguageUnavailableTitle(lang),
                    body = error.reason.ifBlank { LedgerStrings.speechLanguageUnavailableBody(lang) },
                    isClarificationOrError = true,
                    actionLabel = LedgerStrings.downloadVoicePackBannerAction(lang),
                    actionType = BannerActionType.OPEN_LEDGER_SETTINGS
                )
            }
            SpeechErrorKind.SERVICE_UNAVAILABLE -> {
                shouldOpenCommandTray = true
                AssistantBannerMessage(
                    title = LedgerStrings.speechServiceUnavailableTitle(lang),
                    body = LedgerStrings.speechServiceUnavailableBody(lang),
                    isClarificationOrError = true
                )
            }
            SpeechErrorKind.PERMISSION_DENIED -> {
                shouldOpenCommandTray = true
                AssistantBannerMessage(
                    title = LedgerStrings.micPermissionTitle(lang),
                    body = LedgerStrings.micPermissionPermanentDenialBody(lang),
                    isClarificationOrError = true,
                    actionLabel = LedgerStrings.openSettingsLabel(lang),
                    actionType = BannerActionType.OPEN_APP_SETTINGS
                )
            }
            SpeechErrorKind.NO_MATCH -> AssistantBannerMessage(
                title = LedgerStrings.speechRecognitionInfoTitle(lang),
                body = LedgerStrings.speechNoMatchBody(lang),
                isClarificationOrError = true
            )
            SpeechErrorKind.SPEECH_TIMEOUT -> AssistantBannerMessage(
                title = LedgerStrings.speechRecognitionInfoTitle(lang),
                body = LedgerStrings.speechTimeoutBody(lang),
                isClarificationOrError = true
            )
            SpeechErrorKind.AUDIO_OR_BUSY -> AssistantBannerMessage(
                title = LedgerStrings.speechRecognitionInfoTitle(lang),
                body = LedgerStrings.speechBusyBody(lang),
                isClarificationOrError = true
            )
            SpeechErrorKind.UNKNOWN -> {
                shouldOpenCommandTray = true
                AssistantBannerMessage(
                    title = LedgerStrings.speechRecognitionInfoTitle(lang),
                    body = LedgerStrings.speechGenericErrorBody(error.errorCode, lang),
                    isClarificationOrError = true
                )
            }
        }
        _assistantBanner.value = banner
        if (shouldOpenCommandTray) {
            _commandTrayOpenRequestId.value += 1
        }
    }

    /**
     * Runs the voice or text command through [GeminiVoiceInterpreter] (with offline fallback)
     * and presents either:
     * 1. A mandatory transaction confirmation sheet ([NotebookOverlay.ConfirmVoiceProposal]),
     * 2. A deterministic balance inquiry answer calculated by [FinancialCalculator], or
     * 3. A clarification prompt if the command is ambiguous.
     */
    fun interpretSpokenOrTypedCommand(transcript: String) {
        val trimmed = transcript.trim()
        if (trimmed.isEmpty()) return

        voiceInterpretationJob?.cancel()
        val requestSeq = ++voiceInterpretationSeq
        voiceInterpretationJob = viewModelScope.launch {
            _isInterpretingVoice.value = true
            _assistantBanner.value = null
            try {
                val state = uiState.value
                val interpretation = voiceInterpreter.interpretVoiceCommand(
                    transcript = trimmed,
                    existingAccounts = state.accounts,
                    currentAccount = state.currentAccount,
                    language = state.language
                )

                when (interpretation) {
                    is VoiceInterpretationResult.TransactionProposal -> {
                        // Navigate to the matched account page if found so the user sees the page behind the preview
                        interpretation.matchedAccount?.let { matched ->
                            val idx = state.accounts.indexOfFirst { it.id == matched.id }
                            if (idx >= 0) {
                                _currentPageIndex.value = idx
                            }
                        }

                        _activeOverlay.value = NotebookOverlay.ConfirmVoiceProposal(
                            proposal = interpretation,
                            resolvedAccount = interpretation.matchedAccount,
                            idempotencyKey = "voice_tx_${UUID.randomUUID()}"
                        )

                        speechService.speakConfirmation(
                            message = interpretation.spokenConfirmationPrompt,
                            language = state.language,
                            enabled = state.isVoiceResponseEnabled
                        )
                    }

                    is VoiceInterpretationResult.BalanceInquiry -> {
                        val matched = interpretation.matchedAccount
                        if (matched != null) {
                            val idx = state.accounts.indexOfFirst { it.id == matched.id }
                            if (idx >= 0) _currentPageIndex.value = idx

                            val summary = state.balancesByAccount[matched.id]
                                ?: FinancialCalculator.calculateAccountBalance(
                                    account = matched,
                                    transactions = state.transactionsByAccount[matched.id].orEmpty(),
                                    udhaarPayments = state.paymentsByTransaction.values.flatten()
                                )
                            val formattedNet = FinancialCalculator.formatPaiseToInr(kotlin.math.abs(summary.netBalancePaise))
                            val statusText = summary.statusLabel(state.language)

                            val replyMessage = when (state.language) {
                                AppLanguage.ENGLISH -> "${matched.name} (Page #${matched.pageNumber}): $statusText is $formattedNet."
                                AppLanguage.HINDI -> "${matched.name} (पन्ना #${matched.pageNumber}): $statusText $formattedNet है।"
                                AppLanguage.TELUGU -> "${matched.name} (పేజీ #${matched.pageNumber}): $statusText $formattedNet."
                            }

                            _assistantBanner.value = AssistantBannerMessage(
                                title = "Hisaab Balance Inquiry • \"${interpretation.rawTranscript}\"",
                                body = replyMessage,
                                isClarificationOrError = false
                            )
                            speechService.speakConfirmation(
                                message = replyMessage,
                                language = state.language,
                                enabled = state.isVoiceResponseEnabled
                            )
                        } else {
                            val notFoundMsg = "Could not find a Bahi Khata page for \"${interpretation.queriedName}\". Tap + to open a new page."
                            _assistantBanner.value = AssistantBannerMessage(
                                title = "Account Not Found",
                                body = notFoundMsg,
                                isClarificationOrError = true
                            )
                            speechService.speakConfirmation(
                                message = notFoundMsg,
                                language = state.language,
                                enabled = state.isVoiceResponseEnabled
                            )
                        }
                    }

                    is VoiceInterpretationResult.ClarificationNeeded -> {
                        _assistantBanner.value = AssistantBannerMessage(
                            title = "Clarification Needed • \"${interpretation.rawTranscript}\"",
                            body = interpretation.questionToAskUser,
                            isClarificationOrError = true
                        )
                        speechService.speakConfirmation(
                            message = interpretation.questionToAskUser,
                            language = state.language,
                            enabled = state.isVoiceResponseEnabled
                        )
                    }
                }
            } finally {
                if (voiceInterpretationSeq == requestSeq) {
                    _isInterpretingVoice.value = false
                    voiceInterpretationJob = null
                }
            }
        }
    }

    /**
     * Saves a transaction ONLY after the user has explicitly reviewed and tapped "Confirm & Write in Khata".
     * If the voice command referred to a brand-new customer/supplier not yet in the notebook,
     * creates their permanent page first and then records the transaction atomically.
     */
    fun confirmAndSaveProposedTransaction(
        existingAccount: LedgerAccount?,
        newAccountName: String,
        newAccountType: AccountType,
        transactionType: TransactionType,
        amountPaise: Long,
        itemDescription: String,
        transactionDateEpochMs: Long,
        isBackdated: Boolean,
        idempotencyKey: String,
        voiceTranscript: String?
    ) {
        viewModelScope.launch {
            val state = uiState.value
            val targetAccount: LedgerAccount = existingAccount ?: run {
                val created = repository.createAccount(
                    name = newAccountName.ifBlank { "New Customer" },
                    phoneNumber = "",
                    accountType = newAccountType,
                    openingBalancePaise = 0L,
                    villageOrNotes = "Created via Voice Command"
                ).getOrElse { err ->
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Could Not Create Account",
                        body = err.localizedMessage ?: "Validation error.",
                        isClarificationOrError = true
                    )
                    return@launch
                }
                created
            }

            val result = repository.recordConfirmedTransaction(
                accountId = targetAccount.id,
                idempotencyKey = idempotencyKey,
                type = transactionType,
                amountPaise = amountPaise,
                itemDescription = itemDescription,
                transactionDateEpochMs = transactionDateEpochMs,
                isBackdated = isBackdated,
                voiceTranscript = voiceTranscript
            )

            result.fold(
                onSuccess = { savedTx ->
                    _activeOverlay.value = NotebookOverlay.None
                    val formattedAmount = FinancialCalculator.formatPaiseToInr(savedTx.amountPaise)
                    val confirmationText = when (state.language) {
                        AppLanguage.ENGLISH -> "Written in Page #${targetAccount.pageNumber} (${targetAccount.name}): ${savedTx.type.labelEn} of $formattedAmount."
                        AppLanguage.HINDI -> "पन्ना #${targetAccount.pageNumber} (${targetAccount.name}) में $formattedAmount ${savedTx.type.labelHi} लिख दिया गया।"
                        AppLanguage.TELUGU -> "పేజీ #${targetAccount.pageNumber} (${targetAccount.name})లో $formattedAmount ${savedTx.type.labelTe} రాయబడింది."
                    }
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Bahi Khata Entry Confirmed ✓",
                        body = confirmationText,
                        isClarificationOrError = false
                    )
                    speechService.speakConfirmation(
                        message = confirmationText,
                        language = state.language,
                        enabled = state.isVoiceResponseEnabled
                    )
                    // Jump to the target account page
                    val newIdx = uiState.value.accounts.indexOfFirst { it.id == targetAccount.id }
                    if (newIdx >= 0) {
                        _currentPageIndex.value = newIdx
                    }
                },
                onFailure = { err ->
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Entry Rejected",
                        body = err.localizedMessage ?: "Failed to record transaction.",
                        isClarificationOrError = true
                    )
                }
            )
        }
    }

    fun createNewAccount(
        name: String,
        phoneNumber: String,
        accountType: AccountType,
        openingBalanceRupeesInput: String,
        villageOrNotes: String
    ) {
        viewModelScope.launch {
            val openingPaise = if (openingBalanceRupeesInput.isBlank()) {
                0L
            } else {
                FinancialCalculator.parseRupeesToPaise(openingBalanceRupeesInput) ?: run {
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Invalid Opening Balance",
                        body = "Please enter a valid non-negative rupee amount (e.g., 500 or 250.50).",
                        isClarificationOrError = true
                    )
                    return@launch
                }
            }

            val result = repository.createAccount(
                name = name,
                phoneNumber = phoneNumber,
                accountType = accountType,
                openingBalancePaise = openingPaise,
                villageOrNotes = villageOrNotes
            )

            result.fold(
                onSuccess = { created ->
                    _activeOverlay.value = NotebookOverlay.None
                    val updatedList = uiState.value.accounts
                    val idx = updatedList.indexOfFirst { it.id == created.id }
                    if (idx >= 0) {
                        _currentPageIndex.value = idx
                    } else {
                        _currentPageIndex.value = updatedList.size
                    }
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "New Khata Page #${created.pageNumber} Opened",
                        body = "${created.name} (${created.accountType.labelEn}) added to your Bahi Khata.",
                        isClarificationOrError = false
                    )
                },
                onFailure = { err ->
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Could Not Create Page",
                        body = err.localizedMessage ?: "Failed to create account.",
                        isClarificationOrError = true
                    )
                }
            )
        }
    }

    fun submitTransactionCorrection(
        originalTransactionId: String,
        newType: TransactionType,
        newAmountRupeesInput: String,
        newItemDescription: String,
        correctionReason: String
    ) {
        viewModelScope.launch {
            val newAmountPaise = FinancialCalculator.parseRupeesToPaise(newAmountRupeesInput)
            if (newAmountPaise == null || newAmountPaise <= 0L) {
                _assistantBanner.value = AssistantBannerMessage(
                    title = "Invalid Correction Amount",
                    body = "Corrected amount must be greater than ₹0.",
                    isClarificationOrError = true
                )
                return@launch
            }

            val result = repository.recordTransactionCorrection(
                originalTransactionId = originalTransactionId,
                newType = newType,
                newAmountPaise = newAmountPaise,
                newItemDescription = newItemDescription,
                correctionReason = correctionReason
            )

            result.fold(
                onSuccess = { corrTx ->
                    _activeOverlay.value = NotebookOverlay.None
                    val formatted = FinancialCalculator.formatPaiseToInr(corrTx.amountPaise)
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Audit Correction Recorded ✓",
                        body = "Original entry preserved in history and replaced by corrected entry of $formatted.",
                        isClarificationOrError = false
                    )
                },
                onFailure = { err ->
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Correction Failed",
                        body = err.localizedMessage ?: "Could not save correction.",
                        isClarificationOrError = true
                    )
                }
            )
        }
    }

    fun editTransaction(
        transactionId: String,
        newType: TransactionType,
        newAmountPaise: Long,
        newItemDescription: String,
        newTransactionDateEpochMs: Long,
        editReason: String
    ) {
        viewModelScope.launch {
            val lang = uiState.value.language.toShared()
            val result = repository.editTransaction(
                transactionId = transactionId,
                newAmountPaise = newAmountPaise,
                newItemDescription = newItemDescription,
                newTransactionDateEpochMs = newTransactionDateEpochMs,
                editReason = editReason,
                newType = newType
            )
            result.fold(
                onSuccess = { updated ->
                    _activeOverlay.value = NotebookOverlay.None
                    val formatted = FinancialCalculator.formatPaiseToInr(updated.amountPaise)
                    _assistantBanner.value = AssistantBannerMessage(
                        title = LedgerStrings.entryUpdatedBannerTitle(lang),
                        body = LedgerStrings.entryUpdatedBannerBody(formatted, lang),
                        isClarificationOrError = false
                    )
                },
                onFailure = { err ->
                    _assistantBanner.value = AssistantBannerMessage(
                        title = LedgerStrings.editSaveFailedBannerTitle(lang),
                        body = if (lang == LedgerLanguage.ENGLISH) {
                            err.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: LedgerStrings.editValidationFallbackBody(lang)
                        } else {
                            LedgerStrings.editValidationFallbackBody(lang)
                        },
                        isClarificationOrError = true
                    )
                }
            )
        }
    }

    fun recordUdhaarPayment(
        udhaarTransactionId: String,
        amountPaise: Long,
        paidAtEpochMs: Long,
        note: String
    ) {
        viewModelScope.launch {
            val lang = uiState.value.language.toShared()
            val result = repository.recordUdhaarPayment(
                udhaarTransactionId = udhaarTransactionId,
                idempotencyKey = "udhaar_pay_${UUID.randomUUID()}",
                amountPaise = amountPaise,
                paidAtEpochMs = paidAtEpochMs,
                note = note
            )
            result.fold(
                onSuccess = { payment ->
                    _activeOverlay.value = NotebookOverlay.None
                    val formatted = FinancialCalculator.formatPaiseToInr(payment.amountPaise)
                    _assistantBanner.value = AssistantBannerMessage(
                        title = LedgerStrings.paymentRecordedBannerTitle(lang),
                        body = LedgerStrings.paymentRecordedBannerBody(formatted, lang),
                        isClarificationOrError = false
                    )
                },
                onFailure = { err ->
                    _assistantBanner.value = AssistantBannerMessage(
                        title = LedgerStrings.paymentRejectedBannerTitle(lang),
                        body = if (lang == LedgerLanguage.ENGLISH) {
                            err.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: LedgerStrings.paymentRejectedFallbackBody(lang)
                        } else {
                            LedgerStrings.paymentRejectedFallbackBody(lang)
                        },
                        isClarificationOrError = true
                    )
                }
            )
        }
    }

    fun undoUdhaarPayment(
        paymentId: String,
        undoReason: String
    ) {
        viewModelScope.launch {
            val lang = uiState.value.language.toShared()
            val result = repository.undoUdhaarPayment(
                paymentId = paymentId,
                undoReason = undoReason
            )
            result.fold(
                onSuccess = { undone ->
                    _activeOverlay.value = NotebookOverlay.None
                    val formatted = FinancialCalculator.formatPaiseToInr(undone.amountPaise)
                    _assistantBanner.value = AssistantBannerMessage(
                        title = LedgerStrings.paymentUndoneBannerTitle(lang),
                        body = LedgerStrings.paymentUndoneBannerBody(formatted, lang),
                        isClarificationOrError = false
                    )
                },
                onFailure = { err ->
                    _assistantBanner.value = AssistantBannerMessage(
                        title = LedgerStrings.paymentUndoFailedBannerTitle(lang),
                        body = if (lang == LedgerLanguage.ENGLISH) {
                            err.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: LedgerStrings.paymentUndoFailedFallbackBody(lang)
                        } else {
                            LedgerStrings.paymentUndoFailedFallbackBody(lang)
                        },
                        isClarificationOrError = true
                    )
                }
            )
        }
    }

    fun triggerSyncNow() {
        // Prevent duplicate/overlapping manual sync jobs (in addition to repository syncMutex).
        if (manualSyncJob?.isActive == true) {
            return
        }
        manualSyncJob = viewModelScope.launch {
            _isSyncing.value = true
            try {
                // Serialize against any in-flight sign-out so a departing session is never reused.
                signOutJob?.join()

                // If cloud sync is configured and a restored session awaits ownership verification,
                // verify merchant ownership via rpc_bootstrap_merchant before invoking push/pull RPCs.
                if (cloudAuthManager != null) {
                    if (cloudAuthManager.ownershipState.value is MerchantOwnershipState.Unauthenticated) {
                        cloudAuthManager.restoreSession()
                    }
                    if (cloudAuthManager.ownershipState.value is MerchantOwnershipState.AuthenticatedUnverified) {
                        val persistedShopName = securityManager.shopNameFlow.first()
                            .ifBlank { uiState.value.shopName }
                        val persistedLanguage = securityManager.selectedLanguageFlow.first()
                        val verifyResult = cloudAuthManager.verifyAndEvaluateMerchantOwnership(
                            shopName = persistedShopName,
                            preferredLanguage = persistedLanguage.name
                        )
                        if (verifyResult.isFailure) {
                            val err = verifyResult.exceptionOrNull()
                            val authErr = (err as? CloudAuthException)?.error
                            _isCloudOffline.value = authErr == CloudAuthError.NetworkFailure
                            when (authErr) {
                                CloudAuthError.SessionExpired,
                                CloudAuthError.CorruptedSessionCleared -> {
                                    _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                                        noticeType = CloudAuthNoticeType.SESSION_EXPIRED,
                                        noticeDetail = null,
                                        isNoticeError = true
                                    )
                                }
                                is CloudAuthError.MerchantNotActive -> {
                                    _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                                        noticeType = CloudAuthNoticeType.MERCHANT_INACTIVE,
                                        noticeDetail = authErr.status,
                                        isNoticeError = true
                                    )
                                }
                                else -> {}
                            }
                            _assistantBanner.value = when (authErr) {
                                CloudAuthError.NetworkFailure -> AssistantBannerMessage(
                                    title = "Offline — Saved Locally",
                                    body = "No network connection to verify cloud sync. All ledger records remain safely saved locally.",
                                    isClarificationOrError = true
                                )
                                CloudAuthError.SessionExpired,
                                CloudAuthError.CorruptedSessionCleared -> AssistantBannerMessage(
                                    title = "Cloud Sign-In Required",
                                    body = "Your cloud sync session expired. Sign in again to upload pending records; local ledger data is safe.",
                                    isClarificationOrError = true
                                )
                                is CloudAuthError.MerchantNotActive -> AssistantBannerMessage(
                                    title = "Merchant Account Inactive",
                                    body = "Cloud sync is paused because the merchant account is not active (${authErr.status}). Local records remain safe.",
                                    isClarificationOrError = true
                                )
                                else -> AssistantBannerMessage(
                                    title = "Cloud Verification Failed",
                                    body = err?.localizedMessage
                                        ?: "Could not verify cloud merchant ownership. Local ledger records remain safely queued.",
                                    isClarificationOrError = true
                                )
                            }
                            return@launch
                        }
                    }
                }

                val pushResult = repository.syncPendingQueue(SyncTriggerMode.MANUAL)
                val pushSummary = pushResult.getOrElse { err ->
                    _isCloudOffline.value = false
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Sync Queued for Retry",
                        body = err.localizedMessage ?: "Records remain safely saved locally for retry.",
                        isClarificationOrError = true
                    )
                    return@launch
                }

                val shouldPull = pushSummary.backendConfigured &&
                    !pushSummary.isOffline &&
                    !pushSummary.ownershipBlocked &&
                    repository.isPullSyncConfigured

                val pullSummary: SyncPullSummary? = if (shouldPull) {
                    repository.pullCloudUpdates().getOrElse { err ->
                        _isCloudOffline.value = false
                        _assistantBanner.value = AssistantBannerMessage(
                            title = "Cloud Pull Failed — Retry Queued",
                            body = err.localizedMessage ?: "Cloud pull could not be applied cleanly; local records remain safe.",
                            isClarificationOrError = true
                        )
                        return@launch
                    }
                } else {
                    null
                }

                val offlineNow = pushSummary.isOffline || (pullSummary?.isOffline == true)
                _isCloudOffline.value = offlineNow

                val syncFailureReason = pullSummary?.lastFailureReason ?: pushSummary.lastFailureReason
                when (syncFailureReason) {
                    SyncFailureReason.AUTHENTICATION_REQUIRED -> {
                        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                            noticeType = CloudAuthNoticeType.SESSION_EXPIRED,
                            noticeDetail = null,
                            isNoticeError = true
                        )
                    }
                    SyncFailureReason.AUTHORIZATION_FORBIDDEN -> {
                        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                            noticeType = CloudAuthNoticeType.AUTHORIZATION_FAILED,
                            noticeDetail = null,
                            isNoticeError = true
                        )
                    }
                    SyncFailureReason.MERCHANT_NOT_ACTIVE -> {
                        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                            noticeType = CloudAuthNoticeType.MERCHANT_INACTIVE,
                            noticeDetail = null,
                            isNoticeError = true
                        )
                    }
                    null -> {
                        if (!offlineNow && !pushSummary.ownershipBlocked && pullSummary?.ownershipBlocked != true) {
                            val currentNotice = _cloudAuthFlow.value.noticeType
                            if (currentNotice == CloudAuthNoticeType.SESSION_EXPIRED ||
                                currentNotice == CloudAuthNoticeType.AUTHORIZATION_FAILED ||
                                currentNotice == CloudAuthNoticeType.MERCHANT_INACTIVE
                            ) {
                                _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                                    noticeType = CloudAuthNoticeType.NONE,
                                    noticeDetail = null,
                                    isNoticeError = false
                                )
                            }
                        }
                    }
                    else -> {}
                }

                val effectiveConflicts = when {
                    pullSummary != null && pullSummary.lastFailureReason == null -> pullSummary.remainingConflictCount
                    else -> pushSummary.conflictCount
                }
                val reconciledCount = pullSummary?.reconciledConflictCount ?: 0

                _assistantBanner.value = when {
                    !pushSummary.backendConfigured -> AssistantBannerMessage(
                        title = "Cloud Sync Not Configured",
                        body = if (pushSummary.remainingPendingCount > 0) {
                            "All ${pushSummary.remainingPendingCount} ledger records remain safely saved locally on this device (Pending Sync)."
                        } else {
                            "Cloud sync backend is not configured. All ledger data is stored locally on this device."
                        },
                        isClarificationOrError = true
                    )
                    pushSummary.ownershipBlocked || (pullSummary?.ownershipBlocked == true) -> when (cloudAuthManager?.ownershipState?.value) {
                        is MerchantOwnershipState.MerchantMismatch -> AssistantBannerMessage(
                            title = "Cloud Sync Blocked — Account Mismatch",
                            body = "This ledger is linked to another merchant account. Local records are safe and unchanged; sign in with the linked account to sync.",
                            isClarificationOrError = true
                        )
                        is MerchantOwnershipState.RequiresFirstBindConfirmation -> AssistantBannerMessage(
                            title = "Ledger Linking Confirmation Required",
                            body = "Confirm first-time merchant linking before uploading local ledger records to the cloud.",
                            isClarificationOrError = true
                        )
                        else -> AssistantBannerMessage(
                            title = "Cloud Sign-In or Verification Required",
                            body = pullSummary?.takeIf { it.ownershipBlocked }?.message ?: pushSummary.message,
                            isClarificationOrError = true
                        )
                    }
                    offlineNow -> AssistantBannerMessage(
                        title = "Offline — Saved Locally",
                        body = "No network connection. ${pushSummary.remainingPendingCount} record(s) stay queued locally and will retry when online.",
                        isClarificationOrError = true
                    )
                    effectiveConflicts > 0 -> AssistantBannerMessage(
                        title = "Sync Conflict Quarantined",
                        body = pullSummary?.message ?: pushSummary.message,
                        isClarificationOrError = true
                    )
                    pullSummary?.lastFailureReason != null -> {
                        val pullFailTitle = when (pullSummary.lastFailureReason) {
                            SyncFailureReason.AUTHENTICATION_REQUIRED -> "Cloud Sign-In Required"
                            SyncFailureReason.AUTHORIZATION_FORBIDDEN -> "Cloud Sync Permission Denied"
                            SyncFailureReason.MERCHANT_NOT_ACTIVE -> "Merchant Account Inactive"
                            else -> "Sync Incomplete — Retry Queued"
                        }
                        AssistantBannerMessage(
                            title = pullFailTitle,
                            body = pullSummary.message,
                            isClarificationOrError = true
                        )
                    }
                    pushSummary.failedRetryableCount > 0 -> {
                        val failureTitle = when (pushSummary.lastFailureReason) {
                            SyncFailureReason.AUTHENTICATION_REQUIRED -> "Cloud Sign-In Required"
                            SyncFailureReason.AUTHORIZATION_FORBIDDEN -> "Cloud Sync Permission Denied"
                            SyncFailureReason.MERCHANT_NOT_ACTIVE -> "Merchant Account Inactive"
                            else -> "Sync Incomplete — Retry Queued"
                        }
                        AssistantBannerMessage(
                            title = failureTitle,
                            body = pushSummary.message,
                            isClarificationOrError = true
                        )
                    }
                    reconciledCount > 0 -> AssistantBannerMessage(
                        title = "Conflicts Reconciled ✓",
                        body = buildString {
                            if (pushSummary.acknowledgedCount > 0) {
                                append("Confirmed ${pushSummary.acknowledgedCount} upload(s). ")
                            }
                            append(pullSummary?.message.orEmpty())
                        }.trim(),
                        isClarificationOrError = false
                    )
                    pushSummary.deferredCount > 0 || pushSummary.cappedRetryCount > 0 -> AssistantBannerMessage(
                        title = "Sync Deferred — Retry Pending",
                        body = pushSummary.message,
                        isClarificationOrError = true
                    )
                    pushSummary.acknowledgedCount > 0 ||
                        (pullSummary != null && (pullSummary.pulledAccountCount > 0 ||
                            pullSummary.pulledTransactionCount > 0 ||
                            pullSummary.pulledAuditLogCount > 0)) -> AssistantBannerMessage(
                        title = "Cloud Sync Confirmed ✓",
                        body = if (pullSummary != null) {
                            if (pushSummary.acknowledgedCount > 0) {
                                "${pushSummary.message} ${pullSummary.message}"
                            } else {
                                pullSummary.message
                            }
                        } else {
                            pushSummary.message
                        },
                        isClarificationOrError = false
                    )
                    else -> AssistantBannerMessage(
                        title = "All Records Confirmed ✓",
                        body = pushSummary.message,
                        isClarificationOrError = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                _isSyncing.value = false
                if (manualSyncJob === coroutineContext[Job]) {
                    manualSyncJob = null
                }
            }
        }
    }

    private fun isAnyCloudAuthJobActive(): Boolean =
        otpRequestJob?.isActive == true ||
            otpVerifyJob?.isActive == true ||
            bindingConfirmJob?.isActive == true ||
            ownershipVerifyJob?.isActive == true ||
            signOutJob?.isActive == true

    /**
     * Opens the Phase 3B-4 Cloud Authentication modal on the appropriate step
     * (first-time ledger binding confirmation if awaiting confirmation, else email sign-in).
     */
    fun openCloudAuthFlow() {
        _assistantBanner.value = null
        val authManager = cloudAuthManager
        if (authManager == null) {
            _cloudAuthFlow.value = CloudAuthFlowState(
                step = CloudAuthFlowStep.EMAIL_ENTRY,
                noticeType = CloudAuthNoticeType.NOT_CONFIGURED,
                isNoticeError = true
            )
            _activeOverlay.value = NotebookOverlay.CloudAuthSheet
            return
        }
        val currentOwnership = authManager.ownershipState.value
        val targetStep = when (currentOwnership) {
            is MerchantOwnershipState.RequiresFirstBindConfirmation -> CloudAuthFlowStep.FIRST_BIND_CONFIRMATION
            else -> CloudAuthFlowStep.EMAIL_ENTRY
        }
        val existingEmail = when (currentOwnership) {
            is MerchantOwnershipState.RequiresFirstBindConfirmation -> currentOwnership.email
            else -> _cloudAuthFlow.value.pendingEmail
        }
        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
            step = targetStep,
            pendingEmail = existingEmail,
            noticeType = CloudAuthNoticeType.NONE,
            noticeDetail = null,
            isNoticeError = false
        )
        _activeOverlay.value = NotebookOverlay.CloudAuthSheet
    }

    fun dismissCloudAuthNotice() {
        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
            noticeType = CloudAuthNoticeType.NONE,
            noticeDetail = null,
            isNoticeError = false
        )
    }

    /**
     * Returns from OTP entry back to Email entry without making any network request.
     */
    fun editCloudAuthEmail() {
        if (isAnyCloudAuthJobActive()) return
        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
            step = CloudAuthFlowStep.EMAIL_ENTRY,
            noticeType = CloudAuthNoticeType.NONE,
            noticeDetail = null,
            isNoticeError = false
        )
    }

    /**
     * Validates [rawEmail] and invokes [CloudAuthManager.requestEmailOtp] with single-flight protection.
     */
    fun requestCloudEmailOtp(rawEmail: String) {
        val authManager = cloudAuthManager ?: run {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                noticeType = CloudAuthNoticeType.NOT_CONFIGURED,
                noticeDetail = null,
                isNoticeError = true
            )
            return
        }
        if (isAnyCloudAuthJobActive()) return

        val normalizedEmail = rawEmail.trim().lowercase()
        if (!SupabaseAuthClient.isValidEmail(normalizedEmail)) {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                pendingEmail = normalizedEmail,
                noticeType = CloudAuthNoticeType.INVALID_EMAIL,
                noticeDetail = null,
                isNoticeError = true
            )
            return
        }

        otpRequestJob = viewModelScope.launch {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                pendingEmail = normalizedEmail,
                isRequestingOtp = true,
                noticeType = CloudAuthNoticeType.NONE,
                noticeDetail = null,
                isNoticeError = false
            )
            try {
                val result = authManager.requestEmailOtp(normalizedEmail)
                result.fold(
                    onSuccess = {
                        _isCloudOffline.value = false
                        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                            step = CloudAuthFlowStep.OTP_VERIFICATION,
                            pendingEmail = normalizedEmail,
                            isRequestingOtp = false,
                            noticeType = CloudAuthNoticeType.OTP_SENT,
                            noticeDetail = null,
                            isNoticeError = false
                        )
                    },
                    onFailure = { err ->
                        val (noticeType, detail) = classifyCloudAuthFailure(err)
                        _isCloudOffline.value = noticeType == CloudAuthNoticeType.OFFLINE_NETWORK
                        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                            isRequestingOtp = false,
                            noticeType = noticeType,
                            noticeDetail = detail,
                            isNoticeError = true
                        )
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (otpRequestJob === coroutineContext[Job]) {
                    otpRequestJob = null
                }
                if (_cloudAuthFlow.value.isRequestingOtp) {
                    _cloudAuthFlow.value = _cloudAuthFlow.value.copy(isRequestingOtp = false)
                }
            }
        }
    }

    /**
     * Validates a 6-digit numeric OTP and invokes [CloudAuthManager.verifyEmailOtpAndBootstrap]
     * with single-flight protection. Never stores or logs the OTP value.
     */
    fun verifyCloudEmailOtp(rawOtpCode: String) {
        val authManager = cloudAuthManager ?: run {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                noticeType = CloudAuthNoticeType.NOT_CONFIGURED,
                noticeDetail = null,
                isNoticeError = true
            )
            return
        }
        if (isAnyCloudAuthJobActive()) return

        val email = _cloudAuthFlow.value.pendingEmail.trim().lowercase()
        if (!SupabaseAuthClient.isValidEmail(email)) {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                step = CloudAuthFlowStep.EMAIL_ENTRY,
                noticeType = CloudAuthNoticeType.INVALID_EMAIL,
                noticeDetail = null,
                isNoticeError = true
            )
            return
        }

        val cleanOtp = rawOtpCode.trim()
        if (cleanOtp.length != 6 || !cleanOtp.all { it.isDigit() }) {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                noticeType = CloudAuthNoticeType.INVALID_OR_EXPIRED_OTP,
                noticeDetail = null,
                isNoticeError = true
            )
            return
        }

        otpVerifyJob = viewModelScope.launch {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                isVerifyingOtp = true,
                noticeType = CloudAuthNoticeType.NONE,
                noticeDetail = null,
                isNoticeError = false
            )
            try {
                val persistedShopName = securityManager.shopNameFlow.first()
                    .ifBlank { uiState.value.shopName }
                val persistedLanguage = securityManager.selectedLanguageFlow.first()
                val result = authManager.verifyEmailOtpAndBootstrap(
                    email = email,
                    otpCode = cleanOtp,
                    shopName = persistedShopName,
                    preferredLanguage = persistedLanguage.name
                )
                result.fold(
                    onSuccess = { ownership ->
                        _isCloudOffline.value = false
                        applyEvaluatedOwnershipToFlow(ownership)
                    },
                    onFailure = { err ->
                        val (noticeType, detail) = classifyCloudAuthFailure(err)
                        _isCloudOffline.value = noticeType == CloudAuthNoticeType.OFFLINE_NETWORK
                        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                            isVerifyingOtp = false,
                            noticeType = noticeType,
                            noticeDetail = detail,
                            isNoticeError = true
                        )
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (otpVerifyJob === coroutineContext[Job]) {
                    otpVerifyJob = null
                }
                if (_cloudAuthFlow.value.isVerifyingOtp) {
                    _cloudAuthFlow.value = _cloudAuthFlow.value.copy(isVerifyingOtp = false)
                }
            }
        }
    }

    /**
     * Completes explicit user-confirmed first-time local ledger binding via
     * [CloudAuthManager.confirmFirstTimeLedgerBinding]. Never invoked automatically.
     */
    fun confirmCloudFirstTimeBinding() {
        val authManager = cloudAuthManager ?: run {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                noticeType = CloudAuthNoticeType.NOT_CONFIGURED,
                noticeDetail = null,
                isNoticeError = true
            )
            return
        }
        if (isAnyCloudAuthJobActive()) return

        bindingConfirmJob = viewModelScope.launch {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                isConfirmingBinding = true,
                noticeType = CloudAuthNoticeType.NONE,
                noticeDetail = null,
                isNoticeError = false
            )
            try {
                val result = authManager.confirmFirstTimeLedgerBinding(userConfirmed = true)
                result.fold(
                    onSuccess = {
                        _isCloudOffline.value = false
                        _cloudAuthFlow.value = CloudAuthFlowState(
                            step = CloudAuthFlowStep.EMAIL_ENTRY,
                            pendingEmail = "",
                            noticeType = CloudAuthNoticeType.LEDGER_BOUND,
                            noticeDetail = null,
                            isNoticeError = false
                        )
                        if (_activeOverlay.value == NotebookOverlay.CloudAuthSheet) {
                            _activeOverlay.value = NotebookOverlay.PinSettingsSheet
                        }
                    },
                    onFailure = { err ->
                        val (noticeType, detail) = classifyCloudAuthFailure(err)
                        _isCloudOffline.value = noticeType == CloudAuthNoticeType.OFFLINE_NETWORK
                        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                            isConfirmingBinding = false,
                            noticeType = noticeType,
                            noticeDetail = detail,
                            isNoticeError = true
                        )
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (bindingConfirmJob === coroutineContext[Job]) {
                    bindingConfirmJob = null
                }
                if (_cloudAuthFlow.value.isConfirmingBinding) {
                    _cloudAuthFlow.value = _cloudAuthFlow.value.copy(isConfirmingBinding = false)
                }
            }
        }
    }

    /**
     * Cancels first-time binding confirmation without mutating merchant ownership or financial data.
     */
    fun cancelCloudFirstTimeBinding() {
        if (bindingConfirmJob?.isActive == true) return
        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
            noticeType = CloudAuthNoticeType.NONE,
            noticeDetail = null,
            isNoticeError = false
        )
        if (_activeOverlay.value == NotebookOverlay.CloudAuthSheet) {
            _activeOverlay.value = NotebookOverlay.PinSettingsSheet
        }
    }

    /**
     * Verifies a restored [MerchantOwnershipState.AuthenticatedUnverified] session online.
     */
    fun retryCloudOwnershipVerification() {
        val authManager = cloudAuthManager ?: run {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                noticeType = CloudAuthNoticeType.NOT_CONFIGURED,
                noticeDetail = null,
                isNoticeError = true
            )
            return
        }
        if (isAnyCloudAuthJobActive()) return

        ownershipVerifyJob = viewModelScope.launch {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                isVerifyingOwnership = true,
                noticeType = CloudAuthNoticeType.NONE,
                noticeDetail = null,
                isNoticeError = false
            )
            try {
                val persistedShopName = securityManager.shopNameFlow.first()
                    .ifBlank { uiState.value.shopName }
                val persistedLanguage = securityManager.selectedLanguageFlow.first()
                val result = authManager.verifyAndEvaluateMerchantOwnership(
                    shopName = persistedShopName,
                    preferredLanguage = persistedLanguage.name
                )
                result.fold(
                    onSuccess = { ownership ->
                        _isCloudOffline.value = false
                        applyEvaluatedOwnershipToFlow(ownership)
                    },
                    onFailure = { err ->
                        val (noticeType, detail) = classifyCloudAuthFailure(err)
                        _isCloudOffline.value = noticeType == CloudAuthNoticeType.OFFLINE_NETWORK
                        _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                            isVerifyingOwnership = false,
                            noticeType = noticeType,
                            noticeDetail = detail,
                            isNoticeError = true
                        )
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (ownershipVerifyJob === coroutineContext[Job]) {
                    ownershipVerifyJob = null
                }
                if (_cloudAuthFlow.value.isVerifyingOwnership) {
                    _cloudAuthFlow.value = _cloudAuthFlow.value.copy(isVerifyingOwnership = false)
                }
            }
        }
    }

    private fun applyEvaluatedOwnershipToFlow(ownership: MerchantOwnershipState) {
        when (ownership) {
            is MerchantOwnershipState.RequiresFirstBindConfirmation -> {
                val inactive = ownership.verifiedMerchant.accountStatus != MerchantAccountStatus.ACTIVE
                _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                    step = CloudAuthFlowStep.FIRST_BIND_CONFIRMATION,
                    pendingEmail = ownership.email,
                    isVerifyingOtp = false,
                    isVerifyingOwnership = false,
                    noticeType = if (inactive) CloudAuthNoticeType.MERCHANT_INACTIVE else CloudAuthNoticeType.NONE,
                    noticeDetail = if (inactive) ownership.verifiedMerchant.accountStatus.name else null,
                    isNoticeError = inactive
                )
                _activeOverlay.value = NotebookOverlay.CloudAuthSheet
            }
            is MerchantOwnershipState.VerifiedMatch -> {
                val isActive = ownership.isSyncAllowed
                _cloudAuthFlow.value = CloudAuthFlowState(
                    step = CloudAuthFlowStep.EMAIL_ENTRY,
                    pendingEmail = "",
                    noticeType = if (isActive) CloudAuthNoticeType.NONE else CloudAuthNoticeType.MERCHANT_INACTIVE,
                    noticeDetail = if (isActive) null else ownership.verifiedMerchant.accountStatus.name,
                    isNoticeError = !isActive
                )
                if (_activeOverlay.value == NotebookOverlay.CloudAuthSheet) {
                    _activeOverlay.value = NotebookOverlay.PinSettingsSheet
                }
            }
            is MerchantOwnershipState.MerchantMismatch -> {
                _cloudAuthFlow.value = CloudAuthFlowState(
                    step = CloudAuthFlowStep.EMAIL_ENTRY,
                    pendingEmail = "",
                    noticeType = CloudAuthNoticeType.MERCHANT_MISMATCH,
                    noticeDetail = null,
                    isNoticeError = true
                )
                if (_activeOverlay.value == NotebookOverlay.CloudAuthSheet) {
                    _activeOverlay.value = NotebookOverlay.PinSettingsSheet
                }
            }
            is MerchantOwnershipState.AuthenticatedUnverified,
            MerchantOwnershipState.Unauthenticated -> {
                _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                    isVerifyingOtp = false,
                    isVerifyingOwnership = false
                )
            }
        }
    }

    private fun classifyCloudAuthFailure(err: Throwable): Pair<CloudAuthNoticeType, String?> {
        val authErr = (err as? CloudAuthException)?.error
        return when (authErr) {
            CloudAuthError.NotConfigured -> CloudAuthNoticeType.NOT_CONFIGURED to null
            CloudAuthError.InvalidEmail -> CloudAuthNoticeType.INVALID_EMAIL to null
            CloudAuthError.InvalidOtp -> CloudAuthNoticeType.INVALID_OR_EXPIRED_OTP to null
            CloudAuthError.NetworkFailure -> CloudAuthNoticeType.OFFLINE_NETWORK to null
            CloudAuthError.SessionExpired,
            CloudAuthError.CorruptedSessionCleared -> CloudAuthNoticeType.SESSION_EXPIRED to null
            is CloudAuthError.MerchantMismatch -> CloudAuthNoticeType.MERCHANT_MISMATCH to null
            is CloudAuthError.MerchantNotActive -> CloudAuthNoticeType.MERCHANT_INACTIVE to authErr.status
            CloudAuthError.FirstBindConfirmationRequired ->
                CloudAuthNoticeType.GENERIC_ERROR to err.message
            CloudAuthError.BootstrapIdentityMismatch ->
                CloudAuthNoticeType.AUTHORIZATION_FAILED to null
            is CloudAuthError.ServerError -> when (authErr.httpStatus) {
                401 -> CloudAuthNoticeType.SESSION_EXPIRED to null
                403 -> CloudAuthNoticeType.AUTHORIZATION_FAILED to null
                else -> CloudAuthNoticeType.GENERIC_ERROR to err.message
            }
            null -> CloudAuthNoticeType.GENERIC_ERROR to err.localizedMessage
        }
    }

    /**
     * Safely signs out of cloud synchronization: cancels any in-flight manual sync or auth job, wipes
     * encrypted local tokens via [CloudAuthManager.signOut], and preserves `linkedMerchantId`
     * and all local offline ledger data intact.
     */
    fun signOutCloudSync() {
        val authManager = cloudAuthManager ?: return
        if (signOutJob?.isActive == true) {
            return
        }
        manualSyncJob?.cancel()
        manualSyncJob = null
        otpRequestJob?.cancel()
        otpRequestJob = null
        otpVerifyJob?.cancel()
        otpVerifyJob = null
        bindingConfirmJob?.cancel()
        bindingConfirmJob = null
        ownershipVerifyJob?.cancel()
        ownershipVerifyJob = null
        signOutJob = viewModelScope.launch {
            _cloudAuthFlow.value = _cloudAuthFlow.value.copy(
                isRequestingOtp = false,
                isVerifyingOtp = false,
                isConfirmingBinding = false,
                isVerifyingOwnership = false,
                isSigningOut = true,
                noticeType = CloudAuthNoticeType.NONE,
                noticeDetail = null,
                isNoticeError = false
            )
            try {
                authManager.signOut()
                _cloudAuthFlow.value = CloudAuthFlowState(
                    step = CloudAuthFlowStep.EMAIL_ENTRY,
                    pendingEmail = "",
                    isSigningOut = false,
                    noticeType = CloudAuthNoticeType.SIGN_OUT_COMPLETED,
                    noticeDetail = null,
                    isNoticeError = false
                )
                if (_activeOverlay.value == NotebookOverlay.CloudAuthSheet) {
                    _activeOverlay.value = NotebookOverlay.PinSettingsSheet
                }
                _assistantBanner.value = AssistantBannerMessage(
                    title = "Signed Out of Cloud Sync",
                    body = "Cloud session cleared. All local Bahi Khata records remain safely stored on this device.",
                    isClarificationOrError = false
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (signOutJob === coroutineContext[Job]) {
                    signOutJob = null
                }
                if (_cloudAuthFlow.value.isSigningOut) {
                    _cloudAuthFlow.value = _cloudAuthFlow.value.copy(isSigningOut = false)
                }
            }
        }
    }

    /**
     * Explicit, development-only manual action to load sample accounts into an empty ledger.
     * Never invoked automatically and strictly blocked in production/release builds.
     */
    fun loadDevelopmentDemoData() {
        if (!isDebugBuild) return
        viewModelScope.launch {
            val result = repository.seedDevelopmentDemoData(isDebugBuild = isDebugBuild)
            result.fold(
                onSuccess = { count ->
                    _activeOverlay.value = NotebookOverlay.None
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Sample Ledger Loaded (Dev Only)",
                        body = "Loaded $count development sample accounts into the empty ledger.",
                        isClarificationOrError = false
                    )
                },
                onFailure = { err ->
                    _assistantBanner.value = AssistantBannerMessage(
                        title = "Sample Data Unavailable",
                        body = err.localizedMessage ?: "Sample data can only be loaded into an empty debug ledger.",
                        isClarificationOrError = true
                    )
                }
            )
        }
    }

    fun unlockWithPin(enteredPin: String, onError: (String) -> Unit) {
        viewModelScope.launch {
            val lang = uiState.value.language.toShared()
            when (val result = securityManager.verifyPinDetailed(enteredPin)) {
                PinVerificationResult.Success -> {
                    _isPinUnlockedThisSession.value = true
                }
                PinVerificationResult.InvalidFormat -> {
                    onError(LedgerStrings.pinInvalidFormatError(lang))
                }
                is PinVerificationResult.InvalidPin -> {
                    onError(
                        LedgerStrings.pinIncorrectAttemptsError(
                            remainingAttempts = result.remainingAttemptsBeforeLockout,
                            language = lang
                        )
                    )
                }
                is PinVerificationResult.LockedOut -> {
                    onError(
                        LedgerStrings.pinLockedOutError(
                            formattedDuration = formatLockoutDuration(result.remainingSeconds),
                            language = lang
                        )
                    )
                }
                PinVerificationResult.CredentialUnavailable -> {
                    onError(LedgerStrings.pinCredentialUnavailableError(lang))
                }
            }
        }
    }

    private fun formatLockoutDuration(remainingSeconds: Long): String {
        val safeSeconds = remainingSeconds.coerceAtLeast(1L)
        val minutes = safeSeconds / 60L
        val seconds = safeSeconds % 60L
        return if (minutes > 0L) {
            "${minutes}m ${seconds.toString().padStart(2, '0')}s"
        } else {
            "${seconds}s"
        }
    }

    fun configureMerchantPin(newPin: String, shopName: String) {
        viewModelScope.launch {
            val lang = uiState.value.language.toShared()
            securityManager.setShopName(shopName)
            if (newPin.isNotBlank()) {
                val res = securityManager.configurePin(newPin)
                res.fold(
                    onSuccess = {
                        _isPinUnlockedThisSession.value = true
                        _activeOverlay.value = NotebookOverlay.None
                        _assistantBanner.value = AssistantBannerMessage(
                            title = LedgerStrings.pinEnabledBannerTitle(lang),
                            body = LedgerStrings.pinEnabledBannerBody(lang),
                            isClarificationOrError = false
                        )
                    },
                    onFailure = { err ->
                        val isFormatError = err is IllegalArgumentException
                        _assistantBanner.value = AssistantBannerMessage(
                            title = if (isFormatError) {
                                LedgerStrings.pinInvalidBannerTitle(lang)
                            } else {
                                LedgerStrings.pinSaveFailedBannerTitle(lang)
                            },
                            body = if (isFormatError) {
                                if (lang == LedgerLanguage.ENGLISH) {
                                    err.localizedMessage ?: LedgerStrings.pinInvalidFormatError(lang)
                                } else {
                                    LedgerStrings.pinInvalidFormatError(lang)
                                }
                            } else {
                                LedgerStrings.pinSaveFailedBannerBody(lang)
                            },
                            isClarificationOrError = true
                        )
                    }
                )
            } else {
                _activeOverlay.value = NotebookOverlay.None
            }
        }
    }

    fun disableMerchantPin() {
        viewModelScope.launch {
            val lang = uiState.value.language.toShared()
            securityManager.disablePin()
            _isPinUnlockedThisSession.value = false
            _activeOverlay.value = NotebookOverlay.None
            _assistantBanner.value = AssistantBannerMessage(
                title = LedgerStrings.pinDisabledBannerTitle(lang),
                body = LedgerStrings.pinDisabledBannerBody(lang),
                isClarificationOrError = false
            )
        }
    }

    fun lockNotebookNow() {
        if (uiState.value.isPinEnabled) {
            _isPinUnlockedThisSession.value = false
        }
    }

    override fun onCleared() {
        super.onCleared()
        voiceInterpretationJob?.cancel()
        voiceInterpretationJob = null
        manualSyncJob?.cancel()
        manualSyncJob = null
        signOutJob?.cancel()
        signOutJob = null
        otpRequestJob?.cancel()
        otpRequestJob = null
        otpVerifyJob?.cancel()
        otpVerifyJob = null
        bindingConfirmJob?.cancel()
        bindingConfirmJob = null
        ownershipVerifyJob?.cancel()
        ownershipVerifyJob = null
        speechService.shutdown()
        onCloseCloudRuntime()
    }
}
