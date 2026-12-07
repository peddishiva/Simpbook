package com.shivapeddi.simpbook.composeapp

import com.shivapeddi.simpbook.composeapp.ledger.CloudAccountUiState
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthNoticeKind
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStatusKind
import com.shivapeddi.simpbook.composeapp.ledger.CloudAuthStrings
import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CloudAuthStringsLocalizationTest {

    @Test
    fun allCloudAuthStatusBadgesAndNoticesAreLocalizedAcrossEnglishHindiAndTelugu() {
        val sampleEmail = "owner@simpbook.in"

        for (status in CloudAuthStatusKind.entries) {
            val en = CloudAuthStrings.statusBadgeLabel(status, LedgerLanguage.ENGLISH)
            val hi = CloudAuthStrings.statusBadgeLabel(status, LedgerLanguage.HINDI)
            val te = CloudAuthStrings.statusBadgeLabel(status, LedgerLanguage.TELUGU)

            assertTrue(en.isNotBlank(), "English badge blank for $status")
            assertTrue(hi.isNotBlank(), "Hindi badge blank for $status")
            assertTrue(te.isNotBlank(), "Telugu badge blank for $status")
            assertNotEquals(en, hi, "Hindi badge must be localized for $status")
            assertNotEquals(en, te, "Telugu badge must be localized for $status")
        }

        for (notice in CloudAuthNoticeKind.entries) {
            if (notice == CloudAuthNoticeKind.NONE) {
                for (lang in LedgerLanguage.entries) {
                    assertNull(CloudAuthStrings.noticeMessage(notice, lang))
                }
                continue
            }
            val en = CloudAuthStrings.noticeMessage(notice, LedgerLanguage.ENGLISH)
            val hi = CloudAuthStrings.noticeMessage(notice, LedgerLanguage.HINDI)
            val te = CloudAuthStrings.noticeMessage(notice, LedgerLanguage.TELUGU)

            assertNotNull(en, "English notice missing for $notice")
            assertNotNull(hi, "Hindi notice missing for $notice")
            assertNotNull(te, "Telugu notice missing for $notice")
            assertNotEquals(en, hi, "Hindi notice must be localized for $notice")
            assertNotEquals(en, te, "Telugu notice must be localized for $notice")
        }

        for (lang in listOf(LedgerLanguage.HINDI, LedgerLanguage.TELUGU)) {
            assertNotEquals(
                CloudAuthStrings.cloudAccountSectionTitle(LedgerLanguage.ENGLISH),
                CloudAuthStrings.cloudAccountSectionTitle(lang)
            )
            assertNotEquals(
                CloudAuthStrings.bindConfirmTitle(LedgerLanguage.ENGLISH),
                CloudAuthStrings.bindConfirmTitle(lang)
            )
            assertNotEquals(
                CloudAuthStrings.signOutConfirmTitle(LedgerLanguage.ENGLISH),
                CloudAuthStrings.signOutConfirmTitle(lang)
            )
            assertTrue(
                CloudAuthStrings.otpSubtitle(sampleEmail, lang).contains(sampleEmail),
                "OTP subtitle must preserve merchant email in $lang"
            )
            assertTrue(
                CloudAuthStrings.bindConfirmSubtitle(sampleEmail, lang).contains(sampleEmail),
                "Binding subtitle must preserve merchant email in $lang"
            )
        }
    }

    @Test
    fun syncAvailabilityAndBindingLabelsReflectBlockedAndUnboundStatesTruthfully() {
        val blockedMismatch = CloudAccountUiState(
            isBackendConfigured = true,
            statusKind = CloudAuthStatusKind.MERCHANT_MISMATCH,
            isSignedIn = true,
            isLedgerBound = true,
            isSyncAvailable = false,
            isSyncBlocked = true
        )
        assertEquals(
            "Blocked",
            CloudAuthStrings.syncAvailabilityValue(blockedMismatch, LedgerLanguage.ENGLISH)
        )
        assertEquals(
            "Linked to a different merchant",
            CloudAuthStrings.merchantBindingValue(blockedMismatch, LedgerLanguage.ENGLISH)
        )
        assertNotNull(CloudAuthStrings.statusWarningText(CloudAuthStatusKind.MERCHANT_MISMATCH, LedgerLanguage.ENGLISH))

        val awaitingBind = CloudAccountUiState(
            isBackendConfigured = true,
            statusKind = CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION,
            isSignedIn = true,
            isLedgerBound = false,
            isSyncAvailable = false,
            isSyncBlocked = false
        )
        assertEquals(
            "Awaiting ledger link confirmation",
            CloudAuthStrings.syncAvailabilityValue(awaitingBind, LedgerLanguage.ENGLISH)
        )
        assertEquals(
            "Not yet bound (confirmation required)",
            CloudAuthStrings.merchantBindingValue(awaitingBind, LedgerLanguage.ENGLISH)
        )
    }
}
