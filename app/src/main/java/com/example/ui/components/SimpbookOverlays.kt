package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator
import com.shivapeddi.simpbook.core.domain.model.AccountBalanceSummary
import com.shivapeddi.simpbook.core.domain.model.AccountType
import com.shivapeddi.simpbook.core.domain.model.AppLanguage
import com.shivapeddi.simpbook.core.domain.model.AuditLogEntry
import com.shivapeddi.simpbook.core.domain.model.LedgerAccount
import com.shivapeddi.simpbook.core.domain.model.LedgerTransaction
import com.shivapeddi.simpbook.core.domain.model.SyncQueueEntry
import com.shivapeddi.simpbook.core.domain.model.TransactionType
import com.shivapeddi.simpbook.core.domain.model.VoiceInterpretationResult
import com.example.ui.theme.BahiCrimsonCover
import com.example.ui.theme.BahiCrimsonDark
import com.example.ui.theme.BahiGoldCord
import com.example.ui.theme.BahiInkCharcoal
import com.example.ui.theme.BahiInkMuted
import com.example.ui.theme.BahiInkNavy
import com.example.ui.theme.BahiPaperAgedEdge
import com.example.ui.theme.BahiPaperCream
import com.example.ui.theme.BahiPaperWarm
import com.example.ui.theme.CorrectionAmberInk
import com.example.ui.theme.JamaEmeraldInk
import com.example.ui.theme.KalamHandwritingFontFamily
import com.example.ui.theme.PlayfairDisplayFontFamily
import com.example.ui.theme.UdhaarCrimsonInk
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * 1. Mandatory Voice Transaction Preview & Explicit Confirmation Dialog.
 *
 * Product Rule: "Never save a financial transaction without explicit user confirmation."
 * Allows the merchant to review the interpreted customer/supplier account, transaction type,
 * exact INR amount (in integer paise), and description—and adjust any detail before tapping Confirm.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceTransactionConfirmationDialog(
    proposal: VoiceInterpretationResult.TransactionProposal,
    existingAccounts: List<LedgerAccount>,
    initialAccount: LedgerAccount?,
    idempotencyKey: String,
    language: AppLanguage,
    onConfirmSave: (
        selectedAccount: LedgerAccount?,
        newAccountName: String,
        newAccountType: AccountType,
        transactionType: TransactionType,
        amountPaise: Long,
        itemDescription: String,
        transactionDateEpochMs: Long,
        isBackdated: Boolean,
        idempotencyKey: String,
        voiceTranscript: String?
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedAccount by remember { mutableStateOf(initialAccount) }
    var customAccountName by remember { mutableStateOf(proposal.suggestedAccountName) }
    var selectedAccountType by remember {
        mutableStateOf(initialAccount?.accountType ?: proposal.suggestedAccountType)
    }
    var selectedTxType by remember { mutableStateOf(proposal.transactionType) }
    var amountRupeesText by remember {
        val whole = proposal.amountPaise / 100L
        val rem = (proposal.amountPaise % 100L).toInt()
        val str = if (rem > 0) "$whole.%02d".format(rem) else whole.toString()
        mutableStateOf(str)
    }
    var itemDescription by remember { mutableStateOf(proposal.itemDescription) }
    var isBackdated by remember { mutableStateOf(proposal.isBackdated) }
    var errorText by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = BahiPaperCream),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, BahiCrimsonCover),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .padding(vertical = 16.dp)
                .testTag("voice_confirm_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.RecordVoiceOver,
                            contentDescription = null,
                            tint = BahiCrimsonCover,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = when (language) {
                                    AppLanguage.ENGLISH -> "Confirm Bahi Khata Entry"
                                    AppLanguage.HINDI -> "बही खाता प्रविष्टि की पुष्टि करें"
                                    AppLanguage.TELUGU -> "బహీ ఖాతా ఎంట్రీని నిర్ధారించండి"
                                },
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = PlayfairDisplayFontFamily,
                                    color = BahiCrimsonCover,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                            Text(
                                text = proposal.confidenceNote,
                                style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Spoken command box
                Surface(
                    color = BahiPaperWarm,
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, BahiGoldCord)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = "You spoke: \"${proposal.rawTranscript}\"",
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontFamily = KalamHandwritingFontFamily,
                                color = BahiInkNavy,
                                fontWeight = FontWeight.Bold
                            )
                        )
                        Text(
                            text = proposal.spokenConfirmationPrompt,
                            style = MaterialTheme.typography.bodyMedium.copy(color = BahiInkMuted)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Account Matcher selector
                Text(
                    text = "Target Bahi Khata Page:",
                    style = MaterialTheme.typography.labelLarge.copy(color = BahiInkCharcoal)
                )
                Spacer(modifier = Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    existingAccounts.forEach { acc ->
                        FilterChip(
                            selected = selectedAccount?.id == acc.id,
                            onClick = {
                                selectedAccount = acc
                                selectedAccountType = acc.accountType
                                selectedTxType = if (acc.accountType == AccountType.CUSTOMER) {
                                    if (selectedTxType.increasesBalance) TransactionType.CREDIT_GIVEN
                                    else TransactionType.PAYMENT_RECEIVED
                                } else {
                                    if (selectedTxType.increasesBalance) TransactionType.SUPPLIER_PURCHASE
                                    else TransactionType.SUPPLIER_PAYMENT
                                }
                            },
                            label = {
                                Text("Page #${acc.pageNumber}: ${acc.name}")
                            }
                        )
                    }
                    FilterChip(
                        selected = selectedAccount == null,
                        onClick = { selectedAccount = null },
                        label = { Text("+ Open New Page") }
                    )
                }

                if (selectedAccount == null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = customAccountName,
                        onValueChange = { customAccountName = it },
                        label = { Text("New Customer / Supplier Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Transaction Type Selector
                Text(
                    text = "Entry Type (लेन-देन का प्रकार):",
                    style = MaterialTheme.typography.labelLarge.copy(color = BahiInkCharcoal)
                )
                val availableTypes = if ((selectedAccount?.accountType ?: selectedAccountType) == AccountType.CUSTOMER) {
                    listOf(TransactionType.CREDIT_GIVEN, TransactionType.PAYMENT_RECEIVED)
                } else {
                    listOf(TransactionType.SUPPLIER_PURCHASE, TransactionType.SUPPLIER_PAYMENT)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    availableTypes.forEach { type ->
                        val isSelected = selectedTxType == type
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedTxType = type },
                            label = { Text(type.localizedLabel(language)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = if (type.increasesBalance)
                                    UdhaarCrimsonInk.copy(alpha = 0.16f)
                                else JamaEmeraldInk.copy(alpha = 0.16f)
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Exact Rupee Input (converted deterministically to integer paise)
                OutlinedTextField(
                    value = amountRupeesText,
                    onValueChange = {
                        amountRupeesText = it
                        errorText = null
                    },
                    label = { Text("Amount in INR (₹) — Stored as exact Integer Paise") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("confirm_amount_input")
                )

                val previewPaise = FinancialCalculator.parseRupeesToPaise(amountRupeesText)
                if (previewPaise != null && previewPaise > 0L) {
                    Text(
                        text = "Deterministic Paise Storage: $previewPaise paise (${FinancialCalculator.formatPaiseToInr(previewPaise)})",
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = JamaEmeraldInk,
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = itemDescription,
                    onValueChange = { itemDescription = it },
                    label = { Text("Particulars / Items (विवरण)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("confirm_description_input")
                )

                if (errorText != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = errorText!!,
                        style = MaterialTheme.typography.labelLarge.copy(color = UdhaarCrimsonInk)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Explicit Cancel & Confirm Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("cancel_voice_proposal_button")
                    ) {
                        Text("Cancel")
                    }

                    Button(
                        onClick = {
                            val validPaise = FinancialCalculator.parseRupeesToPaise(amountRupeesText)
                            if (validPaise == null || validPaise <= 0L) {
                                errorText = "Please enter a valid rupee amount greater than ₹0."
                                return@Button
                            }
                            val txDate = if (isBackdated) {
                                proposal.transactionDateEpochMs
                            } else {
                                System.currentTimeMillis()
                            }
                            onConfirmSave(
                                selectedAccount,
                                customAccountName,
                                selectedAccount?.accountType ?: selectedAccountType,
                                selectedTxType,
                                validPaise,
                                itemDescription,
                                txDate,
                                isBackdated,
                                idempotencyKey,
                                proposal.rawTranscript
                            )
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BahiCrimsonCover,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(48.dp)
                            .testTag("confirm_save_transaction_button")
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Confirm & Write")
                    }
                }
            }
        }
    }
}

/**
 * 2. Manual Entry Dialog (also requires explicit Confirm before saving).
 */
@Composable
fun ManualTransactionEntryDialog(
    account: LedgerAccount,
    initialType: TransactionType,
    language: AppLanguage,
    onConfirmSave: (
        type: TransactionType,
        amountPaise: Long,
        description: String,
        isBackdatedYesterday: Boolean
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedType by remember { mutableStateOf(initialType) }
    var amountRupeesText by remember { mutableStateOf("") }
    var descriptionText by remember { mutableStateOf("") }
    var isYesterday by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val availableTypes = if (account.accountType == AccountType.CUSTOMER) {
        listOf(TransactionType.CREDIT_GIVEN, TransactionType.PAYMENT_RECEIVED)
    } else {
        listOf(TransactionType.SUPPLIER_PURCHASE, TransactionType.SUPPLIER_PAYMENT)
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = BahiPaperCream),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, BahiCrimsonCover),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("manual_entry_dialog")
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = "Page #${account.pageNumber}: ${account.name}",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = PlayfairDisplayFontFamily,
                        color = BahiCrimsonCover,
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    text = "Write Entry in Bahi Khata (Explicit Confirmation Required)",
                    style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    availableTypes.forEach { t ->
                        FilterChip(
                            selected = selectedType == t,
                            onClick = { selectedType = t },
                            label = { Text(t.localizedLabel(language)) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = amountRupeesText,
                    onValueChange = {
                        amountRupeesText = it
                        errorMessage = null
                    },
                    label = { Text("Amount in Rupees (₹)") },
                    placeholder = { Text("e.g. 500 or 340.50") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_amount_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = descriptionText,
                    onValueChange = { descriptionText = it },
                    label = { Text("Items / Particulars (विवरण)") },
                    placeholder = { Text("e.g. Rice 25kg, Atta, Cash Jama") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_description_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Backdate to Yesterday (कल का हिसाब)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Switch(
                        checked = isYesterday,
                        onCheckedChange = { isYesterday = it }
                    )
                }

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.labelMedium.copy(color = UdhaarCrimsonInk)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            val paise = FinancialCalculator.parseRupeesToPaise(amountRupeesText)
                            if (paise == null || paise <= 0L) {
                                errorMessage = "Enter a valid amount greater than ₹0."
                                return@Button
                            }
                            onConfirmSave(selectedType, paise, descriptionText, isYesterday)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BahiCrimsonCover),
                        modifier = Modifier
                            .weight(1.3f)
                            .height(48.dp)
                            .testTag("manual_confirm_save_button")
                    ) {
                        Text("Confirm & Write")
                    }
                }
            }
        }
    }
}

/**
 * 3. Bahi Khata Index Directory & Search Modal (सूची / సూచిక).
 * Lists every Customer and Supplier with their permanent page number and live net balance.
 */
@Composable
fun BahiIndexDirectoryDialog(
    accounts: List<LedgerAccount>,
    balances: Map<String, AccountBalanceSummary>,
    searchQuery: String,
    selectedFilter: AccountType?,
    language: AppLanguage,
    onSearchQueryChange: (String) -> Unit,
    onFilterChange: (AccountType?) -> Unit,
    onSelectAccountPage: (String) -> Unit,
    onOpenNewPageClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val filteredAccounts = accounts.filter { acc ->
        val matchesType = selectedFilter == null || acc.accountType == selectedFilter
        val q = searchQuery.trim().lowercase()
        val matchesSearch = q.isEmpty() ||
            acc.name.lowercase().contains(q) ||
            acc.phoneNumber.contains(q) ||
            acc.villageOrNotes.lowercase().contains(q) ||
            acc.pageNumber.toString() == q
        matchesType && matchesSearch
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = BahiPaperCream),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, BahiCrimsonCover),
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 620.dp)
                .testTag("bahi_index_dialog")
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Bahi Khata Index (सूची / సూచిక)",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = PlayfairDisplayFontFamily,
                                color = BahiCrimsonCover,
                                fontWeight = FontWeight.Bold
                            )
                        )
                        Text(
                            text = "${accounts.size} Permanent Account Pages",
                            style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close Index")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    placeholder = { Text("Search name, page #, phone, or village...") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("index_search_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedFilter == null,
                        onClick = { onFilterChange(null) },
                        label = { Text("All (${accounts.size})") }
                    )
                    FilterChip(
                        selected = selectedFilter == AccountType.CUSTOMER,
                        onClick = { onFilterChange(AccountType.CUSTOMER) },
                        label = { Text("Customers") }
                    )
                    FilterChip(
                        selected = selectedFilter == AccountType.SUPPLIER,
                        onClick = { onFilterChange(AccountType.SUPPLIER) },
                        label = { Text("Suppliers") }
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredAccounts, key = { it.id }) { acc ->
                        val summary = balances[acc.id]
                        val netPaise = summary?.netBalancePaise ?: acc.openingBalancePaise
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(BahiPaperWarm)
                                .border(1.dp, BahiGoldCord.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                .clickable { onSelectAccountPage(acc.id) }
                                .padding(12.dp)
                                .testTag("index_account_item_${acc.pageNumber}"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Surface(
                                    color = BahiCrimsonCover,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = "#${acc.pageNumber}",
                                        style = MaterialTheme.typography.labelLarge.copy(
                                            color = BahiGoldCord,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = acc.name,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontFamily = PlayfairDisplayFontFamily,
                                            color = BahiInkNavy,
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                    Text(
                                        text = "${acc.accountType.localizedLabel(language)} ${if (acc.villageOrNotes.isNotBlank()) "• ${acc.villageOrNotes}" else ""}",
                                        style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = FinancialCalculator.formatPaiseToInr(abs(netPaise)),
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontFamily = KalamHandwritingFontFamily,
                                        color = if (netPaise > 0L) UdhaarCrimsonInk else JamaEmeraldInk,
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                                Text(
                                    text = if (netPaise == 0L) "Settled"
                                    else if (acc.accountType == AccountType.CUSTOMER) "Baaki (Receivable)"
                                    else "Dena Hai (Payable)",
                                    style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Button(
                    onClick = onOpenNewPageClick,
                    colors = ButtonDefaults.buttonColors(containerColor = BahiCrimsonCover),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("index_open_new_page_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open New Customer / Supplier Page")
                }
            }
        }
    }
}

/**
 * 4. Open New Customer / Supplier Page Dialog.
 */
@Composable
fun CreateAccountPageDialog(
    prefilledName: String,
    prefilledType: AccountType,
    language: AppLanguage,
    onCreateAccount: (
        name: String,
        phone: String,
        type: AccountType,
        openingBalanceRupees: String,
        notes: String
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(prefilledName) }
    var phone by remember { mutableStateOf("") }
    var accountType by remember { mutableStateOf(prefilledType) }
    var openingRupees by remember { mutableStateOf("0") }
    var notes by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = BahiPaperCream),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, BahiCrimsonCover),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("create_account_dialog")
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = "Open New Bahi Khata Page",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = PlayfairDisplayFontFamily,
                        color = BahiCrimsonCover,
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    text = "Assigns a permanent sequential page number automatically.",
                    style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AccountType.entries.forEach { t ->
                        FilterChip(
                            selected = accountType == t,
                            onClick = { accountType = t },
                            label = { Text(t.localizedLabel(language)) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Customer / Supplier Name *") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("new_account_name_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text("Phone Number (Optional)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = openingRupees,
                    onValueChange = { openingRupees = it },
                    label = { Text("Opening Balance in ₹ (पिछला बाकी)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("new_account_opening_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Village / Market / Notes") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            onCreateAccount(name, phone, accountType, openingRupees, notes)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = BahiCrimsonCover),
                        modifier = Modifier
                            .weight(1.3f)
                            .height(48.dp)
                            .testTag("create_account_submit_button")
                    ) {
                        Text("Create Page")
                    }
                }
            }
        }
    }
}

/**
 * 5. Audit Trail Correction Dialog.
 * Financial Rule: "Never silently overwrite or delete financial history. Corrections must maintain an audit trail."
 */
@Composable
fun TransactionCorrectionDialog(
    account: LedgerAccount,
    originalTransaction: LedgerTransaction,
    language: AppLanguage,
    onSubmitCorrection: (
        originalTransactionId: String,
        newType: TransactionType,
        newAmountRupees: String,
        newDescription: String,
        reason: String
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedType by remember { mutableStateOf(originalTransaction.type) }
    var newAmountRupees by remember {
        val whole = originalTransaction.amountPaise / 100L
        val rem = (originalTransaction.amountPaise % 100L).toInt()
        mutableStateOf(if (rem > 0) "$whole.%02d".format(rem) else whole.toString())
    }
    var newDescription by remember { mutableStateOf(originalTransaction.itemDescription) }
    var reason by remember { mutableStateOf("") }

    val availableTypes = if (account.accountType == AccountType.CUSTOMER) {
        listOf(TransactionType.CREDIT_GIVEN, TransactionType.PAYMENT_RECEIVED)
    } else {
        listOf(TransactionType.SUPPLIER_PURCHASE, TransactionType.SUPPLIER_PAYMENT)
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = BahiPaperCream),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, CorrectionAmberInk),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("correction_dialog")
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = "Audit Trail Entry Correction",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = PlayfairDisplayFontFamily,
                        color = CorrectionAmberInk,
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    text = "Original entry of ${FinancialCalculator.formatPaiseToInr(originalTransaction.amountPaise)} will remain visible as struck-through history.",
                    style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    availableTypes.forEach { t ->
                        FilterChip(
                            selected = selectedType == t,
                            onClick = { selectedType = t },
                            label = { Text(t.localizedLabel(language)) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = newAmountRupees,
                    onValueChange = { newAmountRupees = it },
                    label = { Text("Corrected Amount in ₹") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("correction_amount_input")
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = newDescription,
                    onValueChange = { newDescription = it },
                    label = { Text("Corrected Particulars") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("Mandatory Correction Reason *") },
                    placeholder = { Text("e.g. Counted 2 bags instead of 3") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("correction_reason_input")
                )

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("Cancel")
                    }
                    Button(
                        onClick = {
                            onSubmitCorrection(
                                originalTransaction.id,
                                selectedType,
                                newAmountRupees,
                                newDescription,
                                reason
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = CorrectionAmberInk),
                        modifier = Modifier
                            .weight(1.3f)
                            .height(48.dp)
                            .testTag("correction_submit_button")
                    ) {
                        Text("Record Correction")
                    }
                }
            }
        }
    }
}

/**
 * 6. Audit Log History Modal for an Account Page.
 */
@Composable
fun AuditHistoryDialog(
    account: LedgerAccount,
    auditLogs: List<AuditLogEntry>,
    onDismiss: () -> Unit
) {
    val formatter = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.ENGLISH)
    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = BahiPaperCream),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, BahiCrimsonCover),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Immutable Audit Log • Page #${account.pageNumber}",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = PlayfairDisplayFontFamily,
                                color = BahiCrimsonCover,
                                fontWeight = FontWeight.Bold
                            )
                        )
                        Text(
                            text = account.name,
                            style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (auditLogs.isEmpty()) {
                    Text(
                        text = "No audit entries recorded yet for this page.",
                        style = MaterialTheme.typography.bodyMedium.copy(color = BahiInkMuted),
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        items(auditLogs, key = { it.id }) { log ->
                            Surface(
                                color = BahiPaperWarm,
                                shape = RoundedCornerShape(8.dp),
                                border = androidx.compose.foundation.BorderStroke(1.dp, BahiPaperAgedEdge)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = log.actionType,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                color = if (log.actionType == "CORRECTED") CorrectionAmberInk else JamaEmeraldInk,
                                                fontWeight = FontWeight.Bold
                                            )
                                        )
                                        Text(
                                            text = formatter.format(Date(log.timestampEpochMs)),
                                            style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = log.summary,
                                        style = MaterialTheme.typography.bodyMedium.copy(color = BahiInkNavy)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 7. Offline Synchronization Queue & Idempotent Cloud Backup Sheet.
 */
@Composable
fun SyncQueueBackupDialog(
    syncQueue: List<SyncQueueEntry>,
    onSyncNowClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val pendingCount = syncQueue.count { it.status.name != "SYNCED" }
    val syncedCount = syncQueue.count { it.status.name == "SYNCED" }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = BahiPaperCream),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, BahiCrimsonCover),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 540.dp)
                .testTag("sync_queue_dialog")
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CloudDone,
                            contentDescription = null,
                            tint = JamaEmeraldInk
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Offline-First & Sync Queue",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontFamily = PlayfairDisplayFontFamily,
                                    color = BahiCrimsonCover,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                            Text(
                                text = "$pendingCount Pending • $syncedCount Backed Up (Idempotent Keys)",
                                style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted)
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    items(syncQueue.take(25), key = { it.id }) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(BahiPaperWarm, RoundedCornerShape(8.dp))
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${item.entityType} • Key: ${item.idempotencyKey.take(22)}",
                                    style = MaterialTheme.typography.labelLarge.copy(color = BahiInkNavy)
                                )
                                Text(
                                    text = item.payloadJson,
                                    style = MaterialTheme.typography.labelMedium.copy(color = BahiInkMuted),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                color = if (item.status.name == "SYNCED") JamaEmeraldInk.copy(alpha = 0.15f)
                                else CorrectionAmberInk.copy(alpha = 0.15f),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = item.status.label,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = if (item.status.name == "SYNCED") JamaEmeraldInk else CorrectionAmberInk,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Button(
                    onClick = onSyncNowClick,
                    colors = ButtonDefaults.buttonColors(containerColor = BahiCrimsonCover),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("process_sync_queue_button")
                ) {
                    Icon(Icons.Default.Sync, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Process Offline Backup & Sync Queue Now")
                }
            }
        }
    }
}

