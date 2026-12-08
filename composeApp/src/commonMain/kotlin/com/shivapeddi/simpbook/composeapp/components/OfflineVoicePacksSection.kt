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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesign
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.OfflineVoicePackStatusUi
import com.shivapeddi.simpbook.composeapp.ledger.OfflineVoicePackUiState

/**
 * Feature 1 — Settings UI section allowing merchants to download or remove optional
 * offline Vosk voice packs (English / Hindi / Telugu) for Airplane Mode voice commands.
 */
@Composable
fun OfflineVoicePacksSection(
    packs: List<OfflineVoicePackUiState>,
    language: LedgerLanguage,
    onDownload: (LedgerLanguage) -> Unit,
    onDelete: (LedgerLanguage) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    val fonts = SimpbookDesign.fonts

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("offline_voice_packs_section")
    ) {
        Text(
            text = LedgerStrings.offlineVoicePacksTitle(language),
            style = MaterialTheme.typography.titleMedium.copy(
                color = colors.inkPrimary,
                fontWeight = FontWeight.SemiBold
            )
        )
        Text(
            text = LedgerStrings.offlineVoicePacksSubtitle(language),
            style = MaterialTheme.typography.labelMedium.copy(color = colors.inkTertiary)
        )
        Spacer(modifier = Modifier.height(10.dp))

        Surface(
            color = colors.ledgerSubtleSurface,
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, colors.ruleHairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                packs.forEachIndexed { index, pack ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("voice_pack_row_${pack.language.code}")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${pack.language.nativeLabel} (${pack.language.shortBadge})",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        color = colors.inkPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                )
                                val subText = when (pack.status) {
                                    OfflineVoicePackStatusUi.INSTALLED ->
                                        "${LedgerStrings.installedPackLabel(language)} · ~${pack.approxSizeMb} MB"
                                    OfflineVoicePackStatusUi.DOWNLOADING ->
                                        LedgerStrings.downloadingPackLabel(pack.progressPercent, language)
                                    OfflineVoicePackStatusUi.ERROR ->
                                        pack.errorMessage ?: "~${pack.approxSizeMb} MB"
                                    OfflineVoicePackStatusUi.NOT_DOWNLOADED ->
                                        "~${pack.approxSizeMb} MB"
                                }
                                Text(
                                    text = subText,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = fonts.numeric,
                                        color = when (pack.status) {
                                            OfflineVoicePackStatusUi.INSTALLED -> colors.paymentInk
                                            OfflineVoicePackStatusUi.ERROR -> colors.creditInk
                                            else -> colors.inkSecondary
                                        }
                                    ),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Spacer(modifier = Modifier.width(10.dp))

                            when (pack.status) {
                                OfflineVoicePackStatusUi.INSTALLED -> {
                                    Surface(
                                        color = colors.ledgerSurface,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, colors.recordDivider),
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 38.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onDelete(pack.language) }
                                            .testTag("voice_pack_delete_${pack.language.code}")
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = LedgerStrings.removePackLabel(language),
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    color = colors.creditInk,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            )
                                        }
                                    }
                                }
                                OfflineVoicePackStatusUi.DOWNLOADING -> {
                                    Surface(
                                        color = colors.warningSoftBg,
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, colors.warningBorder)
                                    ) {
                                        Text(
                                            text = "${pack.progressPercent}%",
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontFamily = fonts.numeric,
                                                color = colors.warningInk,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                                OfflineVoicePackStatusUi.NOT_DOWNLOADED,
                                OfflineVoicePackStatusUi.ERROR -> {
                                    Surface(
                                        color = colors.accentPrimary,
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier
                                            .defaultMinSize(minHeight = 38.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onDownload(pack.language) }
                                            .testTag("voice_pack_download_${pack.language.code}")
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = if (pack.status == OfflineVoicePackStatusUi.ERROR) {
                                                    LedgerStrings.retryPackLabel(language)
                                                } else {
                                                    LedgerStrings.downloadPackLabel(language)
                                                },
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    color = colors.inkOnDark,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (pack.status == OfflineVoicePackStatusUi.DOWNLOADING) {
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { (pack.progressPercent.coerceIn(0, 100)) / 100f },
                                color = colors.accentPrimary,
                                trackColor = colors.ruleHairline,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                            )
                        }
                    }

                    if (index < packs.lastIndex) {
                        HorizontalDivider(
                            thickness = 0.75.dp,
                            color = colors.ruleHairline,
                            modifier = Modifier.padding(horizontal = 12.dp)
                        )
                    }
                }
            }
        }
    }
}
