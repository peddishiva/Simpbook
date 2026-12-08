package com.shivapeddi.simpbook.composeapp.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesign
import com.shivapeddi.simpbook.composeapp.design.SimpbookIcons
import com.shivapeddi.simpbook.composeapp.ledger.DraftLineItem
import com.shivapeddi.simpbook.composeapp.ledger.FeedbackBannerUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountPageUi
import com.shivapeddi.simpbook.composeapp.ledger.LedgerAccountType
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import com.shivapeddi.simpbook.composeapp.ledger.TransactionItemParser
import com.shivapeddi.simpbook.composeapp.ledger.TransactionPaymentRecordUi
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi

private const val MILLIS_PER_DAY = 86_400_000L
private const val IST_OFFSET_MS = 19_800_000L // UTC+05:30

/**
 * Pure Kotlin Multiplatform date formatter (`dd MMM yyyy`) using Howard Hinnant's civil-from-days
 * algorithm so `:composeApp/commonMain` stays 100% portable with zero `java.text` dependency.
 */
private fun floorDivKmp(a: Long, b: Long): Long {
    var q = a / b
    if ((a xor b) < 0L && q * b != a) {
        q -= 1L
    }
    return q
}

internal fun formatEpochMillisKmp(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val adjustedMs = epochMs + IST_OFFSET_MS
    val z = floorDivKmp(adjustedMs, MILLIS_PER_DAY) + 719468L
    val era = (if (z >= 0L) z else z - 146096L) / 146097L
    val doe = (z - era * 146097L).toInt()
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val y = yoe + era * 400L
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = doy - (153 * mp + 2) / 5 + 1
    val m = mp + if (mp < 10) 3 else -9
    val year = y + if (m <= 2) 1L else 0L
    val monthNames = arrayOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    )
    val dayStr = d.toString().padStart(2, '0')
    val monthStr = monthNames[(m - 1).coerceIn(0, 11)]
    return "$dayStr $monthStr $year"
}

private fun formatPaiseInput(paise: Long): String {
    val safe = paise.coerceAtLeast(0L)
    val whole = safe / 100L
    val rem = (safe % 100L).toInt()
    return if (rem > 0) "$whole.${rem.toString().padStart(2, '0')}" else whole.toString()
}

/**
 * Platform-injectable local calendar helpers so `:composeApp/commonMain` remains KMP-clean
 * while Android uses the device's actual timezone and local calendar date boundaries.
 */
data class LedgerLocalCalendarOps(
    val formatDate: (Long) -> String = ::formatEpochMillisKmp,
    val isNextLocalDayAllowed: (Long) -> Boolean = { true },
    val shiftLocalDays: (Long, Int) -> Long = { epochMs, deltaDays ->
        epochMs + deltaDays.toLong() * MILLIS_PER_DAY
    }
)

/**
 * Feature 2 — Full In-Place Transaction Editing Overlay.
 *
 * Allows editing:
 * - Itemized products (add, edit, delete items with live integer-paise total recalculation),
 * - Quick amount and description/particulars,
 * - Transaction date (−1 day / +1 day),
 * - Optional edit reason recorded in the append-only audit log.
 *
 * Preserves existing Udhaar payments and prevents lowering an Udhaar below its already-paid sum.
 */
