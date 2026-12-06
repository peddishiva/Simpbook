package com.shivapeddi.simpbook.composeapp

import com.shivapeddi.simpbook.composeapp.ledger.LedgerLanguage
import com.shivapeddi.simpbook.composeapp.ledger.LedgerStrings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LedgerStringsLocalizationTest {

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
}
