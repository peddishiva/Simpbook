package com.shivapeddi.simpbook.composeapp

import com.shivapeddi.simpbook.composeapp.ledger.LedgerCloudSyncState
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LedgerStringsLocalizationTest {

    private fun String.containsDevanagari(): Boolean = any { it in '\u0900'..'\u097F' }
    private fun String.containsTelugu(): Boolean = any { it in '\u0C00'..'\u0C7F' }

    @Test
    fun auditStatusAndCorrectionStringsAreLocalizedForHindiAndTelugu() {
        val reason = "Bill weight adjusted"

        assertEquals("Backdated", LedgerStrings.backdatedLabel(LedgerLanguage.ENGLISH))
        assertEquals("Superseded by Audit Correction", LedgerStrings.supersededByCorrectionLabel(LedgerLanguage.ENGLISH))
        assertEquals("Audit Correction", LedgerStrings.auditCorrectionLabel(LedgerLanguage.ENGLISH))
        assertEquals("Correction note: $reason", LedgerStrings.correctionNoteLabel(reason, LedgerLanguage.ENGLISH))

        for (lang in listOf(LedgerLanguage.HINDI, LedgerLanguage.TELUGU)) {
            assertNotEquals("Backdated", LedgerStrings.backdatedLabel(lang))
            assertNotEquals("Superseded by Audit Correction", LedgerStrings.supersededByCorrectionLabel(lang))
            assertNotEquals("Audit Correction", LedgerStrings.auditCorrectionLabel(lang))

            val note = LedgerStrings.correctionNoteLabel(reason, lang)
            assertTrue(note.contains(reason), "Reason must be preserved in $lang")
            assertTrue(!note.startsWith("Correction note:"), "Prefix must be localized in $lang")
        }
    }

    @Test
    fun micPermissionAndSpeechFallbackStringsAreLocalizedAndNeverMentionEmulator() {
        val getters: List<(LedgerLanguage) -> String> = listOf(
            LedgerStrings::openSettingsLabel,
            LedgerStrings::micPermissionTitle,
            LedgerStrings::micPermissionFirstDenialBody,
            LedgerStrings::micPermissionRepeatedDenialBody,
            LedgerStrings::micPermissionPermanentDenialBody,
            LedgerStrings::speechOfflineTitle,
            LedgerStrings::speechOfflineBody,
            LedgerStrings::speechLanguageUnavailableTitle,
            LedgerStrings::speechLanguageUnavailableBody,
            LedgerStrings::speechServiceUnavailableTitle,
            LedgerStrings::speechServiceUnavailableBody,
            LedgerStrings::speechRecognitionInfoTitle,
            LedgerStrings::speechNoMatchBody,
            LedgerStrings::speechTimeoutBody,
            LedgerStrings::speechBusyBody,
            { lang -> LedgerStrings.speechGenericErrorBody(11, lang) }
        )

        for (getter in getters) {
            val en = getter(LedgerLanguage.ENGLISH)
            val hi = getter(LedgerLanguage.HINDI)
            val te = getter(LedgerLanguage.TELUGU)

            assertTrue(en.isNotBlank())
            assertTrue(hi.isNotBlank())
            assertTrue(te.isNotBlank())
            assertNotEquals(en, hi)
            assertNotEquals(en, te)
            assertTrue(hi.containsDevanagari(), "Expected Devanagari in Hindi string: $hi")
            assertTrue(te.containsTelugu(), "Expected Telugu script in Telugu string: $te")

            for (text in listOf(en, hi, te)) {
                assertFalse(
                    text.contains("emulator", ignoreCase = true),
                    "Speech/permission string must never mention emulator: $text"
                )
            }
        }
    }

    @Test
    fun allFiveBug03OverlayAreasAreLocalizedInHindiAndTeluguWhilePreservingEnglish() {
        val localizedGetters: List<(LedgerLanguage) -> String> = listOf(
            // Common
            LedgerStrings::cancelLabel,
            LedgerStrings::closeContentDescription,
            // 1. Add Entry
            { lang -> LedgerStrings.manualEntrySubtitle(1, lang) },
            LedgerStrings::quickEntryModeLabel,
            LedgerStrings::itemizedProductsModeLabel,
            LedgerStrings::amountRupeesLabel,
            LedgerStrings::amountRupeesPlaceholder,
            LedgerStrings::descriptionParticularsLabel,
            LedgerStrings::descriptionParticularsPlaceholder,
            LedgerStrings::billCategoryOptionalLabel,
            LedgerStrings::billCategoryPlaceholder,
            { lang -> LedgerStrings.itemNumberLabel(1, lang) },
            LedgerStrings::qtyLabel,
            LedgerStrings::qtyPlaceholder,
            LedgerStrings::removeItemContentDescription,
            LedgerStrings::addProductLabel,
            LedgerStrings::calculatedTotalLabel,
            LedgerStrings::backdateYesterdayLabel,
            LedgerStrings::confirmAndSaveLabel,
            LedgerStrings::errorAddProductName,
            LedgerStrings::errorItemizedTotalPositive,
            LedgerStrings::errorAmountPositive,
            // 2. Audit Correction
            LedgerStrings::auditCorrectionDialogTitle,
            { lang -> LedgerStrings.auditCorrectionDialogSubtitle("₹150", lang) },
            LedgerStrings::correctedAmountLabel,
            LedgerStrings::correctedParticularsLabel,
            LedgerStrings::correctionReasonRequiredLabel,
            LedgerStrings::correctionReasonPlaceholder,
            LedgerStrings::errorCorrectionReasonRequired,
            LedgerStrings::saveCorrectionLabel,
            // 3. Audit History
            LedgerStrings::auditHistoryTitle,
            { lang -> LedgerStrings.auditHistorySubtitle("Ravi", 1, lang) },
            LedgerStrings::auditHistoryEmptyMessage,
            { lang -> LedgerStrings.auditActionTypeLabel("CREATED", lang) },
            { lang -> LedgerStrings.auditActionTypeLabel("CORRECTED", lang) },
            // 4. Sync Queue
            LedgerStrings::syncQueueTitle,
            { lang -> LedgerStrings.syncQueueSummary(2, 1, 1, 3, lang) },
            LedgerStrings::syncQueueEmptyMessage,
            LedgerStrings::syncingButtonLabel,
            LedgerStrings::processSyncQueueButtonLabel,
            // 5. Shop & Security + PIN Lock
            LedgerStrings::shopAndSecurityTitle,
            LedgerStrings::shopAndSecuritySubtitle,
            LedgerStrings::shopNameLabel,
            LedgerStrings::spokenConfirmationsTitle,
            LedgerStrings::spokenConfirmationsSubtitle,
            LedgerStrings::changePinLabel,
            LedgerStrings::setPinLabel,
            LedgerStrings::removePinButtonLabel,
            LedgerStrings::lockNowButtonLabel,
            LedgerStrings::saveSettingsButtonLabel,
            LedgerStrings::loadDevDemoDataLabel,
            LedgerStrings::pinLockPrompt,
            LedgerStrings::fourDigitPinLabel,
            LedgerStrings::unlockLedgerButtonLabel,
            LedgerStrings::pinInvalidFormatError,
            { lang -> LedgerStrings.pinIncorrectAttemptsError(3, lang) },
            { lang -> LedgerStrings.pinLockedOutError("30s", lang) },
            LedgerStrings::pinCredentialUnavailableError,
            LedgerStrings::pinEnabledBannerTitle,
            LedgerStrings::pinEnabledBannerBody,
            LedgerStrings::pinDisabledBannerTitle,
            LedgerStrings::pinDisabledBannerBody,
            LedgerStrings::pinInvalidBannerTitle,
            LedgerStrings::pinSaveFailedBannerTitle,
            LedgerStrings::pinSaveFailedBannerBody
        )

        for (getter in localizedGetters) {
            val en = getter(LedgerLanguage.ENGLISH)
            val hi = getter(LedgerLanguage.HINDI)
            val te = getter(LedgerLanguage.TELUGU)

            assertTrue(en.isNotBlank())
            assertNotEquals(en, hi, "Hindi must not fall back to English for: $en")
            assertNotEquals(en, te, "Telugu must not fall back to English for: $en")
            assertTrue(hi.containsDevanagari(), "Hindi string must contain Devanagari: $hi")
            assertTrue(te.containsTelugu(), "Telugu string must contain Telugu script: $te")
        }

        // Preserve exact English Sync Queue chip & item badge labels
        assertEquals("Pending", LedgerStrings.cloudSyncStateLabel(LedgerCloudSyncState.PENDING, LedgerLanguage.ENGLISH))
        assertEquals("Syncing", LedgerStrings.cloudSyncStateLabel(LedgerCloudSyncState.SYNCING, LedgerLanguage.ENGLISH))
        assertEquals("Synced", LedgerStrings.cloudSyncStateLabel(LedgerCloudSyncState.SYNCED, LedgerLanguage.ENGLISH))
        assertEquals("Conflict", LedgerStrings.cloudSyncStateLabel(LedgerCloudSyncState.CONFLICT, LedgerLanguage.ENGLISH))
        assertEquals("Failed", LedgerStrings.cloudSyncStateLabel(LedgerCloudSyncState.FAILED, LedgerLanguage.ENGLISH))
        assertEquals("Offline", LedgerStrings.cloudSyncStateLabel(LedgerCloudSyncState.OFFLINE, LedgerLanguage.ENGLISH))

        assertEquals("Pending Sync", LedgerStrings.syncItemStatusLabel(LedgerSyncStatus.PENDING, false, LedgerLanguage.ENGLISH))
        assertEquals("Synced", LedgerStrings.syncItemStatusLabel(LedgerSyncStatus.SYNCED, false, LedgerLanguage.ENGLISH))
        assertEquals("Reconciled", LedgerStrings.syncItemStatusLabel(LedgerSyncStatus.SYNCED, true, LedgerLanguage.ENGLISH))
        assertEquals("Retry Pending", LedgerStrings.syncItemStatusLabel(LedgerSyncStatus.FAILED, false, LedgerLanguage.ENGLISH))
        assertEquals("Sync Conflict", LedgerStrings.syncItemStatusLabel(LedgerSyncStatus.CONFLICT, false, LedgerLanguage.ENGLISH))

        for (state in LedgerCloudSyncState.entries) {
            assertTrue(LedgerStrings.cloudSyncStateLabel(state, LedgerLanguage.HINDI).containsDevanagari())
            assertTrue(LedgerStrings.cloudSyncStateLabel(state, LedgerLanguage.TELUGU).containsTelugu())
        }
        for (status in LedgerSyncStatus.entries) {
            assertTrue(LedgerStrings.syncItemStatusLabel(status, false, LedgerLanguage.HINDI).containsDevanagari())
            assertTrue(LedgerStrings.syncItemStatusLabel(status, false, LedgerLanguage.TELUGU).containsTelugu())
        }
        assertTrue(LedgerStrings.syncItemStatusLabel(LedgerSyncStatus.SYNCED, true, LedgerLanguage.HINDI).containsDevanagari())
        assertTrue(LedgerStrings.syncItemStatusLabel(LedgerSyncStatus.SYNCED, true, LedgerLanguage.TELUGU).containsTelugu())
    }

    @Test
    fun newActionBannersAndConflictAuditLabelsAreLocalizedInEnglishHindiAndTelugu() {
        val getters: List<(LedgerLanguage) -> String> = listOf(
            LedgerStrings::entryUpdatedBannerTitle,
            { lang -> LedgerStrings.entryUpdatedBannerBody("₹500", lang) },
            LedgerStrings::editSaveFailedBannerTitle,
            LedgerStrings::editValidationFallbackBody,
            LedgerStrings::paymentRecordedBannerTitle,
            { lang -> LedgerStrings.paymentRecordedBannerBody("₹200", lang) },
            LedgerStrings::paymentRejectedBannerTitle,
            LedgerStrings::paymentRejectedFallbackBody,
            LedgerStrings::paymentUndoneBannerTitle,
            { lang -> LedgerStrings.paymentUndoneBannerBody("₹200", lang) },
            LedgerStrings::paymentUndoFailedBannerTitle,
            LedgerStrings::paymentUndoFailedFallbackBody,
            { lang -> LedgerStrings.voicePackReadyBannerTitle("Hindi", lang) },
            { lang -> LedgerStrings.voicePackReadyBannerBody("हिन्दी", lang) },
            LedgerStrings::voicePackDownloadFailedBannerTitle,
            LedgerStrings::voicePackDownloadFailedFallbackBody,
            LedgerStrings::voicePackRemoveFailedBannerTitle,
            LedgerStrings::voicePackRemoveFailedFallbackBody,
            { lang -> LedgerStrings.auditActionTypeLabel("CONFLICT_RECONCILED", lang) },
            { lang -> LedgerStrings.auditActionTypeLabel("CONFLICT_REQUIRES_REVIEW", lang) }
        )

        for (getter in getters) {
            val en = getter(LedgerLanguage.ENGLISH)
            val hi = getter(LedgerLanguage.HINDI)
            val te = getter(LedgerLanguage.TELUGU)

            assertTrue(en.isNotBlank())
            assertNotEquals(en, hi, "Hindi banner/label must not fall back to English: $en")
            assertNotEquals(en, te, "Telugu banner/label must not fall back to English: $en")
            assertTrue(hi.containsDevanagari(), "Hindi banner/label must contain Devanagari: $hi")
            assertTrue(te.containsTelugu(), "Telugu banner/label must contain Telugu script: $te")
        }
    }
}

