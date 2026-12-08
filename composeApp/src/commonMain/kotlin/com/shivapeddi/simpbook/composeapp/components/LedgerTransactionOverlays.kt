package com.shivapeddi.simpbook.composeapp.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi
import com.shivapeddi.simpbook.composeapp.ledger.VoiceProposalUi
import com.shivapeddi.simpbook.composeapp.screen.MinimalFeedbackBanner

/**
 * 1. Mandatory Voice Transaction Preview & Explicit Confirmation Modal.
 * Preserves the strict rule: never save any transaction without explicit user confirmation.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceConfirmationOverlay(
    proposal: VoiceProposalUi,
    pages: List<LedgerAccountPageUi>,
    language: LedgerLanguage,
    feedbackBanner: FeedbackBannerUi? = null,
    onDismissFeedback: () -> Unit = {},
    onConfirmSave: (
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
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    val initialPage = remember(pages, proposal.matchedAccountId) {
        pages.firstOrNull { it.id == proposal.matchedAccountId }
    }

    var selectedAccountId by remember { mutableStateOf(initialPage?.id) }
    var customAccountName by remember { mutableStateOf(proposal.suggestedAccountName) }
    var selectedAccountType by remember {
        mutableStateOf(initialPage?.accountType ?: proposal.suggestedAccountType)
    }
    var selectedTxType by remember { mutableStateOf(proposal.transactionType) }
    var amountRupeesText by remember { mutableStateOf(proposal.initialAmountRupeesText) }
    var itemDescription by remember { mutableStateOf(proposal.itemDescription) }
    var errorText by remember { mutableStateOf<String?>(null) }

    val activeAccount = pages.firstOrNull { it.id == selectedAccountId }
    val effectiveAccountType = activeAccount?.accountType ?: selectedAccountType
    val availableTxTypes = if (effectiveAccountType == LedgerAccountType.CUSTOMER) {
        listOf(LedgerTransactionType.CREDIT_GIVEN, LedgerTransactionType.PAYMENT_RECEIVED)
    } else {
        listOf(LedgerTransactionType.SUPPLIER_PURCHASE, LedgerTransactionType.SUPPLIER_PAYMENT)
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
                .testTag("voice_confirm_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                OverlayHeader(
                    title = when (language) {
                        LedgerLanguage.ENGLISH -> "Review & Confirm Entry"
                        LedgerLanguage.HINDI -> "प्रविष्टि जांचें और पुष्टि करें"
                        LedgerLanguage.TELUGU -> "ఎంట్రీని సమీక్షించి నిర్ధారించండి"
                    },
                    subtitle = proposal.confidenceNote,
                    onClose = onDismiss
                )

                ModalFeedbackSection(
                    feedbackBanner = feedbackBanner,
                    onDismissFeedback = onDismissFeedback
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Spoken transcript preview
                Surface(
                    color = colors.ledgerSubtleSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colors.ruleHairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "\"${proposal.rawTranscript}\"",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = colors.inkPrimary
                            )
                        )
                        if (proposal.spokenConfirmationPrompt.isNotBlank()) {
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = proposal.spokenConfirmationPrompt,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = colors.inkSecondary
                                )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "LEDGER ACCOUNT",
                    style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
                )
                Spacer(modifier = Modifier.height(6.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    pages.forEach { acc ->
                        val isSelected = selectedAccountId == acc.id
                        SelectablePill(
                            label = "#${acc.pageNumber} ${acc.name}",
                            selected = isSelected,
                            onClick = {
                                selectedAccountId = acc.id
                                selectedAccountType = acc.accountType
                                selectedTxType = if (acc.accountType == LedgerAccountType.CUSTOMER) {
                                    if (selectedTxType.increasesBalance) LedgerTransactionType.CREDIT_GIVEN
                                    else LedgerTransactionType.PAYMENT_RECEIVED
                                } else {
                                    if (selectedTxType.increasesBalance) LedgerTransactionType.SUPPLIER_PURCHASE
                                    else LedgerTransactionType.SUPPLIER_PAYMENT
                                }
                            }
                        )
                    }
                    SelectablePill(
                        label = "+ New Account",
                        selected = selectedAccountId == null,
                        onClick = { selectedAccountId = null }
                    )
                }

                if (selectedAccountId == null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    MinimalOutlinedField(
                        value = customAccountName,
                        onValueChange = { customAccountName = it },
                        label = "New Account Name"
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "TRANSACTION TYPE",
                    style = MaterialTheme.typography.labelSmall.copy(color = colors.inkTertiary)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    availableTxTypes.forEach { txType ->
                        val selected = selectedTxType == txType
                        val activeInk = if (txType.increasesBalance) colors.creditInk else colors.paymentInk
                        val activeBg = if (txType.increasesBalance) colors.creditSoftBg else colors.paymentSoftBg
                        val activeBorder = if (txType.increasesBalance) colors.creditBorder else colors.paymentBorder

                        Surface(
                            color = if (selected) activeBg else colors.ledgerSubtleSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                1.dp,
                                if (selected) activeBorder else colors.ruleHairline
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { selectedTxType = txType }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = LedgerStrings.transactionTypeLabel(txType, language),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        color = if (selected) activeInk else colors.inkSecondary,
                                        fontSize = 12.5.sp
                                    )
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                MinimalOutlinedField(
                    value = amountRupeesText,
                    onValueChange = {
                        amountRupeesText = it
                        errorText = null
                    },
                    label = "Amount (₹)",
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.testTag("confirm_amount_input")
                )

                val previewPaise = TransactionItemParser.parseRupeesToPaisePure(amountRupeesText)
                if (previewPaise != null && previewPaise > 0L) {
                    Text(
                        text = "Exact storage: $previewPaise paise (${TransactionItemParser.formatPaiseToInrPure(previewPaise)})",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = fonts.numeric,
                            color = colors.paymentInk
                        ),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                MinimalOutlinedField(
                    value = itemDescription,
                    onValueChange = { itemDescription = it },
                    label = "Description / Items",
                    singleLine = false,
                    maxLines = 4,
                    modifier = Modifier.testTag("confirm_description_input")
                )

                if (errorText != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = errorText!!,
                        style = MaterialTheme.typography.labelMedium.copy(color = colors.creditInk)
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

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
                            .testTag("cancel_voice_proposal_button")
                    ) {
                        Text("Cancel", color = colors.inkPrimary)
                    }
                    Button(
                        onClick = {
                            val paise = TransactionItemParser.parseRupeesToPaisePure(amountRupeesText)
                            if (paise == null || paise <= 0L) {
                                errorText = "Enter a valid amount greater than ₹0."
                                return@Button
                            }
                            onConfirmSave(
                                selectedAccountId,
                                customAccountName,
                                effectiveAccountType,
                                selectedTxType,
                                paise,
                                itemDescription,
                                proposal.transactionDateEpochMs,
                                proposal.isBackdated,
                                proposal.idempotencyKey,
                                proposal.rawTranscript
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
                            .testTag("confirm_save_transaction_button")
                    ) {
                        Icon(
                            imageVector = SimpbookIcons.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Confirm & Save")
                    }
                }
            }
        }
    }
}

/**
 * 2. Manual Transaction Entry Sheet — supports both Quick Amount mode and Multi-Product Itemized mode
 * (1 to 30+ products with Product Name, Quantity/Unit, and Individual Price in ₹ summed via exact integer paise).
 */
