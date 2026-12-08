package com.shivapeddi.simpbook.composeapp.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesign
import com.shivapeddi.simpbook.composeapp.design.SimpbookIcons
import com.shivapeddi.simpbook.composeapp.ledger.CloudAccountUiState
import com.shivapeddi.simpbook.composeapp.ledger.FeedbackBannerUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountPageUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAuditLogUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerCloudSyncState
import androidx.compose.material3.LinearProgressIndicator
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncItemUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncStatus
import com.shivapeddi.simpbook.composeapp.ledger.LedgerThemeMode
import com.shivapeddi.simpbook.composeapp.ledger.OfflineVoicePackStatusUi
import com.shivapeddi.simpbook.composeapp.ledger.OfflineVoicePackUiState

/**
 * 1. Account Directory (Ledger Index) Modal — jump directly to any Customer or Supplier page.
 */
@Composable
fun AccountDirectoryOverlay(
    pages: List<LedgerAccountPageUi>,
    searchQuery: String,
    selectedFilter: LedgerAccountType?,
    language: LedgerLanguage,
    onSearchQueryChange: (String) -> Unit,
    onFilterChange: (LedgerAccountType?) -> Unit,
    onSelectAccountPage: (String) -> Unit,
    onOpenNewPageClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    val filtered = remember(pages, searchQuery, selectedFilter) {
        val q = searchQuery.trim().lowercase()
        pages.filter { page ->
            val typeOk = selectedFilter == null || page.accountType == selectedFilter
            val searchOk = q.isEmpty() ||
                page.name.lowercase().contains(q) ||
                page.phoneNumber.contains(q) ||
                page.villageOrNotes.lowercase().contains(q) ||
                page.pageNumber.toString() == q
            typeOk && searchOk
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = colors.elevatedOverlaySurface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, colors.pageBorder),
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.93f)
                .padding(vertical = 16.dp)
                .heightIn(max = 640.dp)
                .testTag("bahi_index_dialog")
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                OverlayHeader(
                    title = LedgerStrings.indexLabel(language),
                    subtitle = "${pages.size} ledger accounts",
                    onClose = onDismiss
                )

                Spacer(modifier = Modifier.height(12.dp))

                LedgerSearchBar(
                    query = searchQuery,
                    placeholder = "Search name, page #, phone, or note…",
                    matchCount = filtered.size,
                    totalCount = pages.size,
                    accountId = "directory",
                    onQueryChange = onSearchQueryChange,
                    onFocusChange = {},
                    modifier = Modifier.testTag("index_search_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SelectablePill(
                        label = "All (${pages.size})",
                        selected = selectedFilter == null,
                        onClick = { onFilterChange(null) },
                        modifier = Modifier.weight(1f)
                    )
                    SelectablePill(
                        label = LedgerStrings.accountTypeLabel(LedgerAccountType.CUSTOMER, language),
                        selected = selectedFilter == LedgerAccountType.CUSTOMER,
                        onClick = { onFilterChange(LedgerAccountType.CUSTOMER) },
                        modifier = Modifier.weight(1f)
                    )
                    SelectablePill(
                        label = LedgerStrings.accountTypeLabel(LedgerAccountType.SUPPLIER, language),
                        selected = selectedFilter == LedgerAccountType.SUPPLIER,
                        onClick = { onFilterChange(LedgerAccountType.SUPPLIER) },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)

                LazyColumn(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                ) {
                    if (filtered.isEmpty()) {
                        item {
                            Text(
                                text = if (pages.isEmpty()) {
                                    "No ledger accounts yet. Tap below to create your first customer or supplier page."
                                } else {
                                    "No matching accounts found."
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary),
                                modifier = Modifier.padding(vertical = 20.dp)
                            )
                        }
                    }
                    items(filtered, key = { it.id }) { page ->
                        val balanceColor = when {
                            page.netBalancePaise == 0L -> colors.inkSecondary
                            page.netBalancePaise > 0L -> colors.creditInk
                            else -> colors.paymentInk
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectAccountPage(page.id) }
                                .testTag("index_account_item_${page.pageNumber}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 60.dp)
                                    .padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Surface(
                                        color = colors.searchFieldSurface,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, colors.ruleHairline)
                                    ) {
                                        Text(
                                            text = page.pageNumber.toString().padStart(2, '0'),
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontFamily = fonts.numeric,
                                                color = colors.inkPrimary
                                            ),
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        HighlightedText(
                                            text = page.name,
                                            query = searchQuery,
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.inkPrimary
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val detail = buildList {
                                            add(LedgerStrings.accountTypeLabel(page.accountType, language))
                                            if (page.villageOrNotes.isNotBlank()) add(page.villageOrNotes)
                                        }.joinToString(" · ")
                                        Text(
                                            text = detail,
                                            style = MaterialTheme.typography.labelMedium.copy(color = colors.inkTertiary),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.width(8.dp))

                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = page.formattedNetBalanceAbs,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontFamily = fonts.numeric,
                                            fontWeight = FontWeight.SemiBold,
                                            color = balanceColor
                                        )
                                    )
                                    Text(
                                        text = page.balanceStatusLabel,
                                        style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary),
                                        maxLines = 1
                                    )
                                }
                            }
                            HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Button(
                    onClick = onOpenNewPageClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = colors.inkOnDark
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("index_open_new_page_button")
                ) {
                    Icon(SimpbookIcons.Plus, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("New Customer / Supplier Account")
                }
            }
        }
    }
}

