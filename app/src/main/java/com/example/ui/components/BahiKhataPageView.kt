package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountBalanceSummary
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.example.ui.theme.BahiCrimsonCover
import com.example.ui.theme.BahiCrimsonDark
import com.example.ui.theme.BahiGoldCord
import com.example.ui.theme.BahiInkCharcoal
import com.example.ui.theme.BahiInkMuted
import com.example.ui.theme.BahiInkNavy
import com.example.ui.theme.BahiMarginDoubleRed
import com.example.ui.theme.BahiMarginRed
import com.example.ui.theme.BahiPaperAgedEdge
import com.example.ui.theme.BahiPaperCream
import com.example.ui.theme.BahiPaperShadow
import com.example.ui.theme.BahiPaperWarm
import com.example.ui.theme.BahiRuleLineBlue
import com.example.ui.theme.CorrectionAmberInk
import com.example.ui.theme.CorrectionSurfaceTint
import com.example.ui.theme.JamaEmeraldInk
import com.example.ui.theme.JamaSurfaceTint
import com.example.ui.theme.KalamHandwritingFontFamily
import com.example.ui.theme.PlayfairDisplayFontFamily
import com.example.ui.theme.PlusJakartaSansFontFamily
import com.example.ui.theme.UdhaarCrimsonInk
import com.example.ui.theme.UdhaarSurfaceTint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Applies a realistic 2D/2.5D page-turn transformation and dynamic paper fold shadow
 * driven by the HorizontalPager pageOffsetFraction.
 */
fun Modifier.bahiPageCurlEffect(pageOffset: Float): Modifier = this
    .graphicsLayer {
        val absOffset = abs(pageOffset).coerceIn(0f, 1f)
        cameraDistance = 16f * density
        // Pivot along the left stitched spine when turning pages
        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
        rotationY = -pageOffset * 28f
        val scale = 1f - (absOffset * 0.04f)
        scaleX = scale
        scaleY = scale
        alpha = 1f - (absOffset * 0.25f)
    }

/**
 * Renders a single full-screen traditional Indian Bahi Khata notebook page for a Customer or Supplier.
 *
 * Includes:
 * - Warm paper texture, ruled horizontal ledger lines, double vertical red margin line, and left stitched binding holes.
 * - Permanent Page Number badge (`पन्ना / పేజీ / Page #N`), auspicious traditional motif, and account header.
 * - Deterministic Balance Summary box (Opening Balance, Total Udhaar/Khareed, Total Jama/Bhugtan, Net Balance).
 * - Handwriting-styled (`Kalam`) chronological ledger rows with running balance after each entry.
 * - Audit trail indicator and tap-to-correct action on active entries.
 */
