package com.shivapeddi.simpbook.composeapp.ledger

import com.shivapeddi.simpbook.core.domain.finance.FinancialCalculator

/**
 * Result of parsing a transaction's stored `itemDescription` into a structured title,
 * collapsed single-line summary, and individual product line items.
 */
data class ParsedTransactionItems(
    val categoryTitle: String,
    val collapsedDescription: String,
    val items: List<TransactionLineItem>
)

/**
 * Pure Kotlin Multiplatform parser, formatter, search matcher, and integer-paise helper
 * for Simpbook's ruled ledger transactions.
 *
 * Supports:
 * 1. Structured multi-line itemized descriptions (e.g., 20–30+ items):
 *    ```
 *    Groceries
 *    1. Sugar — 1 kg — ₹40
 *    2. Dal — 2 kg — ₹73
 *    ```
 * 2. Legacy free-text descriptions stored in Room (e.g., "Aashirvaad Atta 10kg & Toor Dal 2kg"
 *    or "Sunflower Oil 2L, Sugar 2kg, Tea Powder").
 * 3. Plain single-line payment notes (e.g., "Cash Jama at shop counter").
 */
object TransactionItemParser {

    private val NUMBERED_LINE_REGEX = Regex("^\\s*\\d+[.)]\\s*(.+)$")
    private val QUANTITY_TRAIL_REGEX = Regex(
        pattern = "^(.*?)\\s+(\\d+(?:\\.\\d+)?\\s*(?:kg|kgs|g|gm|gms|grams|l|ltr|litre|litres|ml|pcs|pc|pack|packs|pkt|pkts|bag|bags|box|boxes|carton|cartons|bottle|bottles|dozen|unit|units)(?:\\s*\\([^)]*\\))?)\\s*$",
        option = RegexOption.IGNORE_CASE
    )
    private val PRICE_TOKEN_REGEX = Regex("^₹?\\s*([\\d,]+(?:\\.\\d{1,2})?)$")

    fun parse(rawDescription: String): ParsedTransactionItems {
        val trimmed = rawDescription.trim()
        if (trimmed.isEmpty()) {
            return ParsedTransactionItems(
                categoryTitle = "Ledger Entry",
                collapsedDescription = "Ledger Entry",
                items = emptyList()
            )
        }

        val lines = trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() }

        // Case 1: Structured multi-line itemized record (with numbered lines or em-dash lines)
        val numberedLines = lines.mapNotNull { line -> NUMBERED_LINE_REGEX.matchEntire(line)?.groupValues?.get(1) }
        if (numberedLines.isNotEmpty()) {
            val firstLineIsNumbered = NUMBERED_LINE_REGEX.matches(lines.first())
            val title = if (!firstLineIsNumbered) lines.first() else "Items"
            val parsedItems = numberedLines.mapIndexed { idx, content ->
                parseStructuredLine(idx + 1, content)
            }
            val collapsed = buildCollapsedSummary(title, parsedItems)
            return ParsedTransactionItems(
                categoryTitle = title,
                collapsedDescription = collapsed,
                items = parsedItems
            )
        }

        // Case 2: Pipe-delimited single line (e.g. "Groceries | Sugar — 1 kg — ₹40 | Dal — 2 kg — ₹73")
        if (trimmed.contains(" | ")) {
            val segments = trimmed.split(" | ").map { it.trim() }.filter { it.isNotEmpty() }
            if (segments.size >= 2) {
                val firstLooksLikeItem = segments.first().contains("—") || segments.first().contains(" - ")
                val title = if (firstLooksLikeItem) "Items" else segments.first()
                val itemSegments = if (firstLooksLikeItem) segments else segments.drop(1)
                val parsedItems = itemSegments.mapIndexed { idx, seg ->
                    val cleaned = NUMBERED_LINE_REGEX.matchEntire(seg)?.groupValues?.get(1) ?: seg
                    parseStructuredLine(idx + 1, cleaned)
                }
                return ParsedTransactionItems(
                    categoryTitle = title,
                    collapsedDescription = buildCollapsedSummary(title, parsedItems),
                    items = parsedItems
                )
            }
        }

        // Case 3: Comma or ampersand separated grocery items (from existing Room entries or voice commands)
        val commaOrAmpParts = splitLegacyItemList(trimmed)
        if (commaOrAmpParts.size >= 2) {
            val parsedItems = commaOrAmpParts.mapIndexed { idx, part ->
                parseFreeformItem(idx + 1, part)
            }
            val title = if (parsedItems.size <= 2) {
                parsedItems.joinToString(" & ") { it.name }
            } else {
                "Groceries"
            }
            val collapsed = if (parsedItems.size > 1) {
                "$title · ${parsedItems.size} items"
            } else {
                trimmed
            }
            return ParsedTransactionItems(
                categoryTitle = title,
                collapsedDescription = collapsed,
                items = parsedItems
            )
        }

