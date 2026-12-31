package com.tensei.ytxtube

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit

/**
 * Direction of user-generated content (comments, posts, descriptions,
 * titles) decided by the content itself, not the app UI language: Arabic
 * text reads right-to-left even in an English UI, and English text stays
 * left-to-right in an Arabic UI.
 *
 * First strong directional character wins (UAX #9 P2/P3), skipping leading
 * URLs, @mentions and #hashtags so an Arabic comment that starts with a
 * Latin mention still reads RTL. Digits, punctuation and emoji are weak or
 * neutral and never decide. With no strong character, [fallbackRtl] (the UI
 * direction) is used.
 */
internal fun contentIsRtl(text: String, fallbackRtl: Boolean = false): Boolean {
    var rest = text
    while (true) {
        val trimmed = rest.trimStart()
        val token = LEADING_TOKEN.find(trimmed) ?: run {
            rest = trimmed
            break
        }
        // Only skip tokens that carry no RTL text of their own, so an Arabic
        // hashtag still decides the direction.
        if (token.value.any { isRtlStrong(it.code) }) {
            rest = trimmed
            break
        }
        rest = trimmed.substring(token.value.length)
    }
    var i = 0
    while (i < rest.length) {
        val cp = rest.codePointAt(i)
        when (Character.getDirectionality(cp)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
        }
        i += Character.charCount(cp)
    }
    return fallbackRtl
}

private fun isRtlStrong(codePoint: Int): Boolean =
    Character.getDirectionality(codePoint).let {
        it == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
            it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
    }

private val LEADING_TOKEN = Regex("""^(?:https?://\S+|www\.\S+|@[\p{L}\p{N}._-]+|#[\p{L}\p{N}_]+)""")

/** One paragraph of [text]: char range (newline excluded) and its direction. */
internal data class ParagraphDirection(val start: Int, val end: Int, val rtl: Boolean)

/**
 * Per-paragraph directions for multi-paragraph content, so an English
 * paragraph inside an Arabic description (and vice versa) aligns and orders
 * by its own direction. Blank paragraphs are skipped; ranges are char
 * offsets into the original string, so link spans stay valid.
 */
internal fun paragraphDirections(text: String, fallbackRtl: Boolean = false): List<ParagraphDirection> {
    val result = ArrayList<ParagraphDirection>()
    var start = 0
    while (start <= text.length) {
        val newline = text.indexOf('\n', start)
        val end = if (newline < 0) text.length else newline
        if (end > start && text.substring(start, end).isNotBlank()) {
            result += ParagraphDirection(start, end, contentIsRtl(text.substring(start, end), fallbackRtl))
        }
        if (newline < 0) break
        start = newline + 1
    }
    return result
}

/**
 * Paragraphs that need an explicit ParagraphStyle: only those whose
 * direction differs from the whole-text direction already set on the Text
 * style. Styling every paragraph splits the text into separate layout
 * paragraphs and inflates the spacing around paragraphs and blank lines,
 * so uniform-direction content (the common case) gets no paragraph styles
 * at all and keeps its original single-paragraph layout and spacing.
 */
internal fun paragraphStyleOverrides(text: String, wholeRtl: Boolean): List<ParagraphDirection> =
    paragraphDirections(text, fallbackRtl = wholeRtl).filter { it.rtl != wholeRtl }

/**
 * Plain user-content text whose paragraph direction follows the content.
 * Block content (titles, descriptions, chat) aligns to its own direction
 * and fills the width so alignment is visible; inline names next to an
 * avatar pass [alignToContent] = false to keep UI-start placement while
 * still ordering/truncating correctly.
 */
@Composable
fun ContentText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    alignToContent: Boolean = true,
) {
    val fallbackRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val rtl = androidx.compose.runtime.remember(text, fallbackRtl) {
        contentIsRtl(text, fallbackRtl = fallbackRtl)
    }
    Text(
        text = text,
        modifier = if (alignToContent) modifier.fillMaxWidth() else modifier,
        color = color,
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = fontWeight,
        fontFamily = fontFamily,
        letterSpacing = letterSpacing,
        maxLines = maxLines,
        overflow = overflow,
        style = LocalTextStyle.current.copy(
            textDirection = if (rtl) TextDirection.Rtl else TextDirection.Ltr,
            textAlign = when {
                !alignToContent -> TextAlign.Start
                rtl -> TextAlign.Right
                else -> TextAlign.Left
            },
        ),
    )
}
