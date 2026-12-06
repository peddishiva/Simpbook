package com.shivapeddi.simpbook.composeapp.ledger

/**
 * Centralized English, Hindi (हिंदी), and Telugu (తెలుగు) copy for Simpbook's shared UI.
 */
object LedgerStrings {

    fun pageLabel(pageNumber: Int, language: LedgerLanguage): String {
        val padded = pageNumber.toString().padStart(2, '0')
        return when (language) {
            LedgerLanguage.ENGLISH -> "PAGE $padded"
            LedgerLanguage.HINDI -> "पन्ना $padded"
            LedgerLanguage.TELUGU -> "పేజీ $padded"
        }
    }

    fun accountTypeLabel(type: LedgerAccountType, language: LedgerLanguage): String = when (type) {
        LedgerAccountType.CUSTOMER -> when (language) {
            LedgerLanguage.ENGLISH -> "Customer"
            LedgerLanguage.HINDI -> "ग्राहक"
            LedgerLanguage.TELUGU -> "కస్టమర్"
        }
        LedgerAccountType.SUPPLIER -> when (language) {
            LedgerLanguage.ENGLISH -> "Supplier"
            LedgerLanguage.HINDI -> "व्यापारी"
            LedgerLanguage.TELUGU -> "సప్లయర్"
        }
    }

    fun transactionTypeLabel(type: LedgerTransactionType, language: LedgerLanguage): String = when (type) {
        LedgerTransactionType.CREDIT_GIVEN -> when (language) {
            LedgerLanguage.ENGLISH -> "Credit · Udhaar"
            LedgerLanguage.HINDI -> "उधार दिया"
            LedgerLanguage.TELUGU -> "అప్పు ఇచ్చారు"
        }
        LedgerTransactionType.PAYMENT_RECEIVED -> when (language) {
            LedgerLanguage.ENGLISH -> "Payment · Jama"
            LedgerLanguage.HINDI -> "जमा मिला"
            LedgerLanguage.TELUGU -> "జమ అయింది"
        }
        LedgerTransactionType.SUPPLIER_PURCHASE -> when (language) {
            LedgerLanguage.ENGLISH -> "Purchase · Khareed"
            LedgerLanguage.HINDI -> "माल खरीदा"
            LedgerLanguage.TELUGU -> "సరుకు కొనుగోలు"
        }
        LedgerTransactionType.SUPPLIER_PAYMENT -> when (language) {
            LedgerLanguage.ENGLISH -> "Paid · Bhugtan"
            LedgerLanguage.HINDI -> "भुगतान किया"
            LedgerLanguage.TELUGU -> "చెల్లింపు చేశారు"
        }
    }

    fun searchPlaceholder(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Search date, ₹amount, item, or product…"
        LedgerLanguage.HINDI -> "तारीख, ₹राशि, सामान या विवरण खोजें…"
        LedgerLanguage.TELUGU -> "తేదీ, ₹మొత్తం, సరుకు లేదా వివరాలు వెతకండి…"
    }

