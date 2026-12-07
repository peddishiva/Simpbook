package com.shivapeddi.simpbook.composeapp.ledger

/**
 * Centralized English, Hindi (हिंदी), and Telugu (తెలుగు) copy for Phase 3B-4 Cloud Authentication,
 * First-Time Ledger Binding Confirmation, Cloud Account Settings, and Sign-Out flows.
 */
object CloudAuthStrings {

    fun cloudAccountSectionTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Cloud Account & Sync"
        LedgerLanguage.HINDI -> "क्लाउड खाता और सिंक"
        LedgerLanguage.TELUGU -> "క్లౌడ్ ఖాతా & సింక్"
    }

    fun cloudAccountSectionSubtitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Sign in with email to securely link and sync your Bahi Khata."
        LedgerLanguage.HINDI -> "अपने बही खाते को सुरक्षित रूप से जोड़ने और सिंक करने के लिए ईमेल से साइन इन करें।"
        LedgerLanguage.TELUGU -> "మీ బహీ ఖాతాను సురక్షితంగా లింక్ చేసి సింక్ చేయడానికి ఇమెయిల్‌తో సైన్ ఇన్ చేయండి."
    }

    fun statusBadgeLabel(status: CloudAuthStatusKind, language: LedgerLanguage): String = when (status) {
        CloudAuthStatusKind.NOT_CONFIGURED -> when (language) {
            LedgerLanguage.ENGLISH -> "Not Configured"
            LedgerLanguage.HINDI -> "कॉन्फ़िगर नहीं"
            LedgerLanguage.TELUGU -> "కాన్ఫిగర్ కాలేదు"
        }
        CloudAuthStatusKind.SIGNED_OUT -> when (language) {
            LedgerLanguage.ENGLISH -> "Signed Out"
            LedgerLanguage.HINDI -> "साइन आउट"
            LedgerLanguage.TELUGU -> "సైన్ అవుట్"
        }
        CloudAuthStatusKind.AUTHENTICATED_UNVERIFIED -> when (language) {
            LedgerLanguage.ENGLISH -> "Verification Needed"
            LedgerLanguage.HINDI -> "सत्यापन आवश्यक"
            LedgerLanguage.TELUGU -> "ధృవీకరణ అవసరం"
        }
        CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION -> when (language) {
            LedgerLanguage.ENGLISH -> "Binding Confirmation Needed"
            LedgerLanguage.HINDI -> "खाता लिंक पुष्टि आवश्यक"
            LedgerLanguage.TELUGU -> "లింక్ నిర్ధారణ అవసరం"
        }
        CloudAuthStatusKind.BOUND_AND_READY -> when (language) {
            LedgerLanguage.ENGLISH -> "Signed In · Sync Ready"
            LedgerLanguage.HINDI -> "साइन इन · सिंक तैयार"
            LedgerLanguage.TELUGU -> "సైన్ ఇన్ · సింక్ సిద్ధం"
        }
        CloudAuthStatusKind.SESSION_EXPIRED -> when (language) {
            LedgerLanguage.ENGLISH -> "Session Expired"
            LedgerLanguage.HINDI -> "सत्र समाप्त"
            LedgerLanguage.TELUGU -> "సెషన్ గడువు ముగిసింది"
        }
        CloudAuthStatusKind.MERCHANT_MISMATCH -> when (language) {
            LedgerLanguage.ENGLISH -> "Merchant Mismatch"
            LedgerLanguage.HINDI -> "व्यापारी खाता असंगत"
            LedgerLanguage.TELUGU -> "వ్యాపారి ఖాతా సరిపోలలేదు"
        }
        CloudAuthStatusKind.MERCHANT_INACTIVE -> when (language) {
            LedgerLanguage.ENGLISH -> "Merchant Inactive"
            LedgerLanguage.HINDI -> "व्यापारी खाता निष्क्रिय"
            LedgerLanguage.TELUGU -> "వ్యాపారి ఖాతా నిష్క్రియంగా ఉంది"
        }
        CloudAuthStatusKind.AUTHORIZATION_FAILED -> when (language) {
            LedgerLanguage.ENGLISH -> "Permission Denied"
            LedgerLanguage.HINDI -> "अनुमति अस्वीकृत"
            LedgerLanguage.TELUGU -> "అనుమతి నిరాకరించబడింది"
        }
        CloudAuthStatusKind.SYNC_BLOCKED -> when (language) {
            LedgerLanguage.ENGLISH -> "Sync Blocked"
            LedgerLanguage.HINDI -> "सिंक अवरुद्ध"
            LedgerLanguage.TELUGU -> "సింక్ నిరోధించబడింది"
        }
    }

    fun syncAvailabilityLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Cloud Sync"
        LedgerLanguage.HINDI -> "क्लाउड सिंक"
        LedgerLanguage.TELUGU -> "క్లౌడ్ సింక్"
    }

    fun syncAvailabilityValue(state: CloudAccountUiState, language: LedgerLanguage): String = when {
        !state.isBackendConfigured -> when (language) {
            LedgerLanguage.ENGLISH -> "Unavailable (Local-only build)"
            LedgerLanguage.HINDI -> "उपलब्ध नहीं (केवल स्थानीय मोड)"
            LedgerLanguage.TELUGU -> "అందుబాటులో లేదు (లోకల్ మోడ్)"
        }
        state.isSyncBlocked -> when (language) {
            LedgerLanguage.ENGLISH -> "Blocked"
            LedgerLanguage.HINDI -> "अवरुद्ध"
            LedgerLanguage.TELUGU -> "నిరోధించబడింది"
        }
        state.isSyncAvailable -> when (language) {
            LedgerLanguage.ENGLISH -> "Available"
            LedgerLanguage.HINDI -> "उपलब्ध"
            LedgerLanguage.TELUGU -> "అందుబాటులో ఉంది"
        }
        state.statusKind == CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION -> when (language) {
            LedgerLanguage.ENGLISH -> "Awaiting ledger link confirmation"
            LedgerLanguage.HINDI -> "खाता लिंक पुष्टि की प्रतीक्षा"
            LedgerLanguage.TELUGU -> "ఖాతా లింక్ నిర్ధారణ కోసం వేచి ఉంది"
        }
        else -> when (language) {
            LedgerLanguage.ENGLISH -> "Unavailable (Sign in required)"
            LedgerLanguage.HINDI -> "उपलब्ध नहीं (साइन इन आवश्यक)"
            LedgerLanguage.TELUGU -> "అందుబాటులో లేదు (సైన్ ఇన్ అవసరం)"
        }
    }

    fun emailFieldLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Email"
        LedgerLanguage.HINDI -> "ईमेल"
        LedgerLanguage.TELUGU -> "ఇమెయిల్"
    }

    fun merchantBindingLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Merchant Binding"
        LedgerLanguage.HINDI -> "व्यापारी लिंक स्थिति"
        LedgerLanguage.TELUGU -> "వ్యాపారి లింక్ స్థితి"
    }

    fun merchantBindingValue(state: CloudAccountUiState, language: LedgerLanguage): String = when {
        state.statusKind == CloudAuthStatusKind.MERCHANT_MISMATCH -> when (language) {
            LedgerLanguage.ENGLISH -> "Linked to a different merchant"
            LedgerLanguage.HINDI -> "किसी अन्य व्यापारी से जुड़ा है"
            LedgerLanguage.TELUGU -> "వేరే వ్యాపారి ఖాతాకు లింక్ చేయబడింది"
        }
        state.isLedgerBound -> when (language) {
            LedgerLanguage.ENGLISH -> "Bound to this merchant ledger"
            LedgerLanguage.HINDI -> "इस व्यापारी खाते से जुड़ा है"
            LedgerLanguage.TELUGU -> "ఈ వ్యాపారి ఖాతాకు లింక్ చేయబడింది"
        }
        state.statusKind == CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION -> when (language) {
            LedgerLanguage.ENGLISH -> "Not yet bound (confirmation required)"
            LedgerLanguage.HINDI -> "अभी लिंक नहीं हुआ (पुष्टि आवश्यक)"
            LedgerLanguage.TELUGU -> "ఇంకా లింక్ కాలేదు (నిర్ధారణ అవసరం)"
        }
        else -> when (language) {
            LedgerLanguage.ENGLISH -> "Not yet bound"
            LedgerLanguage.HINDI -> "अभी लिंक नहीं हुआ"
            LedgerLanguage.TELUGU -> "ఇంకా లింక్ కాలేదు"
        }
    }

    fun lastSyncLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Last Successful Sync"
        LedgerLanguage.HINDI -> "अंतिम सफल सिंक"
        LedgerLanguage.TELUGU -> "చివరి విజయవంతమైన సింక్"
    }

    fun lastSyncNeverValue(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Not synced yet"
        LedgerLanguage.HINDI -> "अभी तक सिंक नहीं हुआ"
        LedgerLanguage.TELUGU -> "ఇంకా సింక్ కాలేదు"
    }

    fun signInWithEmailButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Sign In with Email"
        LedgerLanguage.HINDI -> "ईमेल से साइन इन करें"
        LedgerLanguage.TELUGU -> "ఇమెయిల్‌తో సైన్ ఇన్ చేయండి"
    }

    fun signInAgainButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Sign In Again"
        LedgerLanguage.HINDI -> "पुनः साइन इन करें"
        LedgerLanguage.TELUGU -> "మళ్లీ సైన్ ఇన్ చేయండి"
    }

    fun reviewBindingButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Review Ledger Binding"
        LedgerLanguage.HINDI -> "खाता लिंक की पुष्टि करें"
        LedgerLanguage.TELUGU -> "ఖాతా లింక్ నిర్ధారించండి"
    }

    fun verifyAccountButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Verify Account"
        LedgerLanguage.HINDI -> "खाता सत्यापित करें"
        LedgerLanguage.TELUGU -> "ఖాతాను ధృవీకరించండి"
    }

    fun verifyingAccountButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Verifying…"
        LedgerLanguage.HINDI -> "सत्यापन हो रहा है…"
        LedgerLanguage.TELUGU -> "ధృవీకరిస్తోంది…"
    }

    fun signOutButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Sign Out"
        LedgerLanguage.HINDI -> "साइन आउट"
        LedgerLanguage.TELUGU -> "సైన్ అవుట్"
    }

    fun signingOutButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Signing Out…"
        LedgerLanguage.HINDI -> "साइन आउट हो रहा है…"
        LedgerLanguage.TELUGU -> "సైన్ అవుట్ అవుతోంది…"
    }

    // ---- Email Sign-In Step ----

    fun emailSignInTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Sign In to Cloud Sync"
        LedgerLanguage.HINDI -> "क्लाउड सिंक में साइन इन करें"
        LedgerLanguage.TELUGU -> "క్లౌడ్ సింక్‌లో సైన్ ఇన్ చేయండి"
    }

    fun emailSignInSubtitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Enter your email address to receive a one-time 6-digit verification code."
        LedgerLanguage.HINDI -> "6 अंकों का वन-टाइम सत्यापन कोड प्राप्त करने के लिए अपना ईमेल पता दर्ज करें।"
        LedgerLanguage.TELUGU -> "6 అంకెల వన్-టైమ్ ధృవీకరణ కోడ్ పొందడానికి మీ ఇమెయిల్ చిరునామాను నమోదు చేయండి."
    }

    fun emailInputLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Merchant Email Address"
        LedgerLanguage.HINDI -> "व्यापारी ईमेल पता"
        LedgerLanguage.TELUGU -> "వ్యాపారి ఇమెయిల్ చిరునామా"
    }

    fun sendOtpButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Send 6-Digit Code"
        LedgerLanguage.HINDI -> "6 अंकों का कोड भेजें"
        LedgerLanguage.TELUGU -> "6 అంకెల కోడ్ పంపండి"
    }

    fun sendingOtpButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Sending Code…"
        LedgerLanguage.HINDI -> "कोड भेजा जा रहा है…"
        LedgerLanguage.TELUGU -> "కోడ్ పంపుతోంది…"
    }

    // ---- OTP Verification Step ----

    fun otpTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Enter 6-Digit Code"
        LedgerLanguage.HINDI -> "6 अंकों का कोड दर्ज करें"
        LedgerLanguage.TELUGU -> "6 అంకెల కోడ్ నమోదు చేయండి"
    }

    fun otpSubtitle(email: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "We sent a 6-digit verification code to $email."
        LedgerLanguage.HINDI -> "हमने $email पर 6 अंकों का सत्यापन कोड भेजा है।"
        LedgerLanguage.TELUGU -> "మేము $email కు 6 అంకెల ధృవీకరణ కోడ్ పంపాము."
    }

    fun otpInputLabel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "6-Digit Verification Code"
        LedgerLanguage.HINDI -> "6 अंकों का सत्यापन कोड"
        LedgerLanguage.TELUGU -> "6 అంకెల ధృవీకరణ కోడ్"
    }

    fun verifyOtpButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Verify Code"
        LedgerLanguage.HINDI -> "कोड सत्यापित करें"
        LedgerLanguage.TELUGU -> "కోడ్ ధృవీకరించండి"
    }

    fun verifyingOtpButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Verifying…"
        LedgerLanguage.HINDI -> "सत्यापित किया जा रहा है…"
        LedgerLanguage.TELUGU -> "ధృవీకరిస్తోంది…"
    }

    fun resendOtpButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Resend Code"
        LedgerLanguage.HINDI -> "कोड पुनः भेजें"
        LedgerLanguage.TELUGU -> "కోడ్ మళ్లీ పంపండి"
    }

    fun changeEmailButton(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Change Email"
        LedgerLanguage.HINDI -> "ईमेल बदलें"
        LedgerLanguage.TELUGU -> "ఇమెయిల్ మార్చండి"
    }

    // ---- First-Time Ledger Binding Confirmation ----

    fun bindConfirmTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Link Local Ledger to Cloud?"
        LedgerLanguage.HINDI -> "स्थानीय खाते को क्लाउड से जोड़ें?"
        LedgerLanguage.TELUGU -> "లోకల్ ఖాతాను క్లౌడ్‌కు లింక్ చేయాలా?"
    }

    fun bindConfirmSubtitle(email: String, language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Signed in as $email"
        LedgerLanguage.HINDI -> "$email के रूप में साइन इन"
        LedgerLanguage.TELUGU -> "$email గా సైన్ ఇన్ అయ్యారు"
    }

    fun bindConfirmBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "Confirming will permanently associate this device's local Bahi Khata with this cloud merchant account for backup and synchronization."
        LedgerLanguage.HINDI ->
            "पुष्टि करने पर इस डिवाइस का स्थानीय बही खाता बैकअप और सिंक के लिए इस क्लाउड व्यापारी खाते से स्थायी रूप से जुड़ जाएगा।"
        LedgerLanguage.TELUGU ->
            "నిర్ధారిస్తే, ఈ పరికరంలోని లోకల్ బహీ ఖాతా బ్యాకప్ మరియు సింక్ కోసం ఈ క్లౌడ్ వ్యాపారి ఖాతాకు శాశ్వతంగా లింక్ చేయబడుతుంది."
    }

    fun bindConsequenceOwnership(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "Future cloud sync on this ledger will only allow this same merchant account. Other merchant accounts will be blocked to protect your records."
        LedgerLanguage.HINDI ->
            "भविष्य में इस बही खाते का सिंक केवल इसी व्यापारी खाते से होगा। रिकॉर्ड की सुरक्षा के लिए अन्य खातों को अवरुद्ध किया जाएगा।"
        LedgerLanguage.TELUGU ->
            "భవిష్యత్తులో ఈ ఖాతా సింక్ ఈ వ్యాపారి ఖాతాకు మాత్రమే అనుమతించబడుతుంది. మీ రికార్డుల రక్షణ కోసం ఇతర ఖాతాలు నిరోధించబడతాయి."
    }

    fun bindConsequenceCancel(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "If you cancel, nothing is linked and all local financial entries remain safely offline and unchanged."
        LedgerLanguage.HINDI ->
            "रद्द करने पर कोई लिंक नहीं होगा और सभी स्थानीय वित्तीय प्रविष्टियाँ सुरक्षित व अपरिवर्तित रहेंगी।"
        LedgerLanguage.TELUGU ->
            "మీరు రద్దు చేస్తే, ఏదీ లింక్ చేయబడదు మరియు మీ అన్ని లోకల్ ఆర్థిక ఎంట్రీలు ఆఫ్‌లైన్‌లో సురక్షితంగా మారకుండా ఉంటాయి."
    }

    fun bindConfirmAction(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Confirm & Link Ledger"
        LedgerLanguage.HINDI -> "पुष्टि करें और लिंक करें"
        LedgerLanguage.TELUGU -> "నిర్ధారించి లింక్ చేయండి"
    }

    fun bindConfirmingAction(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Linking Ledger…"
        LedgerLanguage.HINDI -> "खाता लिंक हो रहा है…"
        LedgerLanguage.TELUGU -> "ఖాతా లింక్ అవుతోంది…"
    }

    fun cancelAction(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Cancel"
        LedgerLanguage.HINDI -> "रद्द करें"
        LedgerLanguage.TELUGU -> "రద్దు చేయండి"
    }

    // ---- Sign-Out Confirmation ----

    fun signOutConfirmTitle(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Sign Out of Cloud Sync?"
        LedgerLanguage.HINDI -> "क्लाउड सिंक से साइन आउट करें?"
        LedgerLanguage.TELUGU -> "క్లౌడ్ సింక్ నుండి సైన్ అవుట్ చేయాలా?"
    }

    fun signOutConfirmBody(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH ->
            "This clears your cloud session tokens on this device. All local accounts, transactions, audit history, and pending sync items stay safely saved and available offline."
        LedgerLanguage.HINDI ->
            "यह इस डिवाइस से क्लाउड सत्र टोकन हटा देगा। सभी स्थानीय खाते, लेनदेन, ऑडिट इतिहास और लंबित सिंक रिकॉर्ड ऑफ़लाइन सुरक्षित रहेंगे।"
        LedgerLanguage.TELUGU ->
            "ఇది ఈ పరికరంలోని క్లౌడ్ సెషన్ టోకెన్‌లను తొలగిస్తుంది. మీ అన్ని లోకల్ ఖాతాలు, లావాదేవీలు, ఆడిట్ చరిత్ర మరియు పెండింగ్ సింక్ రికార్డులు ఆఫ్‌లైన్‌లో సురక్షితంగా ఉంటాయి."
    }

    fun signOutConfirmAction(language: LedgerLanguage): String = when (language) {
        LedgerLanguage.ENGLISH -> "Sign Out"
        LedgerLanguage.HINDI -> "साइन आउट करें"
        LedgerLanguage.TELUGU -> "సైన్ అవుట్ చేయండి"
    }

    // ---- Contextual Warnings & Notice Feedback ----

    fun statusWarningText(status: CloudAuthStatusKind, language: LedgerLanguage): String? = when (status) {
        CloudAuthStatusKind.NOT_CONFIGURED -> when (language) {
            LedgerLanguage.ENGLISH -> "Cloud backend is not configured in this build. Your ledger continues working fully offline."
            LedgerLanguage.HINDI -> "इस बिल्ड में क्लाउड बैकएंड कॉन्फ़िगर नहीं है। आपका बही खाता पूरी तरह ऑफ़लाइन काम करता रहेगा।"
            LedgerLanguage.TELUGU -> "ఈ బిల్డ్‌లో క్లౌడ్ బ్యాకెండ్ కాన్ఫిగర్ చేయబడలేదు. మీ ఖాతా పూర్తిగా ఆఫ్‌లైన్‌లో పనిచేస్తుంది."
        }
        CloudAuthStatusKind.SESSION_EXPIRED -> when (language) {
            LedgerLanguage.ENGLISH -> "Your cloud session has expired. Sign in again to resume cloud sync; local ledger data is safe."
            LedgerLanguage.HINDI -> "आपका क्लाउड सत्र समाप्त हो गया है। सिंक जारी रखने के लिए पुनः साइन इन करें; स्थानीय डेटा सुरक्षित है।"
            LedgerLanguage.TELUGU -> "మీ క్లౌడ్ సెషన్ గడువు ముగిసింది. సింక్ కొనసాగించడానికి మళ్లీ సైన్ ఇన్ చేయండి; లోకల్ డేటా సురక్షితం."
        }
        CloudAuthStatusKind.MERCHANT_MISMATCH -> when (language) {
            LedgerLanguage.ENGLISH -> "This local ledger is already linked to a different merchant account. Cloud sync is blocked and your local records remain untouched. Sign out and sign in with the original merchant email."
            LedgerLanguage.HINDI -> "यह स्थानीय बही खाता पहले से किसी अन्य व्यापारी खाते से जुड़ा है। क्लाउड सिंक अवरुद्ध है और स्थानीय रिकॉर्ड सुरक्षित हैं। कृपया मूल व्यापारी ईमेल से साइन इन करें।"
            LedgerLanguage.TELUGU -> "ఈ లోకల్ ఖాతా ఇప్పటికే వేరే వ్యాపారి ఖాతాకు లింక్ చేయబడింది. క్లౌడ్ సింక్ నిరోధించబడింది మరియు మీ లోకల్ రికార్డులు సురక్షితంగా ఉన్నాయి. దయచేసి అసలు వ్యాపారి ఇమెయిల్‌తో సైన్ ఇన్ చేయండి."
        }
        CloudAuthStatusKind.MERCHANT_INACTIVE -> when (language) {
            LedgerLanguage.ENGLISH -> "This merchant account is not active on the cloud server. Cloud sync is paused; all local records remain safe offline."
            LedgerLanguage.HINDI -> "यह व्यापारी खाता क्लाउड सर्वर पर सक्रिय नहीं है। क्लाउड सिंक रुका हुआ है; सभी स्थानीय रिकॉर्ड सुरक्षित हैं।"
            LedgerLanguage.TELUGU -> "ఈ వ్యాపారి ఖాతా క్లౌడ్ సర్వర్‌లో యాక్టివ్‌గా లేదు. క్లౌడ్ సింక్ నిలిపివేయబడింది; అన్ని లోకల్ రికార్డులు ఆఫ్‌లైన్‌లో సురక్షితం."
        }
        CloudAuthStatusKind.AUTHORIZATION_FAILED -> when (language) {
            LedgerLanguage.ENGLISH -> "Cloud server denied permission for this request. Local records are preserved safely offline."
            LedgerLanguage.HINDI -> "क्लाउड सर्वर ने इस अनुरोध की अनुमति अस्वीकार कर दी। स्थानीय रिकॉर्ड सुरक्षित हैं।"
            LedgerLanguage.TELUGU -> "క్లౌడ్ సర్వర్ ఈ అభ్యర్థనకు అనుమతి నిరాకరించింది. లోకల్ రికార్డులు ఆఫ్‌లైన్‌లో సురక్షితంగా ఉన్నాయి."
        }
        CloudAuthStatusKind.SYNC_BLOCKED -> when (language) {
            LedgerLanguage.ENGLISH -> "Cloud sync is currently blocked to protect your ledger data. Local records remain available offline."
            LedgerLanguage.HINDI -> "आपके खाते के डेटा की सुरक्षा के लिए क्लाउड सिंक अभी अवरुद्ध है। स्थानीय रिकॉर्ड ऑफ़लाइन उपलब्ध हैं।"
            LedgerLanguage.TELUGU -> "మీ ఖాతా డేటా రక్షణ కోసం క్లౌడ్ సింక్ ప్రస్తుతం నిరోధించబడింది. లోకల్ రికార్డులు ఆఫ్‌లైన్‌లో అందుబాటులో ఉన్నాయి."
        }
        CloudAuthStatusKind.AWAITING_BIND_CONFIRMATION -> when (language) {
            LedgerLanguage.ENGLISH -> "Review and confirm first-time ledger binding before cloud sync can begin."
            LedgerLanguage.HINDI -> "क्लाउड सिंक शुरू करने से पहले पहली बार खाता लिंक की पुष्टि करें।"
            LedgerLanguage.TELUGU -> "క్లౌడ్ సింక్ ప్రారంభించే ముందు మొదటిసారి ఖాతా లింక్‌ను సమీక్షించి నిర్ధారించండి."
        }
        CloudAuthStatusKind.AUTHENTICATED_UNVERIFIED -> when (language) {
            LedgerLanguage.ENGLISH -> "Cloud session restored on this device. Verify your account online to enable sync."
            LedgerLanguage.HINDI -> "इस डिवाइस पर क्लाउड सत्र बहाल हुआ है। सिंक सक्षम करने के लिए ऑनलाइन सत्यापन करें।"
            LedgerLanguage.TELUGU -> "ఈ పరికరంలో క్లౌడ్ సెషన్ పునరుద్ధరించబడింది. సింక్ ప్రారంభించడానికి ఆన్‌లైన్‌లో ధృవీకరించండి."
        }
        else -> null
    }

    fun noticeMessage(
        kind: CloudAuthNoticeKind,
        language: LedgerLanguage,
        fallbackDetail: String? = null
    ): String? = when (kind) {
        CloudAuthNoticeKind.NONE -> null
        CloudAuthNoticeKind.OTP_SENT -> when (language) {
            LedgerLanguage.ENGLISH -> "Verification code sent. Check your inbox for the 6-digit code."
            LedgerLanguage.HINDI -> "सत्यापन कोड भेज दिया गया है। 6 अंकों के कोड के लिए अपना इनबॉक्स जांचें।"
            LedgerLanguage.TELUGU -> "ధృవీకరణ కోడ్ పంపబడింది. 6 అంకెల కోడ్ కోసం మీ ఇన్‌బాక్స్‌ను తనిఖీ చేయండి."
        }
        CloudAuthNoticeKind.LEDGER_BOUND -> when (language) {
            LedgerLanguage.ENGLISH -> "Local ledger linked to your cloud merchant account. Cloud sync is now available."
            LedgerLanguage.HINDI -> "स्थानीय बही खाता आपके क्लाउड व्यापारी खाते से जुड़ गया है। अब क्लाउड सिंक उपलब्ध है।"
            LedgerLanguage.TELUGU -> "లోకల్ ఖాతా మీ క్లౌడ్ వ్యాపారి ఖాతాకు లింక్ చేయబడింది. ఇప్పుడు క్లౌడ్ సింక్ అందుబాటులో ఉంది."
        }
        CloudAuthNoticeKind.SIGN_OUT_COMPLETED -> when (language) {
            LedgerLanguage.ENGLISH -> "Signed out of cloud sync. All local ledger records remain available offline."
            LedgerLanguage.HINDI -> "क्लाउड सिंक से साइन आउट हो गया। सभी स्थानीय बही खाता रिकॉर्ड ऑफ़लाइन सुरक्षित हैं।"
            LedgerLanguage.TELUGU -> "క్లౌడ్ సింక్ నుండి సైన్ అవుట్ అయ్యారు. అన్ని లోకల్ ఖాతా రికార్డులు ఆఫ్‌లైన్‌లో అందుబాటులో ఉంటాయి."
        }
        CloudAuthNoticeKind.INVALID_EMAIL -> when (language) {
            LedgerLanguage.ENGLISH -> "Please enter a valid email address."
            LedgerLanguage.HINDI -> "कृपया एक मान्य ईमेल पता दर्ज करें।"
            LedgerLanguage.TELUGU -> "దయచేసి సరైన ఇమెయిల్ చిరునామాను నమోదు చేయండి."
        }
        CloudAuthNoticeKind.INVALID_OR_EXPIRED_OTP -> when (language) {
            LedgerLanguage.ENGLISH -> "Enter a valid 6-digit code. If the code expired, request a new one."
            LedgerLanguage.HINDI -> "कृपया मान्य 6 अंकों का कोड दर्ज करें। यदि कोड समाप्त हो गया है, तो नया कोड मंगवाएँ।"
            LedgerLanguage.TELUGU -> "సరైన 6 అంకెల కోడ్ నమోదు చేయండి. కోడ్ గడువు ముగిసినట్లయితే కొత్త కోడ్ పొందండి."
        }
        CloudAuthNoticeKind.OFFLINE_NETWORK -> when (language) {
            LedgerLanguage.ENGLISH -> "Network unavailable. Check your internet connection and try again; local data is safe offline."
            LedgerLanguage.HINDI -> "नेटवर्क उपलब्ध नहीं है। इंटरनेट कनेक्शन जांचें और पुनः प्रयास करें; स्थानीय डेटा सुरक्षित है।"
            LedgerLanguage.TELUGU -> "నెట్‌వర్క్ అందుబాటులో లేదు. ఇంటర్నెట్ కనెక్షన్ తనిఖీ చేసి మళ్లీ ప్రయత్నించండి; లోకల్ డేటా సురక్షితం."
        }
        CloudAuthNoticeKind.SESSION_EXPIRED -> statusWarningText(CloudAuthStatusKind.SESSION_EXPIRED, language)
        CloudAuthNoticeKind.MERCHANT_MISMATCH -> statusWarningText(CloudAuthStatusKind.MERCHANT_MISMATCH, language)
        CloudAuthNoticeKind.MERCHANT_INACTIVE -> statusWarningText(CloudAuthStatusKind.MERCHANT_INACTIVE, language)
        CloudAuthNoticeKind.AUTHORIZATION_FAILED -> statusWarningText(CloudAuthStatusKind.AUTHORIZATION_FAILED, language)
        CloudAuthNoticeKind.NOT_CONFIGURED -> statusWarningText(CloudAuthStatusKind.NOT_CONFIGURED, language)
        CloudAuthNoticeKind.GENERIC_ERROR -> fallbackDetail?.takeIf { it.isNotBlank() } ?: when (language) {
            LedgerLanguage.ENGLISH -> "Authentication could not be completed. Please try again."
            LedgerLanguage.HINDI -> "प्रमाणीकरण पूरा नहीं हो सका। कृपया पुनः प्रयास करें।"
            LedgerLanguage.TELUGU -> "ధృవీకరణ పూర్తి కాలేదు. దయచేసి మళ్లీ ప్రయత్నించండి."
        }
    }
}
