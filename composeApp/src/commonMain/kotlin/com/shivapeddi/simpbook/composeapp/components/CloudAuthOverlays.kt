package com.shivapeddi.simpbook.composeapp.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesign
import com.shivapeddi.simpbook.composeapp.design.SimpbookIcons
import com.shivapeddi.simpbook.composeapp.ledger.CloudAccountUiState
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthNoticeKind
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStatusKind
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStep
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage

/**
 * Cloud Account & Sync section embedded inside Settings ([MerchantSettingsOverlay]).
 *
 * Displays truthful authentication, merchant binding, sync availability, and last sync details
 * without ever rendering a misleading SYNCED badge when sync is blocked or unavailable.
 */
@Composable
fun CloudAccountSettingsSection(
    cloudAccount: CloudAccountUiState,
    language: LedgerLanguage,
    onOpenCloudAuth: () -> Unit,
    onRetryVerification: () -> Unit,
    onSignOutConfirmed: () -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    var showSignOutConfirmation by remember { mutableStateOf(false) }

    val (badgeBg, badgeBorder, badgeInk) = statusBadgePalette(cloudAccount.statusKind)
    val warningText = CloudAuthStrings.statusWarningText(cloudAccount.statusKind, language)
    val noticeText = CloudAuthStrings.noticeMessage(
        kind = cloudAccount.noticeKind,
        language = language,
        fallbackDetail = cloudAccount.noticeDetail
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("cloud_account_settings_section")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Surface(
                    color = colors.searchFieldSurface,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colors.ruleHairline),
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = SimpbookIcons.CloudSync,
                            contentDescription = null,
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = CloudAuthStrings.cloudAccountSectionTitle(language),
                        style = MaterialTheme.typography.titleMedium.copy(
                            color = colors.inkPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                    Text(
                        text = CloudAuthStrings.cloudAccountSectionSubtitle(language),
                        style = MaterialTheme.typography.labelMedium.copy(color = colors.inkTertiary),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Surface(
            color = badgeBg,
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(0.75.dp, badgeBorder),
            modifier = Modifier
                .semantics(mergeDescendants = true) {}
                .testTag("cloud_account_status_badge")
        ) {
            Text(
                text = CloudAuthStrings.statusBadgeLabel(cloudAccount.statusKind, language),
                style = MaterialTheme.typography.labelSmall.copy(
                    color = badgeInk,
                    fontWeight = FontWeight.SemiBold
                ),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }

        AnimatedVisibility(
            visible = noticeText != null,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            if (noticeText != null) {
                CloudAuthNoticeCard(
                    message = noticeText,
                    isError = cloudAccount.isNoticeError,
                    onDismiss = onDismissNotice,
                    modifier = Modifier
                        .padding(top = 10.dp)
                        .testTag("cloud_account_notice_banner")
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Grouped Account Metadata Card
        Surface(
            color = colors.ledgerSubtleSurface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, colors.ruleHairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                if (!cloudAccount.authenticatedEmail.isNullOrBlank()) {
                    CloudMetadataRow(
                        label = CloudAuthStrings.emailFieldLabel(language),
                        value = cloudAccount.authenticatedEmail,
                        valueTag = "cloud_account_email_value"
                    )
                    HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                }

                CloudMetadataRow(
                    label = CloudAuthStrings.syncAvailabilityLabel(language),
                    value = CloudAuthStrings.syncAvailabilityValue(cloudAccount, language),
                    valueColor = when {
                        cloudAccount.isSyncBlocked -> colors.creditInk
                        cloudAccount.isSyncAvailable -> colors.paymentInk
                        else -> colors.inkPrimary
                    },
                    valueTag = "cloud_account_sync_availability_value"
                )
                HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)

                CloudMetadataRow(
                    label = CloudAuthStrings.merchantBindingLabel(language),
                    value = CloudAuthStrings.merchantBindingValue(cloudAccount, language),
                    valueColor = if (cloudAccount.statusKind == CloudAuthStatusKind.MERCHANT_MISMATCH) {
                        colors.creditInk
                    } else {
                        colors.inkPrimary
                    },
                    valueTag = "cloud_account_binding_value"
                )

                if (cloudAccount.formattedLastSyncTime != null || cloudAccount.isSignedIn || cloudAccount.isLedgerBound) {
                    HorizontalDivider(thickness = 0.75.dp, color = colors.ruleHairline)
                    CloudMetadataRow(
                        label = CloudAuthStrings.lastSyncLabel(language),
                        value = cloudAccount.formattedLastSyncTime ?: CloudAuthStrings.lastSyncNeverValue(language),
                        valueTag = "cloud_account_last_sync_value"
                    )
                }
            }
        }

        if (warningText != null) {
            Spacer(modifier = Modifier.height(10.dp))
            val isDanger = cloudAccount.statusKind == CloudAuthStatusKind.MERCHANT_MISMATCH ||
                cloudAccount.statusKind == CloudAuthStatusKind.MERCHANT_INACTIVE ||
                cloudAccount.statusKind == CloudAuthStatusKind.AUTHORIZATION_FAILED ||
                cloudAccount.statusKind == CloudAuthStatusKind.SYNC_BLOCKED
            Surface(
                color = if (isDanger) colors.creditSoftBg else colors.warningSoftBg,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (isDanger) colors.creditBorder else colors.warningBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("cloud_account_warning_card")
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = SimpbookIcons.AlertTriangle,
                        contentDescription = null,
                        tint = if (isDanger) colors.creditInk else colors.warningInk,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = warningText,
                        style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary)
                    )
                }
            }
        }

        if (cloudAccount.isBackendConfigured) {
            Spacer(modifier = Modifier.height(12.dp))
            when {
                !cloudAccount.isSignedIn -> {
                    Button(
                        onClick = onOpenCloudAuth,
                        enabled = !cloudAccount.isBusy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("cloud_sign_in_button")
                    ) {
                        Icon(SimpbookIcons.Mail, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (cloudAccount.statusKind == CloudAuthStatusKind.SESSION_EXPIRED) {
                                CloudAuthStrings.signInAgainButton(language)
                            } else {
                                CloudAuthStrings.signInWithEmailButton(language)
                            }
                        )
                    }
                }

                cloudAccount.statusKind == CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION -> {
                    Button(
                        onClick = onOpenCloudAuth,
                        enabled = !cloudAccount.isBusy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("cloud_open_bind_confirm_button")
                    ) {
                        Icon(SimpbookIcons.ShieldCheck, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(CloudAuthStrings.reviewBindingButton(language))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    CloudSignOutActionButton(
                        isSigningOut = cloudAccount.isSigningOut,
                        enabled = !cloudAccount.isBusy,
                        language = language,
                        onClick = { showSignOutConfirmation = true }
                    )
                }

                cloudAccount.statusKind == CloudAuthStatusKind.AUTHENTICATED_UNVERIFIED -> {
                    Button(
                        onClick = onRetryVerification,
                        enabled = !cloudAccount.isBusy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accentPrimary,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("cloud_verify_account_button")
                    ) {
                        if (cloudAccount.isVerifyingOwnership) {
                            CircularProgressIndicator(
                                color = colors.inkOnDark,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(CloudAuthStrings.verifyingAccountButton(language))
                        } else {
                            Icon(SimpbookIcons.ShieldCheck, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(CloudAuthStrings.verifyAccountButton(language))
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    CloudSignOutActionButton(
                        isSigningOut = cloudAccount.isSigningOut,
                        enabled = !cloudAccount.isBusy,
                        language = language,
                        onClick = { showSignOutConfirmation = true }
                    )
                }

                else -> {
                    CloudSignOutActionButton(
                        isSigningOut = cloudAccount.isSigningOut,
                        enabled = !cloudAccount.isBusy,
                        language = language,
                        onClick = { showSignOutConfirmation = true }
                    )
                }
            }
        }
    }

    if (showSignOutConfirmation) {
        CloudSignOutConfirmationDialog(
            language = language,
            isSigningOut = cloudAccount.isSigningOut,
            onConfirm = {
                showSignOutConfirmation = false
                onSignOutConfirmed()
            },
            onDismiss = { showSignOutConfirmation = false }
        )
    }
}

/**
 * Phase 3B-4 Cloud Authentication Modal Flow:
 * - Step A: Email Sign-In ([CloudAuthStep.EMAIL_ENTRY])
 * - Step B: Six-Digit OTP Verification ([CloudAuthStep.OTP_VERIFICATION])
 * - Step C: Explicit First-Time Ledger Binding Confirmation ([CloudAuthStep.FIRST_BIND_CONFIRMATION])
 */
@Composable
fun CloudAuthOverlay(
    cloudAccount: CloudAccountUiState,
    language: LedgerLanguage,
    onRequestOtp: (email: String) -> Unit,
    onVerifyOtp: (otpCode: String) -> Unit,
    onEditEmail: () -> Unit,
    onConfirmFirstTimeBinding: () -> Unit,
    onCancelFirstTimeBinding: () -> Unit,
    onDismissNotice: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors
    var emailInput by remember(cloudAccount.pendingOtpEmail) {
        mutableStateOf(cloudAccount.pendingOtpEmail)
    }
    var otpInput by remember(cloudAccount.step, cloudAccount.pendingOtpEmail) {
        mutableStateOf("")
    }

    // Never keep OTP characters in memory after leaving the dialog
    DisposableEffect(Unit) {
        onDispose { otpInput = "" }
    }

    val safeClose: () -> Unit = {
        if (!cloudAccount.isBusy) {
            otpInput = ""
            if (cloudAccount.step == CloudAuthStep.FIRST_BIND_CONFIRMATION) {
                onCancelFirstTimeBinding()
            } else {
                onDismiss()
            }
        }
    }

    Dialog(
        onDismissRequest = safeClose,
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
                .testTag("cloud_auth_dialog")
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                AnimatedContent(
                    targetState = cloudAccount.step,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "cloud_auth_step_transition"
                ) { step ->
                    when (step) {
                        CloudAuthStep.EMAIL_ENTRY -> {
                            CloudEmailEntryStep(
                                emailInput = emailInput,
                                onEmailChange = {
                                    emailInput = it
                                    if (cloudAccount.noticeKind == CloudAuthNoticeKind.INVALID_EMAIL) {
                                        onDismissNotice()
                                    }
                                },
                                cloudAccount = cloudAccount,
                                language = language,
                                onSendOtp = { onRequestOtp(emailInput) },
                                onDismissNotice = onDismissNotice,
                                onClose = safeClose
                            )
                        }

                        CloudAuthStep.OTP_VERIFICATION -> {
                            CloudOtpVerificationStep(
                                otpInput = otpInput,
                                onOtpChange = { raw ->
                                    val digitsOnly = raw.filter { it.isDigit() }.take(6)
                                    otpInput = digitsOnly
                                    if (cloudAccount.noticeKind == CloudAuthNoticeKind.INVALID_OR_EXPIRED_OTP) {
                                        onDismissNotice()
                                    }
                                },
                                cloudAccount = cloudAccount,
                                language = language,
                                onVerifyOtp = { onVerifyOtp(otpInput) },
                                onResendOtp = {
                                    otpInput = ""
                                    onRequestOtp(cloudAccount.pendingOtpEmail)
                                },
                                onChangeEmail = {
                                    otpInput = ""
                                    onEditEmail()
                                },
                                onDismissNotice = onDismissNotice,
                                onClose = safeClose
                            )
                        }

                        CloudAuthStep.FIRST_BIND_CONFIRMATION -> {
                            CloudFirstTimeBindStep(
                                cloudAccount = cloudAccount,
                                language = language,
                                onConfirmBinding = onConfirmFirstTimeBinding,
                                onCancelBinding = onCancelFirstTimeBinding,
                                onDismissNotice = onDismissNotice
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudEmailEntryStep(
    emailInput: String,
    onEmailChange: (String) -> Unit,
    cloudAccount: CloudAccountUiState,
    language: LedgerLanguage,
    onSendOtp: () -> Unit,
    onDismissNotice: () -> Unit,
    onClose: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val noticeText = CloudAuthStrings.noticeMessage(
        kind = cloudAccount.noticeKind,
        language = language,
        fallbackDetail = cloudAccount.noticeDetail
    )

    Column(modifier = Modifier.fillMaxWidth()) {
        CloudAuthStepHeader(
            icon = SimpbookIcons.Mail,
            title = CloudAuthStrings.emailSignInTitle(language),
            subtitle = CloudAuthStrings.emailSignInSubtitle(language),
            closeEnabled = !cloudAccount.isBusy,
            onClose = onClose
        )

        if (noticeText != null) {
            Spacer(modifier = Modifier.height(12.dp))
            CloudAuthNoticeCard(
                message = noticeText,
                isError = cloudAccount.isNoticeError,
                onDismiss = onDismissNotice,
                modifier = Modifier.testTag("cloud_auth_notice_banner")
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        OutlinedTextField(
            value = emailInput,
            onValueChange = onEmailChange,
            enabled = !cloudAccount.isBusy && cloudAccount.isBackendConfigured,
            label = { Text(CloudAuthStrings.emailInputLabel(language)) },
            placeholder = { Text("owner@shop.com") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (!cloudAccount.isBusy && cloudAccount.isBackendConfigured && emailInput.isNotBlank()) {
                        onSendOtp()
                    }
                }
            ),
            colors = minimalTextFieldColors(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cloud_auth_email_input")
        )

        Spacer(modifier = Modifier.height(18.dp))

        Button(
            onClick = onSendOtp,
            enabled = !cloudAccount.isBusy && cloudAccount.isBackendConfigured,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.inkOnDark
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("cloud_auth_send_otp_button")
        ) {
            if (cloudAccount.isRequestingOtp) {
                CircularProgressIndicator(
                    color = colors.inkOnDark,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(CloudAuthStrings.sendingOtpButton(language))
            } else {
                Text(CloudAuthStrings.sendOtpButton(language))
            }
        }
    }
}

@Composable
private fun CloudOtpVerificationStep(
    otpInput: String,
    onOtpChange: (String) -> Unit,
    cloudAccount: CloudAccountUiState,
    language: LedgerLanguage,
    onVerifyOtp: () -> Unit,
    onResendOtp: () -> Unit,
    onChangeEmail: () -> Unit,
    onDismissNotice: () -> Unit,
    onClose: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts
    val noticeText = CloudAuthStrings.noticeMessage(
        kind = cloudAccount.noticeKind,
        language = language,
        fallbackDetail = cloudAccount.noticeDetail
    )

    Column(modifier = Modifier.fillMaxWidth()) {
        CloudAuthStepHeader(
            icon = SimpbookIcons.ShieldCheck,
            title = CloudAuthStrings.otpTitle(language),
            subtitle = CloudAuthStrings.otpSubtitle(cloudAccount.pendingOtpEmail, language),
            closeEnabled = !cloudAccount.isBusy,
            onClose = onClose
        )

        if (noticeText != null) {
            Spacer(modifier = Modifier.height(12.dp))
            CloudAuthNoticeCard(
                message = noticeText,
                isError = cloudAccount.isNoticeError,
                onDismiss = onDismissNotice,
                modifier = Modifier.testTag("cloud_auth_notice_banner")
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Six-cell visual progress display synced with numeric input
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            repeat(6) { index ->
                val char = otpInput.getOrNull(index)?.toString().orEmpty()
                val isCurrent = index == otpInput.length
                Surface(
                    color = if (char.isNotEmpty()) colors.ledgerSurface else colors.searchFieldSurface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(
                        width = if (isCurrent) 1.5.dp else 1.dp,
                        color = if (isCurrent) colors.accentPrimary else colors.ruleHairline
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (char.isNotEmpty()) char else "•",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontFamily = fonts.numeric,
                                color = if (char.isNotEmpty()) colors.inkPrimary else colors.inkTertiary
                            ),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        OutlinedTextField(
            value = otpInput,
            onValueChange = onOtpChange,
            enabled = !cloudAccount.isBusy,
            label = { Text(CloudAuthStrings.otpInputLabel(language)) },
            placeholder = { Text("123456") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (!cloudAccount.isBusy && otpInput.length == 6) {
                        onVerifyOtp()
                    }
                }
            ),
            colors = minimalTextFieldColors(),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("cloud_auth_otp_input")
        )

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = onVerifyOtp,
            enabled = !cloudAccount.isBusy && otpInput.length == 6,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentPrimary,
                contentColor = colors.inkOnDark
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("cloud_auth_verify_otp_button")
        ) {
            if (cloudAccount.isVerifyingOtp) {
                CircularProgressIndicator(
                    color = colors.inkOnDark,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(CloudAuthStrings.verifyingOtpButton(language))
            } else {
                Text(CloudAuthStrings.verifyOtpButton(language))
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onChangeEmail,
                enabled = !cloudAccount.isBusy,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("cloud_auth_change_email_button")
            ) {
                Icon(SimpbookIcons.ArrowLeft, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = CloudAuthStrings.changeEmailButton(language),
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onResendOtp,
                enabled = !cloudAccount.isBusy,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("cloud_auth_resend_otp_button")
            ) {
                Text(
                    text = CloudAuthStrings.resendOtpButton(language),
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun CloudFirstTimeBindStep(
    cloudAccount: CloudAccountUiState,
    language: LedgerLanguage,
    onConfirmBinding: () -> Unit,
    onCancelBinding: () -> Unit,
    onDismissNotice: () -> Unit
) {
    val colors = SimpbookDesign.colors
    val noticeText = CloudAuthStrings.noticeMessage(
        kind = cloudAccount.noticeKind,
        language = language,
        fallbackDetail = cloudAccount.noticeDetail
    )
    val emailDisplay = cloudAccount.authenticatedEmail ?: cloudAccount.pendingOtpEmail
    val isMerchantInactive = cloudAccount.statusKind == CloudAuthStatusKind.MERCHANT_INACTIVE

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cloud_bind_confirm_step")
    ) {
        CloudAuthStepHeader(
            icon = SimpbookIcons.ShieldCheck,
            title = CloudAuthStrings.bindConfirmTitle(language),
            subtitle = CloudAuthStrings.bindConfirmSubtitle(emailDisplay, language),
            closeEnabled = !cloudAccount.isBusy,
            onClose = onCancelBinding
        )

        if (noticeText != null) {
            Spacer(modifier = Modifier.height(12.dp))
            CloudAuthNoticeCard(
                message = noticeText,
                isError = cloudAccount.isNoticeError,
                onDismiss = onDismissNotice,
                modifier = Modifier.testTag("cloud_auth_notice_banner")
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Surface(
            color = colors.warningSoftBg,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, colors.warningBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = CloudAuthStrings.bindConfirmBody(language),
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = colors.inkPrimary,
                        fontWeight = FontWeight.Medium
                    )
                )
                Text(
                    text = CloudAuthStrings.bindConsequenceOwnership(language),
                    style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary)
                )
                Text(
                    text = CloudAuthStrings.bindConsequenceCancel(language),
                    style = MaterialTheme.typography.labelMedium.copy(color = colors.inkSecondary)
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onCancelBinding,
                enabled = !cloudAccount.isBusy,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("cloud_bind_cancel_button")
            ) {
                Text(
                    text = CloudAuthStrings.cancelAction(language),
                    color = colors.inkPrimary
                )
            }
            Button(
                onClick = onConfirmBinding,
                enabled = !cloudAccount.isBusy && !isMerchantInactive,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentPrimary,
                    contentColor = colors.inkOnDark
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1.45f)
                    .height(48.dp)
                    .testTag("cloud_bind_confirm_button")
            ) {
                if (cloudAccount.isConfirmingBinding) {
                    CircularProgressIndicator(
                        color = colors.inkOnDark,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(CloudAuthStrings.bindConfirmingAction(language))
                } else {
                    Text(CloudAuthStrings.bindConfirmAction(language))
                }
            }
        }
    }
}

@Composable
private fun CloudSignOutConfirmationDialog(
    language: LedgerLanguage,
    isSigningOut: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SimpbookDesign.colors

    Dialog(
        onDismissRequest = { if (!isSigningOut) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = colors.elevatedOverlaySurface,
            shape = RoundedCornerShape(22.dp),
            border = BorderStroke(1.dp, colors.pageBorder),
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth(0.90f)
                .testTag("cloud_sign_out_confirm_dialog")
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                CloudAuthStepHeader(
                    icon = SimpbookIcons.LogOut,
                    title = CloudAuthStrings.signOutConfirmTitle(language),
                    subtitle = "",
                    closeEnabled = !isSigningOut,
                    onClose = onDismiss
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = CloudAuthStrings.signOutConfirmBody(language),
                    style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary)
                )
                Spacer(modifier = Modifier.height(18.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !isSigningOut,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("cloud_sign_out_cancel_button")
                    ) {
                        Text(CloudAuthStrings.cancelAction(language), color = colors.inkPrimary)
                    }
                    Button(
                        onClick = onConfirm,
                        enabled = !isSigningOut,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.creditInk,
                            contentColor = colors.inkOnDark
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1.2f)
                            .height(48.dp)
                            .testTag("cloud_sign_out_confirm_button")
                    ) {
                        Text(CloudAuthStrings.signOutConfirmAction(language))
                    }
                }
            }
        }
    }
}

@Composable
private fun CloudSignOutActionButton(
    isSigningOut: Boolean,
    enabled: Boolean,
    language: LedgerLanguage,
    onClick: () -> Unit
) {
    val colors = SimpbookDesign.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(1.dp, colors.creditBorder),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .testTag("cloud_sign_out_button")
    ) {
        if (isSigningOut) {
            CircularProgressIndicator(
                color = colors.creditInk,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = CloudAuthStrings.signingOutButton(language),
                color = colors.creditInk
            )
        } else {
            Icon(
                imageVector = SimpbookIcons.LogOut,
                contentDescription = null,
                tint = colors.creditInk,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = CloudAuthStrings.signOutButton(language),
                color = colors.creditInk
            )
        }
    }
}

@Composable
private fun CloudAuthStepHeader(
    icon: ImageVector,
    title: String,
    subtitle: String,
    closeEnabled: Boolean,
    onClose: () -> Unit
) {
    val colors = SimpbookDesign.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.Top
        ) {
            Surface(
                color = colors.searchFieldSurface,
                shape = CircleShape,
                border = BorderStroke(1.dp, colors.ruleHairline),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium.copy(color = colors.inkPrimary)
                )
                if (subtitle.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkSecondary)
                    )
                }
            }
        }
        IconButton(
            onClick = onClose,
            enabled = closeEnabled,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("cloud_auth_close_button")
        ) {
            Icon(
                imageVector = SimpbookIcons.Close,
                contentDescription = "Close",
                tint = colors.inkSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun CloudAuthNoticeCard(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    val bg = if (isError) colors.creditSoftBg else colors.paymentSoftBg
    val border = if (isError) colors.creditBorder else colors.paymentBorder
    val accent = if (isError) colors.creditInk else colors.paymentInk

    Surface(
        color = bg,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, border),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = accent,
                    fontWeight = FontWeight.Medium
                ),
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = SimpbookIcons.Close,
                    contentDescription = "Dismiss",
                    tint = accent,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
private fun CloudMetadataRow(
    label: String,
    value: String,
    valueColor: Color = SimpbookDesign.colors.inkPrimary,
    valueTag: String
) {
    val colors = SimpbookDesign.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(color = colors.inkSecondary),
            modifier = Modifier.padding(end = 12.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(color = valueColor),
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag(valueTag)
        )
    }
}

@Composable
private fun statusBadgePalette(status: CloudAuthStatusKind): Triple<Color, Color, Color> {
    val colors = SimpbookDesign.colors
    return when (status) {
        CloudAuthStatusKind.BOUND_AND_READY ->
            Triple(colors.paymentSoftBg, colors.paymentBorder, colors.paymentInk)
        CloudAuthStatusKind.MERCHANT_MISMATCH,
        CloudAuthStatusKind.MERCHANT_INACTIVE,
        CloudAuthStatusKind.AUTHORIZATION_FAILED,
        CloudAuthStatusKind.SYNC_BLOCKED ->
            Triple(colors.creditSoftBg, colors.creditBorder, colors.creditInk)
        CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION,
        CloudAuthStatusKind.AUTHENTICATED_UNVERIFIED,
        CloudAuthStatusKind.SESSION_EXPIRED ->
            Triple(colors.warningSoftBg, colors.warningBorder, colors.warningInk)
        CloudAuthStatusKind.SIGNED_OUT,
        CloudAuthStatusKind.NOT_CONFIGURED ->
            Triple(colors.searchFieldSurface, colors.pageBorder, colors.inkSecondary)
    }
}
