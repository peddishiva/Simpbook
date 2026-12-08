package com.shivapeddi.simpbook.composeapp.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shivapeddi.simpbook.composeapp.components.AccountDirectoryOverlay
import com.shivapeddi.simpbook.composeapp.components.AuditCorrectionOverlay
import com.shivapeddi.simpbook.composeapp.components.AuditHistoryOverlay
import com.shivapeddi.simpbook.composeapp.components.CloudAuthOverlay
import com.shivapeddi.simpbook.composeapp.components.CreateAccountOverlay
import com.shivapeddi.simpbook.composeapp.components.CustomerLedgerPage
import com.shivapeddi.simpbook.composeapp.components.EditTransactionOverlay
import com.shivapeddi.simpbook.composeapp.components.ManualEntryOverlay
import com.shivapeddi.simpbook.composeapp.components.MerchantPinLockScreen
import com.shivapeddi.simpbook.composeapp.components.MerchantSettingsOverlay
import com.shivapeddi.simpbook.composeapp.components.LedgerLocalCalendarOps
import com.shivapeddi.simpbook.composeapp.components.RecordUdhaarPaymentOverlay
import com.shivapeddi.simpbook.composeapp.components.SyncQueueOverlay
import com.shivapeddi.simpbook.composeapp.components.UndoPaymentConfirmOverlay
import com.shivapeddi.simpbook.composeapp.components.VoiceConfirmationOverlay
import com.shivapeddi.simpbook.composeapp.components.VoiceEntryDock
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesign
import com.shivapeddi.simpbook.composeapp.design.SimpbookIcons
import com.shivapeddi.simpbook.composeapp.ledger.FeedbackBannerUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCallbacks
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCloudSyncState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerOverlayUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerScreenUiState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import kotlin.math.abs

/**
 * Shared Compose Multiplatform Root Screen for Simpbook.
 *
 * Implements:
 * - Refined Apple-inspired minimalist top chrome (Accounts directory, EN/हिं/తె switcher, Sync dot, Settings, + New Account).
 * - Fluid horizontal customer page swipe navigation (`HorizontalPager` with single-page snap,
 *   natural spring deceleration, subtle scale/alpha/translation depth tracking the user's finger 1:1,
 *   haptic feedback on page settle, and gesture-conflict protection when searching or opening overlays).
 * - Per-customer persistent search state (`searchByAccountId`).
 * - Premium voice-first bottom dock + all modal overlays.
 * - Responsive centered container (`widthIn(max = 640.dp)`) for phones, foldables, and tablets.
 */