/**
 * 8. Shopkeeper Security & PIN Configuration Sheet.
 */
@Composable
fun PinSecuritySettingsDialog(
    shopName: String,
    isPinEnabled: Boolean,
    isVoiceResponseEnabled: Boolean,
    onSaveSettings: (newPin: String, updatedShopName: String) -> Unit,
    onDisablePin: () -> Unit,
    onLockNow: () -> Unit,
    onToggleVoiceResponse: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var editedShopName by remember { mutableStateOf(shopName) }
    var newPin by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            colors = CardDefaults.cardColors(containerColor = BahiPaperCream),
            shape = RoundedCornerShape(16.dp),
            border = androidx.compose.foundation.BorderStroke(2.dp, BahiCrimsonCover),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = BahiCrimsonCover)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Shop & PIN Security",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = PlayfairDisplayFontFamily,
                                color = BahiCrimsonCover,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = editedShopName,
                    onValueChange = { editedShopName = it },
                    label = { Text("Kirana Shop Title on Bahi Khata Cover") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Spoken Voice Confirmations (TTS)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Switch(
                        checked = isVoiceResponseEnabled,
                        onCheckedChange = onToggleVoiceResponse
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                OutlinedTextField(
                    value = newPin,
                    onValueChange = { if (it.length <= 4 && it.all { ch -> ch.isDigit() }) newPin = it },
                    label = { Text(if (isPinEnabled) "Change 4-Digit Shopkeeper PIN" else "Set 4-Digit Shopkeeper PIN") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pin_setup_input")
                )

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isPinEnabled) {
                        OutlinedButton(
                            onClick = onDisablePin,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Text("Remove PIN")
                        }
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onLockNow()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Lock")
                        }
                    }
                    Button(
                        onClick = { onSaveSettings(newPin, editedShopName) },
                        colors = ButtonDefaults.buttonColors(containerColor = BahiCrimsonCover),
                        modifier = Modifier
                            .weight(1.2f)
                            .height(48.dp)
                            .testTag("save_pin_settings_button")
                    ) {
                        Text("Save")
                    }
                }
            }
        }
    }
}

