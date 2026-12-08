package com.shivapeddi.simpbook.composeapp.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesign
import com.shivapeddi.simpbook.composeapp.design.SimpbookIcons
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import com.shivapeddi.simpbook.composeapp.ledger.TransactionItemParser
import com.shivapeddi.simpbook.composeapp.ledger.TransactionLineItem
import com.shivapeddi.simpbook.composeapp.ledger.TransactionPaymentRecordUi
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi

private const val INITIAL_VISIBLE_ITEM_BATCH = 10

/**
 * Digital Ruled Ledger Transaction Line.
 *
 * - Collapsed: Occupies one clean ruled line with Date FIRST -> Semantic Credit/Payment indicator
 *   + Amount -> Description (e.g., `02 Dec 2026  •  ₹599  •  Groceries · 23 items`) + optional
 *   Paid/Partial badge + rotating chevron.
 * - Strike-through is shown ONLY when fully paid (`isFullyPaid`) or superseded by historical
 *   correction (`isReversedByCorrection`) — never on in-place edits or partial payments.
 * - Expanded: Smoothly reveals complete metadata, numbered itemized product list, payment summary
 *   & payment history with Undo Paid (Customer Udhaar), transaction total, running balance, and
 *   Edit / Paid actions.
 */
@Composable
fun ExpandableTransactionRow(
    record: TransactionRecordUi,
    isExpanded: Boolean,
    searchQuery: String,
    language: LedgerLanguage,
    onToggleExpand: () -> Unit,
    onCorrectClick: () -> Unit = {},
    accountType: LedgerAccountType = LedgerAccountType.CUSTOMER,
    onEditClick: () -> Unit = onCorrectClick,
    onMarkPaidClick: () -> Unit = {},
    onUndoPaymentClick: (TransactionPaymentRecordUi) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts
    val haptics = LocalHapticFeedback.current

    val isReversed = record.isReversedByCorrection
    val isCustomerUdhaar = accountType == LedgerAccountType.CUSTOMER &&
        record.type == LedgerTransactionType.CREDIT_GIVEN
    val isFullyPaidUdhaar = isCustomerUdhaar && record.isFullyPaid && !isReversed
    val isPartiallyPaidUdhaar = isCustomerUdhaar && record.isPartiallyPaid && !isReversed
    val isStruckThrough = isReversed || isFullyPaidUdhaar
    val isAddition = record.type.increasesBalance

    val semanticInk = when {
        isStruckThrough -> colors.inkTertiary
        isAddition -> colors.creditInk
        else -> colors.paymentInk
    }
    val semanticSoftBg = when {
        isStruckThrough -> colors.searchFieldSurface
        isAddition -> colors.creditSoftBg
        else -> colors.paymentSoftBg
    }
    val semanticBorder = when {
        isStruckThrough -> colors.ruleHairline
        isAddition -> colors.creditBorder
        else -> colors.paymentBorder
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "chevron_rotation"
    )

    val matchedSubItems = remember(record, searchQuery) {
        if (searchQuery.isBlank()) emptyList()
        else TransactionItemParser.matchingItems(record, searchQuery)
    }

    val textDecoration = if (isStruckThrough) TextDecoration.LineThrough else TextDecoration.None

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(if (isExpanded) colors.ledgerSubtleSurface else colors.ledgerSurface)
            .testTag("transaction_row_${record.id}")
    ) {
        // ── COLLAPSED COMPACT RULED LINE (Date ALWAYS precedes transaction details) ──
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 54.dp)
                .clickable {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleExpand()
                }
                .padding(horizontal = 20.dp, vertical = 13.dp)
                .testTag("transaction_row_header_${record.id}")
        ) {
            val isVeryNarrow = maxWidth < 310.dp

            Column(modifier = Modifier.fillMaxWidth()) {
                if (isVeryNarrow) {
                    // Compact responsive fallback for very narrow screens / high font scaling:
                    // Date remains strictly first on top-left.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HighlightedText(
                            text = record.formattedDate,
                            query = searchQuery,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = fonts.numeric,
                                color = colors.inkSecondary,
                                textDecoration = textDecoration
                            )
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(semanticInk)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            HighlightedText(
                                text = record.formattedAmount,
                                query = searchQuery,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = fonts.numeric,
                                    fontWeight = FontWeight.SemiBold,
                                    color = semanticInk,
                                    textDecoration = textDecoration
                                )
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = SimpbookIcons.ChevronDown,
                                contentDescription = if (isExpanded) "Collapse transaction" else "Expand transaction",
                                tint = colors.inkTertiary,
                                modifier = Modifier
                                    .size(16.dp)
                                    .rotate(chevronRotation)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    HighlightedText(
                        text = record.collapsedDescription,
                        query = searchQuery,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = if (isReversed) colors.inkTertiary else colors.inkPrimary,
                            textDecoration = textDecoration
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    // Primary single compact ruled line: Date -> Amount -> Description -> Chevron
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // 1. Date FIRST
                        HighlightedText(
                            text = record.formattedDate,
                            query = searchQuery,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = fonts.numeric,
                                color = colors.inkSecondary,
                                fontSize = 11.5.sp,
                                textDecoration = textDecoration
                            ),
                            maxLines = 1,
                            modifier = Modifier.width(86.dp)
                        )

                        // 2. Semantic Credit/Payment dot + Amount
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(semanticInk)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        HighlightedText(
                            text = record.formattedAmount,
                            query = searchQuery,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = fonts.numeric,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.5.sp,
                                color = semanticInk,
                                textDecoration = textDecoration
                            ),
                            maxLines = 1
                        )

                        Spacer(modifier = Modifier.width(10.dp))

                        // 3. Description (e.g. "Groceries · 23 items")
                        HighlightedText(
                            text = record.collapsedDescription,
                            query = searchQuery,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = if (isStruckThrough) colors.inkTertiary else colors.inkPrimary,
                                fontWeight = if (isExpanded) FontWeight.Medium else FontWeight.Normal,
                                textDecoration = textDecoration
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        Spacer(modifier = Modifier.width(8.dp))

                        Icon(
                            imageVector = SimpbookIcons.ChevronDown,
                            contentDescription = if (isExpanded) "Collapse transaction" else "Expand transaction",
                            tint = colors.inkTertiary,
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(chevronRotation)
                        )
                    }
                }

                // Compact Paid / Partial Paid status chip on Customer Udhaar rows
                if (isFullyPaidUdhaar || isPartiallyPaidUdhaar) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isFullyPaidUdhaar) {
                            StatusMiniChip(
                                label = LedgerStrings.paidBadgeLabel(language),
                                textColor = colors.paymentInk,
                                bgColor = colors.paymentSoftBg,
                                borderColor = colors.paymentBorder,
                                modifier = Modifier.testTag("paid_badge_${record.id}")
                            )
                        } else if (isPartiallyPaidUdhaar) {
                            StatusMiniChip(
                                label = LedgerStrings.partialPaidBadgeLabel(
                                    formattedRemaining = record.formattedRemainingBalance,
                                    language = language
                                ),
                                textColor = colors.warningInk,
                                bgColor = colors.warningSoftBg,
                                borderColor = colors.warningBorder,
                                modifier = Modifier.testTag("partial_paid_badge_${record.id}")
                            )
                        }
                    }
                }

                // Inline matched-product hint when collapsed during active search
                if (!isExpanded && matchedSubItems.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    val previewItem = matchedSubItems.first()
                    val previewText = buildString {
                        append("Match: ")
                        append(previewItem.name)
                        if (previewItem.quantity.isNotBlank()) append(" — ${previewItem.quantity}")
                        if (previewItem.formattedPrice != null) append(" — ${previewItem.formattedPrice}")
                        if (matchedSubItems.size > 1) append(" (+${matchedSubItems.size - 1} more)")
                    }
                    HighlightedText(
                        text = previewText,
                        query = searchQuery,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = colors.inkSecondary
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // ── EXPANDED DETAIL PANEL (Smooth spring expand/collapse) ──
        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            ) + fadeIn(),
            exit = shrinkVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            ) + fadeOut()
        ) {
            ExpandedTransactionDetailContent(
                record = record,
                accountType = accountType,
                searchQuery = searchQuery,
                language = language,
                semanticInk = semanticInk,
                semanticSoftBg = semanticSoftBg,
                semanticBorder = semanticBorder,
                onEditClick = onEditClick,
                onMarkPaidClick = onMarkPaidClick,
                onUndoPaymentClick = onUndoPaymentClick
            )
        }

        // Strong yet refined horizontal rule separating transaction records
        HorizontalDivider(
            thickness = 1.dp,
            color = colors.recordDivider,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
    }
}