@Composable
fun EditTransactionOverlay(
    account: LedgerAccountPageUi,
    originalTransaction: TransactionRecordUi,
    language: LedgerLanguage,
    feedbackBanner: FeedbackBannerUi? = null,
    onDismissFeedback: () -> Unit = {},
    onConfirmEdit: (
        transactionId: String,
        newType: LedgerTransactionType,
        newAmountPaise: Long,
        newDescription: String,
        newDateEpochMs: Long,
        editReason: String
    ) -> Unit,
    onDismiss: () -> Unit,
    calendarOps: LedgerLocalCalendarOps = LedgerLocalCalendarOps()
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    val hasActivePayments = originalTransaction.paidAmountPaise > 0L
    val initialHasItemizedPrices = remember(originalTransaction.id) {
        originalTransaction.items.isNotEmpty() &&
            originalTransaction.items.any { (it.pricePaise ?: 0L) > 0L }
    }

    var selectedType by remember(originalTransaction.id) { mutableStateOf(originalTransaction.type) }
    var isItemizedMode by remember(originalTransaction.id) {
        mutableStateOf(originalTransaction.items.isNotEmpty() && initialHasItemizedPrices)
    }
    var amountRupeesText by remember(originalTransaction.id) {
        mutableStateOf(formatPaiseInput(originalTransaction.amountPaise))
    }
    var categoryOrDesc by remember(originalTransaction.id) {
        mutableStateOf(
            if (isItemizedMode) originalTransaction.categoryTitle else originalTransaction.rawDescription
        )
    }
    var editedDateEpochMs by remember(originalTransaction.id) {
        mutableLongStateOf(originalTransaction.transactionDateEpochMs)
    }
    var dayOffset by remember(originalTransaction.id) { mutableIntStateOf(0) }
    var editReason by remember(originalTransaction.id) { mutableStateOf("") }
    var errorMessage by remember(originalTransaction.id) { mutableStateOf<String?>(null) }

    var nextDraftId by remember(originalTransaction.id) {
        mutableIntStateOf((originalTransaction.items.size + 1).coerceAtLeast(2))
    }
    val draftItems = remember(originalTransaction.id) {
        val initial = if (originalTransaction.items.isNotEmpty()) {
            originalTransaction.items.mapIndexed { idx, line ->
                DraftLineItem(
                    id = "edit_item_${idx + 1}",
                    name = line.name,
                    quantity = line.quantity,
                    priceRupeesInput = line.pricePaise?.takeIf { it > 0L }?.let { formatPaiseInput(it) }.orEmpty()
                )
            }
        } else {
            listOf(
                DraftLineItem(
                    id = "edit_item_1",
                    name = originalTransaction.categoryTitle,
                    quantity = "",
                    priceRupeesInput = formatPaiseInput(originalTransaction.amountPaise)
                )
            )
        }
        mutableStateListOf<DraftLineItem>().apply { addAll(initial) }
    }

    val itemizedTotalPaise = draftItems.sumOf { item ->
        TransactionItemParser.parseRupeesToPaisePure(item.priceRupeesInput)?.coerceAtLeast(0L) ?: 0L
    }

    val availableTypes = if (account.accountType == LedgerAccountType.CUSTOMER) {
        listOf(LedgerTransactionType.CREDIT_GIVEN, LedgerTransactionType.PAYMENT_RECEIVED)
    } else {
        listOf(LedgerTransactionType.SUPPLIER_PURCHASE, LedgerTransactionType.SUPPLIER_PAYMENT)
    }

    val displayedDate = if (dayOffset == 0 && originalTransaction.formattedDate.isNotBlank()) {
        originalTransaction.formattedDate
    } else if (editedDateEpochMs > 0L) {
        calendarOps.formatDate(editedDateEpochMs)
    } else {
        originalTransaction.formattedDate
    }
    val canStepForwardDay = editedDateEpochMs > 0L && calendarOps.isNextLocalDayAllowed(editedDateEpochMs)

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
                .testTag("edit_transaction_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                OverlayHeader(
                    title = LedgerStrings.editTransactionTitle(language),
                    subtitle = LedgerStrings.editTransactionSubtitle(
                        accountName = account.name,
                        pageNumber = account.pageNumber,
                        language = language
                    ),
                    closeContentDescription = LedgerStrings.closeContentDescription(language),
                    onClose = onDismiss
                )

                ModalFeedbackSection(
                    feedbackBanner = feedbackBanner,
                    onDismissFeedback = onDismissFeedback
                )

                if (hasActivePayments) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        color = colors.warningSoftBg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, colors.warningBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = LedgerStrings.existingPaymentsPreservedNotice(
                                formattedPaid = originalTransaction.formattedPaidAmount,
                                language = language
                            ),
                            style = MaterialTheme.typography.labelMedium.copy(color = colors.warningInk),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Transaction type toggle (locked when active payments exist on customer Udhaar)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    availableTypes.forEach { t ->
                        val selected = selectedType == t
                        val enabled = !hasActivePayments || t == originalTransaction.type
                        val activeInk = if (t.increasesBalance) colors.creditInk else colors.paymentInk
                        val activeBg = if (t.increasesBalance) colors.creditSoftBg else colors.paymentSoftBg
                        val activeBorder = if (t.increasesBalance) colors.creditBorder else colors.paymentBorder

                        Surface(
                            color = if (selected) activeBg else colors.ledgerSubtleSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, if (selected) activeBorder else colors.ruleHairline),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(enabled = enabled) { selectedType = t }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = LedgerStrings.transactionTypeLabel(t, language),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        color = when {
                                            selected -> activeInk
                                            !enabled -> colors.inkTertiary.copy(alpha = 0.5f)
                                            else -> colors.inkSecondary
                                        },
                                        fontSize = 12.5.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Mode Switch: Quick Amount vs Itemized Products
                Surface(
                    color = colors.searchFieldSurface,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        ModeSegmentButton(
                            label = LedgerStrings.quickEntryModeLabel(language),
                            selected = !isItemizedMode,
                            onClick = {
                                if (isItemizedMode) {
                                    if (itemizedTotalPaise > 0L) {
                                        amountRupeesText = formatPaiseInput(itemizedTotalPaise)
                                    }
                                    isItemizedMode = false
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("edit_mode_quick")
                        )
                        ModeSegmentButton(
                            label = LedgerStrings.itemizedProductsModeLabel(language),
                            selected = isItemizedMode,
                            onClick = {
                                if (!isItemizedMode) {
                                    isItemizedMode = true
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("edit_mode_itemized")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (!isItemizedMode) {
                    MinimalOutlinedField(
                        value = amountRupeesText,
                        onValueChange = {
                            amountRupeesText = it
                            errorMessage = null
                        },
                        label = LedgerStrings.amountRupeesLabel(language),
                        placeholder = LedgerStrings.amountRupeesPlaceholder(language),
                        keyboardType = KeyboardType.Decimal,
                        modifier = Modifier.testTag("edit_amount_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    MinimalOutlinedField(
                        value = categoryOrDesc,
                        onValueChange = { categoryOrDesc = it },
                        label = LedgerStrings.descriptionParticularsLabel(language),
                        placeholder = LedgerStrings.descriptionParticularsPlaceholder(language),
                        singleLine = false,
                        maxLines = 4,
                        modifier = Modifier.testTag("edit_description_input")
                    )
                } else {
                    MinimalOutlinedField(
                        value = categoryOrDesc,
                        onValueChange = { categoryOrDesc = it },
                        label = LedgerStrings.billCategoryOptionalLabel(language),
                        placeholder = LedgerStrings.billCategoryPlaceholder(language),
                        modifier = Modifier.testTag("edit_itemized_category_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    draftItems.forEachIndexed { idx, draft ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = draft.name,
                                onValueChange = { updated ->
                                    draftItems[idx] = draft.copy(name = updated)
                                    errorMessage = null
                                },
                                label = { Text(LedgerStrings.itemNumberLabel(idx + 1, language), fontSize = 11.sp) },
                                singleLine = true,
                                colors = minimalTextFieldColors(),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(1.6f)
                                    .testTag("edit_item_name_$idx")
                            )
                            OutlinedTextField(
                                value = draft.quantity,
                                onValueChange = { updated ->
                                    draftItems[idx] = draft.copy(quantity = updated)
                                },
                                label = { Text(LedgerStrings.qtyLabel(language), fontSize = 11.sp) },
                                placeholder = { Text(LedgerStrings.qtyPlaceholder(language), fontSize = 11.sp) },
                                singleLine = true,
                                colors = minimalTextFieldColors(),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(0.95f)
                                    .testTag("edit_item_qty_$idx")
                            )
                            OutlinedTextField(
                                value = draft.priceRupeesInput,
                                onValueChange = { updated ->
                                    draftItems[idx] = draft.copy(priceRupeesInput = updated)
                                    errorMessage = null
                                },
                                label = { Text("₹", fontSize = 11.sp) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                colors = minimalTextFieldColors(),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .weight(0.95f)
                                    .testTag("edit_item_price_$idx")
                            )
                            if (draftItems.size > 1) {
                                IconButton(
                                    onClick = { draftItems.removeAt(idx) },
                                    modifier = Modifier
                                        .size(36.dp)
                                        .testTag("edit_item_remove_$idx")
                                ) {
                                    Icon(
                                        imageVector = SimpbookIcons.Trash,
                                        contentDescription = LedgerStrings.removeItemContentDescription(language),
                                        tint = colors.inkTertiary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            color = colors.searchFieldSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, colors.recordDivider),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    draftItems.add(DraftLineItem(id = "edit_item_${nextDraftId++}"))
                                }
                                .testTag("edit_add_product_button")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = SimpbookIcons.Plus,
                                    contentDescription = null,
                                    tint = colors.inkPrimary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = LedgerStrings.addProductLabel(language),
                                    style = MaterialTheme.typography.labelLarge.copy(color = colors.inkPrimary)
                                )
                            }
                        }

                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = LedgerStrings.calculatedTotalLabel(language),
                                style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
                            )
                            Text(
                                text = TransactionItemParser.formatPaiseToInrPure(itemizedTotalPaise),
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = fonts.numeric,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.inkPrimary
                                ),
                                modifier = Modifier.testTag("edit_calculated_total")
                            )
                        }
                    }
                }

                // Transaction Date adjustment row
                if (editedDateEpochMs > 0L) {
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = LedgerStrings.transactionDateLabel(language),
                                style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
                            )
                            Text(
                                text = displayedDate,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = fonts.numeric,
                                    color = colors.inkPrimary,
                                    fontWeight = FontWeight.Medium
                                ),
                                modifier = Modifier.testTag("edit_date_display")
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DateAdjustChip(
                                label = LedgerStrings.minusOneDayLabel(language),
                                onClick = {
                                    dayOffset -= 1
                                    editedDateEpochMs = calendarOps.shiftLocalDays(editedDateEpochMs, -1)
                                    errorMessage = null
                                },
                                modifier = Modifier.testTag("edit_date_minus_day")
                            )
                            DateAdjustChip(
                                label = LedgerStrings.plusOneDayLabel(language),
                                enabled = canStepForwardDay,
                                onClick = {
                                    if (canStepForwardDay) {
                                        dayOffset += 1
                                        editedDateEpochMs = calendarOps.shiftLocalDays(editedDateEpochMs, 1)
                                        errorMessage = null
                                    }
                                },
                                modifier = Modifier.testTag("edit_date_plus_day")
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                MinimalOutlinedField(
                    value = editReason,
                    onValueChange = { editReason = it },
                    label = LedgerStrings.editReasonOptionalLabel(language),
                    placeholder = LedgerStrings.editReasonPlaceholder(language),
                    modifier = Modifier.testTag("edit_reason_input")
                )

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.labelMedium.copy(color = colors.creditInk),
                        modifier = Modifier.testTag("edit_error_text")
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
                        Text(
                            text = LedgerStrings.cancelLabel(language),
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = {
                            val finalAmountPaise: Long
                            val finalDescription: String
                            if (isItemizedMode) {
                                val nonEmpty = draftItems.filter { it.name.isNotBlank() }
                                if (nonEmpty.isEmpty()) {
                                    errorMessage = LedgerStrings.errorAddProductName(language)
                                    return@Button
                                }
                                if (itemizedTotalPaise <= 0L) {
                                    errorMessage = LedgerStrings.errorItemizedTotalPositive(language)
                                    return@Button
                                }
                                finalAmountPaise = itemizedTotalPaise
                                finalDescription = TransactionItemParser.serializeItemizedDescription(
                                    categoryTitle = categoryOrDesc,
                                    draftItems = nonEmpty
                                )
                            } else {
                                val parsed = TransactionItemParser.parseRupeesToPaisePure(amountRupeesText)
                                if (parsed == null || parsed <= 0L) {
                                    errorMessage = LedgerStrings.errorAmountPositive(language)
                                    return@Button
                                }
                                finalAmountPaise = parsed
                                finalDescription = categoryOrDesc
                            }

                            if (hasActivePayments && finalAmountPaise < originalTransaction.paidAmountPaise) {
                                errorMessage = LedgerStrings.errorEditBelowPaid(
                                    formattedPaid = originalTransaction.formattedPaidAmount,
                                    language = language
                                )
                                return@Button
                            }

                            onConfirmEdit(
                                originalTransaction.id,
                                selectedType,
                                finalAmountPaise,
                                finalDescription,
                                editedDateEpochMs,
                                editReason
                            )
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("edit_save_button")
                    ) {
                        Text(
                            text = LedgerStrings.saveChangesLabel(language),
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
 * Feature 3 — Record Full or Partial Payment against a specific Customer Udhaar transaction.
 */
@Composable
fun RecordUdhaarPaymentOverlay(
    account: LedgerAccountPageUi,
    udhaarTransaction: TransactionRecordUi,
    defaultPaidAtEpochMs: Long,
    language: LedgerLanguage,
    feedbackBanner: FeedbackBannerUi? = null,
    onDismissFeedback: () -> Unit = {},
    onConfirmPayment: (
        udhaarTransactionId: String,
        amountPaise: Long,
        paidAtEpochMs: Long,
        note: String
    ) -> Unit,
    onDismiss: () -> Unit,
    calendarOps: LedgerLocalCalendarOps = LedgerLocalCalendarOps()
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    val remainingPaise = udhaarTransaction.remainingBalancePaise.coerceAtLeast(0L)
    var amountRupeesText by remember(udhaarTransaction.id) {
        mutableStateOf(formatPaiseInput(remainingPaise))
    }
    var paymentDateEpochMs by remember(udhaarTransaction.id) {
        mutableLongStateOf(defaultPaidAtEpochMs)
    }
    var note by remember(udhaarTransaction.id) { mutableStateOf("") }
    var errorMessage by remember(udhaarTransaction.id) { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = colors.elevatedOverlaySurface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, colors.paymentBorder),
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.93f)
                .padding(vertical = 16.dp)
                .testTag("record_payment_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                OverlayHeader(
                    title = LedgerStrings.recordPaymentTitle(language),
                    subtitle = LedgerStrings.recordPaymentSubtitle(account.name, language),
                    closeContentDescription = LedgerStrings.closeContentDescription(language),
                    onClose = onDismiss
                )

                ModalFeedbackSection(
                    feedbackBanner = feedbackBanner,
                    onDismissFeedback = onDismissFeedback
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Udhaar Payment Summary Card
                Surface(
                    color = colors.ledgerSubtleSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colors.ruleHairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "${udhaarTransaction.formattedDate} · ${udhaarTransaction.categoryTitle}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = colors.inkSecondary,
                                fontWeight = FontWeight.Medium
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            PaymentMetricCol(
                                label = LedgerStrings.originalAmountLabel(language),
                                value = udhaarTransaction.formattedAmount,
                                valueColor = colors.inkPrimary
                            )
                            PaymentMetricCol(
                                label = LedgerStrings.amountPaidLabel(language),
                                value = udhaarTransaction.formattedPaidAmount,
                                valueColor = colors.paymentInk
                            )
                            PaymentMetricCol(
                                label = LedgerStrings.remainingBalanceLabel(language),
                                value = udhaarTransaction.formattedRemainingBalance,
                                valueColor = colors.creditInk
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // One-tap Full Remaining quick-fill chip
                Surface(
                    color = colors.paymentSoftBg,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, colors.paymentBorder),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable {
                            amountRupeesText = formatPaiseInput(remainingPaise)
                            errorMessage = null
                        }
                        .testTag("payment_full_remaining_chip")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = SimpbookIcons.Check,
                            contentDescription = null,
                            tint = colors.paymentInk,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = LedgerStrings.fullRemainingChipLabel(
                                formattedRemaining = udhaarTransaction.formattedRemainingBalance,
                                language = language
                            ),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontFamily = fonts.numeric,
                                color = colors.paymentInk
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                MinimalOutlinedField(
                    value = amountRupeesText,
                    onValueChange = {
                        amountRupeesText = it
                        errorMessage = null
                    },
                    label = LedgerStrings.paymentAmountLabel(language),
                    placeholder = LedgerStrings.amountRupeesPlaceholder(language),
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.testTag("payment_amount_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Payment date row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = LedgerStrings.paymentDateLabel(language),
                            style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
                        )
                        Text(
                            text = calendarOps.formatDate(paymentDateEpochMs),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = fonts.numeric,
                                color = colors.inkPrimary
                            ),
                            modifier = Modifier.testTag("payment_date_display")
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DateAdjustChip(
                            label = LedgerStrings.minusOneDayLabel(language),
                            onClick = {
                                paymentDateEpochMs = calendarOps.shiftLocalDays(paymentDateEpochMs, -1)
                            },
                            modifier = Modifier.testTag("payment_date_minus_day")
                        )
                        DateAdjustChip(
                            label = LedgerStrings.todayLabel(language),
                            onClick = { paymentDateEpochMs = defaultPaidAtEpochMs },
                            modifier = Modifier.testTag("payment_date_today")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                MinimalOutlinedField(
                    value = note,
                    onValueChange = { note = it },
                    label = LedgerStrings.paymentNoteOptionalLabel(language),
                    placeholder = LedgerStrings.paymentNotePlaceholder(language),
                    modifier = Modifier.testTag("payment_note_input")
                )

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.labelMedium.copy(color = colors.creditInk),
                        modifier = Modifier.testTag("payment_error_text")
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
                        Text(
                            text = LedgerStrings.cancelLabel(language),
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = {
                            val paise = TransactionItemParser.parseRupeesToPaisePure(amountRupeesText)
                            if (paise == null || paise <= 0L) {
                                errorMessage = LedgerStrings.errorAmountPositive(language)
                                return@Button
                            }
                            if (paise > remainingPaise) {
                                errorMessage = LedgerStrings.errorPaymentExceedsRemaining(
                                    formattedRemaining = udhaarTransaction.formattedRemainingBalance,
                                    language = language
                                )
                                return@Button
                            }
                            onConfirmPayment(
                                udhaarTransaction.id,
                                paise,
                                paymentDateEpochMs,
                                note
                            )
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.paymentInk,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("payment_confirm_button")
                    ) {
                        Text(
                            text = LedgerStrings.confirmPaymentLabel(language),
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
 * Feature 3 — Confirmation Modal for Undoing an Udhaar Payment (non-destructive).
 */
@Composable
fun UndoPaymentConfirmOverlay(
    account: LedgerAccountPageUi,
    udhaarTransaction: TransactionRecordUi,
    payment: TransactionPaymentRecordUi,
    language: LedgerLanguage,
    feedbackBanner: FeedbackBannerUi? = null,
    onDismissFeedback: () -> Unit = {},
    onConfirmUndo: (paymentId: String, undoReason: String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors
    var undoReason by remember(payment.id) { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = colors.elevatedOverlaySurface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, colors.warningBorder),
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(0.93f)
                .padding(vertical = 16.dp)
                .testTag("undo_payment_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                OverlayHeader(
                    title = LedgerStrings.confirmUndoPaymentTitle(language),
                    subtitle = "${account.name} · ${udhaarTransaction.categoryTitle}",
                    closeContentDescription = LedgerStrings.closeContentDescription(language),
                    onClose = onDismiss
                )

                ModalFeedbackSection(
                    feedbackBanner = feedbackBanner,
                    onDismissFeedback = onDismissFeedback
                )

                Spacer(modifier = Modifier.height(12.dp))

                Surface(
                    color = colors.warningSoftBg,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colors.warningBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "${payment.formattedAmount} · ${payment.formattedPaidDate}",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontFamily = SimpbookDesign.fonts.numeric,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.warningInk
                            )
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = LedgerStrings.undoPaymentExplanation(
                                formattedAmount = payment.formattedAmount,
                                language = language
                            ),
                            style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                MinimalOutlinedField(
                    value = undoReason,
                    onValueChange = { undoReason = it },
                    label = LedgerStrings.undoReasonOptionalLabel(language),
                    placeholder = LedgerStrings.undoReasonPlaceholder(language),
                    modifier = Modifier.testTag("undo_reason_input")
                )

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
                        Text(
                            text = LedgerStrings.cancelLabel(language),
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = { onConfirmUndo(payment.id, undoReason) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.warningInk,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("undo_payment_confirm_button")
                    ) {
                        Text(
                            text = LedgerStrings.undoPaidLabel(language),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PaymentMetricCol(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                fontFamily = fonts.numeric,
                fontWeight = FontWeight.SemiBold,
                color = valueColor
            )
        )
    }
}

@Composable
private fun DateAdjustChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val colors = SimpbookDesign.colors
    Surface(
        color = if (enabled) colors.searchFieldSurface else colors.ledgerSubtleSurface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, colors.ruleHairline),
        modifier = modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled) { onClick() }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    color = if (enabled) colors.inkPrimary else colors.inkTertiary.copy(alpha = 0.55f),
                    fontWeight = FontWeight.Medium
                )
            )
        }
    }
}