    fun addEntryLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Add Entry"
        LedgerLanguage.HINDI -> "नई प्रविष्टि"
        LedgerLanguage.TELUGU -> "ఎంట్రీ జోడించు"
    }

    fun speakLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Speak"
        LedgerLanguage.HINDI -> "बोलें"
        LedgerLanguage.TELUGU -> "మాట్లాడండి"
    }

    fun listeningLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Listening…"
        LedgerLanguage.HINDI -> "सुन रहा हूँ…"
        LedgerLanguage.TELUGU -> "వింటోంది…"
    }

    fun processingLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Understanding entry…"
        LedgerLanguage.HINDI -> "प्रविष्टि समझ रहा हूँ…"
        LedgerLanguage.TELUGU -> "ఎంట్రీని అర్థం చేసుకుంటోంది…"
    }

    fun indexLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Accounts"
        LedgerLanguage.HINDI -> "खाता सूची"
        LedgerLanguage.TELUGU -> "ఖాతాలు"
    }

    fun openingBalanceLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Opening Balance"
        LedgerLanguage.HINDI -> "प्रारंभिक शेष"
        LedgerLanguage.TELUGU -> "ప్రారంభ నిల్వ"
    }

    fun totalAdditionsLabel(type: LedgerAccountType, language: LedgerLanguage): String =
        if (type == LedgerAccountType.CUSTOMER) {
            when (language) {
                LedgerLanguage.ENGLISH -> "Total Credit"
                LedgerLanguage.HINDI -> "कुल उधार"
                LedgerLanguage.TELUGU -> "మొత్తం అప్పు"
            }
        } else {
            when (language) {
                LedgerLanguage.ENGLISH -> "Total Purchase"
                LedgerLanguage.HINDI -> "कुल खरीद"
                LedgerLanguage.TELUGU -> "మొత్తం కొనుగోలు"
            }
        }

    fun totalReductionsLabel(type: LedgerAccountType, language: LedgerLanguage): String =
        if (type == LedgerAccountType.CUSTOMER) {
            when (language) {
                LedgerLanguage.ENGLISH -> "Total Paid"
                LedgerLanguage.HINDI -> "कुल जमा"
                LedgerLanguage.TELUGU -> "మొత్తం జమ"
            }
        } else {
            when (language) {
                LedgerLanguage.ENGLISH -> "Total Paid"
                LedgerLanguage.HINDI -> "कुल भुगतान"
                LedgerLanguage.TELUGU -> "మొత్తం చెల్లింపు"
            }
        }

    fun transactionTotalLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Transaction Total"
        LedgerLanguage.HINDI -> "कुल राशि"
        LedgerLanguage.TELUGU -> "మొత్తం విలువ"
    }

    fun balanceAfterLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Running Balance"
        LedgerLanguage.HINDI -> "शेष बाकी"
        LedgerLanguage.TELUGU -> "నిల్వ"
    }

    fun correctEntryLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Correct"
        LedgerLanguage.HINDI -> "सुधारें"
        LedgerLanguage.TELUGU -> "సవరించు"
    }

    fun emptyLedgerTitle(accountName: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "No entries yet for $accountName"
        LedgerLanguage.HINDI -> "$accountName के खाते में कोई प्रविष्टि नहीं"
        LedgerLanguage.TELUGU -> "$accountName ఖాతాలో ఇంకా ఎంట్రీలు లేవు"
    }

    fun emptyLedgerSubtitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Tap Speak below to record by voice, or tap Add Entry to enter items manually."
        LedgerLanguage.HINDI -> "आवाज़ से लिखने के लिए नीचे बोलें दबाएं, या मैन्युअल प्रविष्टि जोड़ें।"
        LedgerLanguage.TELUGU -> "వాయిస్ ద్వారా రాయడానికి మాట్లాడండి నొక్కండి, లేదా మాన్యువల్‌గా జోడించండి."
    }

    fun noSearchMatchesTitle(query: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "No records matching \"$query\""
        LedgerLanguage.HINDI -> "\"$query\" के लिए कोई प्रविष्टि नहीं मिली"
        LedgerLanguage.TELUGU -> "\"$query\" కు సరిపోలే రికార్డులు లేవు"
    }

    fun noSearchMatchesSubtitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Try searching by date (e.g. 02 Dec), amount (₹599), or an item name."
        LedgerLanguage.HINDI -> "तारीख, राशि या किसी सामान के नाम से खोजकर देखें।"
        LedgerLanguage.TELUGU -> "తేదీ, మొత్తం లేదా సరుకు పేరుతో వెతకండి."
    }

    fun sampleCommands(language: LedgerLanguage): List<String> = when (language) {
        LedgerLanguage.ENGLISH -> listOf(
            "Ravi ki account mein 500 rupees udhaar likho",
            "Ravi paid 200 rupees",
            "Ravi Traders se 5000 rupees ka rice kharida",
            "Paid Ravi Traders 2000 rupees",
            "How much does Ravi owe me?"
        )
        LedgerLanguage.HINDI -> listOf(
            "रवि के खाते में 500 रुपये उधार लिखो",
            "रवि ने 200 रुपये जमा किए",
            "रवि ट्रेडर्स से 5000 रुपये का चावल खरीदा",
            "Paid Ravi Traders 2000 rupees",
            "रवि का कितना बाकी है?"
        )
        LedgerLanguage.TELUGU -> listOf(
            "రవి ఖాతాలో 500 రూపాయలు అప్పు రాయి",
            "రవి 200 రూపాయలు ఇచ్చాడు",
            "Ravi Traders se 5000 rupees ka rice kharida",
            "రవి ఎంత ఇవ్వాలి?"
        )
    }

    fun swipeHint(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Swipe left or right to switch ledgers"
        LedgerLanguage.HINDI -> "दूसरे खाते के लिए बाएं या दाएं स्वाइप करें"
        LedgerLanguage.TELUGU -> "ఇతర ఖాతాల కోసం ఎడమ లేదా కుడికి స్వైప్ చేయండి"
    }

    fun backdatedLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Backdated"
        LedgerLanguage.HINDI -> "पिछली तारीख"
        LedgerLanguage.TELUGU -> "పాత తేదీ"
    }

    fun supersededByCorrectionLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Superseded by Audit Correction"
        LedgerLanguage.HINDI -> "सुधार द्वारा प्रतिस्थापित"
        LedgerLanguage.TELUGU -> "సవరణ ద్వారా భర్తీ చేయబడింది"
    }

    fun auditCorrectionLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Audit Correction"
        LedgerLanguage.HINDI -> "ऑडिट सुधार"
        LedgerLanguage.TELUGU -> "ఆడిట్ సవరణ"
    }

    fun correctionNoteLabel(reason: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Correction note: $reason"
        LedgerLanguage.HINDI -> "सुधार कारण: $reason"
        LedgerLanguage.TELUGU -> "సవరణ కారణం: $reason"
    }
}
