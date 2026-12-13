package com.naaammme.bbspace.core.model

import androidx.compose.runtime.Immutable

@Immutable
data class RichText(val text: String, val spans: List<RichTextSpan> = emptyList())

@Immutable
data class RichTextSpan(val start: Int, val end: Int, val content: RichTextContent)

sealed interface RichTextContent {
    @Immutable
    data class Emote(val url: String, val scale: Float = 1f) : RichTextContent

    @Immutable
    data class Link(val target: RichTextTarget, val label: String? = null) : RichTextContent
}

sealed interface RichTextTarget {
    @Immutable
    data class Url(val url: String) : RichTextTarget

    @Immutable
    data class User(val mid: Long, val name: String) : RichTextTarget

    @Immutable
    data class Timestamp(val positionMs: Long) : RichTextTarget
}

private const val EMOTE_PATTERN = """\[[^\[\]]+]"""
private const val URL_PATTERN = """(?i:https?://)(?:\[[a-fA-F0-9:.]+])?[^\s\p{Z}\[\]<>"“”‘’，。！？；、：【】（）《》]*"""
private const val TIMESTAMP_PATTERN = """(?<!\d)(?<!\d[:：])[0-9]+(?:[:：][0-5][0-9])?[:：][0-5][0-9](?![\d:：])"""
private val emoteRegex = Regex(EMOTE_PATTERN)
private val urlRegex = Regex(URL_PATTERN)
private val timestampRegex = Regex(TIMESTAMP_PATTERN)
private val urlAndEmoteRegex = Regex("$URL_PATTERN|$EMOTE_PATTERN")
private val urlAndTimestampRegex = Regex("$URL_PATTERN|$TIMESTAMP_PATTERN")

fun resolveRichText(
    content: RichText,
    emotes: Map<String, RichTextContent.Emote> = emptyMap(),
    links: Map<String, RichTextContent.Link> = emptyMap(),
    mentions: Map<String, Long> = emptyMap(),
    recognizeTimestamps: Boolean = false
): RichText {
    val text = content.text
    if (text.isEmpty()) return content
    val hasEmotes = emotes.isNotEmpty() && '[' in text
    val hasUrls = "://" in text
    val hasMentions = mentions.isNotEmpty() && '@' in text
    val hasTimestamps = recognizeTimestamps && (':' in text || '：' in text)
    if (!hasEmotes && !hasUrls && links.isEmpty() && !hasMentions && !hasTimestamps) return content

    val regex = when {
        links.isNotEmpty() || hasMentions || (hasEmotes && hasTimestamps) -> buildList {
            addAll(links.keys.sortedTokens().map(Regex::escape))
            if (hasUrls) add(URL_PATTERN)
            if (hasMentions) mentions.keys.sortedTokens().forEach { add("""${Regex.escape("@$it")}(?=\s|$)""") }
            if (hasEmotes) {
                if (hasTimestamps) addAll(emotes.keys.sortedTokens().map(Regex::escape)) else add(EMOTE_PATTERN)
            }
            if (hasTimestamps) add(TIMESTAMP_PATTERN)
        }.takeIf { it.isNotEmpty() }?.let { Regex(it.joinToString("|")) } ?: return content
        hasUrls && hasEmotes -> urlAndEmoteRegex
        hasUrls && hasTimestamps -> urlAndTimestampRegex
        hasUrls -> urlRegex
        hasEmotes -> emoteRegex
        else -> timestampRegex
    }

    fun MutableList<RichTextSpan>.appendMatches(segmentStart: Int, segmentEnd: Int): Boolean {
        if (segmentStart >= segmentEnd) return false
        val segment = if (segmentStart == 0 && segmentEnd == text.length) text
            else text.substring(segmentStart, segmentEnd)
        var added = false
        regex.findAll(segment).forEach { match ->
            val start = segmentStart + match.range.first
            val end = segmentStart + match.range.last + 1
            val token = match.value
            val resolved = matchSpan(start, end, token, emotes, links, mentions, hasTimestamps)
            if (resolved != null) {
                add(resolved)
                added = true
            }
        }
        return added
    }

    val existing = content.spans
    if (existing.isEmpty()) {
        val found = mutableListOf<RichTextSpan>()
        return if (found.appendMatches(0, text.length)) content.copy(spans = found) else content
    }

    val merged = ArrayList<RichTextSpan>(existing.size)
    var cursor = 0
    var added = false
    for (span in existing) {
        if (cursor < span.start && merged.appendMatches(cursor, span.start)) added = true
        merged.add(span)
        cursor = maxOf(cursor, span.end)
    }
    if (cursor < text.length && merged.appendMatches(cursor, text.length)) added = true
    return if (added) content.copy(spans = merged) else content
}

private fun matchSpan(
    start: Int,
    end: Int,
    token: String,
    emotes: Map<String, RichTextContent.Emote>,
    links: Map<String, RichTextContent.Link>,
    mentions: Map<String, Long>,
    hasTimestamps: Boolean
): RichTextSpan? {
    links[token]?.let { return RichTextSpan(start, end, it) }
    if (token.startsWith("http", ignoreCase = true)) {
        val trimmed = token.trimEnd('.', ',', ';', ':', '?', '!')
        val url = if ('(' in trimmed) trimmed else trimmed.trimEnd(')')
        val link = links[url] ?: url.takeIf(::hasUrlHost)
            ?.let { RichTextContent.Link(RichTextTarget.Url(it)) }
        if (link != null) return RichTextSpan(start, start + url.length, link)
    }
    if (token.startsWith('@')) {
        val name = token.drop(1)
        val mid = mentions[name]
        if (mid != null && mid > 0L) {
            return RichTextSpan(start, end, RichTextContent.Link(RichTextTarget.User(mid, name)))
        }
    }
    emotes[token]?.let { return RichTextSpan(start, end, it) }
    if (hasTimestamps) {
        timestampMs(token)?.let {
            return RichTextSpan(start, end, RichTextContent.Link(RichTextTarget.Timestamp(it)))
        }
    }
    return null
}

private fun Iterable<String>.sortedTokens(): List<String> =
    filterNot(String::isBlank).sortedByDescending(String::length)

private fun hasUrlHost(url: String): Boolean {
    val authority = url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
    val hostPort = authority.substringAfterLast('@')
    return if (hostPort.startsWith('[')) hostPort.indexOf(']') > 1 else hostPort.substringBefore(':').isNotBlank()
}

private fun timestampMs(timestamp: String): Long? {
    val maxSeconds = Long.MAX_VALUE / 1_000
    val seconds = timestamp.split(':', '：').fold(0L) { total, part ->
        val value = part.toLongOrNull() ?: return null
        if (value < 0L || total > (maxSeconds - value) / 60) return null
        total * 60 + value
    }
    return seconds * 1_000
}
