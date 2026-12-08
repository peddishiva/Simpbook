package com.shivapeddi.simpbook.composeapp.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesign
import com.shivapeddi.simpbook.composeapp.design.SimpbookIcons
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.VoiceListeningUiState

/**
 * Premium Voice-First Bottom Dock.
 *
 * Keeps the main screen calm and uncluttered:
 * - Animated iOS-style page indicator dots when multiple ledgers exist.
 * - Live listening waveform & partial transcript pill while recording.
 * - Processing indicator while interpreting a command.
 * - Clean primary action row: `+ Add Entry` | Tactile Voice Orb | Keyboard Voice Bar toggle.
 * - Expandable typed/sample voice command tray for noisy shops or devices without mic hardware.
 */
@Composable
fun VoiceEntryDock(
    language: LedgerLanguage,
    voiceState: VoiceListeningUiState,
    currentPageIndex: Int,
    pageCount: Int,
    canAddEntry: Boolean,
    commandTrayOpenRequestId: Int = 0,
    onMicClick: () -> Unit,
    onAddManualClick: () -> Unit,
    onSubmitVoiceCommandText: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    val haptics = LocalHapticFeedback.current
    var showCommandTray by remember { mutableStateOf(false) }
    var commandText by remember { mutableStateOf("") }

    LaunchedEffect(commandTrayOpenRequestId) {
        if (commandTrayOpenRequestId > 0) {
            showCommandTray = true
        }
    }

    val isListening = voiceState is VoiceListeningUiState.Listening
    val isProcessing = voiceState is VoiceListeningUiState.Processing

    Surface(
        color = colors.dockSurface,
        shadowElevation = 6.dp,
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 0.75.dp, color = colors.pageBorder)

            // 1. Live Voice Listening / Processing Status Pill
            AnimatedVisibility(
                visible = isListening || isProcessing,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                VoiceStatusStrip(
                    voiceState = voiceState,
                    language = language
                )
            }

            // 2. Optional Expandable Typed / Sample Voice Command Drawer
            AnimatedVisibility(
                visible = showCommandTray,
                enter = expandVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                ) + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                VoiceCommandTray(
                    language = language,
                    text = commandText,
                    onTextChange = { commandText = it },
                    onSubmit = { phrase ->
                        val cleaned = phrase.trim()
                        if (cleaned.isNotEmpty()) {
                            onSubmitVoiceCommandText(cleaned)
                            commandText = ""
                            showCommandTray = false
                        }
                    }
                )
            }

            // 3. Subtle Page Indicator Dots (when > 1 customer page)
            if (pageCount > 1) {
                LedgerPageDots(
                    currentPage = currentPageIndex,
                    pageCount = pageCount,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 2.dp)
                )
            }

            // 4. Primary Action Row: Add Entry + Premium Voice Mic Button + Quick Type Toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left: Clean Manual Add Entry Pill
                Surface(
                    color = colors.ledgerSurface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.recordDivider),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = canAddEntry) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onAddManualClick()
                        }
                        .testTag("dock_add_manual_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Icon(
                            imageVector = SimpbookIcons.Plus,
                            contentDescription = "Add manual transaction",
                            tint = if (canAddEntry) colors.inkPrimary else colors.inkTertiary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = LedgerStrings.addEntryLabel(language),
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = if (canAddEntry) colors.inkPrimary else colors.inkTertiary
                            )
                        )
                    }
                }

                // Center: Tactile Voice Microphone Orb with Pulsing Concentric Halo
                PremiumVoiceMicButton(
                    isListening = isListening,
                    isProcessing = isProcessing,
                    label = if (isListening) {
                        LedgerStrings.listeningLabel(language)
                    } else {
                        LedgerStrings.speakLabel(language)
                    },
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onMicClick()
                    }
                )

                // Right: Expandable Voice Text / Sample Phrases Toggle
                Surface(
                    color = if (showCommandTray) colors.accentPrimary else colors.ledgerSurface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        1.dp,
                        if (showCommandTray) colors.accentPrimary else colors.recordDivider
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { showCommandTray = !showCommandTray }
                        .testTag("toggle_voice_text_tray_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (showCommandTray) SimpbookIcons.Close else SimpbookIcons.Keyboard,
                            contentDescription = "Type or pick voice command",
                            tint = if (showCommandTray) colors.inkOnDark else colors.inkPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PremiumVoiceMicButton(
    isListening: Boolean,
    isProcessing: Boolean,
    label: String,
    onClick: () -> Unit
) {
    val colors = SimpbookDesign.colors

    val containerColor by animateColorAsState(
        targetValue = when {
            isListening -> colors.creditInk
            isProcessing -> colors.accentBlue
            else -> colors.accentPrimary
        },
        label = "mic_bg_color"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "mic_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.24f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.defaultMinSize(minHeight = 56.dp)
    ) {
        if (isListening) {
            Box(
                modifier = Modifier
                    .height(52.dp)
                    .width(126.dp)
                    .scale(pulseScale)
                    .clip(RoundedCornerShape(999.dp))
                    .background(colors.creditInk.copy(alpha = 0.14f))
            )
        }

        Surface(
            color = containerColor,
            shape = RoundedCornerShape(999.dp),
            shadowElevation = if (isListening) 6.dp else 3.dp,
            modifier = Modifier
                .defaultMinSize(minHeight = 50.dp)
                .clip(RoundedCornerShape(999.dp))
                .clickable(enabled = !isProcessing) { onClick() }
                .testTag("voice_mic_button")
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp)
            ) {
                if (isProcessing) {
                    CircularProgressIndicator(
                        color = colors.inkOnDark,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    Icon(
                        imageVector = if (isListening) SimpbookIcons.StopSquare else SimpbookIcons.Mic,
                        contentDescription = if (isListening) "Stop listening" else "Speak transaction",
                        tint = colors.inkOnDark,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isProcessing) "Working…" else label,
                    style = MaterialTheme.typography.labelLarge.copy(
                        color = colors.inkOnDark,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp
                    )
                )
            }
        }
    }
}

@Composable
private fun VoiceStatusStrip(
    voiceState: VoiceListeningUiState,
    language: LedgerLanguage
) {
    val colors = SimpbookDesign.colors
    val infiniteTransition = rememberInfiniteTransition(label = "waveform")
    val bar1 by infiniteTransition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(420), RepeatMode.Reverse),
        label = "bar1"
    )
    val bar2 by infiniteTransition.animateFloat(
        initialValue = 0.9f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(340), RepeatMode.Reverse),
        label = "bar2"
    )
    val bar3 by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(510), RepeatMode.Reverse),
        label = "bar3"
    )

    val isListening = voiceState is VoiceListeningUiState.Listening
    val text = when (voiceState) {
        is VoiceListeningUiState.Listening -> {
            if (voiceState.partialTranscript.isNotBlank()) {
                "\"${voiceState.partialTranscript}\""
            } else {
                "${LedgerStrings.listeningLabel(language)} (${language.nativeLabel})"
            }
        }
        VoiceListeningUiState.Processing -> LedgerStrings.processingLabel(language)
        VoiceListeningUiState.Idle -> ""
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isListening) colors.creditSoftBg else colors.accentBlueSoft)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isListening) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.height(18.dp)
            ) {
                listOf(bar1, bar2, bar3).forEach { fraction ->
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height((6 + 12 * fraction).dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(colors.creditInk)
                    )
                }
            }
        } else {
            CircularProgressIndicator(
                color = colors.accentBlue,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp)
            )
        }

        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(
                color = if (isListening) colors.creditInk else colors.accentBlue,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun VoiceCommandTray(
    language: LedgerLanguage,
    text: String,
    onTextChange: (String) -> Unit,
    onSubmit: (String) -> Unit
) {
    val colors = SimpbookDesign.colors
    val samples = remember(language) { LedgerStrings.sampleCommands(language) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.ledgerSubtleSurface)
            .padding(horizontal = 20.dp, vertical = 10.dp)
    ) {
        // Horizontal quick voice sample chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            samples.forEachIndexed { idx, sample ->
                Surface(
                    color = colors.ledgerSurface,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, colors.recordDivider),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onSubmit(sample) }
                        .testTag("sample_voice_chip_$idx")
                ) {
                    Text(
                        text = sample,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = colors.inkSecondary
                        ),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Minimalist text command bar
        Surface(
            color = colors.ledgerSurface,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.recordDivider),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (text.isEmpty()) {
                        Text(
                            text = language.sampleVoiceHint,
                            style = MaterialTheme.typography.bodyMedium.copy(color = colors.inkTertiary),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = onTextChange,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPrimary),
                        cursorBrush = SolidColor(colors.accentBlue),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onSubmit(text) }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("voice_command_text_input")
                    )
                }
                IconButton(
                    onClick = { onSubmit(text) },
                    enabled = text.isNotBlank(),
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("send_voice_text_button")
                ) {
                    Icon(
                        imageVector = SimpbookIcons.Send,
                        contentDescription = "Interpret voice command",
                        tint = if (text.isNotBlank()) colors.accentBlue else colors.inkTertiary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LedgerPageDots(
    currentPage: Int,
    pageCount: Int,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    // Show up to 9 clean dots (windowed smoothly for very large notebooks)
    val maxDots = 9
    val startIdx = if (pageCount <= maxDots) 0 else (currentPage - maxDots / 2).coerceIn(0, pageCount - maxDots)
    val endIdx = (startIdx + maxDots).coerceAtMost(pageCount)

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (i in startIdx until endIdx) {
            val isActive = i == currentPage
            val width by animateDpAsState(
                targetValue = if (isActive) 18.dp else 5.dp,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium
                ),
                label = "page_dot_width"
            )
            Box(
                modifier = Modifier
                    .padding(horizontal = 3.dp)
                    .height(5.dp)
                    .width(width)
                    .clip(CircleShape)
                    .background(if (isActive) colors.inkPrimary else colors.recordDivider)
            )
        }
    }
}
