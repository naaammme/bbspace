package com.naaammme.bbspace.core.dynamic

import com.bapis.bilibili.app.dynamic.v2.DescType
import com.bapis.bilibili.app.dynamic.v2.Description
import com.bapis.bilibili.app.dynamic.v2.TextNode
import com.naaammme.bbspace.core.common.media.httpsImageUrlOrNull
import com.naaammme.bbspace.core.model.RichText
import com.naaammme.bbspace.core.model.RichTextContent
import com.naaammme.bbspace.core.model.RichTextSpan
import com.naaammme.bbspace.core.model.RichTextTarget
import com.naaammme.bbspace.core.model.resolveRichText

internal fun List<Description>.toRichDescription(): RichText? = mapRichText { node ->
    val content = when (node.type) {
        DescType.desc_type_emoji -> emote(node.uri, node.emojiSize)
        DescType.desc_type_none, DescType.desc_type_text -> null
        else -> link(node.uri, node.rid.takeIf {
            node.type == DescType.desc_type_aite || node.type == DescType.desc_type_user
        })
    }
    node.text to content
}

internal fun List<TextNode>.toRichText(): RichText? = mapRichText { node ->
    when {
        node.hasEmote() -> {
            val text = node.rawText.ifBlank { node.emote.rawText.words }
            text to emote(node.emote.emoteUrl, node.emote.emoteWidth.emojiSize)
        }
        node.hasLink() -> {
            val link = node.link
            val label = link.showText.words
            val text = node.rawText.ifBlank { label.ifBlank { link.link } }
            val userId = link.bizId.takeIf { node.nodeType == TextNode.TextNodeType.AT }
            text to link(link.link, userId, label.takeIf(String::isNotBlank))
        }
        else -> node.rawText.ifBlank { node.word.words } to null
    }
}

private inline fun <T> List<T>.mapRichText(map: (T) -> Pair<String, RichTextContent?>): RichText? {
    val text = StringBuilder()
    val spans = buildList {
        for (node in this@mapRichText) {
            val (part, content) = map(node)
            val start = text.length
            text.append(part)
            if (content != null && part.isNotEmpty()) add(RichTextSpan(start, text.length, content))
        }
    }
    return text.toString().takeIf(String::isNotBlank)?.let { resolveRichText(RichText(it, spans)) }
}

private fun emote(url: String, size: Int): RichTextContent.Emote? =
    url.takeIf(String::isNotBlank).httpsImageUrlOrNull()?.let {
        RichTextContent.Emote(it, if (size > 1) 1.5f else 1f)
    }

private fun link(uri: String, userId: String?, label: String? = null): RichTextContent.Link? {
    val url = userId?.toLongOrNull()?.takeIf { it > 0 }?.let { "https://space.bilibili.com/$it" }
        ?: uri.takeIf(String::isNotBlank)
        ?: return null
    val target = when {
        url.startsWith("//") -> "https:$url"
        url.startsWith("https://") || url.startsWith("http://") || url.startsWith("bilibili://") -> url
        else -> return null
    }
    return RichTextContent.Link(RichTextTarget.Url(target), label)
}