        // Case 4: Single item with quantity (e.g., "Sona Masoori Rice 5 Bags (25kg each)")
        val singleQuantityMatch = QUANTITY_TRAIL_REGEX.matchEntire(trimmed)
        if (singleQuantityMatch != null) {
            val name = singleQuantityMatch.groupValues[1].trim()
            val qty = normalizeQuantitySpacing(singleQuantityMatch.groupValues[2].trim())
            if (name.isNotEmpty()) {
                val singleItem = TransactionLineItem(
                    index = 1,
                    name = name,
                    quantity = qty
                )
                return ParsedTransactionItems(
                    categoryTitle = name,
                    collapsedDescription = "$name · $qty",
                    items = listOf(singleItem)
                )
            }
        }

        // Case 5: Plain single-line note (e.g., "Cash Jama at shop counter")
        return ParsedTransactionItems(
            categoryTitle = trimmed,
            collapsedDescription = trimmed,
            items = emptyList()
        )
    }

    /**
     * Serializes a title + structured list of [DraftLineItem] into the lossless multi-line string
     * stored in `LedgerTransaction.itemDescription`.
     */
    fun serializeItemizedDescription(
        categoryTitle: String,
        draftItems: List<DraftLineItem>
    ): String {
        val validItems = draftItems.filter { it.name.trim().isNotEmpty() }
        val cleanTitle = categoryTitle.trim().ifEmpty {
            if (validItems.size > 1) "Groceries" else validItems.firstOrNull()?.name?.trim().orEmpty()
        }
        if (validItems.isEmpty()) return cleanTitle

        return buildString {
            append(cleanTitle)
            validItems.forEachIndexed { idx, item ->
                append("\n")
                append("${idx + 1}. ${item.name.trim()}")
                val qty = item.quantity.trim()
                if (qty.isNotEmpty()) {
                    append(" — $qty")
                }
                val paise = parseRupeesToPaisePure(item.priceRupeesInput)
                if (paise != null && paise > 0L) {
                    append(" — ${formatPaiseToInrPure(paise)}")
                }
            }
        }
    }

    /**
     * Evaluates whether a [TransactionRecordUi] matches a merchant's per-page search query.
     * Supports date ("02 Dec"), amount ("₹599", "599"), description ("Groceries"),
     * individual product names ("Sugar"), product quantities ("2 kg", "1 litre"),
     * transaction type, and voice transcript.
     */
    fun matchesSearch(record: TransactionRecordUi, rawQuery: String): Boolean {
        val query = rawQuery.trim()
        if (query.isEmpty()) return true
        val lower = query.lowercase()
        val normalizedNumericQuery = lower.replace("₹", "").replace(",", "").trim()

        if (record.formattedDate.lowercase().contains(lower)) return true
        if (record.formattedAmount.lowercase().contains(lower)) return true
        if (normalizedNumericQuery.isNotEmpty()) {
            val plainAmount = record.formattedAmount.replace("₹", "").replace(",", "").lowercase()
            if (plainAmount.contains(normalizedNumericQuery)) return true
        }
        if (record.categoryTitle.lowercase().contains(lower)) return true
        if (record.collapsedDescription.lowercase().contains(lower)) return true
        if (record.rawDescription.lowercase().contains(lower)) return true
        if (record.typeShortLabel.lowercase().contains(lower)) return true
        if (record.typeFullLabel.lowercase().contains(lower)) return true
        if (record.voiceTranscript?.lowercase()?.contains(lower) == true) return true
        if (record.correctionReason?.lowercase()?.contains(lower) == true) return true

        return record.items.any { itemMatchesQuery(it, lower, normalizedNumericQuery) }
    }

    fun matchingItems(record: TransactionRecordUi, rawQuery: String): List<TransactionLineItem> {
        val query = rawQuery.trim()
        if (query.isEmpty()) return emptyList()
        val lower = query.lowercase()
        val normalizedNumericQuery = lower.replace("₹", "").replace(",", "").trim()
        return record.items.filter { itemMatchesQuery(it, lower, normalizedNumericQuery) }
    }

    fun itemMatchesQuery(
        item: TransactionLineItem,
        lowerQuery: String,
        normalizedNumericQuery: String = lowerQuery.replace("₹", "").replace(",", "").trim()
    ): Boolean {
        if (lowerQuery.isEmpty()) return false
        if (item.name.lowercase().contains(lowerQuery)) return true
        if (item.quantity.lowercase().contains(lowerQuery)) return true
        val formattedPrice = item.formattedPrice?.lowercase()
        if (formattedPrice != null) {
            if (formattedPrice.contains(lowerQuery)) return true
            if (normalizedNumericQuery.isNotEmpty() &&
                formattedPrice.replace("₹", "").replace(",", "").contains(normalizedNumericQuery)
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Delegates to shared `:core:domain` [FinancialCalculator.parseRupeesToPaise]
     * so `:composeApp` and `:app` share one deterministic integer-paise parser.
     */
    fun parseRupeesToPaisePure(input: String): Long? =
        FinancialCalculator.parseRupeesToPaise(input)

    /**
     * Delegates to shared `:core:domain` [FinancialCalculator.formatPaiseToInr]
     * so `:composeApp` and `:app` share one Indian numbering INR formatter.
     */
    fun formatPaiseToInrPure(paise: Long, includeSymbol: Boolean = true): String =
        FinancialCalculator.formatPaiseToInr(paise = paise, includeSymbol = includeSymbol)

    private fun parseStructuredLine(index: Int, rawLine: String): TransactionLineItem {
        val delimiter = when {
            rawLine.contains("—") -> "—"
            rawLine.contains("–") -> "–"
            rawLine.contains(" - ") -> " - "
            else -> null
        }
        if (delimiter != null) {
            val parts = rawLine.split(delimiter).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 3) {
                val priceStr = parts.last()
                val paise = parsePriceToken(priceStr)
                val qty = parts.drop(1).dropLast(1).joinToString(" ")
                return TransactionLineItem(
                    index = index,
                    name = parts.first(),
                    quantity = qty,
                    pricePaise = paise,
                    formattedPrice = paise?.let { formatPaiseToInrPure(it) } ?: priceStr.takeIf { it.startsWith("₹") }
                )
            } else if (parts.size == 2) {
                val second = parts[1]
                val paise = parsePriceToken(second)
                return if (paise != null) {
                    val splitNameQty = parseFreeformItem(index, parts[0])
                    splitNameQty.copy(
                        pricePaise = paise,
                        formattedPrice = formatPaiseToInrPure(paise)
                    )
                } else {
                    TransactionLineItem(
                        index = index,
                        name = parts[0],
                        quantity = second
                    )
                }
            }
        }
        return parseFreeformItem(index, rawLine)
    }

    private fun parseFreeformItem(index: Int, segment: String): TransactionLineItem {
        val cleaned = segment.trim()
        val match = QUANTITY_TRAIL_REGEX.matchEntire(cleaned)
        return if (match != null && match.groupValues[1].trim().isNotEmpty()) {
            TransactionLineItem(
                index = index,
                name = match.groupValues[1].trim(),
                quantity = normalizeQuantitySpacing(match.groupValues[2].trim())
            )
        } else {
            TransactionLineItem(
                index = index,
                name = cleaned
            )
        }
    }

    private fun splitLegacyItemList(text: String): List<String> {
        if (text.contains("Cash", ignoreCase = true) ||
            text.contains("UPI", ignoreCase = true) ||
            text.contains("Payment", ignoreCase = true) ||
            text.contains("Jama", ignoreCase = true)
        ) {
            return emptyList()
        }
        val parts = text
            .split(Regex("\\s*,\\s*|\\s+&\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return if (parts.size >= 2) parts else emptyList()
    }

    private fun parsePriceToken(token: String): Long? {
        val cleaned = token.trim()
        if (!cleaned.startsWith("₹") && !PRICE_TOKEN_REGEX.matches(cleaned)) return null
        val hasCurrencyOrPureNumber = cleaned.startsWith("₹") || cleaned.all { it.isDigit() || it == '.' || it == ',' }
        if (!hasCurrencyOrPureNumber) return null
        return parseRupeesToPaisePure(cleaned)
    }

    private fun normalizeQuantitySpacing(raw: String): String {
        return raw.replace(Regex("^(\\d+(?:\\.\\d+)?)([a-zA-Z]+)"), "$1 $2")
    }

    private fun buildCollapsedSummary(title: String, items: List<TransactionLineItem>): String {
        if (items.isEmpty()) return title
        val suffix = if (items.size == 1) "1 item" else "${items.size} items"
        return "$title · $suffix"
    }
}