/**
 * 2. Create New Account Page Modal.
 */
@Composable
fun CreateAccountOverlay(
    prefilledName: String,
    prefilledType: LedgerAccountType,
    language: LedgerLanguage,
    feedbackBanner: FeedbackBannerUi? = null,
    onDismissFeedback: () -> Unit = {},
    onCreateAccount: (
        name: String,
        phone: String,
        type: LedgerAccountType,
        openingBalanceRupees: String,
        notes: String
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors
    var name by remember { mutableStateOf(prefilledName) }
    var phone by remember { mutableStateOf("") }
    var accountType by remember { mutableStateOf(prefilledType) }
    var openingRupees by remember { mutableStateOf("0") }
    var notes by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = colors.elevatedOverlaySurface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, colors.pageBorder),
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.93f)
                .padding(vertical = 16.dp)
                .testTag("create_account_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                OverlayHeader(
                    title = "New Ledger Account",
                    subtitle = "Automatically assigns the next sequential page number.",
                    onClose = onDismiss
                )

                ModalFeedbackSection(
                    feedbackBanner = feedbackBanner,
                    onDismissFeedback = onDismissFeedback
                )

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LedgerAccountType.entries.forEach { t ->
                        SelectablePill(
                            label = LedgerStrings.accountTypeLabel(t, language),
                            selected = accountType == t,
                            onClick = { accountType = t },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                MinimalOutlinedField(
                    value = name,
                    onValueChange = {
                        name = it
                        errorText = null
                    },
                    label = "Account Name *",
                    modifier = Modifier.testTag("new_account_name_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                MinimalOutlinedField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = "Phone Number (Optional)",
                    keyboardType = KeyboardType.Phone
                )

                Spacer(modifier = Modifier.height(10.dp))

                MinimalOutlinedField(
                    value = openingRupees,
                    onValueChange = { openingRupees = it },
                    label = "Opening Balance (₹)",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.testTag("new_account_opening_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                MinimalOutlinedField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = "Address / Notes (Optional)"
                )

                if (errorText != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = errorText!!,
                        style = MaterialTheme.typography.labelMedium.copy(color = colors.creditInk)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("Cancel", color = colors.inkPrimary)
                    }
                    Button(
                        onClick = {
                            if (name.isBlank()) {
                                errorText = "Please enter a customer or supplier name."
                                return@Button
                            }
                            onCreateAccount(name, phone, accountType, openingRupees, notes)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("create_account_submit_button")
                    ) {
                        Text("Create Account")
                    }
                }
            }
        }
    }
}

