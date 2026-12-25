package com.naaammme.bbspace.core.model

import androidx.compose.runtime.Immutable

@Immutable
data class SpaceRoute(
    val mid: Long = 0L,
    val name: String? = null,
    val from: Int = SpaceRouteTool.FROM_DEFAULT,
    val fromViewAid: Long? = null
)

object SpaceRouteTool {
    const val FROM_DEFAULT = 0
}

@Immutable
data class SpaceHome(
    val profile: SpaceProfile,
    val bannerUrl: String?
)

@Immutable
data class SpaceProfile(
    val mid: Long,
    val name: String,
    val face: String?,
    val sign: String,
    val level: Int,
    val levelExp: SpaceLevelExp? = null,
    val vipLabel: String?,
    val fansCount: Long,
    val followingCount: Long,
    val likeCount: Long,
    val videoCount: Int,
    val articleCount: Int,
    val seasonCount: Int,
    val seriesCount: Int,
    val tags: List<String>,
    val relation: Int = -999,
    val guestRelation: Int = -999,
    val liveEntry: SpaceLiveEntry? = null
)

@Immutable
data class SpaceLevelExp(
    val current: Int,
    val next: String
)

@Immutable
data class SpaceLiveEntry(
    val roomId: Long,
    val isLiving: Boolean
)

@Immutable
data class SpaceVideo(
    val aid: Long,
    val cid: Long,
    val target: VideoTarget.Ugc,
    val title: String,
    val cover: String,
    val author: String?,
    val categoryName: String?,
    val durationSec: Long,
    val viewText: String,
    val danmakuText: String?,
    val publishTimeText: String?,
    val badge: String? = null
)

@Immutable
data class SpaceOrderOption(
    val title: String,
    val value: String
)

@Immutable
data class SpaceArchivePage(
    val videos: List<SpaceVideo>,
    val orders: List<SpaceOrderOption>,
    val hasMore: Boolean
)
