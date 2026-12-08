package com.shivapeddi.simpbook.composeapp.components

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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesign
import com.shivapeddi.simpbook.composeapp.design.SimpbookIcons
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountPageUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import com.shivapeddi.simpbook.composeapp.ledger.TransactionItemParser
import com.shivapeddi.simpbook.composeapp.ledger.TransactionPaymentRecordUi
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi

/**
 * Dedicated Apple-inspired Digital Ruled Ledger Page for a single Customer or Supplier.
 *
 * Features:
 * - Clean luminous ledger sheet with refined architectural hairline rules (no skeuomorphic paper texture).
 * - Customer header with Page identifier, Account Type pill, Customer Name, Phone/Notes, Audit History action,
 *   and prominent tabular Outstanding Balance with understated Credit / Paid inline totals.
 * - Persistent per-customer search bar supporting date, amount, description, product names, and quantities.
 * - Chronological transaction list with single-expanded-at-a-time interaction and smooth spring animation.
 */
@Composable
fun CustomerLedgerPage(
    page: LedgerAccountPageUi,
    language: LedgerLanguage,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSearchFocusChange: (Boolean) -> Unit,
    onAddManualEntry: (LedgerTransactionType) -> Unit,
    onCorrectTransaction: (TransactionRecordUi) -> Unit = {},
    onEditTransaction: (TransactionRecordUi) -> Unit = onCorrectTransaction,
    onMarkPaidTransaction: (TransactionRecordUi) -> Unit = {},
    onUndoPayment: (TransactionRecordUi, TransactionPaymentRecordUi) -> Unit = { _, _ -> },
    onViewAuditHistory: () -> Unit,
    onTapVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    // Only one transaction is expanded at a time on each customer page
    var expandedTransactionId by rememberSaveable(page.id) { mutableStateOf<String?>(null) }

    val listState = rememberLazyListState()
    val newestTransactionId = page.transactions.firstOrNull()?.id
    var previousNewestTransactionId by remember(page.id) { mutableStateOf(newestTransactionId) }

    // Reveal newly added top records smoothly when prepended to the reverse-chronological ledger
    LaunchedEffect(page.id, newestTransactionId) {
        if (newestTransactionId != null &&
            previousNewestTransactionId != null &&
            newestTransactionId != previousNewestTransactionId &&
            searchQuery.isBlank()
        ) {
            listState.animateScrollToItem(0)
        }
        previousNewestTransactionId = newestTransactionId
    }

    val filteredTransactions = remember(page.transactions, searchQuery) {
        if (searchQuery.isBlank()) {
            page.transactions
        } else {
            page.transactions.filter { tx ->
                TransactionItemParser.matchesSearch(tx, searchQuery)
            }
        }
    }

    val defaultCreditType = if (page.accountType == LedgerAccountType.CUSTOMER) {
        LedgerTransactionType.CREDIT_GIVEN
    } else {
        LedgerTransactionType.SUPPLIER_PURCHASE
    }
    val defaultPaymentType = if (page.accountType == LedgerAccountType.CUSTOMER) {
        LedgerTransactionType.PAYMENT_RECEIVED
    } else {
        LedgerTransactionType.SUPPLIER_PAYMENT
    }

    Surface(
        color = colors.ledgerSurface,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, colors.pageBorder),
        shadowElevation = 2.dp,
        modifier = modifier
            .fillMaxSize()
            .testTag("customer_ledger_page_${page.pageNumber}")
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            // In landscape or compact heights, scroll the header/search/actions with the ledger
            // entries so the transaction list is never squeezed to zero height.
            val isCompactHeight = maxHeight < 420.dp

            Column(modifier = Modifier.fillMaxSize()) {
                if (!isCompactHeight) {
                    LedgerHeaderChrome(
                        page = page,
                        language = language,
                        searchQuery = searchQuery,
                        matchCount = filteredTransactions.size,
                        defaultCreditType = defaultCreditType,
                        defaultPaymentType = defaultPaymentType,
                        onSearchQueryChange = onSearchQueryChange,
                        onSearchFocusChange = onSearchFocusChange,
                        onAddManualEntry = onAddManualEntry,
                        onViewAuditHistory = onViewAuditHistory
                    )
                }

                // ── REVERSE CHRONOLOGICAL RULED TRANSACTION LIST (NEWEST FIRST) ──
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .drawBehind {
                            // Subtle digital ruled notebook lines in empty tail space beneath records
                            val spacingPx = 54.dp.toPx()
                            var y = spacingPx
                            val padPx = 20.dp.toPx()
                            while (y < size.height) {
                                drawLine(
                                    color = colors.ruleHairline.copy(alpha = 0.5f),
                                    start = Offset(padPx, y),
                                    end = Offset(size.width - padPx, y),
                                    strokeWidth = 0.75.dp.toPx()
                                )
                                y += spacingPx
                            }
                        }
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("ledger_transactions_list_${page.id}"),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        if (isCompactHeight) {
                            item(key = "compact_header_${page.id}") {
                                LedgerHeaderChrome(
                                    page = page,
                                    language = language,
                                    searchQuery = searchQuery,
                                    matchCount = filteredTransactions.size,
                                    defaultCreditType = defaultCreditType,
                                    defaultPaymentType = defaultPaymentType,
                                    onSearchQueryChange = onSearchQueryChange,
                                    onSearchFocusChange = onSearchFocusChange,
                                    onAddManualEntry = onAddManualEntry,
                                    onViewAuditHistory = onViewAuditHistory
                                )
                            }
                        }

                        ledgerTransactionItems(
                            page = page,
                            filteredTransactions = filteredTransactions,
                            expandedTransactionId = expandedTransactionId,
                            searchQuery = searchQuery,
                            language = language,
                            defaultCreditType = defaultCreditType,
                            onSearchQueryChange = onSearchQueryChange,
                            onToggleExpand = { recordId ->
                                expandedTransactionId = if (expandedTransactionId == recordId) null else recordId
                            },
                            onEditTransaction = onEditTransaction,
                            onMarkPaidTransaction = onMarkPaidTransaction,
                            onUndoPayment = onUndoPayment,
                            onTapVoice = onTapVoice,
                            onAddManualEntry = onAddManualEntry
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LedgerHeaderChrome(
    page: LedgerAccountPageUi,
    language: LedgerLanguage,
    searchQuery: String,
    matchCount: Int,
    defaultCreditType: LedgerTransactionType,
    defaultPaymentType: LedgerTransactionType,
    onSearchQueryChange: (String) -> Unit,
    onSearchFocusChange: (Boolean) -> Unit,
    onAddManualEntry: (LedgerTransactionType) -> Unit,
    onViewAuditHistory: () -> Unit
) {
    val colors = SimpbookDesign.colors
    CustomerPageHeader(
        page = page,
        language = language,
        onViewAuditHistory = onViewAuditHistory
    )

    HorizontalDivider(
        thickness = 1.dp,
        color = colors.ruleHairline,
        modifier = Modifier.padding(horizontal = 20.dp)
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        LedgerSearchBar(
            query = searchQuery,
            placeholder = LedgerStrings.searchPlaceholder(language),
            matchCount = matchCount,
            totalCount = page.transactions.size,
            accountId = page.id,
            onQueryChange = onSearchQueryChange,
            onFocusChange = onSearchFocusChange
        )
    }

    QuickActionStrip(
        defaultCreditType = defaultCreditType,
        defaultPaymentType = defaultPaymentType,
        language = language,
        onAddManualEntry = onAddManualEntry
    )

    Spacer(modifier = Modifier.height(12.dp))

    RuledColumnHeader(language = language)

    HorizontalDivider(
        thickness = 1.25.dp,
        color = colors.recordDivider,
        modifier = Modifier.padding(horizontal = 20.dp)
    )
}

private fun LazyListScope.ledgerTransactionItems(
    page: LedgerAccountPageUi,
    filteredTransactions: List<TransactionRecordUi>,
    expandedTransactionId: String?,
    searchQuery: String,
    language: LedgerLanguage,
    defaultCreditType: LedgerTransactionType,
    onSearchQueryChange: (String) -> Unit,
    onToggleExpand: (String) -> Unit,
    onEditTransaction: (TransactionRecordUi) -> Unit,
    onMarkPaidTransaction: (TransactionRecordUi) -> Unit,
    onUndoPayment: (TransactionRecordUi, TransactionPaymentRecordUi) -> Unit,
    onTapVoice: () -> Unit,
    onAddManualEntry: (LedgerTransactionType) -> Unit
) {
    if (page.transactions.isEmpty()) {
        if (searchQuery.isBlank() && page.openingBalancePaise > 0L) {
            item(key = "opening_balance_${page.id}") {
                RuledOpeningBalanceLine(
                    date = page.formattedCreatedDate,
                    formattedAmount = page.formattedOpeningBalance,
                    label = LedgerStrings.openingBalanceLabel(language)
                )
            }
        }
        item(key = "empty_ledger_${page.id}") {
            EmptyLedgerPageState(
                accountName = page.name,
                language = language,
                onTapVoice = onTapVoice,
                onTapManual = { onAddManualEntry(defaultCreditType) }
            )
        }
    } else if (filteredTransactions.isEmpty()) {
        item(key = "empty_search_${page.id}") {
            EmptySearchResultsState(
                query = searchQuery,
                language = language,
                onClearSearch = { onSearchQueryChange("") }
            )
        }
    } else {
        items(
            items = filteredTransactions,
            key = { it.id }
        ) { record ->
            val isExpanded = expandedTransactionId == record.id
            ExpandableTransactionRow(
                record = record,
                isExpanded = isExpanded,
                searchQuery = searchQuery,
                language = language,
                accountType = page.accountType,
                onToggleExpand = { onToggleExpand(record.id) },
                onEditClick = { onEditTransaction(record) },
                onMarkPaidClick = { onMarkPaidTransaction(record) },
                onUndoPaymentClick = { payment -> onUndoPayment(record, payment) }
            )
        }

        // Historical opening balance appears beneath the oldest record in reverse-chronological order
        if (searchQuery.isBlank() && page.openingBalancePaise > 0L) {
            item(key = "opening_balance_${page.id}") {
                RuledOpeningBalanceLine(
                    date = page.formattedCreatedDate,
                    formattedAmount = page.formattedOpeningBalance,
                    label = LedgerStrings.openingBalanceLabel(language)
                )
            }
        }
    }
}

@Composable
private fun QuickActionStrip(
    defaultCreditType: LedgerTransactionType,
    defaultPaymentType: LedgerTransactionType,
    language: LedgerLanguage,
    onAddManualEntry: (LedgerTransactionType) -> Unit
) {
    val colors = SimpbookDesign.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        QuickLedgerActionPill(
            label = LedgerStrings.transactionTypeLabel(defaultCreditType, language),
            accentColor = colors.creditInk,
            softBg = colors.creditSoftBg,
            borderColor = colors.creditBorder,
            isCredit = true,
            onClick = { onAddManualEntry(defaultCreditType) },
            modifier = Modifier
                .weight(1f)
                .testTag("manual_udhaar_button")
        )
        QuickLedgerActionPill(
            label = LedgerStrings.transactionTypeLabel(defaultPaymentType, language),
            accentColor = colors.paymentInk,
            softBg = colors.paymentSoftBg,
            borderColor = colors.paymentBorder,
            isCredit = false,
            onClick = { onAddManualEntry(defaultPaymentType) },
            modifier = Modifier
                .weight(1f)
                .testTag("manual_jama_button")
        )
    }
}

@Composable
private fun RuledColumnHeader(language: LedgerLanguage) {
    val colors = SimpbookDesign.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = when (language) {
                LedgerLanguage.ENGLISH -> "DATE"
                LedgerLanguage.HINDI -> "तारीख"
                LedgerLanguage.TELUGU -> "తేదీ"
            },
            style = MaterialTheme.typography.labelSmall.copy(
                color = colors.inkTertiary,
                letterSpacing = 0.8.sp
            ),
            modifier = Modifier.width(86.dp)
        )
        Text(
            text = when (language) {
                LedgerLanguage.ENGLISH -> "AMOUNT & PARTICULARS"
                LedgerLanguage.HINDI -> "राशि और विवरण"
                LedgerLanguage.TELUGU -> "మొత్తం & వివరాలు"
            },
            style = MaterialTheme.typography.labelSmall.copy(
                color = colors.inkTertiary,
                letterSpacing = 0.8.sp
            ),
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun CustomerPageHeader(
    page: LedgerAccountPageUi,
    language: LedgerLanguage,
    onViewAuditHistory: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    val balanceColor = when {
        page.netBalancePaise == 0L -> colors.inkSecondary
        page.netBalancePaise > 0L -> colors.creditInk
        else -> colors.paymentInk
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 14.dp)
    ) {
        // Metadata row: PAGE 01 · Customer + Audit history icon
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = LedgerStrings.pageLabel(page.pageNumber, language),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = fonts.numeric,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.inkTertiary,
                        letterSpacing = 1.sp
                    ),
                    modifier = Modifier.testTag("page_number_badge")
                )
                Surface(
                    color = colors.searchFieldSurface,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(0.75.dp, colors.ruleHairline)
                ) {
                    Text(
                        text = LedgerStrings.accountTypeLabel(page.accountType, language),
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = colors.inkSecondary,
                            fontWeight = FontWeight.Medium
                        ),
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }

            IconButton(
                onClick = onViewAuditHistory,
                modifier = Modifier
                    .size(44.dp)
                    .testTag("audit_history_button")
            ) {
                Icon(
                    imageVector = SimpbookIcons.History,
                    contentDescription = "Audit history",
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(19.dp)
                )
            }
        }

        // Main identity + Outstanding Balance row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = page.name,
                    style = MaterialTheme.typography.headlineLarge.copy(
                        color = colors.inkPrimary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("current_account_name")
                )

                val subtitle = buildList {
                    if (page.phoneNumber.isNotBlank()) add(page.phoneNumber)
                    if (page.villageOrNotes.isNotBlank()) add(page.villageOrNotes)
                }.joinToString(" · ")

                if (subtitle.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = colors.inkTertiary
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = page.formattedNetBalanceAbs,
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontFamily = fonts.numeric,
                        fontWeight = FontWeight.SemiBold,
                        color = balanceColor
                    ),
                    modifier = Modifier.testTag("net_balance_amount")
                )
                Text(
                    text = page.balanceStatusLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = balanceColor.copy(alpha = 0.85f),
                        fontWeight = FontWeight.Medium
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (page.requiresReconciliation) {
                    Text(
                        text = "Sync Conflict · Pull to Reconcile",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = colors.warningInk,
                            fontWeight = FontWeight.SemiBold
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("account_conflict_status_badge")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Understated inline financial summary strip (no bulky colorful cards)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            InlineMetricPair(
                label = LedgerStrings.totalAdditionsLabel(page.accountType, language),
                value = page.formattedTotalAdditions,
                valueColor = colors.inkPrimary
            )
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(14.dp)
                    .background(colors.ruleHairline)
            )
            InlineMetricPair(
                label = LedgerStrings.totalReductionsLabel(page.accountType, language),
                value = page.formattedTotalReductions,
                valueColor = colors.paymentInk
            )
        }
    }
}

