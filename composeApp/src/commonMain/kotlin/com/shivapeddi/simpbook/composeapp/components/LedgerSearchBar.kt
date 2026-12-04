package com.shivapeddi.simpbook.composeapp.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shivapeddi.simpbook.composeapp.design.SimpbookDesign
import com.shivapeddi.simpbook.composeapp.design.SimpbookIcons

/**
 * Persistent, minimalist per-customer ledger search bar.
 *
 * Designed to avoid gesture conflicts with horizontal page swiping:
 * notifies [onFocusChange] so the parent pager can cleanly yield focus/scroll priority while editing.
 */
@Composable
fun LedgerSearchBar(
    query: String,
    placeholder: String,
    matchCount: Int,
    totalCount: Int,
    accountId: String,
    onQueryChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = SimpbookDesign.colors
    val focusManager = LocalFocusManager.current
    var isFocused by remember { mutableStateOf(false) }

    Surface(
        color = if (isFocused) colors.ledgerSurface else colors.searchFieldSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (isFocused) colors.inkPrimary.copy(alpha = 0.32f) else colors.ruleHairline
        ),
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .testTag("ledger_search_bar_$accountId")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = SimpbookIcons.Search,
                contentDescription = "Search ledger records",
                tint = if (isFocused) colors.inkPrimary else colors.inkTertiary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = colors.inkTertiary
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = colors.inkPrimary
                    ),
                    cursorBrush = SolidColor(colors.accentBlue),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = { focusManager.clearFocus() }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focusState ->
                            isFocused = focusState.isFocused
                            onFocusChange(focusState.isFocused)
                        }
                        .testTag("ledger_search_input_$accountId")
                )
            }

            AnimatedVisibility(
                visible = query.isNotBlank(),
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        color = colors.ledgerSubtleSurface,
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, colors.ruleHairline)
                    ) {
                        Text(
                            text = "$matchCount/$totalCount",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = SimpbookDesign.fonts.numeric,
                                color = colors.inkSecondary
                            ),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            onQueryChange("")
                            focusManager.clearFocus()
                        },
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("ledger_search_clear_$accountId")
                    ) {
                        Icon(
                            imageVector = SimpbookIcons.Close,
                            contentDescription = "Clear search",
                            tint = colors.inkSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Renders [text] with subtle warm-gold match highlighting for any case-insensitive occurrence of [query].
 */
@Composable
fun HighlightedText(
    text: String,
    query: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    highlightBackground: Color = SimpbookDesign.colors.highlightBg,
    highlightColor: Color = SimpbookDesign.colors.highlightInk
) {
    val annotated = remember(text, query, highlightBackground, highlightColor) {
        buildHighlightedString(
            source = text,
            query = query,
            highlightBg = highlightBackground,
            highlightFg = highlightColor
        )
    }
    Text(
        text = annotated,
        style = style,
        maxLines = maxLines,
        overflow = overflow,
        modifier = modifier
    )
}

internal fun buildHighlightedString(
    source: String,
    query: String,
    highlightBg: Color,
    highlightFg: Color
): AnnotatedString {
    val cleanQuery = query.trim()
    if (cleanQuery.isEmpty() || source.isEmpty()) {
        return AnnotatedString(source)
    }

    val lowerSource = source.lowercase()
    val candidates = buildList {
        add(cleanQuery.lowercase())
        val stripped = cleanQuery.replace("₹", "").replace(",", "").trim().lowercase()
        if (stripped.isNotEmpty() && stripped != cleanQuery.lowercase()) {
            add(stripped)
        }
    }

    return buildAnnotatedString {
        append(source)
        for (term in candidates) {
            var startIndex = lowerSource.indexOf(term)
            while (startIndex >= 0) {
                val endIndex = (startIndex + term.length).coerceAtMost(source.length)
                addStyle(
                    style = SpanStyle(
                        background = highlightBg,
                        color = highlightFg,
                        fontWeight = FontWeight.SemiBold
                    ),
                    start = startIndex,
                    end = endIndex
                )
                startIndex = lowerSource.indexOf(term, startIndex + term.length)
            }
        }
    }
}