@Composable
private fun ExpandedTransactionDetailContent(
    record: TransactionRecordUi,
    accountType: LedgerAccountType,
    searchQuery: String,
    language: LedgerLanguage,
    semanticInk: androidx.compose.ui.graphics.Color,
    semanticSoftBg: androidx.compose.ui.graphics.Color,
    semanticBorder: androidx.compose.ui.graphics.Color,
    onEditClick: () -> Unit,
    onMarkPaidClick: () -> Unit,
    onUndoPaymentClick: (TransactionPaymentRecordUi) -> Unit
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp)
            .testTag("transaction_expanded_detail_${record.id}")
    ) {
        // Subtle hairline separating collapsed header from detail body
        HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
        Spacer(modifier = Modifier.height(12.dp))

        // Row 1: Complete headline ("02 Dec 2026 — ₹599") + Semantic Type Badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            HighlightedText(
                text = "${record.formattedDate}  —  ${record.formattedAmount}",
                query = searchQuery,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontFamily = fonts.numeric,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.inkPrimary
                )
            )

            Surface(
                color = semanticSoftBg,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, semanticBorder)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = if (record.type.increasesBalance) {
                            SimpbookIcons.ArrowUpRight
                        } else {
                            SimpbookIcons.ArrowDownLeft
                        },
                        contentDescription = null,
                        tint = semanticInk,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = LedgerStrings.transactionTypeLabel(record.type, language),
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = semanticInk,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                }
            }
        }

        // Optional status pills: Backdated / Audit Correction / Superseded
        if (record.isBackdated || record.isReversedByCorrection || record.isCorrectionEntry) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (record.isBackdated) {
                    StatusMiniChip(
                        label = LedgerStrings.backdatedLabel(language),
                        textColor = colors.warningInk,
                        bgColor = colors.warningSoftBg,
                        borderColor = colors.warningBorder
                    )
                }
                if (record.isReversedByCorrection) {
                    StatusMiniChip(
                        label = LedgerStrings.supersededByCorrectionLabel(language),
                        textColor = colors.warningInk,
                        bgColor = colors.warningSoftBg,
                        borderColor = colors.warningBorder
                    )
                } else if (record.isCorrectionEntry) {
                    StatusMiniChip(
                        label = LedgerStrings.auditCorrectionLabel(language),
                        textColor = colors.warningInk,
                        bgColor = colors.warningSoftBg,
                        borderColor = colors.warningBorder
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Category / Description heading (e.g., "Groceries")
        HighlightedText(
            text = record.categoryTitle,
            query = searchQuery,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.SemiBold,
                color = colors.inkPrimary
            )
        )

        // Itemized Product List (supports 1 to 30+ products cleanly)
        if (record.items.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            ProductItemList(
                transactionId = record.id,
                items = record.items,
                searchQuery = searchQuery
            )
        }

        // Optional Voice Transcript citation
        if (!record.voiceTranscript.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                color = colors.ledgerSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, colors.ruleHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Icon(
                        imageVector = SimpbookIcons.Mic,
                        contentDescription = null,
                        tint = colors.inkTertiary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    HighlightedText(
                        text = "\"${record.voiceTranscript}\"",
                        query = searchQuery,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = colors.inkSecondary,
                            fontSize = 12.5.sp
                        )
                    )
                }
            }
        }

        // Optional Correction Reason
        if (!record.correctionReason.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            HighlightedText(
                text = LedgerStrings.correctionNoteLabel(record.correctionReason, language),
                query = searchQuery,
                style = MaterialTheme.typography.labelMedium.copy(
                    color = colors.warningInk
                )
            )
        }

        // Customer Udhaar Payment Summary & History (strictly Customer CREDIT_GIVEN only)
        val isCustomerUdhaar = accountType == LedgerAccountType.CUSTOMER &&
            record.type == LedgerTransactionType.CREDIT_GIVEN
        if (isCustomerUdhaar && (record.paidAmountPaise > 0L || record.payments.isNotEmpty())) {
            Spacer(modifier = Modifier.height(10.dp))
            UdhaarPaymentSummaryAndHistory(
                record = record,
                language = language,
                onUndoPaymentClick = onUndoPaymentClick
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
        Spacer(modifier = Modifier.height(10.dp))

        // Footer: Transaction Total + Running Balance + Edit / Paid Actions
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column {
                Text(
                    text = LedgerStrings.transactionTotalLabel(language),
                    style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
                )
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val signPrefix = if (record.type.increasesBalance) "+" else "−"
                    Text(
                        text = "$signPrefix${record.formattedAmount}",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontFamily = fonts.numeric,
                            fontWeight = FontWeight.SemiBold,
                            color = semanticInk
                        )
                    )
                    if (!record.isReversedByCorrection) {
                        Text(
                            text = "${LedgerStrings.balanceAfterLabel(language)}: ${record.formattedRunningBalance}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = fonts.numeric,
                                color = colors.inkSecondary
                            ),
                            modifier = Modifier.padding(bottom = 2.dp)
                        )
                    }
                }
            }

            val canEdit = !record.isReversedByCorrection
            val canMarkPaid = isCustomerUdhaar &&
                !record.isReversedByCorrection &&
                record.remainingBalancePaise > 0L

            if (canEdit || canMarkPaid) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (canEdit) {
                        Surface(
                            color = colors.ledgerSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.recordDivider),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onEditClick() }
                                .testTag("edit_transaction_button_${record.id}")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = SimpbookIcons.Edit,
                                    contentDescription = LedgerStrings.editEntryLabel(language),
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = LedgerStrings.editEntryLabel(language),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        color = colors.inkPrimary,
                                        fontSize = 12.5.sp
                                    )
                                )
                            }
                        }
                    }

                    if (canMarkPaid) {
                        Surface(
                            color = colors.paymentSoftBg,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.paymentBorder),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onMarkPaidClick() }
                                .testTag("mark_paid_button_${record.id}")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    imageVector = SimpbookIcons.Check,
                                    contentDescription = LedgerStrings.markPaidLabel(language),
                                    tint = colors.paymentInk,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = LedgerStrings.markPaidLabel(language),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        color = colors.paymentInk,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UdhaarPaymentSummaryAndHistory(
    record: TransactionRecordUi,
    language: LedgerLanguage,
    onUndoPaymentClick: (TransactionPaymentRecordUi) -> Unit
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    Surface(
        color = colors.ledgerSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colors.ruleHairline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("payment_summary_${record.id}")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = LedgerStrings.originalAmountLabel(language),
                        style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
                    )
                    Text(
                        text = record.formattedAmount,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = fonts.numeric,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.inkPrimary
                        )
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = LedgerStrings.amountPaidLabel(language),
                        style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
                    )
                    Text(
                        text = record.formattedPaidAmount,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = fonts.numeric,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.paymentInk
                        )
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = LedgerStrings.remainingBalanceLabel(language),
                        style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
                    )
                    Text(
                        text = record.formattedRemainingBalance,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = fonts.numeric,
                            fontWeight = FontWeight.SemiBold,
                            color = if (record.remainingBalancePaise == 0L) colors.paymentInk else colors.creditInk
                        )
                    )
                }
            }

            if (record.payments.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = LedgerStrings.paymentHistoryTitle(language),
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = colors.inkTertiary,
                        fontWeight = FontWeight.SemiBold
                    ),
                    modifier = Modifier.testTag("payment_history_${record.id}")
                )
                Spacer(modifier = Modifier.height(6.dp))
                record.payments.forEachIndexed { idx, payment ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = payment.formattedAmount,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontFamily = fonts.numeric,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (payment.isUndone) colors.inkTertiary else colors.paymentInk,
                                        textDecoration = if (payment.isUndone) TextDecoration.LineThrough else TextDecoration.None
                                    )
                                )
                                Text(
                                    text = "· ${payment.formattedPaidDate}",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = fonts.numeric,
                                        color = colors.inkSecondary
                                    )
                                )
                                if (payment.isUndone) {
                                    StatusMiniChip(
                                        label = LedgerStrings.undoneBadgeLabel(language),
                                        textColor = colors.warningInk,
                                        bgColor = colors.warningSoftBg,
                                        borderColor = colors.warningBorder,
                                        modifier = Modifier.testTag("payment_undone_badge_${payment.id}")
                                    )
                                }
                            }
                            if (payment.note.isNotBlank()) {
                                Text(
                                    text = payment.note,
                                    style = MaterialTheme.typography.labelSmall.copy(color = colors.inkSecondary),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (payment.isUndone && !payment.undoReason.isNullOrBlank()) {
                                Text(
                                    text = payment.undoReason,
                                    style = MaterialTheme.typography.labelSmall.copy(color = colors.warningInk),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (!payment.isUndone) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                color = colors.warningSoftBg,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(0.75.dp, colors.warningBorder),
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 36.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onUndoPaymentClick(payment) }
                                    .testTag("undo_payment_button_${payment.id}")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = LedgerStrings.undoPaidLabel(language),
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = colors.warningInk,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    )
                                }
                            }
                        }
                    }
                    if (idx < record.payments.lastIndex) {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.ruleHairline)
                    }
                }
            }
        }
    }
}

