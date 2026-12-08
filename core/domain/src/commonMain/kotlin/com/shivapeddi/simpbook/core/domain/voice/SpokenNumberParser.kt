package com.shivapeddi.simpbook.core.domain.voice

import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator

/**
 * Pure Kotlin Multiplatform deterministic spoken-number parser for Indian Kirana voice commands
 * across English, Hindi (Devanagari & Romanized Hinglish), and Telugu (Telugu script & Romanized).
 *
 * Offline STT engines such as Vosk emit spoken words ("five hundred", "पांच सौ", "ఐదు వందలు")
 * rather than Arabic numerals. This parser converts those spoken numbers into exact integer paise
 * (`Long`) with zero floating-point arithmetic.
 */
object SpokenNumberParser {

    private val CURRENCY_RUPEE_WORDS = setOf(
        "rupee", "rupees", "rs", "inr",
        "रुपया", "रुपये", "रुपए", "रुपयों", "रुपिया", "rupaye", "rupaiye", "rupay",
        "రూపాయి", "రూపాయలు", "రూపాయల", "రూపాయలకు", "rupayalu", "rupai"
    )

    private val CURRENCY_PAISE_WORDS = setOf(
        "paise", "paisa",
        "पैसे", "पैसा",
        "పైసలు", "పైసా", "పైసల", "paisalu"
    )

    private val CONNECTOR_WORDS = setOf(
        "and", "aur", "और", "మరియు"
    )

    private val HALF_WORDS = setOf(
        "half", "आधा", "aadha", "adha", "అర", "ara"
    )

    private val DEDH_WORDS = setOf("डेढ़", "डेढ़", "dedh") // 1.5
    private val DHAI_WORDS = setOf("ढाई", "अढ़ाई", "dhai", "adhai") // 2.5
    private val SADHE_WORDS = setOf("साढ़े", "साढ़े", "sadhe", "saadhe") // +0.5 before unit + scale

    private val UNITS_AND_TENS: Map<String, Long> = mapOf(
        // English
        "zero" to 0L, "oh" to 0L,
        "a" to 1L, "one" to 1L, "two" to 2L, "three" to 3L, "four" to 4L, "five" to 5L,
        "six" to 6L, "seven" to 7L, "eight" to 8L, "nine" to 9L, "ten" to 10L,
        "eleven" to 11L, "twelve" to 12L, "thirteen" to 13L, "fourteen" to 14L,
        "fifteen" to 15L, "sixteen" to 16L, "seventeen" to 17L, "eighteen" to 18L,
        "nineteen" to 19L, "twenty" to 20L, "thirty" to 30L, "forty" to 40L, "fourty" to 40L,
        "fifty" to 50L, "sixty" to 60L, "seventy" to 70L, "eighty" to 80L, "ninety" to 90L,

        // Hindi (Devanagari & Romanized)
        "शून्य" to 0L, "जीरो" to 0L,
        "एक" to 1L, "ek" to 1L,
        "दो" to 2L, "do" to 2L,
        "तीन" to 3L, "teen" to 3L, "tin" to 3L,
        "चार" to 4L, "chaar" to 4L, "char" to 4L,
        "पांच" to 5L, "पाँच" to 5L, "paanch" to 5L, "panch" to 5L,
        "छह" to 6L, "छः" to 6L, "छे" to 6L, "chhe" to 6L, "che" to 6L,
        "सात" to 7L, "saat" to 7L, "sat" to 7L,
        "आठ" to 8L, "aath" to 8L, "ath" to 8L,
        "नौ" to 9L, "nau" to 9L,
        "दस" to 10L, "das" to 10L,
        "ग्यारह" to 11L, "gyarah" to 11L,
        "बारह" to 12L, "barah" to 12L,
        "तेरह" to 13L, "terah" to 13L,
        "चौदह" to 14L, "chaudah" to 14L,
        "पंद्रह" to 15L, "पन्द्रह" to 15L, "pandrah" to 15L,
        "सोलह" to 16L, "solah" to 16L,
        "सत्रह" to 17L, "satrah" to 17L,
        "अठारह" to 18L, "atharah" to 18L,
        "उन्नीस" to 19L, "unnees" to 19L,
        "बीस" to 20L, "bees" to 20L, "bis" to 20L,
        "पच्चीस" to 25L, "पचीस" to 25L, "pachchees" to 25L, "pachis" to 25L,
        "तीस" to 30L, "tees" to 30L,
        "पैंतीस" to 35L, "paintees" to 35L, "paintis" to 35L,
        "चालीस" to 40L, "chaalis" to 40L, "chalis" to 40L,
        "पैंतालीस" to 45L, "paintalis" to 45L,
        "पचास" to 50L, "pachaas" to 50L, "pachas" to 50L,
        "पचपन" to 55L, "pachpan" to 55L,
        "साठ" to 60L, "saath" to 60L, "sath" to 60L,
        "पैंसठ" to 65L, "painsath" to 65L,
        "सत्तर" to 70L, "sattar" to 70L,
        "पचहत्तर" to 75L, "pachhattar" to 75L,
        "अस्सी" to 80L, "assi" to 80L,
        "पचासी" to 85L, "pachasi" to 85L,
        "नब्बे" to 90L, "नबे" to 90L, "nabbe" to 90L,
        "पचानवे" to 95L, "pachanve" to 95L,

        // Telugu (Telugu script & Romanized)
        "సున్నా" to 0L, "sunna" to 0L,
        "ఒక" to 1L, "ఒకటి" to 1L, "ఒక్క" to 1L, "oka" to 1L, "okati" to 1L,
        "రెండు" to 2L, "రెండూ" to 2L, "rendu" to 2L,
        "మూడు" to 3L, "moodu" to 3L, "mudu" to 3L,
        "నాలుగు" to 4L, "naalugu" to 4L, "nalugu" to 4L,
        "ఐదు" to 5L, "అయిదు" to 5L, "aidu" to 5L, "ayidu" to 5L,
        "ఆరు" to 6L, "aaru" to 6L, "aru" to 6L,
        "ఏడు" to 7L, "edu" to 7L, "yedu" to 7L,
        "ఎనిమిది" to 8L, "enimidi" to 8L,
        "తొమ్మిది" to 9L, "tommidi" to 9L,
        "పది" to 10L, "padi" to 10L,
        "పదకొండు" to 11L, "padakondu" to 11L,
        "పన్నెండు" to 12L, "pannendu" to 12L,
        "పదమూడు" to 13L, "padamoodu" to 13L,
        "పద్నాలుగు" to 14L, "padnalugu" to 14L,
        "పదిహేను" to 15L, "padihenu" to 15L,
        "పదహారు" to 16L, "padahaaru" to 16L,
        "పదిహేడు" to 17L, "padihedu" to 17L,
        "పద్దెనిమిది" to 18L, "paddenimidi" to 18L,
        "పందొమ్మిది" to 19L, "pandommidi" to 19L,
        "ఇరవై" to 20L, "iravai" to 20L,
        "ముప్పై" to 30L, "muppai" to 30L,
        "నలభై" to 40L, "nalabhai" to 40L,
        "యాభై" to 50L, "yaabhai" to 50L, "yabhai" to 50L,
        "అరవై" to 60L, "aravai" to 60L,
        "డెబ్బై" to 70L, "debbai" to 70L,
        "ఎనభై" to 80L, "enabhai" to 80L,
        "తొంభై" to 90L, "tombhai" to 90L
    )