/**
 * 3. Immutable Audit Log History Sheet for a Ledger Account.
 */
@Composable
fun AuditHistoryOverlay(
    accountName: String,
    pageNumber: Int,
    auditLogs: List<LedgerAuditLogUi>,
    language: LedgerLanguage = LedgerLanguage.ENGLISH,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = colors.elevatedOverlaySurface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, colors.pageBorder),
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.93f)
                .padding(vertical = 16.dp)
                .heightIn(max = 560.dp)
                .testTag("audit_history_dialog")
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                OverlayHeader(
                    title = LedgerStrings.auditHistoryTitle(language),
                    subtitle = LedgerStrings.auditHistorySubtitle(accountName, pageNumber, language),
                    closeContentDescription = LedgerStrings.closeContentDescription(language),
                    onClose = onDismiss
                )

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)

                if (auditLogs.isEmpty()) {
                    Text(
                        text = LedgerStrings.auditHistoryEmptyMessage(language),
                        style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary),
                        modifier = Modifier.padding(vertical = 28.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                    ) {
                        items(auditLogs, key = { it.id }) { log ->
                            val badgeColor = when (log.actionType.uppercase()) {
                                "CORRECTED", "EDITED" -> colors.warningInk
                                "PAYMENT_UNDONE" -> colors.creditInk
                                else -> colors.paymentInk
                            }
                            Column(modifier = Modifier.padding(vertical = 10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = LedgerStrings.auditActionTypeLabel(log.actionType, language),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = badgeColor,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    )
                                    Text(
                                        text = log.formattedTimestamp,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            fontFamily = fonts.numeric,
                                            color = colors.inkTertiary
                                        )
                                    )
                                }
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = log.summary,
                                    style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary)
                                )
                            }
                            HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 4. Offline Synchronization Queue Sheet.
 */