@Composable
fun BahiKhataPageView(
    account: LedgerAccount,
    transactions: List<LedgerTransaction>,
    balanceSummary: AccountBalanceSummary?,
    runningBalances: Map<String, Long>,
    language: AppLanguage,
    pageOffsetFraction: Float,
    onAddManualEntryClick: (TransactionType) -> Unit,
    onCorrectTransactionClick: (LedgerTransaction) -> Unit,
    onViewAuditHistoryClick: () -> Unit,
    onTapMicrophone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dateFormatter = SimpleDateFormat("dd MMM yy", Locale.ENGLISH)

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .bahiPageCurlEffect(pageOffsetFraction)
            .clip(RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp, topStart = 6.dp, bottomStart = 6.dp))
            .border(
                width = 1.5.dp,
                color = BahiPaperShadow,
                shape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp, topStart = 6.dp, bottomStart = 6.dp)
            )
            .background(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        BahiPaperAgedEdge,
                        BahiPaperCream,
                        BahiPaperCream,
                        BahiPaperWarm
                    )
                )
            )
            .drawBehind {
                // 1. Draw left crimson cloth binding edge & golden cord stitches
                val spineWidth = 14.dp.toPx()
                drawRect(
                    color = BahiCrimsonCover,
                    topLeft = Offset.Zero,
                    size = Size(spineWidth, size.height)
                )
                val stitchCount = 12
                val stitchSpacing = size.height / (stitchCount + 1)
                for (i in 1..stitchCount) {
                    val y = i * stitchSpacing
                    drawCircle(
                        color = BahiCrimsonDark,
                        radius = 3.5.dp.toPx(),
                        center = Offset(spineWidth + 8.dp.toPx(), y)
                    )
                    drawLine(
                        color = BahiGoldCord,
                        start = Offset(2.dp.toPx(), y - 3.dp.toPx()),
                        end = Offset(spineWidth + 8.dp.toPx(), y),
                        strokeWidth = 2.dp.toPx()
                    )
                    drawLine(
                        color = BahiGoldCord,
                        start = Offset(2.dp.toPx(), y + 3.dp.toPx()),
                        end = Offset(spineWidth + 8.dp.toPx(), y),
                        strokeWidth = 2.dp.toPx()
                    )
                }

                // 2. Draw horizontal blue-grey ruled ledger lines across the paper
                val lineSpacing = 34.dp.toPx()
                var currentY = 96.dp.toPx()
                while (currentY < size.height) {
                    drawLine(
                        color = BahiRuleLineBlue.copy(alpha = 0.48f),
                        start = Offset(spineWidth, currentY),
                        end = Offset(size.width, currentY),
                        strokeWidth = 1.dp.toPx()
                    )
                    currentY += lineSpacing
                }

                // 3. Draw traditional double red vertical margin line on the left
                val marginX1 = 44.dp.toPx()
                val marginX2 = 48.dp.toPx()
                drawLine(
                    color = BahiMarginRed.copy(alpha = 0.65f),
                    start = Offset(marginX1, 0f),
                    end = Offset(marginX1, size.height),
                    strokeWidth = 1.3.dp.toPx()
                )
                drawLine(
                    color = BahiMarginDoubleRed.copy(alpha = 0.65f),
                    start = Offset(marginX2, 0f),
                    end = Offset(marginX2, size.height),
                    strokeWidth = 1.dp.toPx()
                )

                // 4. Draw dynamic page curl fold shadow overlay when turning pages
                val curlProgress = abs(pageOffsetFraction).coerceIn(0f, 1f)
                if (curlProgress > 0.01f) {
                    val curlEdgeX = size.width * (1f - curlProgress * 0.45f)
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                BahiInkCharcoal.copy(alpha = 0.14f * curlProgress),
                                BahiPaperAgedEdge.copy(alpha = 0.85f * curlProgress)
                            ),
                            startX = curlEdgeX - 80.dp.toPx(),
                            endX = size.width
                        )
                    )
                    // Draw folded corner triangle hint during swipe
                    val cornerSize = (72.dp.toPx() * curlProgress).coerceAtLeast(12f)
                    val foldPath = Path().apply {
                        moveTo(size.width, size.height - cornerSize)
                        lineTo(size.width - cornerSize, size.height)
                        lineTo(size.width - cornerSize * 0.85f, size.height - cornerSize * 0.85f)
                        close()
                    }
                    drawPath(path = foldPath, color = BahiPaperAgedEdge)
                    drawPath(
                        path = foldPath,
                        color = BahiMarginRed.copy(alpha = 0.4f),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
            }
            .testTag("bahi_page_${account.pageNumber}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 54.dp, end = 14.dp, top = 12.dp, bottom = 10.dp)
        ) {
            // Top Auspicious Header & Permanent Page Number Badge
            NotebookPageHeader(
                account = account,
                language = language,
                onViewAuditHistoryClick = onViewAuditHistoryClick
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Deterministic Balance Summary Box
            if (balanceSummary != null) {
                NotebookBalanceStrip(
                    account = account,
                    summary = balanceSummary,
                    language = language
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Quick Manual Entry Buttons (+ Udhaar/Khareed & + Jama/Bhugtan)
            ManualQuickEntryBar(
                accountType = account.accountType,
                language = language,
                onAddEntry = onAddManualEntryClick
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Column headers for the traditional ledger table
            LedgerTableColumnsHeader(accountType = account.accountType, language = language)

            // Opening balance line + Chronological Transaction Rows
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("ledger_transactions_list"),
                contentPadding = PaddingValues(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Permanent Opening Balance row at top of page
                item(key = "opening_balance_${account.id}") {
                    OpeningBalanceRow(
                        openingBalancePaise = account.openingBalancePaise,
                        createdAtFormatted = dateFormatter.format(Date(account.createdAtEpochMs)),
                        language = language
                    )
                }

                if (transactions.isEmpty()) {
                    item(key = "empty_page_prompt") {
                        EmptyNotebookPagePrompt(
                            accountName = account.name,
                            language = language,
                            onTapMicrophone = onTapMicrophone
                        )
                    }
                } else {
                    items(
                        items = transactions,
                        key = { it.id }
                    ) { tx ->
                        val runningAfterPaise = runningBalances[tx.id] ?: 0L
                        HandwrittenTransactionRow(
                            transaction = tx,
                            runningBalancePaise = runningAfterPaise,
                            formattedDate = dateFormatter.format(Date(tx.transactionDateEpochMs)),
                            language = language,
                            onCorrectClick = { onCorrectTransactionClick(tx) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NotebookPageHeader(
    account: LedgerAccount,
    language: AppLanguage,
    onViewAuditHistoryClick: () -> Unit
) {
    val isCustomer = account.accountType == AccountType.CUSTOMER
    val accountBadgeColor = if (isCustomer) BahiCrimsonCover else BahiInkNavy

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Account Type Pill
            Surface(
                color = accountBadgeColor.copy(alpha = 0.12f),
                shape = RoundedCornerShape(6.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, accountBadgeColor.copy(alpha = 0.4f))
            ) {
                Text(
                    text = account.accountType.localizedLabel(language),
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = accountBadgeColor,
                        fontWeight = FontWeight.Bold
                    ),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }

            // Auspicious Traditional Ledger Motif
            Text(
                text = "॥ श्री गणेशाय नमः ॥",
                style = MaterialTheme.typography.labelMedium.copy(
                    color = BahiCrimsonCover,
                    fontWeight = FontWeight.Bold
                )
            )

            // Permanent Page Number Corner Stamp
            Surface(
                color = BahiCrimsonCover,
                shape = RoundedCornerShape(8.dp),
                shadowElevation = 2.dp
            ) {
                Text(
                    text = when (language) {
                        AppLanguage.ENGLISH -> "Page #${account.pageNumber}"
                        AppLanguage.HINDI -> "पन्ना #${account.pageNumber}"
                        AppLanguage.TELUGU -> "పేజీ #${account.pageNumber}"
                    },
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontFamily = PlayfairDisplayFontFamily,
                        color = BahiGoldCord,
                        fontWeight = FontWeight.Bold
                    ),
                    modifier = Modifier
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .testTag("page_number_badge")
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account.name,
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontFamily = PlayfairDisplayFontFamily,
                        color = BahiInkNavy,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("current_account_name")
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (account.phoneNumber.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Phone,
                                contentDescription = "Phone number",
                                tint = BahiInkMuted,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = account.phoneNumber,
                                style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                            )
                        }
                    }
                    if (account.villageOrNotes.isNotBlank()) {
                        Text(
                            text = "• ${account.villageOrNotes}",
                            style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            IconButton(
                onClick = onViewAuditHistoryClick,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("audit_history_button")
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = "View Audit Log History",
                    tint = BahiCrimsonCover
                )
            }
        }
    }
}

@Composable
private fun NotebookBalanceStrip(
    account: LedgerAccount,
    summary: AccountBalanceSummary,
    language: AppLanguage
) {
    val netPaise = summary.netBalancePaise
    val isPositiveReceivableOrPayable = netPaise > 0L
    val accentInk = when {
        netPaise == 0L -> BahiInkMuted
        isPositiveReceivableOrPayable -> UdhaarCrimsonInk
        else -> JamaEmeraldInk
    }

    val additionLabel = if (account.accountType == AccountType.CUSTOMER) {
        when (language) {
            AppLanguage.ENGLISH -> "Total Udhaar (+)"
            AppLanguage.HINDI -> "कुल उधार (+)"
            AppLanguage.TELUGU -> "మొత్తం అప్పు (+)"
        }
    } else {
        when (language) {
            AppLanguage.ENGLISH -> "Total Purchase (+)"
            AppLanguage.HINDI -> "कुल खरीद (+)"
            AppLanguage.TELUGU -> "మొత్తం కొనుగోలు (+)"
        }
    }

    val reductionLabel = if (account.accountType == AccountType.CUSTOMER) {
        when (language) {
            AppLanguage.ENGLISH -> "Total Jama (-)"
            AppLanguage.HINDI -> "कुल जमा (-)"
            AppLanguage.TELUGU -> "మొత్తం జమ (-)"
        }
    } else {
        when (language) {
            AppLanguage.ENGLISH -> "Total Paid (-)"
            AppLanguage.HINDI -> "कुल भुगतान (-)"
            AppLanguage.TELUGU -> "మొత్తం చెల్లింపు (-)"
        }
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = BahiPaperWarm.copy(alpha = 0.9f)
        ),
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, BahiGoldCord.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("balance_summary_card")
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = summary.statusLabel(language),
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = accentInk,
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Text(
                        text = FinancialCalculator.formatPaiseToInr(abs(netPaise)),
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontFamily = KalamHandwritingFontFamily,
                            color = accentInk,
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = Modifier.testTag("net_balance_amount")
                    )
                }

                // Breakdown columns: Udhaar/Purchase vs Jama/Paid
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = additionLabel,
                            style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                        )
                        Text(
                            text = FinancialCalculator.formatPaiseToInr(summary.totalAdditionsPaise),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = KalamHandwritingFontFamily,
                                color = UdhaarCrimsonInk,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = reductionLabel,
                            style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                        )
                        Text(
                            text = FinancialCalculator.formatPaiseToInr(summary.totalReductionsPaise),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = KalamHandwritingFontFamily,
                                color = JamaEmeraldInk,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ManualQuickEntryBar(
    accountType: AccountType,
    language: AppLanguage,
    onAddEntry: (TransactionType) -> Unit
) {
    val increaseType = if (accountType == AccountType.CUSTOMER) {
        TransactionType.CREDIT_GIVEN
    } else {
        TransactionType.SUPPLIER_PURCHASE
    }
    val decreaseType = if (accountType == AccountType.CUSTOMER) {
        TransactionType.PAYMENT_RECEIVED
    } else {
        TransactionType.SUPPLIER_PAYMENT
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = { onAddEntry(increaseType) },
            colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                containerColor = UdhaarSurfaceTint,
                contentColor = UdhaarCrimsonInk
            ),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("manual_udhaar_button")
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = increaseType.localizedLabel(language),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        FilledTonalButton(
            onClick = { onAddEntry(decreaseType) },
            colors = androidx.compose.material3.ButtonDefaults.filledTonalButtonColors(
                containerColor = JamaSurfaceTint,
                contentColor = JamaEmeraldInk
            ),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("manual_jama_button")
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = decreaseType.localizedLabel(language),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 12.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LedgerTableColumnsHeader(
    accountType: AccountType,
    language: AppLanguage
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(BahiPaperAgedEdge.copy(alpha = 0.65f), RoundedCornerShape(6.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = when (language) {
                AppLanguage.ENGLISH -> "Date & Particulars (विवरण)"
                AppLanguage.HINDI -> "तारीख और विवरण"
                AppLanguage.TELUGU -> "తేదీ & వివరాలు"
            },
            style = MaterialTheme.typography.labelMedium.copy(
                color = BahiInkCharcoal,
                fontWeight = FontWeight.Bold
            ),
            modifier = Modifier.weight(1f)
        )
        Text(
            text = if (accountType == AccountType.CUSTOMER) "Udhaar / Jama (बाकी)" else "Khareed / Paid (बाकी)",
            style = MaterialTheme.typography.labelMedium.copy(
                color = BahiInkCharcoal,
                fontWeight = FontWeight.Bold
            )
        )
    }
}

@Composable
private fun OpeningBalanceRow(
    openingBalancePaise: Long,
    createdAtFormatted: String,
    language: AppLanguage
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(BahiPaperWarm.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
            .border(1.dp, BahiPaperShadow, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = when (language) {
                    AppLanguage.ENGLISH -> "Opening Balance (पिछला बाकी / ప్రారంభ నిల్వ)"
                    AppLanguage.HINDI -> "पिछला खाता बाकी (Opening Balance)"
                    AppLanguage.TELUGU -> "ప్రారంభ నిల్వ (Opening Balance)"
                },
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = KalamHandwritingFontFamily,
                    color = BahiInkNavy,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            )
            Text(
                text = "Page opened on $createdAtFormatted",
                style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
            )
        }
        Text(
            text = FinancialCalculator.formatPaiseToInr(openingBalancePaise),
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = KalamHandwritingFontFamily,
                color = BahiInkNavy,
                fontWeight = FontWeight.Bold
            )
        )
    }
}

@Composable
private fun HandwrittenTransactionRow(
    transaction: LedgerTransaction,
    runningBalancePaise: Long,
    formattedDate: String,
    language: AppLanguage,
    onCorrectClick: () -> Unit
) {
    val isReversed = transaction.isReversedByCorrection
    val isCorrectionEntry = transaction.correctsTransactionId != null
    val isAddition = transaction.type.increasesBalance

    val inkColor = when {
        isReversed -> BahiInkMuted
        isAddition -> UdhaarCrimsonInk
        else -> JamaEmeraldInk
    }

    val rowBackground = when {
        isReversed -> BahiPaperAgedEdge.copy(alpha = 0.4f)
        isCorrectionEntry -> CorrectionSurfaceTint.copy(alpha = 0.7f)
        isAddition -> UdhaarSurfaceTint.copy(alpha = 0.5f)
        else -> JamaSurfaceTint.copy(alpha = 0.5f)
    }

    val textDecoration = if (isReversed) TextDecoration.LineThrough else TextDecoration.None

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(rowBackground)
            .border(
                width = 1.dp,
                color = if (isCorrectionEntry) CorrectionAmberInk.copy(alpha = 0.45f)
                else inkColor.copy(alpha = 0.25f),
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(enabled = !isReversed) { onCorrectClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag("transaction_row_${transaction.id}"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = formattedDate,
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = BahiInkMuted,
                        fontWeight = FontWeight.Bold
                    )
                )
                Surface(
                    color = inkColor.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = transaction.type.traditionalTerm,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = inkColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.sp
                        ),
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                if (transaction.isBackdated) {
                    Text(
                        text = "• Backdated",
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = CorrectionAmberInk,
                            fontSize = 10.sp
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            // Handwritten transaction entry description
            Text(
                text = transaction.itemDescription,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = KalamHandwritingFontFamily,
                    color = BahiInkNavy,
                    fontWeight = FontWeight.Bold,
                    textDecoration = textDecoration,
                    fontSize = 18.sp
                )
            )

            if (!transaction.voiceTranscript.isNullOrBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.RecordVoiceOver,
                        contentDescription = null,
                        tint = BahiInkMuted,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "\"${transaction.voiceTranscript}\"",
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = BahiInkMuted,
                            fontSize = 11.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (isReversed) {
                Text(
                    text = "Superseded by Audit Correction (Preserved in Ledger History)",
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = CorrectionAmberInk,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    )
                )
            } else if (!transaction.correctionReason.isNullOrBlank()) {
                Text(
                    text = "Audit Reason: ${transaction.correctionReason}",
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = CorrectionAmberInk,
                        fontWeight = FontWeight.Medium,
                        fontSize = 11.sp
                    )
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        // Right column: Signed Paise Amount + Running Balance + Edit/Correction affordance
        Column(horizontalAlignment = Alignment.End) {
            val prefix = if (isAddition) "+" else "-"
            Text(
                text = "$prefix${FinancialCalculator.formatPaiseToInr(transaction.amountPaise)}",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontFamily = KalamHandwritingFontFamily,
                    color = inkColor,
                    fontWeight = FontWeight.Bold,
                    textDecoration = textDecoration,
                    fontSize = 20.sp
                )
            )
            if (!isReversed) {
                Text(
                    text = "Baaki: ${FinancialCalculator.formatPaiseToInr(abs(runningBalancePaise))}",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = PlusJakartaSansFontFamily,
                        color = BahiInkMuted,
                        fontSize = 11.sp
                    )
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "Correct Entry",
                        tint = BahiInkMuted,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = "Correct",
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = BahiInkMuted,
                            fontSize = 10.sp
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyNotebookPagePrompt(
    accountName: String,
    language: AppLanguage,
    onTapMicrophone: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            color = BahiCrimsonCover.copy(alpha = 0.1f),
            shape = CircleShape,
            modifier = Modifier
                .size(56.dp)
                .clickable { onTapMicrophone() }
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = "Tap microphone to speak first entry",
                    tint = BahiCrimsonCover,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = when (language) {
                AppLanguage.ENGLISH -> "Fresh Bahi Khata Page for $accountName"
                AppLanguage.HINDI -> "$accountName का नया बही खाता पन्ना"
                AppLanguage.TELUGU -> "$accountName కోసం కొత్త బహీ ఖాతా పేజీ"
            },
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = PlayfairDisplayFontFamily,
                color = BahiInkNavy,
                fontWeight = FontWeight.Bold
            )
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = when (language) {
                AppLanguage.ENGLISH -> "Tap the microphone below and say:\n\"$accountName ki account mein 500 rupees udhaar likho\""
                AppLanguage.HINDI -> "नीचे माइक दबाएं और बोलें:\n\"$accountName के खाते में 500 रुपये उधार लिखो\""
                AppLanguage.TELUGU -> "కింద ఉన్న మైక్ నొక్కి చెప్పండి:\n\"$accountName ఖాతాలో 500 రూపాయలు అప్పు రాయి\""
            },
            style = MaterialTheme.typography.bodyLarge.copy(
                fontFamily = KalamHandwritingFontFamily,
                color = BahiInkMuted
            ),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
