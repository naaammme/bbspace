package com.naaammme.bbspace.core.model

import androidx.compose.runtime.Immutable

const val EMOTE_TYPE_TEXT = 4

@Immutable
data class EmotePackage(
    val id: Long,
    val name: String,
    val iconUrl: String,
    val type: Int,
    val size: Int,
    val emotes: List<EmoteItem>
) {
    val isTextPackage: Boolean
        get() = type == EMOTE_TYPE_TEXT
}

@Immutable
data class EmoteItem(
    val text: String,
    val url: String,
    val richUrl: String = url,
    val isText: Boolean = false,
    val size: Int = 1
)