@Composable
fun SyncQueueOverlay(
    syncQueue: List<LedgerSyncItemUi>,
    cloudSyncState: LedgerCloudSyncState = LedgerCloudSyncState.PENDING,
    isSyncing: Boolean = false,
    language: LedgerLanguage = LedgerLanguage.ENGLISH,
    feedbackBanner: FeedbackBannerUi? = null,
    onDismissFeedback: () -> Unit = {},
    onSyncNowClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val pendingOnlyCount = syncQueue.count { it.status == LedgerSyncStatus.PENDING }
    val conflictCount = syncQueue.count { it.status == LedgerSyncStatus.CONFLICT }
    val failedCount = syncQueue.count { it.status == LedgerSyncStatus.FAILED }
    val syncedCount = syncQueue.count { it.status == LedgerSyncStatus.SYNCED }
    val subtitleText = LedgerStrings.syncQueueSummary(
        pendingCount = pendingOnlyCount,
        conflictCount = conflictCount,
        failedCount = failedCount,
        syncedCount = syncedCount,
        language = language
    )

    val overallBg = when (cloudSyncState) {
        LedgerCloudSyncState.SYNCED -> colors.paymentSoftBg
        LedgerCloudSyncState.FAILED -> colors.creditSoftBg
        LedgerCloudSyncState.CONFLICT,
        LedgerCloudSyncState.PENDING,
        LedgerCloudSyncState.SYNCING -> colors.warningSoftBg
        LedgerCloudSyncState.OFFLINE -> colors.searchFieldSurface
    }
    val overallBorder = when (cloudSyncState) {
        LedgerCloudSyncState.SYNCED -> colors.paymentBorder
        LedgerCloudSyncState.FAILED -> colors.creditBorder
        LedgerCloudSyncState.CONFLICT,
        LedgerCloudSyncState.PENDING,
        LedgerCloudSyncState.SYNCING -> colors.warningBorder
        LedgerCloudSyncState.OFFLINE -> colors.pageBorder
    }
    val overallInk = when (cloudSyncState) {
        LedgerCloudSyncState.SYNCED -> colors.paymentInk
        LedgerCloudSyncState.FAILED -> colors.creditInk
        LedgerCloudSyncState.CONFLICT,
        LedgerCloudSyncState.PENDING,
        LedgerCloudSyncState.SYNCING -> colors.warningInk
        LedgerCloudSyncState.OFFLINE -> colors.inkSecondary
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = colors.elevatedOverlaySurface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, colors.pageBorder),
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.93f)
                .padding(vertical = 16.dp)
                .heightIn(max = 580.dp)
                .testTag("sync_queue_dialog")
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                OverlayHeader(
                    title = LedgerStrings.syncQueueTitle(language),
                    subtitle = subtitleText,
                    closeContentDescription = LedgerStrings.closeContentDescription(language),
                    onClose = onDismiss
                )

                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    color = overallBg,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(0.75.dp, overallBorder),
                    modifier = Modifier.testTag("sync_overall_status_chip")
                ) {
                    Text(
                        text = LedgerStrings.cloudSyncStateLabel(cloudSyncState, language),
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = overallInk,
                            fontWeight = FontWeight.SemiBold
                        ),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }

                ModalFeedbackSection(
                    feedbackBanner = feedbackBanner,
                    onDismissFeedback = onDismissFeedback
                )

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)

                LazyColumn(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                ) {
                    if (syncQueue.isEmpty()) {
                        item {
                            Text(
                                text = LedgerStrings.syncQueueEmptyMessage(language),
                                style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary),
                                modifier = Modifier.padding(vertical = 20.dp)
                            )
                        }
                    }
                    items(syncQueue.take(30), key = { it.id }) { item ->
                        val badgeBg = when (item.status) {
                            LedgerSyncStatus.SYNCED -> colors.paymentSoftBg
                            LedgerSyncStatus.FAILED -> colors.creditSoftBg
                            LedgerSyncStatus.CONFLICT,
                            LedgerSyncStatus.PENDING -> colors.warningSoftBg
                        }
                        val badgeBorder = when (item.status) {
                            LedgerSyncStatus.SYNCED -> colors.paymentBorder
                            LedgerSyncStatus.FAILED -> colors.creditBorder
                            LedgerSyncStatus.CONFLICT,
                            LedgerSyncStatus.PENDING -> colors.warningBorder
                        }
                        val badgeInk = when (item.status) {
                            LedgerSyncStatus.SYNCED -> colors.paymentInk
                            LedgerSyncStatus.FAILED -> colors.creditInk
                            LedgerSyncStatus.CONFLICT,
                            LedgerSyncStatus.PENDING -> colors.warningInk
                        }
                        val effectiveReconciled = item.isReconciled ||
                            (item.status == LedgerSyncStatus.SYNCED &&
                                item.statusLabel.equals("Reconciled", ignoreCase = true))
                        val badgeLabel = LedgerStrings.syncItemStatusLabel(
                            status = item.status,
                            isReconciled = effectiveReconciled,
                            language = language
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${item.entityType} · ${item.idempotencyKey.take(20)}",
                                    style = MaterialTheme.typography.labelLarge.copy(color = colors.inkPrimary),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = item.payloadPreview,
                                    style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!item.statusDetail.isNullOrBlank()) {
                                    Text(
                                        text = item.statusDetail,
                                        style = MaterialTheme.typography.labelSmall.copy(color = badgeInk),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                color = badgeBg,
                                shape = RoundedCornerShape(999.dp),
                                border = BorderStroke(0.75.dp, badgeBorder)
                            ) {
                                Text(
                                    text = badgeLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = badgeInk,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Button(
                    onClick = onSyncNowClick,
                    enabled = !isSyncing,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = colors.inkOnDark
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("process_sync_queue_button")
                ) {
                    Text(
                        text = if (isSyncing) {
                            LedgerStrings.syncingButtonLabel(language)
                        } else {
                            LedgerStrings.processSyncQueueButtonLabel(language)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * 5. Merchant & PIN Security Settings Modal.
 */
@Composable
fun MerchantSettingsOverlay(
    shopName: String,
    isPinEnabled: Boolean,
    isVoiceResponseEnabled: Boolean,
    language: LedgerLanguage = LedgerLanguage.ENGLISH,
    themeMode: LedgerThemeMode = LedgerThemeMode.LIGHT,
    offlineVoicePacks: List<OfflineVoicePackUiState> = emptyList(),
    cloudAccount: CloudAccountUiState = CloudAccountUiState(),
    canLoadDevDemoData: Boolean = false,
    feedbackBanner: FeedbackBannerUi? = null,
    onDismissFeedback: () -> Unit = {},
    onLoadDevDemoData: () -> Unit = {},
    onSaveSettings: (newPin: String, updatedShopName: String) -> Unit,
    onDisablePin: () -> Unit,
    onLockNow: () -> Unit,
    onToggleVoiceResponse: (Boolean) -> Unit,
    onSelectThemeMode: (LedgerThemeMode) -> Unit = {},
    onDownloadOfflineVoicePack: (LedgerLanguage) -> Unit = {},
    onDeleteOfflineVoicePack: (LedgerLanguage) -> Unit = {},
    onOpenCloudAuth: () -> Unit = {},
    onRetryCloudVerification: () -> Unit = {},
    onSignOutCloud: () -> Unit = {},
    onDismissCloudAuthNotice: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors
    var editedShopName by remember { mutableStateOf(shopName) }
    var newPin by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = colors.elevatedOverlaySurface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, colors.pageBorder),
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.93f)
                .padding(vertical = 16.dp)
                .testTag("merchant_settings_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                OverlayHeader(
                    title = LedgerStrings.shopAndSecurityTitle(language),
                    subtitle = LedgerStrings.shopAndSecuritySubtitle(language),
                    closeContentDescription = LedgerStrings.closeContentDescription(language),
                    onClose = onDismiss
                )

                ModalFeedbackSection(
                    feedbackBanner = feedbackBanner,
                    onDismissFeedback = onDismissFeedback
                )

                Spacer(modifier = Modifier.height(14.dp))

                MinimalOutlinedField(
                    value = editedShopName,
                    onValueChange = { editedShopName = it },
                    label = LedgerStrings.shopNameLabel(language)
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = LedgerStrings.spokenConfirmationsTitle(language),
                            style = MaterialTheme.typography.titleMedium.copy(color = colors.inkPrimary)
                        )
                        Text(
                            text = LedgerStrings.spokenConfirmationsSubtitle(language),
                            style = MaterialTheme.typography.labelMedium.copy(color = colors.inkTertiary)
                        )
                    }
                    Switch(
                        checked = isVoiceResponseEnabled,
                        onCheckedChange = onToggleVoiceResponse
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                Spacer(modifier = Modifier.height(12.dp))

                // Feature 4: Light / Dark Appearance Selection
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = LedgerStrings.appearanceTitle(language),
                        style = MaterialTheme.typography.titleMedium.copy(
                            color = colors.inkPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                    Text(
                        text = LedgerStrings.appearanceSubtitle(language),
                        style = MaterialTheme.typography.labelMedium.copy(color = colors.inkTertiary)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        color = colors.searchFieldSurface,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(modifier = Modifier.padding(3.dp)) {
                            ModeSegmentButton(
                                label = LedgerStrings.lightThemeLabel(language),
                                selected = themeMode == LedgerThemeMode.LIGHT,
                                onClick = { onSelectThemeMode(LedgerThemeMode.LIGHT) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("theme_mode_light")
                            )
                            ModeSegmentButton(
                                label = LedgerStrings.darkThemeLabel(language),
                                selected = themeMode == LedgerThemeMode.DARK,
                                onClick = { onSelectThemeMode(LedgerThemeMode.DARK) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("theme_mode_dark")
                            )
                        }
                    }
                }

                // Feature 1: Offline Voice Packs (EN / HI / TE)
                if (offlineVoicePacks.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                    Spacer(modifier = Modifier.height(12.dp))
                    OfflineVoicePacksSection(
                        packs = offlineVoicePacks,
                        language = language,
                        onDownload = onDownloadOfflineVoicePack,
                        onDelete = onDeleteOfflineVoicePack
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                Spacer(modifier = Modifier.height(12.dp))

                OutlinedTextField(
                    value = newPin,
                    onValueChange = { if (it.length <= 4 && it.all { ch -> ch.isDigit() }) newPin = it },
                    label = {
                        Text(
                            if (isPinEnabled) {
                                LedgerStrings.changePinLabel(language)
                            } else {
                                LedgerStrings.setPinLabel(language)
                            }
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    colors = minimalTextFieldColors(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pin_setup_input")
                )

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isPinEnabled) {
                        OutlinedButton(
                            onClick = onDisablePin,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Text(
                                text = LedgerStrings.removePinButtonLabel(language),
                                color = colors.creditInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onLockNow()
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Text(
                                text = LedgerStrings.lockNowButtonLabel(language),
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Button(
                        onClick = { onSaveSettings(newPin, editedShopName) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.2f)
                            .height(48.dp)
                            .testTag("save_pin_settings_button")
                    ) {
                        Text(
                            text = LedgerStrings.saveSettingsButtonLabel(language),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))
                HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                Spacer(modifier = Modifier.height(16.dp))

                CloudAccountSettingsSection(
                    cloudAccount = cloudAccount,
                    language = language,
                    onOpenCloudAuth = onOpenCloudAuth,
                    onRetryVerification = onRetryCloudVerification,
                    onSignOutConfirmed = onSignOutCloud,
                    onDismissNotice = onDismissCloudAuthNotice
                )

                if (canLoadDevDemoData) {
                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = onLoadDevDemoData,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("load_dev_demo_data_button")
                    ) {
                        Text(
                            text = LedgerStrings.loadDevDemoDataLabel(language),
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * 6. Minimalist Shopkeeper PIN Lock Screen.
 */
@Composable
fun MerchantPinLockScreen(
    shopName: String,
    language: LedgerLanguage = LedgerLanguage.ENGLISH,
    onUnlockAttempt: (String, (String) -> Unit) -> Unit
) {
    val colors = SimpbookDesign.colors
    var enteredPin by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvasBackground)
            .padding(24.dp)
            .testTag("pin_lock_screen"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = colors.ledgerSurface,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, colors.pageBorder),
            shadowElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp)
        ) {
            Column(
                modifier = Modifier.padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    color = colors.searchFieldSurface,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colors.ruleHairline),
                    modifier = Modifier.size(60.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = SimpbookIcons.Lock,
                            contentDescription = LedgerStrings.pinLockPrompt(language),
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = shopName.ifBlank { "Simpbook" },
                    style = MaterialTheme.typography.headlineMedium.copy(color = colors.inkPrimary),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = LedgerStrings.pinLockPrompt(language),
                    style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary),
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(20.dp))

                OutlinedTextField(
                    value = enteredPin,
                    onValueChange = {
                        if (it.length <= 4 && it.all { ch -> ch.isDigit() }) {
                            enteredPin = it
                            errorMessage = null
                        }
                    },
                    label = { Text(LedgerStrings.fourDigitPinLabel(language)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    colors = minimalTextFieldColors(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("unlock_pin_input")
                )

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.labelMedium.copy(color = colors.creditInk)
                    )
                }

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = {
                        onUnlockAttempt(enteredPin) { err -> errorMessage = err }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentPrimary,
                        contentColor = colors.inkOnDark
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("unlock_pin_submit_button")
                ) {
                    Text(
                        text = LedgerStrings.unlockLedgerButtonLabel(language),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