/**
 * Clean numbered product/item list component engineered to handle 20, 30, or more items
 * gracefully without visual clutter or nested scroll jank.
 *
 * Example rendered row: `1. Sugar — 1 kg — ₹40`
 */
@Composable
fun ProductItemList(
    transactionId: String,
    items: List<TransactionLineItem>,
    searchQuery: String,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    // When a transaction has many items (e.g. 23 or 35), show first batch cleanly with
    // a one-tap toggle to show every single product. If searching, always reveal all items
    // so every matched product is immediately visible.
    var showAllItems by remember(transactionId) { mutableStateOf(false) }
    val isSearching = searchQuery.isNotBlank()
    val visibleItems = remember(items, showAllItems, isSearching) {
        if (showAllItems || isSearching || items.size <= INITIAL_VISIBLE_ITEM_BATCH) {
            items
        } else {
            items.take(INITIAL_VISIBLE_ITEM_BATCH)
        }
    }
    val hiddenCount = (items.size - visibleItems.size).coerceAtLeast(0)

    Surface(
        color = colors.ledgerSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, colors.ruleHairline),
        modifier = modifier
            .fillMaxWidth()
            .testTag("product_item_list_$transactionId")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            visibleItems.forEachIndexed { listIdx, item ->
                val lowerQuery = searchQuery.trim().lowercase()
                val isItemMatched = lowerQuery.isNotEmpty() && TransactionItemParser.itemMatchesQuery(item, lowerQuery)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (isItemMatched) colors.highlightBg.copy(alpha = 0.28f)
                            else colors.ledgerSurface
                        )
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Fixed-width tabular numbering (supports 1..999 cleanly)
                    Text(
                        text = "${item.index}.",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = fonts.numeric,
                            color = colors.inkTertiary
                        ),
                        modifier = Modifier.width(28.dp)
                    )

                    // Product Name + Quantity (e.g. "Sugar — 1 kg")
                    val nameAndQty = buildString {
                        append(item.name)
                        if (item.quantity.isNotBlank()) {
                            append(" — ${item.quantity}")
                        }
                    }
                    HighlightedText(
                        text = nameAndQty,
                        query = searchQuery,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = colors.inkPrimary,
                            fontWeight = if (isItemMatched) FontWeight.SemiBold else FontWeight.Normal
                        ),
                        modifier = Modifier.weight(1f)
                    )

                    // Individual Price aligned cleanly on the right
                    if (!item.formattedPrice.isNullOrBlank()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        HighlightedText(
                            text = item.formattedPrice,
                            query = searchQuery,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = fonts.numeric,
                                fontWeight = FontWeight.Medium,
                                color = colors.inkPrimary
                            )
                        )
                    }
                }

                if (listIdx < visibleItems.lastIndex || hiddenCount > 0 || (showAllItems && items.size > INITIAL_VISIBLE_ITEM_BATCH && !isSearching)) {
                    HorizontalDivider(
                        thickness = 0.75.dp,
                        color = colors.ruleHairline,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
            }

            if (items.size > INITIAL_VISIBLE_ITEM_BATCH && !isSearching) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 44.dp)
                        .clickable { showAllItems = !showAllItems }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("toggle_all_items_$transactionId"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (showAllItems) {
                            "Show fewer items"
                        } else {
                            "Show all ${items.size} items (+$hiddenCount more)"
                        },
                        style = MaterialTheme.typography.labelLarge.copy(
                            color = colors.accentBlue
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusMiniChip(
    label: String,
    textColor: androidx.compose.ui.graphics.Color,
    bgColor: androidx.compose.ui.graphics.Color,
    borderColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(0.75.dp, borderColor),
        modifier = modifier
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = textColor,
                fontWeight = FontWeight.Medium
            ),
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}
