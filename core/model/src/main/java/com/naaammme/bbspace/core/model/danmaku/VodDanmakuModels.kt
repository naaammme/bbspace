package com.naaammme.bbspace.core.model

import androidx.compose.runtime.Immutable

const val VOD_DANMAKU_SEGMENT_DURATION_MS = 360_000L
const val MAX_VOD_DANMAKU_LENGTH = 100

fun Long.toDanmakuWindowId(): Long {
    return (coerceAtLeast(0L) / VOD_DANMAKU_SEGMENT_DURATION_MS) + 1L
}

fun danmakuWindowStartMs(windowId: Long): Long {
    return (windowId.coerceAtLeast(1L) - 1L) * VOD_DANMAKU_SEGMENT_DURATION_MS
}

@Immutable
data class DanmakuItem(
    val id: Long,
    val idStr: String,
    val progressMs: Int,
    val mode: Int,
    val fontSize: Int,
    val color: Int,
    val midHash: String,
    val content: String,
    val createdAtEpochSecond: Long,
    val weight: Int,
    val action: String,
    val pool: Int,
    val attr: Int,
    val likeCount: Long,
    val animation: String,
    val extra: String,
    val colorfulType: Int,
    val type: Int,
    val oid: Long,
    val dmFromType: Int
)

@Immutable
data class DanmakuSendOptions(
    val mode: Int = 1,
    val fontSize: Int = 25,
    val color: Int = 0xFFFFFF
)

sealed interface DanmakuEvent {
    data class Sent(
        val content: String,
        val options: DanmakuSendOptions
    ) : DanmakuEvent
}

@Immutable
data class VodDanmakuRequest(
    val ids: ResolvedVideoIds,
    val positionMs: Long,
    val durationMs: Long
) {
    val segmentIndex: Long
        get() = positionMs.toDanmakuWindowId()

    @Suppress("unused")
    val segmentStartMs: Long
        get() = danmakuWindowStartMs(segmentIndex)
}

@Immutable
data class VodDanmakuSegment(
    val request: VodDanmakuRequest,
    val items: List<DanmakuItem>,
    val state: Int,
    val segmentRules: List<Long>,
    val colorfulSources: Map<Int, String>,
    val contextSrc: String
)