    private val SCALES: Map<String, Long> = mapOf(
        // English
        "hundred" to 100L,
        "thousand" to 1_000L,
        "lakh" to 100_000L,
        "lakhs" to 100_000L,
        "lac" to 100_000L,
        "lacs" to 100_000L,

        // Hindi
        "सौ" to 100L, "sau" to 100L, "so" to 100L,
        "हज़ार" to 1_000L, "हजार" to 1_000L, "hazaar" to 1_000L, "hazar" to 1_000L,
        "लाख" to 100_000L, "laakh" to 100_000L,

        // Telugu
        "వంద" to 100L, "వందలు" to 100L, "వందల" to 100L, "నూరు" to 100L, "నూట" to 100L,
        "vanda" to 100L, "vandalu" to 100L, "vandala" to 100L, "noota" to 100L,
        "వెయ్యి" to 1_000L, "వేయి" to 1_000L, "వేలు" to 1_000L, "వేల" to 1_000L,
        "veyyi" to 1_000L, "velu" to 1_000L, "vela" to 1_000L,
        "లక్ష" to 100_000L, "లక్షలు" to 100_000L, "లక్షల" to 100_000L,
        "laksha" to 100_000L, "lakshalu" to 100_000L
    )

    /**
     * All vocabulary tokens that represent numbers or currency words so candidate name extraction
     * never mistakes a spoken amount for a customer name.
     */
    val ALL_NUMBER_AND_CURRENCY_WORDS: Set<String> = buildSet {
        addAll(UNITS_AND_TENS.keys)
        addAll(SCALES.keys)
        addAll(CURRENCY_RUPEE_WORDS)
        addAll(CURRENCY_PAISE_WORDS)
        addAll(DEDH_WORDS)
        addAll(DHAI_WORDS)
        addAll(SADHE_WORDS)
        addAll(HALF_WORDS)
    }

