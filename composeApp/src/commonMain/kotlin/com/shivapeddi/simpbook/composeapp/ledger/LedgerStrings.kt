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

    // -------------------------------------------------------------------------
    // Common Dialog & Action Labels
    // -------------------------------------------------------------------------

    fun cancelLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Cancel"
        LedgerLanguage.HINDI -> "रद्द करें"
        LedgerLanguage.TELUGU -> "రద్దు"
    }

    fun closeContentDescription(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Close"
        LedgerLanguage.HINDI -> "बंद करें"
        LedgerLanguage.TELUGU -> "మూసివేయి"
    }

    fun openSettingsLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Open Settings"
        LedgerLanguage.HINDI -> "सेटिंग्स खोलें"
        LedgerLanguage.TELUGU -> "సెట్టింగ్‌లు తెరవండి"
    }

    // -------------------------------------------------------------------------
    // BUG-01: Microphone Permission Guidance (EN / HI / TE)
    // -------------------------------------------------------------------------

    fun micPermissionTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Microphone Permission Needed"
        LedgerLanguage.HINDI -> "माइक्रोफ़ोन अनुमति आवश्यक है"
        LedgerLanguage.TELUGU -> "మైక్రోఫోన్ అనుమతి అవసరం"
    }

    fun micPermissionFirstDenialBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "Simpbook uses the microphone only to hear voice entries. Tap Speak again to allow, or use the command bar or Add Entry below."
        LedgerLanguage.HINDI ->
            "सिम्पबुक आवाज़ से प्रविष्टि सुनने के लिए माइक्रोफ़ोन का उपयोग करता है। अनुमति देने के लिए फिर से बोलें दबाएं, या नीचे टाइप करें या नई प्रविष्टि जोड़ें।"
        LedgerLanguage.TELUGU ->
            "వాయిస్ ఎంట్రీలు వినడానికి మాత్రమే సింప్‌బుక్ మైక్రోఫోన్‌ను ఉపయోగిస్తుంది. అనుమతించడానికి మళ్లీ మాట్లాడండి నొక్కండి, లేదా కింద టైప్ చేయండి లేదా ఎంట్రీ జోడించండి."
    }

    fun micPermissionRepeatedDenialBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "Voice capture stays off without microphone access. Tap Speak to allow, open App Settings to enable it, or type your command below."
        LedgerLanguage.HINDI ->
            "माइक्रोफ़ोन अनुमति के बिना आवाज़ रिकॉर्डिंग बंद रहेगी। अनुमति देने के लिए बोलें दबाएं, सेटिंग्स खोलें, या नीचे कमांड टाइप करें।"
        LedgerLanguage.TELUGU ->
            "మైక్రోఫోన్ అనుమతి లేకుండా వాయిస్ రికార్డింగ్ పనిచేయదు. అనుమతించడానికి మాట్లాడండి నొక్కండి, సెట్టింగ్‌లు తెరవండి, లేదా కింద కమాండ్ టైప్ చేయండి."
    }

    fun micPermissionPermanentDenialBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "Microphone permission is blocked in Android settings. Tap Open Settings → Permissions → Microphone to enable voice entry, or use the offline command bar or Add Entry below."
        LedgerLanguage.HINDI ->
            "एंड्रॉइड सेटिंग्स में माइक्रोफ़ोन अनुमति बंद है। आवाज़ से प्रविष्टि के लिए सेटिंग्स खोलें → अनुमतियां → माइक्रोफ़ोन चालू करें, या नीचे कमांड बार अथवा नई प्रविष्टि का उपयोग करें।"
        LedgerLanguage.TELUGU ->
            "ఆండ్రాయిడ్ సెట్టింగ్‌లలో మైక్రోఫోన్ అనుమతి నిలిపివేయబడింది. వాయిస్ ఎంట్రీ కోసం సెట్టింగ్‌లు తెరవండి → అనుమతులు → మైక్రోఫోన్ ప్రారంభించండి, లేదా కింద ఆఫ్‌లైన్ కమాండ్ బార్ లేదా ఎంట్రీ జోడించు ఉపయోగించండి."
    }

    // -------------------------------------------------------------------------
    // BUG-02: Offline & Device-Neutral Speech Recognition Fallbacks (EN / HI / TE)
    // -------------------------------------------------------------------------

    fun speechOfflineTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Voice Recognition Unavailable Offline"
        LedgerLanguage.HINDI -> "ऑफ़लाइन आवाज़ पहचान उपलब्ध नहीं"
        LedgerLanguage.TELUGU -> "ఆఫ్‌లైన్‌లో వాయిస్ గుర్తింపు అందుబాటులో లేదు"
    }

    fun speechOfflineBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "Live speech-to-text needs an internet connection or an installed offline speech pack on this device. Type or tap a sample command below—the offline parser is ready."
        LedgerLanguage.HINDI ->
            "लाइव आवाज़ पहचान के लिए इंटरनेट या डिवाइस में ऑफ़लाइन स्पीच पैक आवश्यक है। नीचे कमांड टाइप करें या नमूना चुनें—ऑफ़लाइन पार्सर तैयार है।"
        LedgerLanguage.TELUGU ->
            "లైవ్ వాయిస్ గుర్తింపుకు ఇంటర్నెట్ లేదా పరికరంలో ఆఫ్‌లైన్ స్పీచ్ ప్యాక్ అవసరం. కింద కమాండ్ టైప్ చేయండి లేదా నమూనాను ఎంచుకోండి—ఆఫ్‌లైన్ పార్సర్ సిద్ధంగా ఉంది."
    }

    fun speechLanguageUnavailableTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Offline Speech Pack Not Installed"
        LedgerLanguage.HINDI -> "ऑफ़लाइन भाषा पैक इंस्टॉल नहीं है"
        LedgerLanguage.TELUGU -> "ఆఫ్‌లైన్ భాష ప్యాక్ ఇన్‌స్టాల్ కాలేదు"
    }

    fun speechLanguageUnavailableBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "Offline speech recognition for this language is not installed on this device. Connect to the internet or use the offline command bar below."
        LedgerLanguage.HINDI ->
            "इस भाषा के लिए ऑफ़लाइन स्पीच पैक डिवाइस में इंस्टॉल नहीं है। इंटरनेट से जुड़ें या नीचे ऑफ़लाइन कमांड बार का उपयोग करें।"
        LedgerLanguage.TELUGU ->
            "ఈ భాష కోసం ఆఫ్‌లైన్ స్పీచ్ ప్యాక్ పరికరంలో ఇన్‌స్టాల్ కాలేదు. ఇంటర్నెట్‌కు కనెక్ట్ అవ్వండి లేదా కింద ఆఫ్‌లైన్ కమాండ్ బార్ ఉపయోగించండి."
    }

    fun speechServiceUnavailableTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Voice Service Unavailable"
        LedgerLanguage.HINDI -> "आवाज़ सेवा उपलब्ध नहीं"
        LedgerLanguage.TELUGU -> "వాయిస్ సేవ అందుబాటులో లేదు"
    }

    fun speechServiceUnavailableBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "Speech recognition service is not available on this device right now. Use the command bar below or tap Add Entry."
        LedgerLanguage.HINDI ->
            "इस डिवाइस पर अभी आवाज़ पहचान सेवा उपलब्ध नहीं है। नीचे कमांड बार का उपयोग करें या नई प्रविष्टि दबाएं।"
        LedgerLanguage.TELUGU ->
            "ఈ పరికరంలో ప్రస్తుతం వాయిస్ గుర్తింపు సేవ అందుబాటులో లేదు. కింద కమాండ్ బార్ ఉపయోగించండి లేదా ఎంట్రీ జోడించు నొక్కండి."
    }

    fun speechRecognitionInfoTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Voice Recognition Info"
        LedgerLanguage.HINDI -> "आवाज़ पहचान सूचना"
        LedgerLanguage.TELUGU -> "వాయిస్ గుర్తింపు సమాచారం"
    }

    fun speechNoMatchBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Could not hear a clear command. Try speaking again, or type your command below."
        LedgerLanguage.HINDI -> "स्पष्ट कमांड सुनाई नहीं दिया। फिर से बोलें, या नीचे टाइप करें।"
        LedgerLanguage.TELUGU -> "స్పష్టమైన కమాండ్ వినిపించలేదు. మళ్లీ మాట్లాడండి, లేదా కింద టైప్ చేయండి."
    }

    fun speechTimeoutBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "No speech detected. Tap Speak and try again, or type your command below."
        LedgerLanguage.HINDI -> "कोई आवाज़ नहीं मिली। फिर से बोलें दबाएं, या नीचे टाइप करें।"
        LedgerLanguage.TELUGU -> "ఏ మాట వినిపించలేదు. మళ్లీ మాట్లాడండి నొక్కండి, లేదా కింద టైప్ చేయండి."
    }

    fun speechBusyBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Microphone or speech service is currently busy. Try again shortly, or type your command below."
        LedgerLanguage.HINDI -> "माइक्रोफ़ोन या आवाज़ सेवा अभी व्यस्त है। थोड़ी देर बाद प्रयास करें, या नीचे टाइप करें।"
        LedgerLanguage.TELUGU -> "మైక్రోఫోన్ లేదా వాయిస్ సేవ ప్రస్తుతం బిజీగా ఉంది. కాసేపటి తర్వాత ప్రయత్నించండి, లేదా కింద టైప్ చేయండి."
    }

    fun speechGenericErrorBody(errorCode: Int?, language: LedgerLanguage): String {
        val codeSuffix = errorCode?.let { " ($it)" }.orEmpty()
        return when (language) {
            LedgerLanguage.ENGLISH -> "Voice recognition could not complete$codeSuffix. Use the command bar below."
            LedgerLanguage.HINDI -> "आवाज़ पहचान पूरी नहीं हो सकी$codeSuffix। नीचे कमांड बार का उपयोग करें।"
            LedgerLanguage.TELUGU -> "వాయిస్ గుర్తింపు పూర్తి కాలేదు$codeSuffix. కింద కమాండ్ బార్ ఉపయోగించండి."
        }
    }

    // -------------------------------------------------------------------------
    // BUG-03: Add Entry (ManualEntryOverlay)
    // -------------------------------------------------------------------------

    fun manualEntrySubtitle(pageNumber: Int, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "${pageLabel(pageNumber, language)} · Explicit confirmation required"
        LedgerLanguage.HINDI -> "${pageLabel(pageNumber, language)} · पुष्टि आवश्यक है"
        LedgerLanguage.TELUGU -> "${pageLabel(pageNumber, language)} · నిర్ధారణ అవసరం"
    }

    fun quickEntryModeLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Quick Entry"
        LedgerLanguage.HINDI -> "त्वरित प्रविष्टि"
        LedgerLanguage.TELUGU -> "త్వరిత ఎంట్రీ"
    }

    fun itemizedProductsModeLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Itemized Products"
        LedgerLanguage.HINDI -> "सामान सूची"
        LedgerLanguage.TELUGU -> "వస్తువుల జాబితా"
    }

    fun amountRupeesLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Amount (₹)"
        LedgerLanguage.HINDI -> "राशि (₹)"
        LedgerLanguage.TELUGU -> "మొత్తం (₹)"
    }

    fun amountRupeesPlaceholder(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "e.g. 599 or 340.50"
        LedgerLanguage.HINDI -> "उदा. 599 या 340.50"
        LedgerLanguage.TELUGU -> "ఉదా. 599 లేదా 340.50"
    }

    fun descriptionParticularsLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Description / Particulars"
        LedgerLanguage.HINDI -> "विवरण / सामान"
        LedgerLanguage.TELUGU -> "వివరాలు / సరుకు"
    }

    fun descriptionParticularsPlaceholder(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "e.g. Groceries, Atta 10kg, Cash Jama"
        LedgerLanguage.HINDI -> "उदा. किराना, आटा 10 किग्रा, नकद जमा"
        LedgerLanguage.TELUGU -> "ఉదా. కిరాణా, గోధుమ పిండి 10 కిలోలు, నగదు జమ"
    }

    fun billCategoryOptionalLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Bill Category (Optional)"
        LedgerLanguage.HINDI -> "बिल श्रेणी (वैकल्पिक)"
        LedgerLanguage.TELUGU -> "బిల్లు వర్గం (ఐచ్ఛికం)"
    }

    fun billCategoryPlaceholder(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "e.g. Groceries"
        LedgerLanguage.HINDI -> "उदा. किराना"
        LedgerLanguage.TELUGU -> "ఉదా. కిరాణా"
    }

    fun itemNumberLabel(indexOneBased: Int, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "$indexOneBased. Item"
        LedgerLanguage.HINDI -> "$indexOneBased. सामान"
        LedgerLanguage.TELUGU -> "$indexOneBased. వస్తువు"
    }

    fun qtyLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Qty"
        LedgerLanguage.HINDI -> "मात्रा"
        LedgerLanguage.TELUGU -> "పరిమాణం"
    }

    fun qtyPlaceholder(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "1 kg"
        LedgerLanguage.HINDI -> "1 किग्रा"
        LedgerLanguage.TELUGU -> "1 కిలో"
    }

    fun removeItemContentDescription(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Remove item"
        LedgerLanguage.HINDI -> "सामान हटाएं"
        LedgerLanguage.TELUGU -> "వస్తువు తొలగించు"
    }

    fun addProductLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Add Product"
        LedgerLanguage.HINDI -> "सामान जोड़ें"
        LedgerLanguage.TELUGU -> "వస్తువు జోడించు"
    }

    fun calculatedTotalLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Calculated Total"
        LedgerLanguage.HINDI -> "कुल योग"
        LedgerLanguage.TELUGU -> "మొత్తం విలువ"
    }

    fun backdateYesterdayLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Backdate to Yesterday"
        LedgerLanguage.HINDI -> "कल की तारीख में लिखें"
        LedgerLanguage.TELUGU -> "నిన్నటి తేదీలో నమోదు చేయండి"
    }

    fun confirmAndSaveLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Confirm & Save"
        LedgerLanguage.HINDI -> "पुष्टि करें और सहेजें"
        LedgerLanguage.TELUGU -> "నిర్ధారించి సేవ్ చేయండి"
    }

    fun errorAddProductName(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Add at least one product name."
        LedgerLanguage.HINDI -> "कम से कम एक सामान का नाम जोड़ें।"
        LedgerLanguage.TELUGU -> "కనీసం ఒక వస్తువు పేరును జోడించండి."
    }

    fun errorItemizedTotalPositive(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Enter prices totaling more than ₹0."
        LedgerLanguage.HINDI -> "₹0 से अधिक कुल राशि दर्ज करें।"
        LedgerLanguage.TELUGU -> "మొత్తం ₹0 కంటే ఎక్కువ ఉండే ధరలను నమోదు చేయండి."
    }

    fun errorAmountPositive(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Enter a valid amount greater than ₹0."
        LedgerLanguage.HINDI -> "₹0 से अधिक वैध राशि दर्ज करें।"
        LedgerLanguage.TELUGU -> "₹0 కంటే ఎక్కువ సరైన మొత్తాన్ని నమోదు చేయండి."
    }

    // -------------------------------------------------------------------------
    // BUG-03: Audit Correction (AuditCorrectionOverlay)
    // -------------------------------------------------------------------------

    fun auditCorrectionDialogTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Audit Trail Correction"
        LedgerLanguage.HINDI -> "ऑडिट सुधार प्रविष्टि"
        LedgerLanguage.TELUGU -> "ఆడిట్ సవరణ ఎంట్రీ"
    }

    fun auditCorrectionDialogSubtitle(formattedAmount: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Original $formattedAmount entry stays preserved as struck-through history."
        LedgerLanguage.HINDI -> "मूल $formattedAmount प्रविष्टि इतिहास में सुरक्षित रहेगी।"
        LedgerLanguage.TELUGU -> "అసలు $formattedAmount ఎంట్రీ చరిత్రలో అలాగే భద్రంగా ఉంటుంది."
    }

    fun correctedAmountLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Corrected Amount (₹)"
        LedgerLanguage.HINDI -> "सही राशि (₹)"
        LedgerLanguage.TELUGU -> "సవరించిన మొత్తం (₹)"
    }

    fun correctedParticularsLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Corrected Particulars"
        LedgerLanguage.HINDI -> "सही विवरण"
        LedgerLanguage.TELUGU -> "సవరించిన వివరాలు"
    }

    fun correctionReasonRequiredLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Correction Reason *"
        LedgerLanguage.HINDI -> "सुधार का कारण *"
        LedgerLanguage.TELUGU -> "సవరణ కారణం *"
    }

    fun correctionReasonPlaceholder(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "e.g. Updated quantity from 2 kg to 3 kg"
        LedgerLanguage.HINDI -> "उदा. मात्रा 2 किग्रा से 3 किग्रा की गई"
        LedgerLanguage.TELUGU -> "ఉదా. పరిమాణం 2 కిలోల నుండి 3 కిలోలకు మార్చబడింది"
    }

    fun errorCorrectionReasonRequired(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Please enter a reason for the audit log."
        LedgerLanguage.HINDI -> "ऑडिट रिकॉर्ड के लिए सुधार का कारण दर्ज करें।"
        LedgerLanguage.TELUGU -> "ఆడిట్ రికార్డు కోసం సవరణ కారణాన్ని నమోదు చేయండి."
    }

    fun saveCorrectionLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Save Correction"
        LedgerLanguage.HINDI -> "सुधार सहेजें"
        LedgerLanguage.TELUGU -> "సవరణ సేవ్ చేయండి"
    }

    // -------------------------------------------------------------------------
    // BUG-03: Audit History (AuditHistoryOverlay)
    // -------------------------------------------------------------------------

    fun auditHistoryTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Audit History"
        LedgerLanguage.HINDI -> "ऑडिट इतिहास"
        LedgerLanguage.TELUGU -> "ఆడిట్ చరిత్ర"
    }

    fun auditHistorySubtitle(accountName: String, pageNumber: Int, language: LedgerLanguage): String {
        val padded = pageNumber.toString().padStart(2, '0')
        return when (language) {
            LedgerLanguage.ENGLISH -> "$accountName · Page #$padded"
            LedgerLanguage.HINDI -> "$accountName · पन्ना #$padded"
            LedgerLanguage.TELUGU -> "$accountName · పేజీ #$padded"
        }
    }

    fun auditHistoryEmptyMessage(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "No audit records logged yet for this account."
        LedgerLanguage.HINDI -> "इस खाते के लिए अभी कोई ऑडिट रिकॉर्ड नहीं है।"
        LedgerLanguage.TELUGU -> "ఈ ఖాతాకు ఇంకా ఆడిట్ రికార్డులు నమోదు కాలేదు."
    }

    fun auditActionTypeLabel(actionType: String, language: LedgerLanguage): String = when (actionType.uppercase()) {
        "CREATED" -> when (language) {
            LedgerLanguage.ENGLISH -> "CREATED"
            LedgerLanguage.HINDI -> "दर्ज किया गया"
            LedgerLanguage.TELUGU -> "నమోదు చేయబడింది"
        }
        "CORRECTED" -> when (language) {
            LedgerLanguage.ENGLISH -> "CORRECTED"
            LedgerLanguage.HINDI -> "सुधारा गया"
            LedgerLanguage.TELUGU -> "సవరించబడింది"
        }
        "EDITED" -> when (language) {
            LedgerLanguage.ENGLISH -> "EDITED"
            LedgerLanguage.HINDI -> "बदला गया"
            LedgerLanguage.TELUGU -> "మార్చబడింది"
        }
        "PAYMENT_APPLIED" -> when (language) {
            LedgerLanguage.ENGLISH -> "PAID"
            LedgerLanguage.HINDI -> "भुगतान प्राप्त"
            LedgerLanguage.TELUGU -> "చెల్లింపు నమోదైంది"
        }
        "PAYMENT_UNDONE" -> when (language) {
            LedgerLanguage.ENGLISH -> "PAYMENT UNDONE"
            LedgerLanguage.HINDI -> "भुगतान वापस लिया"
            LedgerLanguage.TELUGU -> "చెల్లింపు రద్దు చేయబడింది"
        }
        "ACCOUNT_CREATED" -> when (language) {
            LedgerLanguage.ENGLISH -> "ACCOUNT CREATED"
            LedgerLanguage.HINDI -> "खाता खोला गया"
            LedgerLanguage.TELUGU -> "ఖాతా సృష్టించబడింది"
        }
        "RECONCILED", "CONFLICT_RECONCILED" -> when (language) {
            LedgerLanguage.ENGLISH -> "RECONCILED"
            LedgerLanguage.HINDI -> "मिलान किया गया"
            LedgerLanguage.TELUGU -> "సరిపోల్చబడింది"
        }
        "CONFLICT_REQUIRES_REVIEW" -> when (language) {
            LedgerLanguage.ENGLISH -> "REVIEW REQUIRED"
            LedgerLanguage.HINDI -> "समीक्षा आवश्यक"
            LedgerLanguage.TELUGU -> "సమీక్ష అవసరం"
        }
        else -> actionType
    }

    // -------------------------------------------------------------------------
    // BUG-03: Sync Queue (SyncQueueOverlay)
    // -------------------------------------------------------------------------

    fun syncQueueTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Offline Sync Queue"
        LedgerLanguage.HINDI -> "ऑफ़लाइन सिंक कतार"
        LedgerLanguage.TELUGU -> "ఆఫ్‌లైన్ సింక్ క్యూ"
    }

    fun syncQueueSummary(
        pendingCount: Int,
        conflictCount: Int,
        failedCount: Int,
        syncedCount: Int,
        language: LedgerLanguage
    ): String = buildList {
        add(
            when (language) {
                LedgerLanguage.ENGLISH -> "$pendingCount pending"
                LedgerLanguage.HINDI -> "$pendingCount बाकी"
                LedgerLanguage.TELUGU -> "$pendingCount పెండింగ్"
            }
        )
        if (conflictCount > 0) {
            add(
                when (language) {
                    LedgerLanguage.ENGLISH -> "$conflictCount conflict"
                    LedgerLanguage.HINDI -> "$conflictCount टकराव"
                    LedgerLanguage.TELUGU -> "$conflictCount విభేదం"
                }
            )
        }
        if (failedCount > 0) {
            add(
                when (language) {
                    LedgerLanguage.ENGLISH -> "$failedCount retry"
                    LedgerLanguage.HINDI -> "$failedCount पुनः प्रयास"
                    LedgerLanguage.TELUGU -> "$failedCount మళ్లీ ప్రయత్నం"
                }
            )
        }
        add(
            when (language) {
                LedgerLanguage.ENGLISH -> "$syncedCount synced"
                LedgerLanguage.HINDI -> "$syncedCount सिंक हुए"
                LedgerLanguage.TELUGU -> "$syncedCount సింక్ అయ్యాయి"
            }
        )
    }.joinToString(" · ")

    fun cloudSyncStateLabel(state: LedgerCloudSyncState, language: LedgerLanguage): String = when (state) {
        LedgerCloudSyncState.PENDING -> when (language) {
            LedgerLanguage.ENGLISH -> "Pending"
            LedgerLanguage.HINDI -> "बाकी"
            LedgerLanguage.TELUGU -> "పెండింగ్"
        }
        LedgerCloudSyncState.SYNCING -> when (language) {
            LedgerLanguage.ENGLISH -> "Syncing"
            LedgerLanguage.HINDI -> "सिंक हो रहा है"
            LedgerLanguage.TELUGU -> "సింక్ అవుతోంది"
        }
        LedgerCloudSyncState.SYNCED -> when (language) {
            LedgerLanguage.ENGLISH -> "Synced"
            LedgerLanguage.HINDI -> "सिंक हो गया"
            LedgerLanguage.TELUGU -> "సింక్ అయింది"
        }
        LedgerCloudSyncState.CONFLICT -> when (language) {
            LedgerLanguage.ENGLISH -> "Conflict"
            LedgerLanguage.HINDI -> "टकराव"
            LedgerLanguage.TELUGU -> "విభేదం"
        }
        LedgerCloudSyncState.FAILED -> when (language) {
            LedgerLanguage.ENGLISH -> "Failed"
            LedgerLanguage.HINDI -> "विफल"
            LedgerLanguage.TELUGU -> "విఫలమైంది"
        }
        LedgerCloudSyncState.OFFLINE -> when (language) {
            LedgerLanguage.ENGLISH -> "Offline"
            LedgerLanguage.HINDI -> "ऑफ़लाइन"
            LedgerLanguage.TELUGU -> "ఆఫ్‌లైన్"
        }
    }

    fun syncItemStatusLabel(
        status: LedgerSyncStatus,
        isReconciled: Boolean,
        language: LedgerLanguage
    ): String {
        if (isReconciled && status == LedgerSyncStatus.SYNCED) {
            return when (language) {
                LedgerLanguage.ENGLISH -> "Reconciled"
                LedgerLanguage.HINDI -> "मिलान हुआ"
                LedgerLanguage.TELUGU -> "సరిపోల్చబడింది"
            }
        }
        return when (status) {
            LedgerSyncStatus.PENDING -> when (language) {
                LedgerLanguage.ENGLISH -> "Pending Sync"
                LedgerLanguage.HINDI -> "सिंक बाकी"
                LedgerLanguage.TELUGU -> "సింక్ పెండింగ్"
            }
            LedgerSyncStatus.SYNCED -> when (language) {
                LedgerLanguage.ENGLISH -> "Synced"
                LedgerLanguage.HINDI -> "सिंक हो गया"
                LedgerLanguage.TELUGU -> "సింక్ అయింది"
            }
            LedgerSyncStatus.FAILED -> when (language) {
                LedgerLanguage.ENGLISH -> "Retry Pending"
                LedgerLanguage.HINDI -> "पुनः प्रयास बाकी"
                LedgerLanguage.TELUGU -> "మళ్లీ ప్రయత్నం పెండింగ్"
            }
            LedgerSyncStatus.CONFLICT -> when (language) {
                LedgerLanguage.ENGLISH -> "Sync Conflict"
                LedgerLanguage.HINDI -> "सिंक टकराव"
                LedgerLanguage.TELUGU -> "సింక్ విభేదం"
            }
        }
    }

    fun syncQueueEmptyMessage(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "No pending or synced records yet."
        LedgerLanguage.HINDI -> "अभी कोई बाकी या सिंक किया गया रिकॉर्ड नहीं है।"
        LedgerLanguage.TELUGU -> "ఇంకా పెండింగ్ లేదా సింక్ చేసిన రికార్డులు లేవు."
    }

    fun syncingButtonLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Syncing…"
        LedgerLanguage.HINDI -> "सिंक हो रहा है…"
        LedgerLanguage.TELUGU -> "సింక్ అవుతోంది…"
    }

    fun processSyncQueueButtonLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Process Sync Queue"
        LedgerLanguage.HINDI -> "सिंक कतार चलाएं"
        LedgerLanguage.TELUGU -> "సింక్ క్యూ ప్రాసెస్ చేయండి"
    }

    // -------------------------------------------------------------------------
    // BUG-03: Shop & Security PIN Controls (MerchantSettingsOverlay & PIN Lock)
    // -------------------------------------------------------------------------

    fun shopAndSecurityTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Shop & Security"
        LedgerLanguage.HINDI -> "दुकान और सुरक्षा"
        LedgerLanguage.TELUGU -> "దుకాణం మరియు భద్రత"
    }

    fun shopAndSecuritySubtitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Configure ledger title, voice speech feedback, and shopkeeper PIN."
        LedgerLanguage.HINDI -> "खाते का नाम, आवाज़ में पुष्टि और दुकानदार पिन सेट करें।"
        LedgerLanguage.TELUGU -> "ఖాతా పేరు, మాటల నిర్ధారణ మరియు దుకాణదారు పిన్ సెట్ చేయండి."
    }

    fun shopNameLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Shop Name"
        LedgerLanguage.HINDI -> "दुकान का नाम"
        LedgerLanguage.TELUGU -> "దుకాణం పేరు"
    }

    fun spokenConfirmationsTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Spoken Confirmations"
        LedgerLanguage.HINDI -> "आवाज़ में पुष्टि"
        LedgerLanguage.TELUGU -> "మాటల నిర్ధారణలు"
    }

    fun spokenConfirmationsSubtitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Read ledger confirmations aloud in selected language"
        LedgerLanguage.HINDI -> "चुनी हुई भाषा में खाते की पुष्टि बोलकर सुनाएं"
        LedgerLanguage.TELUGU -> "ఎంచుకున్న భాషలో ఖాతా నిర్ధారణలను వినిపించండి"
    }

    fun changePinLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Change 4-Digit PIN"
        LedgerLanguage.HINDI -> "4-अंकों का पिन बदलें"
        LedgerLanguage.TELUGU -> "4-అంకెల పిన్ మార్చండి"
    }

    fun setPinLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Set 4-Digit Shopkeeper PIN"
        LedgerLanguage.HINDI -> "4-अंकों का दुकानदार पिन सेट करें"
        LedgerLanguage.TELUGU -> "4-అంకెల దుకాణదారు పిన్ సెట్ చేయండి"
    }

    fun removePinButtonLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Remove"
        LedgerLanguage.HINDI -> "हटाएं"
        LedgerLanguage.TELUGU -> "తొలగించు"
    }

    fun lockNowButtonLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Lock"
        LedgerLanguage.HINDI -> "लॉक करें"
        LedgerLanguage.TELUGU -> "లాక్"
    }

    fun saveSettingsButtonLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Save"
        LedgerLanguage.HINDI -> "सहेजें"
        LedgerLanguage.TELUGU -> "సేవ్"
    }

    fun loadDevDemoDataLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Load Sample Ledger (Dev Only)"
        LedgerLanguage.HINDI -> "नमूना खाता लोड करें (केवल डेव)"
        LedgerLanguage.TELUGU -> "నమూనా ఖాతా లోడ్ చేయండి (డెవ్ మాత్రమే)"
    }

    fun pinLockPrompt(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Enter your 4-digit shopkeeper PIN to unlock your ledger."
        LedgerLanguage.HINDI -> "अपना खाता अनलॉक करने के लिए 4-अंकों का दुकानदार पिन दर्ज करें।"
        LedgerLanguage.TELUGU -> "మీ ఖాతాను అన్‌లాక్ చేయడానికి 4-అంకెల దుకాణదారు పిన్ నమోదు చేయండి."
    }

    fun fourDigitPinLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "4-Digit PIN"
        LedgerLanguage.HINDI -> "4-अंकों का पिन"
        LedgerLanguage.TELUGU -> "4-అంకెల పిన్"
    }

    fun unlockLedgerButtonLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Unlock Ledger"
        LedgerLanguage.HINDI -> "खाता अनलॉक करें"
        LedgerLanguage.TELUGU -> "ఖాతా అన్‌లాక్ చేయండి"
    }

    fun pinInvalidFormatError(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Enter a valid 4-digit shopkeeper PIN."
        LedgerLanguage.HINDI -> "कृपया 4-अंकों का वैध दुकानदार पिन दर्ज करें।"
        LedgerLanguage.TELUGU -> "దయచేసి సరైన 4-అంకెల దుకాణదారు పిన్ నమోదు చేయండి."
    }

    fun pinIncorrectAttemptsError(remainingAttempts: Int, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> {
            val attemptLabel = if (remainingAttempts == 1) "1 attempt" else "$remainingAttempts attempts"
            "Incorrect PIN. $attemptLabel left before temporary lockout."
        }
        LedgerLanguage.HINDI ->
            "गलत पिन। अस्थायी लॉक से पहले $remainingAttempts प्रयास शेष हैं।"
        LedgerLanguage.TELUGU ->
            "తప్పు పిన్. తాత్కాలిక లాక్‌కు ముందు $remainingAttempts ప్రయత్నాలు మిగిలి ఉన్నాయి."
    }

    fun pinLockedOutError(formattedDuration: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Too many incorrect attempts. Try again in $formattedDuration."
        LedgerLanguage.HINDI -> "बहुत अधिक गलत प्रयास। $formattedDuration बाद पुनः प्रयास करें।"
        LedgerLanguage.TELUGU -> "చాలా ఎక్కువ తప్పు ప్రయత్నాలు. $formattedDuration తర్వాత మళ్లీ ప్రయత్నించండి."
    }

    fun pinCredentialUnavailableError(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Stored PIN credential could not be verified on this device. Access remains locked."
        LedgerLanguage.HINDI -> "इस डिवाइस पर सहेजा गया पिन सत्यापित नहीं हो सका। खाता लॉक रहेगा।"
        LedgerLanguage.TELUGU -> "ఈ పరికరంలో సేవ్ చేసిన పిన్‌ను ధృవీకరించలేకపోయాము. ఖాతా లాక్‌లో ఉంటుంది."
    }

    fun pinEnabledBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Shopkeeper PIN Enabled"
        LedgerLanguage.HINDI -> "दुकानदार पिन चालू हो गया"
        LedgerLanguage.TELUGU -> "దుకాణదారు పిన్ ప్రారంభించబడింది"
    }

    fun pinEnabledBannerBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Your Bahi Khata is now protected with a Keystore-encrypted 4-digit PIN (PBKDF2-HMAC-SHA256)."
        LedgerLanguage.HINDI -> "आपका बही खाता अब सुरक्षित 4-अंकों के एन्क्रिप्टेड पिन से सुरक्षित है।"
        LedgerLanguage.TELUGU -> "మీ ఖాతా ఇప్పుడు సురక్షితమైన 4-అంకెల ఎన్‌క్రిప్టెడ్ పిన్‌తో రక్షించబడింది."
    }

    fun pinDisabledBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "PIN Protection Disabled"
        LedgerLanguage.HINDI -> "पिन सुरक्षा बंद हो गई"
        LedgerLanguage.TELUGU -> "పిన్ రక్షణ నిలిపివేయబడింది"
    }

    fun pinDisabledBannerBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Shopkeeper PIN lock has been turned off."
        LedgerLanguage.HINDI -> "दुकानदार पिन लॉक बंद कर दिया गया है।"
        LedgerLanguage.TELUGU -> "దుకాణదారు పిన్ లాక్ ఆఫ్ చేయబడింది."
    }

    fun pinInvalidBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Invalid PIN"
        LedgerLanguage.HINDI -> "अमान्य पिन"
        LedgerLanguage.TELUGU -> "చెల్లని పిన్"
    }

    fun pinSaveFailedBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Unable to Save PIN"
        LedgerLanguage.HINDI -> "पिन सहेजा नहीं जा सका"
        LedgerLanguage.TELUGU -> "పిన్ సేవ్ చేయలేకపోయాము"
    }

    fun pinSaveFailedBannerBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Could not secure PIN using Android Keystore on this device."
        LedgerLanguage.HINDI -> "इस डिवाइस पर एंड्रॉइड कीस्टोर से पिन सुरक्षित नहीं किया जा सका।"
        LedgerLanguage.TELUGU -> "ఈ పరికరంలో ఆండ్రాయిడ్ కీస్టోర్‌తో పిన్‌ను భద్రపరచలేకపోయాము."
    }

    // -------------------------------------------------------------------------
    // Feature 2: Full Transaction Editing (EN / HI / TE)
    // -------------------------------------------------------------------------

    fun editEntryLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Edit"
        LedgerLanguage.HINDI -> "बदलें"
        LedgerLanguage.TELUGU -> "మార్చు"
    }

    fun editTransactionTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Edit Transaction"
        LedgerLanguage.HINDI -> "प्रविष्टि बदलें"
        LedgerLanguage.TELUGU -> "ఎంట్రీని మార్చండి"
    }

    fun editTransactionSubtitle(accountName: String, pageNumber: Int, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "$accountName · ${pageLabel(pageNumber, language)} · Updates entry in place with audit log"
        LedgerLanguage.HINDI -> "$accountName · ${pageLabel(pageNumber, language)} · ऑडिट लॉग के साथ प्रविष्टि अपडेट होगी"
        LedgerLanguage.TELUGU -> "$accountName · ${pageLabel(pageNumber, language)} · ఆడిట్ లాగ్‌తో ఎంట్రీ అప్‌డేట్ అవుతుంది"
    }

    fun saveChangesLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Save Changes"
        LedgerLanguage.HINDI -> "बदलाव सहेजें"
        LedgerLanguage.TELUGU -> "మార్పులు సేవ్ చేయండి"
    }

    fun editReasonOptionalLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Edit Note (Optional)"
        LedgerLanguage.HINDI -> "बदलाव का कारण (वैकल्पिक)"
        LedgerLanguage.TELUGU -> "మార్పు గమనిక (ఐచ్ఛికం)"
    }

    fun editReasonPlaceholder(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "e.g. Added 1 kg rice or fixed item price"
        LedgerLanguage.HINDI -> "उदा. 1 किग्रा चावल जोड़ा या कीमत बदली"
        LedgerLanguage.TELUGU -> "ఉదా. 1 కిలో బియ్యం జోడించాము లేదా ధర మార్చాము"
    }

    fun transactionDateLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Transaction Date"
        LedgerLanguage.HINDI -> "प्रविष्टि की तारीख"
        LedgerLanguage.TELUGU -> "లావాదేవీ తేదీ"
    }

    fun todayLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Today"
        LedgerLanguage.HINDI -> "आज"
        LedgerLanguage.TELUGU -> "ఈరోజు"
    }

    fun yesterdayLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Yesterday"
        LedgerLanguage.HINDI -> "कल"
        LedgerLanguage.TELUGU -> "నిన్న"
    }

    fun minusOneDayLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "−1 day"
        LedgerLanguage.HINDI -> "−1 दिन"
        LedgerLanguage.TELUGU -> "−1 రోజు"
    }

    fun plusOneDayLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "+1 day"
        LedgerLanguage.HINDI -> "+1 दिन"
        LedgerLanguage.TELUGU -> "+1 రోజు"
    }

    fun existingPaymentsPreservedNotice(formattedPaid: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Existing payments ($formattedPaid) will be preserved. Amount cannot be below $formattedPaid."
        LedgerLanguage.HINDI -> "पहले से प्राप्त भुगतान ($formattedPaid) सुरक्षित रहेगा। राशि $formattedPaid से कम नहीं हो सकती।"
        LedgerLanguage.TELUGU -> "ఇప్పటికే ఉన్న చెల్లింపులు ($formattedPaid) భద్రంగా ఉంటాయి. మొత్తం $formattedPaid కంటే తక్కువ ఉండకూడదు."
    }

    fun errorEditBelowPaid(formattedPaid: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Transaction amount cannot be less than already paid ($formattedPaid)."
        LedgerLanguage.HINDI -> "कुल राशि पहले से जमा ($formattedPaid) से कम नहीं हो सकती।"
        LedgerLanguage.TELUGU -> "లావాదేవీ మొత్తం ఇప్పటికే చెల్లించిన ($formattedPaid) కంటే తక్కువ ఉండకూడదు."
    }

    // -------------------------------------------------------------------------
    // Feature 3: Paid / Partial Paid / Undo Paid (Customer Udhaar)
    // -------------------------------------------------------------------------

    fun markPaidLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Paid"
        LedgerLanguage.HINDI -> "भुगतान"
        LedgerLanguage.TELUGU -> "చెల్లించారు"
    }

    fun paidBadgeLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Paid"
        LedgerLanguage.HINDI -> "पूरा भुगतान"
        LedgerLanguage.TELUGU -> "చెల్లించబడింది"
    }

    fun partialPaidBadgeLabel(formattedRemaining: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Partial · $formattedRemaining left"
        LedgerLanguage.HINDI -> "आंशिक · $formattedRemaining बाकी"
        LedgerLanguage.TELUGU -> "పాక్షికం · $formattedRemaining మిగిలింది"
    }

    fun originalAmountLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Original"
        LedgerLanguage.HINDI -> "मूल राशि"
        LedgerLanguage.TELUGU -> "అసలు మొత్తం"
    }

    fun amountPaidLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Paid"
        LedgerLanguage.HINDI -> "जमा हुआ"
        LedgerLanguage.TELUGU -> "చెల్లించినది"
    }

    fun remainingBalanceLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Remaining"
        LedgerLanguage.HINDI -> "शेष बाकी"
        LedgerLanguage.TELUGU -> "మిగిలినది"
    }

    fun paymentHistoryTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Payment History"
        LedgerLanguage.HINDI -> "भुगतान इतिहास"
        LedgerLanguage.TELUGU -> "చెల్లింపుల చరిత్ర"
    }

    fun undoPaidLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Undo Paid"
        LedgerLanguage.HINDI -> "भुगतान वापस लें"
        LedgerLanguage.TELUGU -> "చెల్లింపు రద్దు"
    }

    fun undoneBadgeLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Undone"
        LedgerLanguage.HINDI -> "वापस लिया"
        LedgerLanguage.TELUGU -> "రద్దు చేయబడింది"
    }

    fun recordPaymentTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Record Payment"
        LedgerLanguage.HINDI -> "भुगतान दर्ज करें"
        LedgerLanguage.TELUGU -> "చెల్లింపు నమోదు చేయండి"
    }

    fun recordPaymentSubtitle(accountName: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "$accountName · Pay full remaining balance or a partial amount"
        LedgerLanguage.HINDI -> "$accountName · पूरा बाकी या आंशिक भुगतान दर्ज करें"
        LedgerLanguage.TELUGU -> "$accountName · పూర్తి మిగిలిన మొత్తం లేదా పాక్షిక చెల్లింపు నమోదు చేయండి"
    }

    fun fullRemainingChipLabel(formattedRemaining: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Full Remaining ($formattedRemaining)"
        LedgerLanguage.HINDI -> "पूरा शेष ($formattedRemaining)"
        LedgerLanguage.TELUGU -> "పూర్తి మిగిలినది ($formattedRemaining)"
    }

    fun paymentAmountLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Payment Amount (₹)"
        LedgerLanguage.HINDI -> "भुगतान राशि (₹)"
        LedgerLanguage.TELUGU -> "చెల్లింపు మొత్తం (₹)"
    }

    fun paymentDateLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Payment Date"
        LedgerLanguage.HINDI -> "भुगतान तारीख"
        LedgerLanguage.TELUGU -> "చెల్లింపు తేదీ"
    }

    fun paymentNoteOptionalLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Payment Note (Optional)"
        LedgerLanguage.HINDI -> "भुगतान विवरण (वैकल्पिक)"
        LedgerLanguage.TELUGU -> "చెల్లింపు గమనిక (ఐచ్ఛికం)"
    }

    fun paymentNotePlaceholder(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "e.g. Cash, UPI, Part payment"
        LedgerLanguage.HINDI -> "उदा. नकद, यूपीआई, आंशिक जमा"
        LedgerLanguage.TELUGU -> "ఉదా. నగదు, UPI, పాక్షిక చెల్లింపు"
    }

    fun confirmPaymentLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Confirm Payment"
        LedgerLanguage.HINDI -> "भुगतान सहेजें"
        LedgerLanguage.TELUGU -> "చెల్లింపు నిర్ధారించు"
    }

    fun errorPaymentExceedsRemaining(formattedRemaining: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Payment cannot exceed remaining balance ($formattedRemaining)."
        LedgerLanguage.HINDI -> "भुगतान राशि शेष बाकी ($formattedRemaining) से अधिक नहीं हो सकती।"
        LedgerLanguage.TELUGU -> "చెల్లింపు మిగిలిన నిల్వ ($formattedRemaining) కంటే ఎక్కువ ఉండకూడదు."
    }

    fun confirmUndoPaymentTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Undo Payment?"
        LedgerLanguage.HINDI -> "भुगतान वापस लें?"
        LedgerLanguage.TELUGU -> "చెల్లింపును రద్దు చేయాలా?"
    }

    fun undoPaymentExplanation(formattedAmount: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Undoing $formattedAmount restores the remaining Udhaar balance and customer total. All items and payment history remain safely preserved."
        LedgerLanguage.HINDI -> "$formattedAmount वापस लेने से उधार का शेष और ग्राहक का कुल बाकी फिर से जुड़ जाएगा। सभी सामान और इतिहास सुरक्षित रहेंगे।"
        LedgerLanguage.TELUGU -> "$formattedAmount రద్దు చేస్తే అప్పు మిగిలిన నిల్వ మరియు కస్టమర్ బ్యాలెన్స్ తిరిగి వస్తుంది. అన్ని వస్తువులు మరియు చెల్లింపు చరిత్ర భద్రంగా ఉంటాయి."
    }

    fun undoReasonOptionalLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Reason (Optional)"
        LedgerLanguage.HINDI -> "कारण (वैकल्पिक)"
        LedgerLanguage.TELUGU -> "కారణం (ఐచ్ఛికం)"
    }

    fun undoReasonPlaceholder(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "e.g. Marked paid by mistake"
        LedgerLanguage.HINDI -> "उदा. गलती से भुगतान दर्ज हो गया"
        LedgerLanguage.TELUGU -> "ఉదా. పొరపాటున చెల్లింపుగా గుర్తించాము"
    }

    // -------------------------------------------------------------------------
    // Feature 4: Light / Dark Appearance Settings (EN / HI / TE)
    // -------------------------------------------------------------------------

    fun appearanceTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Appearance"
        LedgerLanguage.HINDI -> "दिखावट (थीम)"
        LedgerLanguage.TELUGU -> "రూపం (థీమ్)"
    }

    fun appearanceSubtitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Choose Light or Dark theme for the ledger"
        LedgerLanguage.HINDI -> "खाते के लिए लाइट या डार्क थीम चुनें"
        LedgerLanguage.TELUGU -> "ఖాతా కోసం లైట్ లేదా డార్క్ థీమ్ ఎంచుకోండి"
    }

    fun lightThemeLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Light"
        LedgerLanguage.HINDI -> "लाइट"
        LedgerLanguage.TELUGU -> "లైట్"
    }

    fun darkThemeLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Dark"
        LedgerLanguage.HINDI -> "डार्क"
        LedgerLanguage.TELUGU -> "డార్క్"
    }

    // -------------------------------------------------------------------------
    // Feature 1: Offline Voice Packs Settings (EN / HI / TE)
    // -------------------------------------------------------------------------

    fun offlineVoicePacksTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Offline Voice Packs"
        LedgerLanguage.HINDI -> "ऑफ़लाइन वॉइस पैक"
        LedgerLanguage.TELUGU -> "ఆఫ్‌లైన్ వాయిస్ ప్యాక్స్"
    }

    fun offlineVoicePacksSubtitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Download once to use Speak in Airplane Mode with zero internet."
        LedgerLanguage.HINDI -> "बिना इंटरनेट या एयरप्लेन मोड में बोलकर लिखने के लिए एक बार डाउनलोड करें।"
        LedgerLanguage.TELUGU -> "ఇంటర్నెట్ లేకుండా లేదా ఎయిర్‌ప్లేన్ మోడ్‌లో మాట్లాడి రాయడానికి ఒక్కసారి డౌన్‌లోడ్ చేయండి."
    }

    fun downloadPackLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Download"
        LedgerLanguage.HINDI -> "डाउनलोड"
        LedgerLanguage.TELUGU -> "డౌన్‌లోడ్"
    }

    fun downloadingPackLabel(percent: Int, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Downloading $percent%"
        LedgerLanguage.HINDI -> "डाउनलोड $percent%"
        LedgerLanguage.TELUGU -> "డౌన్‌లోడ్ $percent%"
    }

    fun installedPackLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Installed"
        LedgerLanguage.HINDI -> "इंस्टॉल है"
        LedgerLanguage.TELUGU -> "ఇన్‌స్టాల్ అయింది"
    }

    fun removePackLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Remove"
        LedgerLanguage.HINDI -> "हटाएं"
        LedgerLanguage.TELUGU -> "తొలగించు"
    }

    fun retryPackLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Retry"
        LedgerLanguage.HINDI -> "पुनः प्रयास"
        LedgerLanguage.TELUGU -> "మళ్లీ ప్రయత్నం"
    }

    fun downloadVoicePackBannerAction(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Download Voice Pack"
        LedgerLanguage.HINDI -> "वॉइस पैक डाउनलोड करें"
        LedgerLanguage.TELUGU -> "వాయిస్ ప్యాక్ డౌన్‌లోడ్"
    }

    // -------------------------------------------------------------------------
    // Localized Action Feedback Banners (Edit / Udhaar Payment / Undo / Voice Packs)
    // -------------------------------------------------------------------------

    fun entryUpdatedBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Entry Updated ✓"
        LedgerLanguage.HINDI -> "एंट्री अपडेट हो गई ✓"
        LedgerLanguage.TELUGU -> "ఎంట్రీ నవీకరించబడింది ✓"
    }

    fun entryUpdatedBannerBody(formattedAmount: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Updated entry to $formattedAmount and recorded the change in Audit History."
        LedgerLanguage.HINDI -> "एंट्री $formattedAmount में अपडेट हो गई और बदलाव ऑडिट इतिहास में दर्ज किया गया।"
        LedgerLanguage.TELUGU -> "ఎంట్రీ $formattedAmount కు నవీకరించబడింది మరియు మార్పు ఆడిట్ చరిత్రలో నమోదైంది."
    }

    fun editSaveFailedBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Could Not Save Edit"
        LedgerLanguage.HINDI -> "बदलाव सेव नहीं हो सका"
        LedgerLanguage.TELUGU -> "మార్పును సేవ్ చేయలేకపోయాము"
    }

    fun editValidationFallbackBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Please check the amount, date, and description and try again."
        LedgerLanguage.HINDI -> "कृपया राशि, तारीख और विवरण जांचें और फिर प्रयास करें।"
        LedgerLanguage.TELUGU -> "దయచేసి మొత్తం, తేదీ మరియు వివరణను సరిచూసి మళ్లీ ప్రయత్నించండి."
    }

    fun paymentRecordedBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Payment Recorded ✓"
        LedgerLanguage.HINDI -> "भुगतान दर्ज हो गया ✓"
        LedgerLanguage.TELUGU -> "చెల్లింపు నమోదైంది ✓"
    }

    fun paymentRecordedBannerBody(formattedAmount: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Recorded $formattedAmount payment against Udhaar and updated customer balance."
        LedgerLanguage.HINDI -> "उधार के विरुद्ध $formattedAmount भुगतान दर्ज किया गया और ग्राहक का बैलेंस अपडेट हुआ।"
        LedgerLanguage.TELUGU -> "అప్పుపై $formattedAmount చెల్లింపు నమోదైంది మరియు కస్టమర్ బ్యాలెన్స్ నవీకరించబడింది."
    }

    fun paymentRejectedBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Payment Rejected"
        LedgerLanguage.HINDI -> "भुगतान अस्वीकृत"
        LedgerLanguage.TELUGU -> "చెల్లింపు తిరస్కరించబడింది"
    }

    fun paymentRejectedFallbackBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Could not record payment. Check the amount and try again."
        LedgerLanguage.HINDI -> "भुगतान दर्ज नहीं हो सका। राशि जांचें और फिर प्रयास करें।"
        LedgerLanguage.TELUGU -> "చెల్లింపు నమోదు చేయలేకపోయాము. మొత్తాన్ని సరిచూసి మళ్లీ ప్రయత్నించండి."
    }

    fun paymentUndoneBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Payment Undone"
        LedgerLanguage.HINDI -> "भुगतान वापस लिया गया"
        LedgerLanguage.TELUGU -> "చెల్లింపు రద్దు చేయబడింది"
    }

    fun paymentUndoneBannerBody(formattedAmount: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Reversed $formattedAmount payment and restored balances. Full history remains preserved."
        LedgerLanguage.HINDI -> "$formattedAmount भुगतान वापस लिया गया और बैलेंस बहाल किया गया। पूरा इतिहास सुरक्षित है।"
        LedgerLanguage.TELUGU -> "$formattedAmount చెల్లింపు రద్దు చేయబడింది మరియు బ్యాలెన్స్ పునరుద్ధరించబడింది. పూర్తి చరిత్ర భద్రంగా ఉంది."
    }

    fun paymentUndoFailedBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Could Not Undo Payment"
        LedgerLanguage.HINDI -> "भुगतान वापस नहीं लिया जा सका"
        LedgerLanguage.TELUGU -> "చెల్లింపును రద్దు చేయలేకపోయాము"
    }

    fun paymentUndoFailedFallbackBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Unable to undo this payment."
        LedgerLanguage.HINDI -> "इस भुगतान को वापस नहीं लिया जा सका।"
        LedgerLanguage.TELUGU -> "ఈ చెల్లింపును రద్దు చేయలేకపోయాము."
    }

    fun voicePackReadyBannerTitle(languageDisplayName: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "$languageDisplayName Offline Voice Ready ✓"
        LedgerLanguage.HINDI -> "$languageDisplayName ऑफ़लाइन वॉइस तैयार है ✓"
        LedgerLanguage.TELUGU -> "$languageDisplayName ఆఫ్‌లైన్ వాయిస్ సిద్ధంగా ఉంది ✓"
    }

    fun voicePackReadyBannerBody(languageNativeName: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "You can now use Speak in $languageNativeName completely offline, even in Airplane Mode."
        LedgerLanguage.HINDI -> "अब आप बिना इंटरनेट या एयरप्लेन मोड में भी $languageNativeName में बोलकर लिख सकते हैं।"
        LedgerLanguage.TELUGU -> "ఇప్పుడు మీరు ఇంటర్నెట్ లేకుండా లేదా ఎయిర్‌ప్లేన్ మోడ్‌లో కూడా $languageNativeName లో మాట్లాడి రాయవచ్చు."
    }

    fun voicePackDownloadFailedBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Voice Pack Download Failed"
        LedgerLanguage.HINDI -> "वॉइस पैक डाउनलोड विफल"
        LedgerLanguage.TELUGU -> "వాయిస్ ప్యాక్ డౌన్‌లోడ్ విఫలమైంది"
    }

    fun voicePackDownloadFailedFallbackBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Connect to the internet and try again."
        LedgerLanguage.HINDI -> "इंटरनेट से जुड़ें और फिर से प्रयास करें।"
        LedgerLanguage.TELUGU -> "ఇంటర్నెట్‌కు కనెక్ట్ చేసి మళ్లీ ప్రయత్నించండి."
    }

    fun voicePackRemoveFailedBannerTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Could Not Remove Voice Pack"
        LedgerLanguage.HINDI -> "वॉइस पैक हटाया नहीं जा सका"
        LedgerLanguage.TELUGU -> "వాయిస్ ప్యాక్ తొలగించలేకపోయాము"
    }

    fun voicePackRemoveFailedFallbackBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Unable to delete offline voice pack."
        LedgerLanguage.HINDI -> "ऑफ़लाइन वॉइस पैक हटाया नहीं जा सका।"
        LedgerLanguage.TELUGU -> "ఆఫ్‌లైన్ వాయిస్ ప్యాక్‌ను తొలగించలేకపోయాము."
    }
}
