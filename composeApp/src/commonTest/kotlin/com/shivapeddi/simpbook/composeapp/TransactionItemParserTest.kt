package com.shivapeddi.simpbook.composeapp

import com.shivapeddi.simpbook.composeapp.ledger.DraftLineItem
import com.shivapeddi.simpbook.composeapp.ledger.LedgerSyncStatus
import com.shivapeddi.simpbook.composeapp.ledger.LedgerTransactionType
import com.shivapeddi.simpbook.composeapp.ledger.TransactionItemParser
import com.shivapeddi.simpbook.composeapp.ledger.TransactionRecordUi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransactionItemParserTest {

    @Test
    fun parsesStructuredMultiItemGroceryBillWith30ProductsAccurately() {
        val drafts = (1..30).map { i ->
            DraftLineItem(
                id = "d_$i",
                name = when (i) {
                    1 -> "Sugar"
                    2 -> "Dal"
                    3 -> "Rice"
                    4 -> "Oil"
                    else -> "Kirana Item $i"
                },
                quantity = when (i) {
                    1 -> "1 kg"
                    2 -> "2 kg"
                    3 -> "5 kg"
                    4 -> "1 litre"
                    else -> "$i pcs"
                },
                priceRupeesInput = when (i) {
                    1 -> "40"
                    2 -> "73"
                    3 -> "250"
                    4 -> "150"
                    else -> "10.50"
                }
            )
        }

        val serialized = TransactionItemParser.serializeItemizedDescription("Groceries", drafts)
        val parsed = TransactionItemParser.parse(serialized)

        assertEquals("Groceries", parsed.categoryTitle)
        assertEquals("Groceries · 30 items", parsed.collapsedDescription)
        assertEquals(30, parsed.items.size)

        assertEquals("Sugar", parsed.items[0].name)
        assertEquals("1 kg", parsed.items[0].quantity)
        assertEquals(40_00L, parsed.items[0].pricePaise)
        assertEquals("₹40", parsed.items[0].formattedPrice)

        assertEquals("Oil", parsed.items[3].name)
        assertEquals("1 litre", parsed.items[3].quantity)
        assertEquals(150_00L, parsed.items[3].pricePaise)

        assertEquals(30, parsed.items[29].index)
        assertEquals("Kirana Item 30", parsed.items[29].name)
        assertEquals("30 pcs", parsed.items[29].quantity)
        assertEquals(10_50L, parsed.items[29].pricePaise)
        assertEquals("₹10.50", parsed.items[29].formattedPrice)
    }

    @Test
    fun parsesLegacyRoomCommaAndAmpersandDescriptionsCleanly() {
        val parsed1 = TransactionItemParser.parse("Aashirvaad Atta 10kg & Toor Dal 2kg")
        assertEquals(2, parsed1.items.size)
        assertEquals("Aashirvaad Atta", parsed1.items[0].name)
        assertEquals("10 kg", parsed1.items[0].quantity)
        assertEquals("Toor Dal", parsed1.items[1].name)
        assertEquals("2 kg", parsed1.items[1].quantity)

        val parsed2 = TransactionItemParser.parse("Sunflower Oil 2L, Sugar 2kg, Tea Powder")
        assertEquals(3, parsed2.items.size)
        assertEquals("Groceries · 3 items", parsed2.collapsedDescription)
        assertEquals("Tea Powder", parsed2.items[2].name)

        val paymentNote = TransactionItemParser.parse("Cash Jama at shop counter")
        assertTrue(paymentNote.items.isEmpty())
        assertEquals("Cash Jama at shop counter", paymentNote.collapsedDescription)
    }

    @Test
    fun searchMatchesDateAmountDescriptionProductsAndQuantities() {
        val raw = """
            Groceries
            1. Sugar — 1 kg — ₹40
            2. Dal — 2 kg — ₹73
            3. Rice — 5 kg — ₹250
            4. Oil — 1 litre — ₹150
        """.trimIndent()
        val parsed = TransactionItemParser.parse(raw)

        val record = TransactionRecordUi(
            id = "tx_599",
            accountId = "acc_1",
            type = LedgerTransactionType.CREDIT_GIVEN,
            typeShortLabel = "UDHAAR",
            typeFullLabel = "Credit Given (Udhaar)",
            amountPaise = 599_00L,
            formattedAmount = "₹599",
            runningBalancePaise = 599_00L,
            formattedRunningBalance = "₹599",
            formattedDate = "02 Dec 2026",
            rawDescription = raw,
            categoryTitle = parsed.categoryTitle,
            collapsedDescription = parsed.collapsedDescription,
            items = parsed.items,
            isBackdated = false,
            isReversedByCorrection = false,
            isCorrectionEntry = false,
            correctionReason = null,
            voiceTranscript = null,
            syncStatus = LedgerSyncStatus.PENDING
        )

        assertTrue(TransactionItemParser.matchesSearch(record, "02 Dec"))
        assertTrue(TransactionItemParser.matchesSearch(record, "₹599"))
        assertTrue(TransactionItemParser.matchesSearch(record, "599"))
        assertTrue(TransactionItemParser.matchesSearch(record, "Sugar"))
        assertTrue(TransactionItemParser.matchesSearch(record, "Groceries"))
        assertTrue(TransactionItemParser.matchesSearch(record, "1 litre"))
        assertTrue(TransactionItemParser.matchesSearch(record, "2 kg"))
        assertFalse(TransactionItemParser.matchesSearch(record, "Soap"))

        val matchedItems = TransactionItemParser.matchingItems(record, "Sugar")
        assertEquals(1, matchedItems.size)
        assertEquals("Sugar", matchedItems.first().name)
    }

    @Test
    fun pureKotlinPaiseParserAndIndianFormatterAvoidFloatingPointDrift() {
        assertEquals(599_00L, TransactionItemParser.parseRupeesToPaisePure("599"))
        assertEquals(340_50L, TransactionItemParser.parseRupeesToPaisePure("₹340.50"))
        assertEquals(1250_75L, TransactionItemParser.parseRupeesToPaisePure("1,250.75"))
        assertEquals(19_99L, TransactionItemParser.parseRupeesToPaisePure("19.99"))
        assertNull(TransactionItemParser.parseRupeesToPaisePure("-50"))
        assertNull(TransactionItemParser.parseRupeesToPaisePure("12.345"))

        assertEquals("₹599", TransactionItemParser.formatPaiseToInrPure(599_00L))
        assertEquals("₹1,25,000", TransactionItemParser.formatPaiseToInrPure(125000_00L))
        assertEquals("₹340.50", TransactionItemParser.formatPaiseToInrPure(340_50L))
    }
}