@Composable
fun ManualEntryOverlay(
    account: LedgerAccountPageUi,
    initialType: LedgerTransactionType,
    language: LedgerLanguage,
    feedbackBanner: FeedbackBannerUi? = null,
    onDismissFeedback: () -> Unit = {},
    onConfirmSave: (
        type: LedgerTransactionType,
        amountPaise: Long,
        description: String,
        isBackdatedYesterday: Boolean
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    var selectedType by remember { mutableStateOf(initialType) }
    var isItemizedMode by remember { mutableStateOf(false) }
    var amountRupeesText by remember { mutableStateOf("") }
    var categoryOrDesc by remember { mutableStateOf("") }
    var isYesterday by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var nextDraftId by remember { mutableIntStateOf(3) }
    val draftItems = remember {
        mutableStateListOf(
            DraftLineItem(id = "item_1"),
            DraftLineItem(id = "item_2")
        )
    }

    val itemizedTotalPaise = draftItems.sumOf { item ->
        TransactionItemParser.parseRupeesToPaisePure(item.priceRupeesInput)?.coerceAtLeast(0L) ?: 0L
    }

    val availableTypes = if (account.accountType == LedgerAccountType.CUSTOMER) {
        listOf(LedgerTransactionType.CREDIT_GIVEN, LedgerTransactionType.PAYMENT_RECEIVED)
    } else {
        listOf(LedgerTransactionType.SUPPLIER_PURCHASE, LedgerTransactionType.SUPPLIER_PAYMENT)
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
                .testTag("manual_entry_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                OverlayHeader(
                    title = account.name,
                    subtitle = LedgerStrings.manualEntrySubtitle(account.pageNumber, language),
                    closeContentDescription = LedgerStrings.closeContentDescription(language),
                    onClose = onDismiss
                )

                ModalFeedbackSection(
                    feedbackBanner = feedbackBanner,
                    onDismissFeedback = onDismissFeedback
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Transaction type toggle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    availableTypes.forEach { t ->
                        val selected = selectedType == t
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
                                .clickable { selectedType = t }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = LedgerStrings.transactionTypeLabel(t, language),
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        color = if (selected) activeInk else colors.inkSecondary,
                                        fontSize = 12.5.sp
                                    )
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Mode Switch: Quick Entry vs Itemized Products
                Surface(
                    color = colors.searchFieldSurface,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(3.dp)) {
                        ModeSegmentButton(
                            label = LedgerStrings.quickEntryModeLabel(language),
                            selected = !isItemizedMode,
                            onClick = { isItemizedMode = false },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("mode_quick_entry")
                        )
                        ModeSegmentButton(
                            label = LedgerStrings.itemizedProductsModeLabel(language),
                            selected = isItemizedMode,
                            onClick = { isItemizedMode = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("mode_itemized_products")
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
                        modifier = Modifier.testTag("manual_amount_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    MinimalOutlinedField(
                        value = categoryOrDesc,
                        onValueChange = { categoryOrDesc = it },
                        label = LedgerStrings.descriptionParticularsLabel(language),
                        placeholder = LedgerStrings.descriptionParticularsPlaceholder(language),
                        modifier = Modifier.testTag("manual_description_input")
                    )
                } else {
                    MinimalOutlinedField(
                        value = categoryOrDesc,
                        onValueChange = { categoryOrDesc = it },
                        label = LedgerStrings.billCategoryOptionalLabel(language),
                        placeholder = LedgerStrings.billCategoryPlaceholder(language),
                        modifier = Modifier.testTag("itemized_category_input")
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
                                modifier = Modifier.weight(1.6f)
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
                                modifier = Modifier.weight(0.95f)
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
                                modifier = Modifier.weight(0.95f)
                            )
                            if (draftItems.size > 1) {
                                IconButton(
                                    onClick = { draftItems.removeAt(idx) },
                                    modifier = Modifier.size(36.dp)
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
                                    draftItems.add(DraftLineItem(id = "item_${nextDraftId++}"))
                                }
                                .testTag("add_draft_product_button")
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
                                )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = LedgerStrings.backdateYesterdayLabel(language),
                        style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary)
                    )
                    Switch(
                        checked = isYesterday,
                        onCheckedChange = { isYesterday = it }
                    )
                }

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = errorMessage!!,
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
                        Text(
                            text = LedgerStrings.cancelLabel(language),
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = {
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
                                val encodedDesc = TransactionItemParser.serializeItemizedDescription(
                                    categoryTitle = categoryOrDesc,
                                    draftItems = nonEmpty
                                )
                                onConfirmSave(selectedType, itemizedTotalPaise, encodedDesc, isYesterday)
                            } else {
                                val paise = TransactionItemParser.parseRupeesToPaisePure(amountRupeesText)
                                if (paise == null || paise <= 0L) {
                                    errorMessage = LedgerStrings.errorAmountPositive(language)
                                    return@Button
                                }
                                onConfirmSave(selectedType, paise, categoryOrDesc, isYesterday)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("manual_confirm_save_button")
                    ) {
                        Text(
                            text = LedgerStrings.confirmAndSaveLabel(language),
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
 * 3. Audit Trail Entry Correction Modal (never deletes/overwrites financial history).
 */
@Composable
fun AuditCorrectionOverlay(
    account: LedgerAccountPageUi,
    originalTransaction: TransactionRecordUi,
    language: LedgerLanguage,
    feedbackBanner: FeedbackBannerUi? = null,
    onDismissFeedback: () -> Unit = {},
    onSubmitCorrection: (
        originalTransactionId: String,
        newType: LedgerTransactionType,
        newAmountRupees: String,
        newDescription: String,
        reason: String
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors

    var selectedType by remember { mutableStateOf(originalTransaction.type) }
    var newAmountRupees by remember {
        val whole = originalTransaction.amountPaise / 100L
        val rem = (originalTransaction.amountPaise % 100L).toInt()
        mutableStateOf(if (rem > 0) "$whole.${rem.toString().padStart(2, '0')}" else whole.toString())
    }
    var newDescription by remember { mutableStateOf(originalTransaction.rawDescription) }
    var reason by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    val availableTypes = if (account.accountType == LedgerAccountType.CUSTOMER) {
        listOf(LedgerTransactionType.CREDIT_GIVEN, LedgerTransactionType.PAYMENT_RECEIVED)
    } else {
        listOf(LedgerTransactionType.SUPPLIER_PURCHASE, LedgerTransactionType.SUPPLIER_PAYMENT)
    }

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
                .widthIn(max = 560.dp)
                .fillMaxWidth(0.93f)
                .padding(vertical = 16.dp)
                .testTag("correction_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                OverlayHeader(
                    title = LedgerStrings.auditCorrectionDialogTitle(language),
                    subtitle = LedgerStrings.auditCorrectionDialogSubtitle(
                        formattedAmount = originalTransaction.formattedAmount,
                        language = language
                    ),
                    closeContentDescription = LedgerStrings.closeContentDescription(language),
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
                    availableTypes.forEach { t ->
                        SelectablePill(
                            label = LedgerStrings.transactionTypeLabel(t, language),
                            selected = selectedType == t,
                            onClick = { selectedType = t },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                MinimalOutlinedField(
                    value = newAmountRupees,
                    onValueChange = {
                        newAmountRupees = it
                        errorText = null
                    },
                    label = LedgerStrings.correctedAmountLabel(language),
                    keyboardType = KeyboardType.Decimal,
                    modifier = Modifier.testTag("correction_amount_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                MinimalOutlinedField(
                    value = newDescription,
                    onValueChange = { newDescription = it },
                    label = LedgerStrings.correctedParticularsLabel(language),
                    singleLine = false,
                    maxLines = 4
                )

                Spacer(modifier = Modifier.height(10.dp))

                MinimalOutlinedField(
                    value = reason,
                    onValueChange = {
                        reason = it
                        errorText = null
                    },
                    label = LedgerStrings.correctionReasonRequiredLabel(language),
                    placeholder = LedgerStrings.correctionReasonPlaceholder(language),
                    modifier = Modifier.testTag("correction_reason_input")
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
                        Text(
                            text = LedgerStrings.cancelLabel(language),
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = {
                            if (reason.isBlank()) {
                                errorText = LedgerStrings.errorCorrectionReasonRequired(language)
                                return@Button
                            }
                            onSubmitCorrection(
                                originalTransaction.id,
                                selectedType,
                                newAmountRupees,
                                newDescription,
                                reason
                            )
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.warningInk,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("correction_submit_button")
                    ) {
                        Text(
                            text = LedgerStrings.saveCorrectionLabel(language),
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
internal fun ModalFeedbackSection(
    feedbackBanner: FeedbackBannerUi?,
    onDismissFeedback: () -> Unit
) {
    AnimatedVisibility(
        visible = feedbackBanner != null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut()
    ) {
        feedbackBanner?.let { banner ->
            MinimalFeedbackBanner(
                banner = banner,
                onDismiss = onDismissFeedback,
                modifier = Modifier
                    .padding(top = 12.dp)
                    .testTag("overlay_feedback_banner")
            )
        }
    }
}

@Composable
internal fun OverlayHeader(
    title: String,
    subtitle: String,
    onClose: () -> Unit,
    closeContentDescription: String = "Close"
) {
    val colors = SimpbookDesign.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium.copy(color = colors.inkPrimary)
            )
            if (subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium.copy(color = colors.inkSecondary)
                )
            }
        }
        IconButton(
            onClick = onClose,
            modifier = Modifier.size(40.dp)
        ) {
            Icon(
                imageVector = SimpbookIcons.Close,
                contentDescription = closeContentDescription,
                tint = colors.inkSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
internal fun SelectablePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    Surface(
        color = if (selected) colors.accentPrimary else colors.ledgerSubtleSurface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (selected) colors.accentPrimary else colors.ruleHairline),
        modifier = modifier
            .defaultMinSize(minHeight = 38.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    color = if (selected) colors.inkOnDark else colors.inkPrimary,
                    fontSize = 12.5.sp
                )
            )
        }
    }
}

@Composable
internal fun ModeSegmentButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    Surface(
        color = if (selected) colors.ledgerSurface else colors.searchFieldSurface,
        shape = RoundedCornerShape(8.dp),
        shadowElevation = if (selected) 1.dp else 0.dp,
        modifier = modifier
            .defaultMinSize(minHeight = 38.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onClick() }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(vertical = 8.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    color = if (selected) colors.inkPrimary else colors.inkSecondary,
                    fontSize = 12.5.sp
                )
            )
        }
    }
}

@Composable
internal fun MinimalOutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
    singleLine: Boolean = true,
    maxLines: Int = 1
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = if (placeholder.isNotEmpty()) {
            { Text(placeholder, color = SimpbookDesign.colors.inkTertiary) }
        } else null,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        singleLine = singleLine,
        maxLines = maxLines,
        colors = minimalTextFieldColors(),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth()
    )
}

@Composable
internal fun minimalTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = SimpbookDesign.colors.inkPrimary,
    unfocusedBorderColor = SimpbookDesign.colors.recordDivider,
    focusedLabelColor = SimpbookDesign.colors.inkPrimary,
    unfocusedLabelColor = SimpbookDesign.colors.inkSecondary,
    focusedContainerColor = SimpbookDesign.colors.ledgerSurface,
    unfocusedContainerColor = SimpbookDesign.colors.ledgerSurface,
    cursorColor = SimpbookDesign.colors.accentBlue
)