    /**
     * Converts Devanagari (`०-९`) and Telugu (`౦-౯`) digits to ASCII (`0-9`) so existing numeric
     * regexes work across all three scripts.
     */
    fun normalizeIndicDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0966'..'\u096F' -> sb.append(('0'.code + (ch.code - 0x0966)).toChar())
                in '\u0C66'..'\u0C6F' -> sb.append(('0'.code + (ch.code - 0x0C66)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Extracts a spoken rupee (+ optional paise) amount from a transcript using pure integer
     * arithmetic, returning exact integer paise (`Long`) or `null` if no valid number phrase exists.
     */
    fun extractAmountPaise(transcript: String): Long? {
        val normalized = normalizeIndicDigits(transcript).lowercase()
        val tokens = normalized
            .replace('-', ' ')
            .split(Regex("""[\s,।.?!]+"""))
            .filter { it.isNotBlank() }

        if (tokens.isEmpty()) return null

        var totalRupees = 0L
        var currentChunk = 0L
        var foundAnyNumber = false
        var pendingSadhe = false
        var paiseComponent = 0L
        var readingPaise = false

        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]

            if (token in CURRENCY_RUPEE_WORDS) {
                if (foundAnyNumber) {
                    totalRupees += currentChunk
                    currentChunk = 0L
                    readingPaise = true
                }
                i++
                continue
            }

            if (token in CURRENCY_PAISE_WORDS) {
                if (readingPaise && currentChunk in 1L..99L) {
                    paiseComponent = currentChunk
                    currentChunk = 0L
                }
                i++
                continue
            }

            if (token in DEDH_WORDS) {
                val nextScale = tokens.getOrNull(i + 1)?.let { SCALES[it] }
                if (nextScale != null) {
                    totalRupees += (nextScale * 3L) / 2L
                    foundAnyNumber = true
                    i += 2
                    continue
                }
            }

            if (token in DHAI_WORDS) {
                val nextScale = tokens.getOrNull(i + 1)?.let { SCALES[it] }
                if (nextScale != null) {
                    totalRupees += (nextScale * 5L) / 2L
                    foundAnyNumber = true
                    i += 2
                    continue
                }
            }

            if (token in SADHE_WORDS) {
                pendingSadhe = true
                i++
                continue
            }

            // Skip bare "a" unless immediately followed by a scale ("a hundred", "a thousand")
            if (token == "a") {
                val nextScale = tokens.getOrNull(i + 1)?.let { SCALES[it] }
                if (nextScale != null) {
                    currentChunk = 1L
                    foundAnyNumber = true
                }
                i++
                continue
            }

            val unitVal = UNITS_AND_TENS[token]
            if (unitVal != null) {
                if (readingPaise) {
                    currentChunk += unitVal
                } else {
                    currentChunk += unitVal
                    foundAnyNumber = true
                }
                i++
                continue
            }

            val scaleVal = SCALES[token]
            if (scaleVal != null && !readingPaise) {
                val base = if (currentChunk == 0L) 1L else currentChunk
                val scaled = if (pendingSadhe) {
                    pendingSadhe = false
                    (base * scaleVal) + (scaleVal / 2L)
                } else {
                    base * scaleVal
                }
                if (scaleVal >= 1_000L) {
                    totalRupees += scaled
                    currentChunk = 0L
                } else {
                    // Hundred stays in currentChunk so "two hundred thousand" or "five hundred fifty" works
                    currentChunk = scaled
                }
                foundAnyNumber = true
                i++
                continue
            }

            if (token in CONNECTOR_WORDS && foundAnyNumber) {
                i++
                continue
            }

            // Non-number word encountered
            if (foundAnyNumber && !readingPaise) {
                // Keep scanning only if we haven't finalized; finalize current number span
                totalRupees += currentChunk
                currentChunk = 0L
                // Check if a currency word follows shortly (e.g., "fifty paise"); otherwise break
                val hasPaiseAhead = tokens.drop(i + 1).any { it in CURRENCY_PAISE_WORDS }
                if (!hasPaiseAhead) {
                    break
                }
                readingPaise = true
            }
            pendingSadhe = false
            i++
        }

        if (!foundAnyNumber) return null
        if (!readingPaise) {
            totalRupees += currentChunk
        } else if (paiseComponent == 0L && currentChunk in 1L..99L) {
            // Only treat trailing number after "rupees" as paise if "paise" word appeared or <=99
            val hadPaiseWord = tokens.any { it in CURRENCY_PAISE_WORDS }
            if (hadPaiseWord) {
                paiseComponent = currentChunk
            }
        }

        if (totalRupees <= 0L && paiseComponent <= 0L) return null
        val totalPaise = (totalRupees * FinancialCalculator.PAISE_PER_RUPEE) + paiseComponent
        if (totalPaise > FinancialCalculator.MAX_SINGLE_TRANSACTION_PAISE) return null
        return totalPaise
    }
}