@Composable
fun SimpbookLedgerRoot(
    uiState: LedgerScreenUiState,
    callbacks: LedgerCallbacks,
    modifier: Modifier = Modifier,
    calendarOps: LedgerLocalCalendarOps = LedgerLocalCalendarOps()
) {
    val colors = SimpbookDesign.colors
    val haptics = LocalHapticFeedback.current

    if (uiState.isPinLocked) {
        MerchantPinLockScreen(
            shopName = uiState.shopName,
            language = uiState.language,
            onUnlockAttempt = callbacks.onUnlockWithPin
        )
        return
    }

    // Per-customer persistent search queries (each customer page keeps its own search input)
    val searchByAccountId = remember { mutableStateMapOf<String, String>() }
    var isSearchInputFocused by remember { mutableStateOf(false) }

    val pageCount = uiState.pages.size.coerceAtLeast(1)
    val pagerState = rememberPagerState(
        initialPage = uiState.currentPageIndex.coerceIn(0, pageCount - 1),
        pageCount = { pageCount }
    )

    // Sync ViewModel-driven page jumps (e.g., from Index directory or Voice command match) -> Pager
    LaunchedEffect(uiState.currentPageIndex, uiState.pages.size) {
        if (uiState.pages.isNotEmpty()) {
            val target = uiState.currentPageIndex.coerceIn(0, uiState.pages.size - 1)
            if (pagerState.currentPage != target && !pagerState.isScrollInProgress) {
                pagerState.animateScrollToPage(
                    page = target,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
            }
        }
    }

    // Sync User Swipe -> ViewModel + Subtle Native Haptic Tick
    var lastSettledPage by remember { mutableStateOf(uiState.currentPageIndex) }
    val currentPageIndexState by rememberUpdatedState(uiState.currentPageIndex)
    val currentOnSelectPage by rememberUpdatedState(callbacks.onSelectPage)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled ->
                if (settled != lastSettledPage) {
                    lastSettledPage = settled
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                if (settled != currentPageIndexState) {
                    currentOnSelectPage(settled)
                }
            }
    }

    val fluidFlingBehavior = PagerDefaults.flingBehavior(
        state = pagerState,
        pagerSnapDistance = PagerSnapDistance.atMost(1),
        snapAnimationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        snapPositionalThreshold = 0.28f
    )

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = colors.canvasBackground,
        topBar = {
            MinimalLedgerTopBar(
                shopName = uiState.shopName,
                language = uiState.language,
                currentPageIndex = pagerState.currentPage,
                totalPages = uiState.pages.size,
                pendingSyncCount = uiState.pendingSyncCount,
                cloudSyncState = uiState.cloudSyncState,
                onOpenIndex = { callbacks.onOpenOverlay(LedgerOverlayUi.AccountDirectory) },
                onSelectLanguage = callbacks.onSelectLanguage,
                onOpenSync = { callbacks.onOpenOverlay(LedgerOverlayUi.SyncQueue) },
                onOpenSettings = { callbacks.onOpenOverlay(LedgerOverlayUi.Settings) },
                onOpenNewAccount = { callbacks.onOpenOverlay(LedgerOverlayUi.CreateAccount()) }
            )
        },
        bottomBar = {
            val activePage = uiState.currentPage
            val defaultManualType = if (activePage?.accountType == LedgerAccountType.SUPPLIER) {
                LedgerTransactionType.SUPPLIER_PURCHASE
            } else {
                LedgerTransactionType.CREDIT_GIVEN
            }
            VoiceEntryDock(
                language = uiState.language,
                voiceState = uiState.voiceState,
                currentPageIndex = pagerState.currentPage,
                pageCount = uiState.pages.size,
                canAddEntry = activePage != null,
                commandTrayOpenRequestId = uiState.commandTrayOpenRequestId,
                onMicClick = callbacks.onMicTap,
                onAddManualClick = {
                    activePage?.let { page ->
                        callbacks.onOpenOverlay(
                            LedgerOverlayUi.ManualEntry(
                                accountId = page.id,
                                defaultType = defaultManualType
                            )
                        )
                    }
                },
                onSubmitVoiceCommandText = callbacks.onSubmitVoiceText
            )
        }
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(colors.canvasBackground),
            contentAlignment = Alignment.TopCenter
        ) {
            val isWideScreen = maxWidth >= 600.dp
            val horizontalPagePadding = if (isWideScreen) 28.dp else 14.dp

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp)
            ) {
                // Smooth Success / Clarification / Error Feedback Banner (shown on main canvas when no modal is open)
                AnimatedVisibility(
                    visible = uiState.activeOverlay == LedgerOverlayUi.None && uiState.feedbackBanner != null,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    uiState.feedbackBanner?.let { banner ->
                        MinimalFeedbackBanner(
                            banner = banner,
                            onDismiss = callbacks.onDismissBanner,
                            onAction = callbacks.onBannerAction,
                            modifier = Modifier
                                .padding(
                                    horizontal = horizontalPagePadding,
                                    vertical = 6.dp
                                )
                                .testTag("assistant_feedback_banner")
                        )
                    }
                }

                when {
                    uiState.isLoading -> {
                        LoadingLedgerState(modifier = Modifier.weight(1f).fillMaxWidth())
                    }
                    uiState.pages.isEmpty() -> {
                        EmptyNotebookState(
                            onCreateFirstAccount = {
                                callbacks.onOpenOverlay(LedgerOverlayUi.CreateAccount())
                            },
                            modifier = Modifier.weight(1f).fillMaxWidth()
                        )
                    }
                    else -> {
                        // Fluid Apple-Inspired Horizontal Customer Ledger Pager
                        HorizontalPager(
                            state = pagerState,
                            flingBehavior = fluidFlingBehavior,
                            beyondViewportPageCount = 1,
                            pageSpacing = 12.dp,
                            contentPadding = PaddingValues(
                                start = horizontalPagePadding,
                                end = horizontalPagePadding,
                                top = 6.dp,
                                bottom = 10.dp
                            ),
                            // Yield swipe gestures cleanly while typing in search or while an overlay is open
                            userScrollEnabled = !isSearchInputFocused && uiState.activeOverlay == LedgerOverlayUi.None,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .testTag("bahi_notebook_pager")
                        ) { pageIndex ->
                            val page = uiState.pages.getOrNull(pageIndex)
                            if (page != null) {
                                val pageOffset =
                                    (pagerState.currentPage - pageIndex) + pagerState.currentPageOffsetFraction

                                CustomerLedgerPage(
                                    page = page,
                                    language = uiState.language,
                                    searchQuery = searchByAccountId[page.id].orEmpty(),
                                    onSearchQueryChange = { q -> searchByAccountId[page.id] = q },
                                    onSearchFocusChange = { focused -> isSearchInputFocused = focused },
                                    onAddManualEntry = { txType ->
                                        callbacks.onOpenOverlay(
                                            LedgerOverlayUi.ManualEntry(
                                                accountId = page.id,
                                                defaultType = txType
                                            )
                                        )
                                    },
                                    onEditTransaction = { tx ->
                                        callbacks.onOpenOverlay(
                                            LedgerOverlayUi.EditEntry(
                                                accountId = page.id,
                                                transaction = tx
                                            )
                                        )
                                    },
                                    onMarkPaidTransaction = { tx ->
                                        callbacks.onOpenOverlay(
                                            LedgerOverlayUi.RecordPayment(
                                                accountId = page.id,
                                                transaction = tx
                                            )
                                        )
                                    },
                                    onUndoPayment = { tx, payment ->
                                        callbacks.onOpenOverlay(
                                            LedgerOverlayUi.UndoPayment(
                                                accountId = page.id,
                                                transaction = tx,
                                                payment = payment
                                            )
                                        )
                                    },
                                    onViewAuditHistory = {
                                        callbacks.onOpenOverlay(
                                            LedgerOverlayUi.AuditHistory(
                                                accountId = page.id,
                                                accountName = page.name,
                                                pageNumber = page.pageNumber
                                            )
                                        )
                                    },
                                    onTapVoice = callbacks.onMicTap,
                                    modifier = Modifier.fluidLedgerSwipeEffect(pageOffset)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Active Overlays
    when (val overlay = uiState.activeOverlay) {
        LedgerOverlayUi.None -> {}

        LedgerOverlayUi.AccountDirectory -> {
            AccountDirectoryOverlay(
                pages = uiState.pages,
                searchQuery = uiState.directorySearchQuery,
                selectedFilter = uiState.directoryFilterType,
                language = uiState.language,
                onSearchQueryChange = callbacks.onDirectorySearchChange,
                onFilterChange = callbacks.onDirectoryFilterChange,
                onSelectAccountPage = callbacks.onJumpToAccount,
                onOpenNewPageClick = { callbacks.onOpenOverlay(LedgerOverlayUi.CreateAccount()) },
                onDismiss = callbacks.onCloseOverlay
            )
        }

        is LedgerOverlayUi.CreateAccount -> {
            CreateAccountOverlay(
                prefilledName = overlay.prefilledName,
                prefilledType = overlay.prefilledType,
                language = uiState.language,
                feedbackBanner = uiState.feedbackBanner,
                onDismissFeedback = callbacks.onDismissBanner,
                onCreateAccount = callbacks.onCreateAccount,
                onDismiss = callbacks.onCloseOverlay
            )
        }

        is LedgerOverlayUi.ManualEntry -> {
            val targetAccount = uiState.pages.firstOrNull { it.id == overlay.accountId }
            if (targetAccount != null) {
                ManualEntryOverlay(
                    account = targetAccount,
                    initialType = overlay.defaultType,
                    language = uiState.language,
                    feedbackBanner = uiState.feedbackBanner,
                    onDismissFeedback = callbacks.onDismissBanner,
                    onConfirmSave = { type, amountPaise, description, isYesterday ->
                        callbacks.onConfirmManualTransaction(
                            targetAccount.id,
                            type,
                            amountPaise,
                            description,
                            isYesterday
                        )
                    },
                    onDismiss = callbacks.onCloseOverlay
                )
            }
        }

        is LedgerOverlayUi.ConfirmVoiceProposal -> {
            VoiceConfirmationOverlay(
                proposal = overlay.proposal,
                pages = uiState.pages,
                language = uiState.language,
                feedbackBanner = uiState.feedbackBanner,
                onDismissFeedback = callbacks.onDismissBanner,
                onConfirmSave = callbacks.onConfirmVoiceProposal,
                onDismiss = callbacks.onCloseOverlay
            )
        }

        is LedgerOverlayUi.CorrectEntry -> {
            val targetAccount = uiState.pages.firstOrNull { it.id == overlay.accountId }
            if (targetAccount != null) {
                AuditCorrectionOverlay(
                    account = targetAccount,
                    originalTransaction = overlay.transaction,
                    language = uiState.language,
                    feedbackBanner = uiState.feedbackBanner,
                    onDismissFeedback = callbacks.onDismissBanner,
                    onSubmitCorrection = callbacks.onSubmitCorrection,
                    onDismiss = callbacks.onCloseOverlay
                )
            }
        }

        is LedgerOverlayUi.EditEntry -> {
            val targetAccount = uiState.pages.firstOrNull { it.id == overlay.accountId }
            if (targetAccount != null) {
                EditTransactionOverlay(
                    account = targetAccount,
                    originalTransaction = overlay.transaction,
                    language = uiState.language,
                    feedbackBanner = uiState.feedbackBanner,
                    onDismissFeedback = callbacks.onDismissBanner,
                    onConfirmEdit = callbacks.onEditTransaction,
                    onDismiss = callbacks.onCloseOverlay,
                    calendarOps = calendarOps
                )
            }
        }

        is LedgerOverlayUi.RecordPayment -> {
            val targetAccount = uiState.pages.firstOrNull { it.id == overlay.accountId }
            if (targetAccount != null) {
                RecordUdhaarPaymentOverlay(
                    account = targetAccount,
                    udhaarTransaction = overlay.transaction,
                    defaultPaidAtEpochMs = overlay.defaultPaidAtEpochMs,
                    language = uiState.language,
                    feedbackBanner = uiState.feedbackBanner,
                    onDismissFeedback = callbacks.onDismissBanner,
                    onConfirmPayment = callbacks.onRecordUdhaarPayment,
                    onDismiss = callbacks.onCloseOverlay,
                    calendarOps = calendarOps
                )
            }
        }

        is LedgerOverlayUi.UndoPayment -> {
            val targetAccount = uiState.pages.firstOrNull { it.id == overlay.accountId }
            if (targetAccount != null) {
                UndoPaymentConfirmOverlay(
                    account = targetAccount,
                    udhaarTransaction = overlay.transaction,
                    payment = overlay.payment,
                    language = uiState.language,
                    feedbackBanner = uiState.feedbackBanner,
                    onDismissFeedback = callbacks.onDismissBanner,
                    onConfirmUndo = callbacks.onUndoUdhaarPayment,
                    onDismiss = callbacks.onCloseOverlay
                )
            }
        }

        is LedgerOverlayUi.AuditHistory -> {
            AuditHistoryOverlay(
                accountName = overlay.accountName,
                pageNumber = overlay.pageNumber,
                auditLogs = uiState.activeAuditLogs,
                language = uiState.language,
                onDismiss = callbacks.onCloseOverlay
            )
        }

        LedgerOverlayUi.SyncQueue -> {
            SyncQueueOverlay(
                syncQueue = uiState.syncQueue,
                cloudSyncState = uiState.cloudSyncState,
                isSyncing = uiState.isSyncing,
                language = uiState.language,
                feedbackBanner = uiState.feedbackBanner,
                onDismissFeedback = callbacks.onDismissBanner,
                onSyncNowClick = callbacks.onTriggerSyncNow,
                onDismiss = callbacks.onCloseOverlay
            )
        }

        LedgerOverlayUi.Settings -> {
            MerchantSettingsOverlay(
                shopName = uiState.shopName,
                isPinEnabled = uiState.isPinEnabled,
                isVoiceResponseEnabled = uiState.isVoiceResponseEnabled,
                language = uiState.language,
                themeMode = uiState.themeMode,
                offlineVoicePacks = uiState.offlineVoicePacks,
                cloudAccount = uiState.cloudAccount,
                canLoadDevDemoData = uiState.isDebugBuild && uiState.pages.isEmpty(),
                feedbackBanner = uiState.feedbackBanner,
                onDismissFeedback = callbacks.onDismissBanner,
                onLoadDevDemoData = callbacks.onLoadDevDemoData,
                onSaveSettings = callbacks.onSaveMerchantSettings,
                onDisablePin = callbacks.onDisablePin,
                onLockNow = callbacks.onLockNow,
                onToggleVoiceResponse = callbacks.onToggleVoiceResponse,
                onSelectThemeMode = callbacks.onSelectThemeMode,
                onDownloadOfflineVoicePack = callbacks.onDownloadOfflineVoicePack,
                onDeleteOfflineVoicePack = callbacks.onDeleteOfflineVoicePack,
                onOpenCloudAuth = callbacks.onOpenCloudAuth,
                onRetryCloudVerification = callbacks.onRetryCloudVerification,
                onSignOutCloud = callbacks.onSignOutCloud,
                onDismissCloudAuthNotice = callbacks.onDismissCloudAuthNotice,
                onDismiss = callbacks.onCloseOverlay
            )
        }

        LedgerOverlayUi.CloudAuth -> {
            CloudAuthOverlay(
                cloudAccount = uiState.cloudAccount,
                language = uiState.language,
                onRequestOtp = callbacks.onRequestCloudOtp,
                onVerifyOtp = callbacks.onVerifyCloudOtp,
                onEditEmail = callbacks.onEditCloudAuthEmail,
                onConfirmFirstTimeBinding = callbacks.onConfirmFirstTimeBinding,
                onCancelFirstTimeBinding = callbacks.onCancelFirstTimeBinding,
                onDismissNotice = callbacks.onDismissCloudAuthNotice,
                onDismiss = callbacks.onCloseOverlay
            )
        }
    }
}

/**
 * Fluid Apple-inspired swipe depth transform:
 * - Tracks finger movement 1:1 without excessive 3D rotation or abrupt jumps.
 * - Subtle scale (1.0 -> 0.96), soft alpha depth (1.0 -> 0.78), and whisper-light parallax.
 */
private fun Modifier.fluidLedgerSwipeEffect(pageOffset: Float): Modifier = this.graphicsLayer {
    val absOffset = abs(pageOffset).coerceIn(0f, 1f)
    val scale = 1f - (absOffset * 0.04f)
    scaleX = scale
    scaleY = scale
    alpha = 1f - (absOffset * 0.22f)
    translationY = absOffset * 8.dp.toPx()
}

@Composable
private fun MinimalLedgerTopBar(
    shopName: String,
    language: LedgerLanguage,
    currentPageIndex: Int,
    totalPages: Int,
    pendingSyncCount: Int,
    cloudSyncState: LedgerCloudSyncState = LedgerCloudSyncState.PENDING,
    onOpenIndex: () -> Unit,
    onSelectLanguage: (LedgerLanguage) -> Unit,
    onOpenSync: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenNewAccount: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    Surface(
        color = colors.canvasBackground,
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Accounts Directory Pill
            Surface(
                color = colors.ledgerSurface,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.pageBorder),
                modifier = Modifier
                    .defaultMinSize(minHeight = 42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onOpenIndex() }
                    .testTag("open_index_button")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = SimpbookIcons.LedgerIndex,
                        contentDescription = "Open accounts index",
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (totalPages > 0) "${currentPageIndex + 1}/$totalPages" else LedgerStrings.indexLabel(language),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = fonts.numeric,
                            color = colors.inkPrimary,
                            fontSize = 12.5.sp
                        )
                    )
                }
            }

            // Center: Refined Compact Multilingual Switcher (EN | हिं | తె)
            Surface(
                color = colors.searchFieldSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colors.ruleHairline)
            ) {
                Row(
                    modifier = Modifier.padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LedgerLanguage.entries.forEach { lang ->
                        val active = lang == language
                        Surface(
                            color = if (active) colors.ledgerSurface else colors.searchFieldSurface,
                            shape = RoundedCornerShape(8.dp),
                            shadowElevation = if (active) 1.dp else 0.dp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSelectLanguage(lang) }
                                .testTag("lang_chip_${lang.code}")
                        ) {
                            Text(
                                text = lang.shortBadge,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = if (active) colors.inkPrimary else colors.inkTertiary,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            // Right: Subtle Utility Actions (Sync status dot + Settings + New Account)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box {
                    val syncIconTint = when (cloudSyncState) {
                        LedgerCloudSyncState.SYNCED -> colors.paymentInk
                        LedgerCloudSyncState.FAILED -> colors.creditInk
                        LedgerCloudSyncState.CONFLICT,
                        LedgerCloudSyncState.SYNCING -> colors.warningInk
                        LedgerCloudSyncState.OFFLINE -> colors.inkTertiary
                        LedgerCloudSyncState.PENDING ->
                            if (pendingSyncCount > 0) colors.warningInk else colors.inkSecondary
                    }
                    val showAttentionDot = pendingSyncCount > 0 ||
                        cloudSyncState == LedgerCloudSyncState.CONFLICT ||
                        cloudSyncState == LedgerCloudSyncState.FAILED ||
                        cloudSyncState == LedgerCloudSyncState.OFFLINE
                    IconButton(
                        onClick = onOpenSync,
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("top_sync_button")
                    ) {
                        Icon(
                            imageVector = SimpbookIcons.CloudSync,
                            contentDescription = "Cloud sync status: ${cloudSyncState.label} ($pendingSyncCount pending)",
                            tint = syncIconTint,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    if (showAttentionDot) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 8.dp, end = 7.dp)
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(syncIconTint)
                        )
                    }
                }

                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("top_pin_button")
                ) {
                    Icon(
                        imageVector = SimpbookIcons.Settings,
                        contentDescription = "Shop & security settings",
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }

                Surface(
                    color = colors.accentPrimary,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onOpenNewAccount() }
                        .testTag("open_new_page_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = SimpbookIcons.Plus,
                            contentDescription = "New customer or supplier account",
                            tint = colors.inkOnDark,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun MinimalFeedbackBanner(
    banner: FeedbackBannerUi,
    onDismiss: () -> Unit,
    onAction: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    val accent = if (banner.isWarningOrError) colors.warningInk else colors.paymentInk
    val bg = if (banner.isWarningOrError) colors.warningSoftBg else colors.paymentSoftBg
    val border = if (banner.isWarningOrError) colors.warningBorder else colors.paymentBorder

    Surface(
        color = bg,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, border),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = banner.title,
                        style = MaterialTheme.typography.labelLarge.copy(
                            color = accent,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = banner.body,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = colors.inkPrimary
                        )
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = SimpbookIcons.Close,
                        contentDescription = "Dismiss notification",
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            if (!banner.actionLabel.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, border),
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("banner_action_button")
                ) {
                    Text(
                        text = banner.actionLabel,
                        style = MaterialTheme.typography.labelLarge.copy(
                            color = accent,
                            fontWeight = FontWeight.SemiBold
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun LoadingLedgerState(modifier: Modifier = Modifier) {
    val colors = SimpbookDesign.colors
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(
                color = colors.inkPrimary,
                strokeWidth = 2.dp,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Opening your ledger…",
                style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary)
            )
        }
    }
}

@Composable
private fun EmptyNotebookState(
    onCreateFirstAccount: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    Box(
        modifier = modifier.padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = colors.ledgerSurface,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, colors.pageBorder),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("empty_notebook_state")
        ) {
            Column(
                modifier = Modifier.padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Welcome to Simpbook",
                    style = MaterialTheme.typography.headlineMedium.copy(color = colors.inkPrimary),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Your ledger starts clean. Create your first customer or supplier page to record transactions by voice or manually.",
                    style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(
                    onClick = onCreateFirstAccount,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = colors.inkOnDark
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("create_first_account_button")
                ) {
                    Icon(SimpbookIcons.Plus, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Create First Account")
                }
            }
        }
    }
}