/**
 * 9. Full-screen Bahi Khata Cover PIN Lock Overlay when merchant PIN is enabled.
 */
@Composable
fun BahiPinLockScreen(
    shopName: String,
    onUnlockAttempt: (String, (String) -> Unit) -> Unit
) {
    var enteredPin by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BahiCrimsonDark)
            .padding(24.dp)
            .testTag("pin_lock_screen"),
        contentAlignment = Alignment.Center
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = BahiPaperCream),
            shape = RoundedCornerShape(18.dp),
            border = androidx.compose.foundation.BorderStroke(3.dp, BahiGoldCord),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Surface(
                    color = BahiCrimsonCover,
                    shape = CircleShape,
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            tint = BahiGoldCord,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = shopName,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontFamily = PlayfairDisplayFontFamily,
                        color = BahiCrimsonCover,
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    text = "Enter 4-Digit Shopkeeper PIN to Open Bahi Khata",
                    style = MaterialTheme.typography.bodyMedium.copy(color = BahiInkMuted)
                )

                Spacer(modifier = Modifier.height(16.dp))

                OutlinedTextField(
                    value = enteredPin,
                    onValueChange = {
                        if (it.length <= 4 && it.all { ch -> ch.isDigit() }) {
                            enteredPin = it
                            errorMessage = null
                        }
                    },
                    label = { Text("4-Digit PIN") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("unlock_pin_input")
                )

                if (errorMessage != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = errorMessage!!,
                        style = MaterialTheme.typography.labelLarge.copy(color = UdhaarCrimsonInk)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    onClick = {
                        onUnlockAttempt(enteredPin) { err ->
                            errorMessage = err
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = BahiCrimsonCover),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("unlock_pin_submit_button")
                ) {
                    Text("Unlock Bahi Khata")
                }
            }
        }
    }
}
