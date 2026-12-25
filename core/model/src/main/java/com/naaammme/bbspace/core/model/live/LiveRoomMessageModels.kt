package com.naaammme.bbspace.core.model

import androidx.compose.runtime.Immutable

@Immutable
data class LiveRoomUser(
    val uid: Long,
    val name: String,
    val avatar: String? = null,
    val nameColor: String? = null
)

@Immutable
data class LiveRoomMedal(
    val name: String,
    val level: Int,
    val colorStart: String? = null,
    val colorEnd: String? = null,
    val colorBorder: String? = null
)

@Immutable
data class LiveRoomSuperChat(
    val id: Long,
    val price: Int,
    val message: String,
    val user: LiveRoomUser? = null,
    val medal: LiveRoomMedal? = null,
    val backgroundColor: Int? = null,
    val backgroundBottomColor: Int? = null,
    val expireAtMs: Long = 0L
)

@Immutable
data class LiveRoomMessage(
    val localId: Long,
    val msgId: String? = null,
    val cmd: String,
    val content: String,
    val user: LiveRoomUser? = null,
    val medal: LiveRoomMedal? = null,
    val mode: Int = 1,
    val fontSize: Int = 25,
    val color: Int = 0xFFFFFF,
    val sendTimeMs: Long = 0L
)

@Immutable
data class LiveRoomPanelState(
    val onlineRankText: String? = null,
    val rankChangedText: String? = null
)

fun LiveRoomPanelState.merge(
    next: LiveRoomPanelState
): LiveRoomPanelState {
    return copy(
        onlineRankText = next.onlineRankText ?: onlineRankText,
        rankChangedText = next.rankChangedText ?: rankChangedText
    )
}

@Immutable
data class LiveRoomSessionState(
    val roomId: Long = 0L,
    val panel: LiveRoomPanelState = LiveRoomPanelState(),
    val messages: List<LiveRoomMessage> = emptyList(),
    val superChats: List<LiveRoomSuperChat> = emptyList(),
    val lastError: String? = null
)