@Composable
private fun InlineMetricPair(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(color = colors.inkTertiary)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(
                fontFamily = fonts.numeric,
                fontWeight = FontWeight.SemiBold,
                color = valueColor
            )
        )
    }
}

@Composable
private fun QuickLedgerActionPill(
    label: String,
    accentColor: androidx.compose.ui.graphics.Color,
    softBg: androidx.compose.ui.graphics.Color,
    borderColor: androidx.compose.ui.graphics.Color,
    isCredit: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = softBg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .defaultMinSize(minHeight = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = if (isCredit) SimpbookIcons.ArrowUpRight else SimpbookIcons.ArrowDownLeft,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    color = accentColor,
                    fontSize = 12.5.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RuledOpeningBalanceLine(
    date: String,
    formattedAmount: String,
    label: String
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.ledgerSubtleSurface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = date,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = fonts.numeric,
                    color = colors.inkTertiary,
                    fontSize = 11.5.sp
                ),
                modifier = Modifier.width(86.dp)
            )
            Text(
                text = formattedAmount,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = fonts.numeric,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    color = colors.inkSecondary
                )
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = colors.inkSecondary
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = colors.recordDivider,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
    }
}

@Composable
private fun EmptyLedgerPageState(
    accountName: String,
    language: LedgerLanguage,
    onTapVoice: () -> Unit,
    onTapManual: () -> Unit
) {
    val colors = SimpbookDesign.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            color = colors.searchFieldSurface,
            shape = CircleShape,
            border = BorderStroke(1.dp, colors.ruleHairline),
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .clickable { onTapVoice() }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = SimpbookIcons.Mic,
                    contentDescription = "Start voice entry",
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = LedgerStrings.emptyLedgerTitle(accountName, language),
            style = MaterialTheme.typography.titleLarge.copy(color = colors.inkPrimary),
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = LedgerStrings.emptyLedgerSubtitle(language),
            style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary),
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(16.dp))
        Surface(
            color = colors.accentPrimary,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .defaultMinSize(minHeight = 44.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable { onTapManual() }
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Icon(
                    imageVector = SimpbookIcons.Plus,
                    contentDescription = null,
                    tint = colors.inkOnDark,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = LedgerStrings.addEntryLabel(language),
                    style = MaterialTheme.typography.labelLarge.copy(color = colors.inkOnDark)
                )
            }
        }
    }
}

@Composable
private fun EmptySearchResultsState(
    query: String,
    language: LedgerLanguage,
    onClearSearch: () -> Unit
) {
    val colors = SimpbookDesign.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = SimpbookIcons.Search,
            contentDescription = null,
            tint = colors.inkTertiary,
            modifier = Modifier.size(28.dp)
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = LedgerStrings.noSearchMatchesTitle(query, language),
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.SemiBold,
                color = colors.inkPrimary
            ),
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = LedgerStrings.noSearchMatchesSubtitle(language),
            style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary),
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(12.dp))
        Surface(
            color = colors.searchFieldSurface,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, colors.recordDivider),
            modifier = Modifier
                .defaultMinSize(minHeight = 44.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable { onClearSearch() }
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Text(
                    text = "Clear search",
                    style = MaterialTheme.typography.labelLarge.copy(color = colors.inkPrimary)
                )
            }
        }
    }
}
