package com.tensei.ytxtube

import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit

/**
 * Text with tappable links (#35).
 *
 * Paragraph direction follows the content itself (see [contentIsRtl]),
 * per paragraph, so Arabic comments/posts/descriptions read RTL even in
 * an English UI and vice versa. Block content: fills the width so the
 * alignment is visible.
 *
 * - http(s) / www links open in the browser.
 * - YouTube watch / youtu.be / shorts links open inside the app when
 *   [onOpenVideo] is supplied.
 * - Timestamps like 1:23 or 1:02:03 seek the current video when
 *   [onSeek] is supplied.
 */
@Composable
fun LinkifiedText(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = TextUnit.Unspecified,
    lineHeight: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    color: androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color.Unspecified,
    onSeek: ((Long) -> Unit)? = null,
    onOpenVideo: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val linkColor = MaterialTheme.colorScheme.primary
    val fallbackRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val rtl = contentIsRtl(text, fallbackRtl)
    val currentOnSeek by androidx.compose.runtime.rememberUpdatedState(onSeek)
    val currentOnOpenVideo by androidx.compose.runtime.rememberUpdatedState(onOpenVideo)
    val annotated = remember(text, linkColor, fallbackRtl, onSeek != null, onOpenVideo != null) {
        buildLinkified(
            text = text,
            fallbackRtl = fallbackRtl,
            linkColor = linkColor,
            onOpenUrl = { url ->
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            },
            onSeek = if (onSeek != null) ({ ms -> currentOnSeek?.invoke(ms) }) else null,
            onOpenVideo = if (onOpenVideo != null) ({ id -> currentOnOpenVideo?.invoke(id) }) else null,
        )
    }
    Text(
        annotated,
        modifier = modifier.fillMaxWidth(),
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = fontWeight,
        color = color,
        style = LocalTextStyle.current.copy(
            textDirection = if (rtl) TextDirection.Rtl else TextDirection.Ltr,
            textAlign = if (rtl) TextAlign.Right else TextAlign.Left,
        ),
    )
}

private val URL_REGEX = Regex("""https?://[^\s<>()\[\]{}"']+|www\.[^\s<>()\[\]{}"']+""")
private val TIMESTAMP_REGEX = Regex("""(?<![\d:])(\d{1,2}):(\d{2})(?::(\d{2}))?(?![\d:])""")
private val YT_ID_REGEX = Regex("""(?:youtube\.com/(?:watch\?(?:[^ \n]*&)?v=|shorts/|live/|embed/)|youtu\.be/)([A-Za-z0-9_-]{11})""")

private fun buildLinkified(
    text: String,
    fallbackRtl: Boolean,
    linkColor: androidx.compose.ui.graphics.Color,
    onOpenUrl: (String) -> Unit,
    onSeek: ((Long) -> Unit)?,
    onOpenVideo: ((String) -> Unit)?,
): AnnotatedString {
    data class Span(val start: Int, val end: Int, val action: () -> Unit)
    val spans = ArrayList<Span>()
    val urlRanges = ArrayList<IntRange>()
    for (m in URL_REGEX.findAll(text)) {
        // Arabic sentence punctuation (، ؟ ؛) clings to a URL the same
        // way ASCII punctuation does; don't swallow it into the link.
        val raw = m.value.trimEnd('.', ',', ';', '!', '?', ')', '،', '؟', '؛')
        if (raw.isEmpty()) continue
        val url = if (raw.startsWith("www.")) "https://$raw" else raw
        val end = m.range.first + raw.length
        urlRanges += m.range.first until end
        val videoId = YT_ID_REGEX.find(url)?.groupValues?.get(1)
        val action: () -> Unit = when {
            videoId != null && onOpenVideo != null -> ({ onOpenVideo(videoId) })
            else -> ({ onOpenUrl(url) })
        }
        spans += Span(m.range.first, end, action)
    }
    if (onSeek != null) {
        for (m in TIMESTAMP_REGEX.findAll(text)) {
            if (urlRanges.any { m.range.first in it }) continue
            val a = m.groupValues[1].toLongOrNull() ?: continue
            val b = m.groupValues[2].toLongOrNull() ?: continue
            val c = m.groupValues[3].toLongOrNull()
            if (c != null) {
                if (b >= 60 || c >= 60) continue
            } else if (b >= 60) {
                continue
            }
            val seconds = if (c != null) a * 3600 + b * 60 + c else a * 60 + b
            spans += Span(m.range.first, m.range.last + 1) { onSeek(seconds * 1000) }
        }
    }
    spans.sortBy { it.start }
    // Per-paragraph direction on the original offsets: link spans stay
    // valid, blank lines are preserved, and no bidi control characters
    // pollute the text. Only paragraphs whose direction differs from the
    // whole-text direction (already on the Text style) get a
    // ParagraphStyle: styling every paragraph splits the layout and
    // inflates paragraph/blank-line spacing.
    val wholeRtl = contentIsRtl(text, fallbackRtl)
    return buildAnnotatedString {
        append(text)
        for (paragraph in paragraphStyleOverrides(text, wholeRtl)) {
            addStyle(
                ParagraphStyle(
                    textDirection = if (paragraph.rtl) TextDirection.Rtl else TextDirection.Ltr,
                    textAlign = if (paragraph.rtl) TextAlign.Right else TextAlign.Left,
                ),
                paragraph.start,
                paragraph.end,
            )
        }
        val styles = TextLinkStyles(
            style = SpanStyle(color = linkColor, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)
        )
        for (span in spans) {
            addLink(
                LinkAnnotation.Clickable(
                    tag = "link-${span.start}",
                    styles = styles,
                    linkInteractionListener = { span.action() },
                ),
                span.start, span.end,
            )
        }
    }
}
