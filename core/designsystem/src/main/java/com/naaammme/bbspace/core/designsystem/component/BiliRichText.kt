package com.naaammme.bbspace.core.designsystem.component

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import com.naaammme.bbspace.core.model.RichText
import com.naaammme.bbspace.core.model.RichTextContent
import com.naaammme.bbspace.core.model.RichTextTarget

@Composable
fun BiliRichText(
    content: RichText,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    suffix: AnnotatedString? = null,
    onLink: ((RichTextTarget) -> Unit)? = null
) {
    if (content.spans.isEmpty() && suffix == null) {
        Text(content.text, modifier, color = color, style = style, maxLines = maxLines, overflow = overflow)
        return
    }

    val linkColor = MaterialTheme.colorScheme.primary
    val currentOnLink by rememberUpdatedState(onLink)
    val annotated = remember(content, suffix, linkColor, onLink != null) {
        val linkStyle = SpanStyle(color = linkColor)
        val linkStyles = TextLinkStyles(linkStyle)
        buildAnnotatedString {
            var offset = 0
            content.spans.forEach { span ->
                append(content.text, offset, span.start)
                val token = content.text.substring(span.start, span.end)
                when (val item = span.content) {
                    is RichTextContent.Emote -> appendInlineContent(item.inlineId(), token)
                    is RichTextContent.Link -> {
                        if (onLink == null) {
                            withStyle(linkStyle) { append(item.label ?: token) }
                        } else {
                            withLink(LinkAnnotation.Clickable(span.start.toString(), linkStyles) {
                                currentOnLink?.invoke(item.target)
                            }) { append(item.label ?: token) }
                        }
                    }
                }
                offset = span.end
            }
            append(content.text, offset, content.text.length)
            suffix?.let { append(it) }
        }
    }
    val baseSize = style.lineHeight.takeIf { it != TextUnit.Unspecified }
        ?: style.fontSize.takeIf { it != TextUnit.Unspecified }
        ?: MaterialTheme.typography.bodyMedium.lineHeight
    val inlineContent = remember(content, baseSize) {
        buildMap {
            content.spans.forEach { span ->
                val emote = span.content as? RichTextContent.Emote ?: return@forEach
                val id = emote.inlineId()
                if (containsKey(id)) return@forEach
                val size = baseSize * emote.scale
                put(id, InlineTextContent(
                    Placeholder(size, size, PlaceholderVerticalAlign.TextCenter)
                ) { token ->
                    BiliAsyncImage(
                        url = emote.url,
                        contentDescription = token,
                        modifier = Modifier.fillMaxSize(),
                        variant = BiliImageVariant.Original,
                        contentScale = ContentScale.Fit
                    )
                })
            }
        }
    }
    Text(annotated, modifier, color = color, style = style, maxLines = maxLines, overflow = overflow,
        inlineContent = inlineContent)
}

private fun RichTextContent.Emote.inlineId(): String = "$url#$scale"
