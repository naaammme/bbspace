package com.naaammme.bbspace.core.video

import com.bapis.bilibili.app.archive.middleware.v1.PlayerArgs
import com.bapis.bilibili.app.archive.middleware.v1.QnPolicy
import com.bapis.bilibili.app.viewunite.common.DescType
import com.bapis.bilibili.app.viewunite.common.DescV2
import com.bapis.bilibili.app.viewunite.common.Module
import com.bapis.bilibili.app.viewunite.common.OgvIntroduction
import com.bapis.bilibili.app.viewunite.common.RelateCard
import com.bapis.bilibili.app.viewunite.common.SectionData
import com.bapis.bilibili.app.viewunite.common.Stat
import com.bapis.bilibili.app.viewunite.common.UgcSeasons
import com.bapis.bilibili.app.viewunite.common.ViewEpisode
import com.bapis.bilibili.app.viewunite.pgcanymodel.OgvData
import com.bapis.bilibili.app.viewunite.pgcanymodel.ViewPgcAny
import com.bapis.bilibili.app.viewunite.pugvanymodel.ViewPugvAny
import com.bapis.bilibili.app.viewunite.ugcanymodel.ViewUgcAny
import com.bapis.bilibili.app.viewunite.v1.Relate
import com.bapis.bilibili.app.viewunite.v1.TabType
import com.bapis.bilibili.app.viewunite.v1.ViewReply
import com.bapis.bilibili.app.viewunite.v1.ViewReq
import com.bapis.bilibili.pagination.Pagination
import com.bapis.bilibili.playershared.BizType
import com.naaammme.bbspace.core.common.media.httpsImageUrl
import com.naaammme.bbspace.core.model.PlayBiz
import com.naaammme.bbspace.core.model.ResolvedVideoIds
import com.naaammme.bbspace.core.model.RichText
import com.naaammme.bbspace.core.model.RichTextContent
import com.naaammme.bbspace.core.model.RichTextSpan
import com.naaammme.bbspace.core.model.RichTextTarget
import com.naaammme.bbspace.core.model.VideoDetail
import com.naaammme.bbspace.core.model.VideoDetailResult
import com.naaammme.bbspace.core.model.VideoOwner
import com.naaammme.bbspace.core.model.VideoPagePart
import com.naaammme.bbspace.core.model.VideoRelate
import com.naaammme.bbspace.core.model.VideoRequestIds
import com.naaammme.bbspace.core.model.VideoSeason
import com.naaammme.bbspace.core.model.VideoSeasonEpisode
import com.naaammme.bbspace.core.model.VideoSeasonSection
import com.naaammme.bbspace.core.model.VideoSrc
import com.naaammme.bbspace.core.model.VideoStaff
import com.naaammme.bbspace.core.model.VideoStat
import com.naaammme.bbspace.core.model.VideoTarget
import com.naaammme.bbspace.core.model.VideoTargetTool
import com.naaammme.bbspace.core.model.resolveRichText
import com.naaammme.bbspace.core.model.toUgcTarget
import com.naaammme.bbspace.infra.crypto.BiliSessionId
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import com.naaammme.bbspace.infra.grpc.BiliGrpcClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Singleton
class VideoDetailRepository @Inject constructor(
    private val grpcClient: BiliGrpcClient,
    private val deviceIdentity: DeviceIdentity
) {
    suspend fun fetchVideoDetail(
        ids: VideoRequestIds,
        src: VideoSrc,
        playbackAid: Long = 0L,
        playbackCid: Long = 0L
    ): VideoDetailResult {
        val reply = withContext(Dispatchers.IO) {
            grpcClient.call(
                endpoint = ENDPOINT,
                requestBytes = buildRequest(ids, src).toByteArray(),
                parser = ViewReply.parser()
            )
        }
        return withContext(Dispatchers.Default) {
            mapReply(ids, reply, playbackAid, playbackCid)
        }
    }

    private fun buildRequest(ids: VideoRequestIds, src: VideoSrc): ViewReq {
        val playerArgs = PlayerArgs.newBuilder()
            .setQn(DEFAULT_QN)
            .setFnver(DEFAULT_FNVER)
            .setFnval(DEFAULT_FNVAL)
            .setForceHost(DEFAULT_FORCE_HOST)
            .setVoiceBalance(DEFAULT_VOICE_BALANCE)
            .setQnPolicy(QnPolicy.QN_POLICY_DEFAULT)
            .setClientAttr(DEFAULT_CLIENT_ATTR)
            .putExtraContent("short_edge", SHORT_EDGE)
            .putExtraContent("long_edge", LONG_EDGE)
            .build()

        val builder = ViewReq.newBuilder()
            .setFrom(src.from)
            .setSpmid(VideoTargetTool.SPMID)
            .setFromSpmid(src.fromSpmid)
            .setSessionId(BiliSessionId.view(deviceIdentity.buvid))
            .setPlayerArgs(playerArgs)
            .putAllExtraContent(EXTRA_CONTENT)
            .setRelate(Relate.newBuilder().setPagination(Pagination.newBuilder().build()).build())
            .setFromScene(FROM_SCENE)
        ids.aid.takeIf { it > 0L }?.let(builder::setAid)
        ids.bvid?.takeIf(String::isNotBlank)?.let(builder::setBvid)
        ids.cid.takeIf { it > 0L }?.let { builder.putExtraContent("cid", it.toString()) }
        ids.epId.takeIf { it > 0L }?.let { builder.putExtraContent("ep_id", it.toString()) }
        ids.seasonId.takeIf { it > 0L }?.let { builder.putExtraContent("season_id", it.toString()) }
        src.trackId?.takeIf(String::isNotBlank)?.let { builder.trackId = it }
        return builder.build()
    }

    private fun mapReply(
        requestIds: VideoRequestIds,
        reply: ViewReply,
        playbackAid: Long,
        playbackCid: Long
    ): VideoDetailResult {
        // 先判定业务类型并按需解包一次 supplement
        val biz = resolveBiz(reply)
        val supplement = reply.takeIf { it.hasSupplement() }?.supplement
        val supplementType = supplement?.typeUrl.orEmpty()
        val supplementBytes = supplement?.value?.takeUnless { it.isEmpty }
        val ugcAny = supplementBytes
            ?.takeIf { supplementType.endsWith("ViewUgcAny") }
            ?.let(ViewUgcAny::parseFrom)
        val pgcData = supplementBytes
            ?.takeIf { supplementType.endsWith("ViewPgcAny") }
            ?.let { ViewPgcAny.parseFrom(it).ogvData }
        val pugvAny = supplementBytes
            ?.takeIf { supplementType.endsWith("ViewPugvAny") }
            ?.let(ViewPugvAny::parseFrom)

        // 接着单次遍历简介模块，收集各业务所需字段
        var title = reply.arc.title
        var ogvTitle = ""
        var ogvIntro: OgvIntroduction? = null
        var pubTs: Long? = null
        var desc = RichText("")
        val tags = mutableListOf<String>()
        val staffs = mutableListOf<VideoStaff>()
        val relates = mutableListOf<VideoRelate>()
        val sectionModules = mutableListOf<SectionData>()
        var season: VideoSeason? = null

        val introModules = reply.tab.tabModuleList
            .firstOrNull { it.tabType == TabType.TAB_INTRODUCTION }
            ?.introduction
            ?.modulesList
            .orEmpty()
        for (mod in introModules) {
            when (mod.dataCase) {
                Module.DataCase.HEAD_LINE -> if (title.isBlank()) title = mod.headLine.content
                Module.DataCase.OGV_TITLE -> if (ogvTitle.isBlank()) ogvTitle = mod.ogvTitle.title
                Module.DataCase.OGV_INTRODUCTION -> if (ogvIntro == null) ogvIntro = mod.ogvIntroduction
                Module.DataCase.UGC_INTRODUCTION -> {
                    val ugc = mod.ugcIntroduction
                    tags += ugc.tagsList.mapNotNull { it.name.takeIf(String::isNotBlank) }
                    pubTs = ugc.pubdate.takeIf { it > 0L }
                    desc = mapDesc(ugc.descList)
                }
                Module.DataCase.STAFFS -> {
                    staffs += mod.staffs.staffList.mapNotNull { staff ->
                        val name = staff.name.ifBlank { return@mapNotNull null }
                        VideoStaff(role = staff.title.ifBlank { "成员" }, name = name)
                    }
                }
                Module.DataCase.UGC_SEASON -> season = mapUgcSeason(mod.ugcSeason)
                Module.DataCase.SECTION_DATA -> sectionModules += mod.sectionData
                Module.DataCase.RELATES -> relates += mapRelates(mod.relates.cardsList)
                else -> Unit
            }
        }

        // 然后按业务挑出当前集并合并最终 ID
        val matchIds = requestIds.copy(
            aid = requestIds.aid.takeIf { it > 0L } ?: playbackAid,
            cid = requestIds.cid.takeIf { it > 0L } ?: playbackCid
        )
        val pgcEpisode = if (biz == PlayBiz.PGC) {
            val preferredEpId = pgcData?.userStatus?.watchProgress?.lastEpId?.takeIf { it > 0L } ?: 0L
            pickPgcEpisode(
                matchIds = matchIds,
                preferredEpId = preferredEpId,
                sections = sectionModules,
                fallbackEpisodes = pgcData?.reserve?.episodesList.orEmpty()
            )
        } else {
            null
        }
        val currentEpIds = when (biz) {
            PlayBiz.PGC -> {
                val seasonId = pgcData?.seasonId ?: 0L
                pgcEpisode?.let { ep ->
                    ResolvedVideoIds(
                        aid = ep.aid,
                        cid = ep.cid,
                        epId = ep.epId,
                        seasonId = seasonId,
                        bvid = ep.bvid.takeIf(String::isNotBlank) ?: VideoTargetTool.bvid(ep.shareUrl)
                    )
                } ?: ResolvedVideoIds(
                    epId = pgcData?.userStatus?.watchProgress?.lastEpId?.takeIf { it > 0L }
                        ?: pgcData?.newEp?.id?.takeIf { it > 0 }?.toLong()
                        ?: 0L,
                    seasonId = seasonId
                )
            }
            PlayBiz.PUGV -> pugvAny?.let { pickPugvIds(matchIds, it) }
            PlayBiz.UGC -> null
        }
        val ids = mergeIds(matchIds, currentEpIds, reply)
        val subType = if (biz == PlayBiz.PGC) {
            pgcData?.seasonType?.takeIf { it > 0 }
                ?: reply.reportMap["sub_type"]?.toIntOrNull()?.takeIf { it > 0 }
        } else {
            null
        }

        // 最后组装页面展示字段（PGC 补齐标题/封面/统计/选集，UGC 走稿件字段）
        if (season == null && sectionModules.isNotEmpty()) {
            season = mapPgcSeason(sectionModules, ids.seasonId, subType)
        }
        if (biz == PlayBiz.PGC) {
            val baseTitle = ogvTitle.ifBlank { pgcData?.title.orEmpty() }.ifBlank { title }
            val epTitle = pgcEpisode?.let(::formatEpisodeTitle).orEmpty()
            title = when {
                baseTitle.isNotBlank() && epTitle.isNotBlank() && epTitle != baseTitle -> "$baseTitle · $epTitle"
                baseTitle.isNotBlank() -> baseTitle
                else -> epTitle
            }
            if (pubTs == null) pubTs = pgcEpisode?.pubTime?.takeIf { it > 0L }
            if (tags.isEmpty()) {
                ogvIntro?.score?.takeIf(String::isNotBlank)?.let(tags::add)
                pgcData?.publish?.updateInfoDesc?.takeIf(String::isNotBlank)?.let(tags::add)
                pgcData?.publish?.releaseDateShow?.takeIf(String::isNotBlank)?.let(tags::add)
            }
        }

        val cover = reply.arc.cover.ifBlank {
            pgcEpisode?.cover.orEmpty()
                .ifBlank { pgcData?.horizontalCover1610.orEmpty() }
                .ifBlank { pgcData?.horizontalCover169.orEmpty() }
                .ifBlank { pgcData?.cover.orEmpty() }
        }.httpsImageUrl().ifBlank { null }

        val stat = if (biz == PlayBiz.PGC && (ogvIntro != null || pgcData?.hasStat() == true || pgcEpisode?.hasStatForUnity() == true)) {
            mapPgcStat(ogvIntro, pgcData, pgcEpisode)
        } else {
            mapStat(reply.arc.stat)
        }

        val pages = ugcAny?.pagesList.orEmpty().mapNotNull { page ->
            val part = page.part.ifBlank { return@mapNotNull null }
            VideoPagePart(cid = page.cid, part = part, durationSec = page.duration)
        }

        return VideoDetailResult(
            detail = VideoDetail(
                title = title.ifBlank { "视频详情" },
                cover = cover,
                owner = mapOwner(reply),
                stat = stat,
                pubTs = pubTs,
                tags = tags.distinct(),
                desc = desc,
                staffs = staffs,
                season = season,
                pages = pages,
                relates = relates,
                isFavorite = reply.hasReqUser() && reply.reqUser.favorite == 1,
                isLiked = reply.reqUser.like == 1,
                isDisliked = reply.reqUser.dislike == 1,
                hasCoin = reply.reqUser.coin == 1
            ),
            ids = ids,
            biz = biz,
            subType = subType
        )
    }

    private fun resolveBiz(reply: ViewReply): PlayBiz {
        if (reply.hasViewBase()) {
            when (reply.viewBase.bizTypeValue) {
                BizType.BIZ_TYPE_UGC_VALUE -> return PlayBiz.UGC
                BizType.BIZ_TYPE_PGC_VALUE -> return PlayBiz.PGC
                BizType.BIZ_TYPE_PUGV_VALUE -> return PlayBiz.PUGV
            }
        }
        return when {
            reply.supplement.typeUrl.endsWith("ViewPugvAny") -> PlayBiz.PUGV
            reply.supplement.typeUrl.endsWith("ViewPgcAny") -> PlayBiz.PGC
            else -> PlayBiz.UGC
        }
    }

    private fun pickPgcEpisode(
        matchIds: VideoRequestIds,
        preferredEpId: Long,
        sections: List<SectionData>,
        fallbackEpisodes: List<ViewEpisode>
    ): ViewEpisode? {
        var byCid: ViewEpisode? = null
        var byAid: ViewEpisode? = null
        var byPreferred: ViewEpisode? = null
        var first: ViewEpisode? = null

        fun match(ep: ViewEpisode): Boolean {
            if (first == null) first = ep
            if (matchIds.epId > 0L && ep.epId == matchIds.epId) return true
            if (byCid == null && matchIds.cid > 0L && ep.cid == matchIds.cid) byCid = ep
            if (byAid == null && matchIds.aid > 0L && ep.aid == matchIds.aid) byAid = ep
            if (byPreferred == null && preferredEpId > 0L && ep.epId == preferredEpId) byPreferred = ep
            return false
        }

        if (sections.isNotEmpty()) {
            for (section in sections) {
                for (ep in section.episodesList) {
                    if (match(ep)) return ep
                }
            }
        } else {
            for (ep in fallbackEpisodes) {
                if (match(ep)) return ep
            }
        }
        return byCid ?: byAid ?: byPreferred ?: first
    }

    private fun pickPugvIds(matchIds: VideoRequestIds, pugv: ViewPugvAny): ResolvedVideoIds {
        val seasonId = pugv.seasonOverview.seasonId
        var byCid: ResolvedVideoIds? = null
        var byAid: ResolvedVideoIds? = null
        var byLastPlay: ResolvedVideoIds? = null
        var first: ResolvedVideoIds? = null

        for (section in pugv.sectionInfo.sectionsList) {
            for (ep in section.episodesList) {
                if (!ep.hasVideoEpisode()) continue
                val video = ep.videoEpisode
                val resolved = ResolvedVideoIds(
                    aid = video.aid,
                    cid = video.cid,
                    epId = video.episodeId,
                    seasonId = seasonId,
                    bvid = VideoTargetTool.bvid(video.shareLink)
                )
                if (!resolved.hasAny) continue
                if (first == null) first = resolved
                if (matchIds.epId > 0L && resolved.epId == matchIds.epId) return resolved
                if (byCid == null && matchIds.cid > 0L && resolved.cid == matchIds.cid) byCid = resolved
                if (byAid == null && matchIds.aid > 0L && resolved.aid == matchIds.aid) byAid = resolved
                if (byLastPlay == null && video.history.lastPlay) byLastPlay = resolved
            }
        }
        return byCid ?: byAid ?: byLastPlay ?: first ?: ResolvedVideoIds(seasonId = seasonId)
    }

    private fun mergeIds(
        matchIds: VideoRequestIds,
        selected: ResolvedVideoIds?,
        reply: ViewReply
    ): ResolvedVideoIds {
        val report = reply.reportMap
        val reportAid = report["aid"]?.toLongOrNull() ?: 0L
        val reportCid = report["cid"]?.toLongOrNull() ?: 0L
        val reportEpId = report["epid"]?.toLongOrNull() ?: report["ep_id"]?.toLongOrNull() ?: 0L
        val reportSeasonId = report["sid"]?.toLongOrNull() ?: report["season_id"]?.toLongOrNull() ?: 0L
        val reportBvid = report["bvid"]?.takeIf(String::isNotBlank)
        return ResolvedVideoIds(
            aid = matchIds.aid.takeIf { it > 0L }
                ?: selected?.aid?.takeIf { it > 0L }
                ?: reportAid.takeIf { it > 0L }
                ?: reply.arc.aid,
            cid = matchIds.cid.takeIf { it > 0L }
                ?: selected?.cid?.takeIf { it > 0L }
                ?: reportCid.takeIf { it > 0L }
                ?: reply.arc.cid,
            epId = matchIds.epId.takeIf { it > 0L }
                ?: selected?.epId?.takeIf { it > 0L }
                ?: reportEpId,
            seasonId = matchIds.seasonId.takeIf { it > 0L }
                ?: selected?.seasonId?.takeIf { it > 0L }
                ?: reportSeasonId,
            bvid = matchIds.bvid?.takeIf(String::isNotBlank)
                ?: selected?.bvid?.takeIf(String::isNotBlank)
                ?: reportBvid
                ?: reply.arc.bvid.takeIf(String::isNotBlank)
        )
    }

    private fun mapOwner(reply: ViewReply): VideoOwner? {
        val owner = reply.owner
        val name = owner.title.ifBlank { return null }
        val fansText = owner.fans.ifBlank {
            owner.fansNum.takeIf { it > 0L }?.toString().orEmpty()
        }.ifBlank { null }
        return VideoOwner(
            mid = owner.mid,
            name = name,
            fansText = fansText,
            arcCountText = owner.arcCount.ifBlank { null },
            face = owner.face.httpsImageUrl().ifBlank { null }
        )
    }

    private fun mapStat(stat: Stat): VideoStat {
        return VideoStat(
            view = stat.vt.text.ifBlank { stat.vt.value.toString() },
            danmaku = stat.danmaku.text.ifBlank { stat.danmaku.value.toString() },
            reply = stat.reply.toString(),
            like = stat.like.toString(),
            coin = stat.coin.toString(),
            fav = stat.fav.toString(),
            share = stat.share.toString()
        )
    }

    private fun mapPgcStat(
        ogvIntro: OgvIntroduction?,
        pgcData: OgvData?,
        episode: ViewEpisode?
    ): VideoStat {
        val epStat = episode?.takeIf { it.hasStatForUnity() }?.statForUnity
        val playData = ogvIntro?.takeIf { it.hasPlayData() }?.playData
            ?: pgcData?.takeIf { it.hasStat() && it.stat.hasPlayData() }?.stat?.playData
        val view = playData?.text?.ifBlank { playData.value.toString() }
            ?: epStat?.vt?.text?.ifBlank { epStat.vt.value.toString() }
            ?: "0"
        val danmaku = epStat?.danmaku?.text?.ifBlank { epStat.danmaku.value.toString() } ?: "0"
        val fav = ogvIntro?.followers?.ifBlank { null }
            ?: pgcData?.stat?.followers?.ifBlank { null }
            ?: (epStat?.fav ?: 0L).toString()
        return VideoStat(
            view = view,
            danmaku = danmaku,
            reply = (epStat?.reply ?: 0L).toString(),
            like = (epStat?.like ?: 0L).toString(),
            coin = (epStat?.coin ?: 0L).toString(),
            fav = fav,
            share = (epStat?.share ?: 0L).toString()
        )
    }

    private fun mapUgcSeason(season: UgcSeasons): VideoSeason? {
        val title = season.title.ifBlank { season.seasonTitle }.ifBlank { return null }
        val src = VideoTargetTool.relate()
        val sections = season.sectionList.mapNotNull { sec ->
            val eps = sec.episodesList.mapNotNull { ep ->
                val epTitle = ep.title.ifBlank { return@mapNotNull null }
                VideoSeasonEpisode(
                    target = VideoTarget.Ugc(aid = ep.aid, cid = ep.cid, src = src),
                    cid = ep.cid,
                    title = epTitle,
                    subTitle = ep.coverRightText.ifBlank { null },
                    cover = ep.cover.httpsImageUrl().ifBlank { null },
                    badge = ep.badge.text.ifBlank { null }
                )
            }
            if (eps.isEmpty()) null else VideoSeasonSection(title = sec.title, eps = eps)
        }
        return VideoSeason(
            title = title,
            subTitle = season.supernatantTitle.ifBlank { season.unionTitle }.ifBlank { null },
            sections = sections
        )
    }

    private fun mapPgcSeason(
        sections: List<SectionData>,
        seasonId: Long,
        subType: Int?
    ): VideoSeason? {
        val src = VideoTargetTool.relate()
        val mapped = sections.mapNotNull { section ->
            val sectionTitle = section.title.ifBlank { "选集" }
            val eps = section.episodesList.mapNotNull { ep ->
                val epId = ep.epId.takeIf { it > 0L } ?: return@mapNotNull null
                val title = formatEpisodeTitle(ep) ?: return@mapNotNull null
                VideoSeasonEpisode(
                    target = VideoTarget.Pgc(
                        aid = ep.aid,
                        cid = ep.cid,
                        epId = epId,
                        seasonId = seasonId.takeIf { it > 0L },
                        subType = subType,
                        src = src
                    ),
                    cid = ep.cid,
                    title = title,
                    subTitle = ep.subtitle.ifBlank { null },
                    cover = ep.cover.httpsImageUrl().ifBlank { null },
                    badge = ep.badgeInfo.text.ifBlank { ep.badge }.ifBlank { null }
                )
            }
            if (eps.isEmpty()) null else VideoSeasonSection(title = sectionTitle, eps = eps)
        }
        if (mapped.isEmpty()) return null
        val primary = sections.first()
        return VideoSeason(
            title = primary.title.ifBlank { "选集" },
            subTitle = primary.more.ifBlank { null },
            sections = mapped
        )
    }

    private fun formatEpisodeTitle(ep: ViewEpisode): String? {
        return ep.showTitle.ifBlank {
            when {
                ep.title.isNotBlank() && ep.longTitle.isNotBlank() -> "第${ep.title}话 ${ep.longTitle}"
                ep.title.isNotBlank() -> "第${ep.title}话"
                ep.longTitle.isNotBlank() -> ep.longTitle
                else -> ""
            }
        }.ifBlank { null }
    }

    private fun mapRelates(cards: List<RelateCard>): List<VideoRelate> {
        return cards.mapNotNull { card ->
            val basic = card.basicInfo
            val title = basic.title.ifBlank { return@mapNotNull null }
            val src = VideoTargetTool.relate(
                trackId = basic.trackId,
                reportFlowData = basic.reportFlowData,
                fromSpmidSuffix = basic.fromSpmidSuffix
            )
            when (card.cardCase) {
                RelateCard.CardCase.AV -> {
                    val aid = basic.id.takeIf { it > 0L }
                        ?: VideoTargetTool.aid(basic.uri)
                        ?: return@mapNotNull null
                    val cid = card.av.cid.takeIf { it > 0L }
                        ?: VideoTargetTool.cid(basic.uri)
                        ?: return@mapNotNull null
                    val ids = ResolvedVideoIds(aid = aid, cid = cid, bvid = VideoTargetTool.bvid(basic.uri))
                    VideoRelate(
                        target = ids.toUgcTarget(src),
                        title = title,
                        cover = basic.cover.httpsImageUrl(),
                        author = basic.author.title.ifBlank { null },
                        durationText = card.av.durationText,
                        viewText = card.av.stat.vt.text.ifBlank { card.av.stat.vt.value.toString() }.takeIf(String::isNotBlank),
                        danmakuText = card.av.stat.danmaku.text.ifBlank { card.av.stat.danmaku.value.toString() }.takeIf(String::isNotBlank),
                        reason = card.av.takeIf { it.hasRcmdReason() }?.rcmdReason?.text?.takeIf(String::isNotBlank)
                    )
                }

                RelateCard.CardCase.BANGUMI -> {
                    val bangumi = card.bangumi
                    val seasonId = bangumi.seasonId.toLong().takeIf { it > 0L }
                        ?: basic.id.takeIf { it > 0L }
                        ?: return@mapNotNull null
                    VideoRelate(
                        target = VideoTarget.Pgc(
                            epId = VideoTargetTool.epId(basic.uri) ?: 0L,
                            seasonId = seasonId,
                            subType = bangumi.seasonType.takeIf { it > 0 },
                            src = src
                        ),
                        title = title,
                        cover = basic.cover.ifBlank { bangumi.newEp.cover }.httpsImageUrl(),
                        author = listOfNotNull(
                            bangumi.rating.score.takeIf(String::isNotBlank)?.let { "${it}分" },
                            bangumi.newEp.indexShow.takeIf(String::isNotBlank)
                        ).joinToString(" · ").takeIf(String::isNotBlank),
                        durationText = null,
                        viewText = bangumi.stat.vt.text.ifBlank {
                            bangumi.stat.vt.value.takeIf { it > 0L }?.toString().orEmpty()
                        }.takeIf(String::isNotBlank),
                        danmakuText = bangumi.stat.danmaku.text.ifBlank {
                            bangumi.stat.danmaku.value.takeIf { it > 0L }?.toString().orEmpty()
                        }.takeIf(String::isNotBlank),
                        reason = bangumi.rcmdReason.takeIf(String::isNotBlank)
                    )
                }

                else -> null
            }
        }
    }

    private fun mapDesc(nodes: List<DescV2>): RichText {
        val text = StringBuilder()
        val spans = mutableListOf<RichTextSpan>()
        for (node in nodes) {
            val raw = node.text
            if (raw.isEmpty()) continue
            if (node.type == DescType.DescTypeAt) {
                val label = if (raw.startsWith('@')) raw else "@$raw"
                val start = text.length
                text.append(label)
                if (node.rid > 0L) {
                    spans += RichTextSpan(
                        start,
                        text.length,
                        RichTextContent.Link(RichTextTarget.User(node.rid, raw.removePrefix("@")))
                    )
                }
                text.append(' ')
            } else {
                text.append(raw)
            }
        }
        val trimmed = text.toString().trim()
        if (trimmed.isEmpty()) return RichText("")
        val lead = text.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val adjusted = spans.mapNotNull { span ->
            val start = (span.start - lead).coerceIn(0, trimmed.length)
            val end = (span.end - lead).coerceIn(start, trimmed.length)
            if (start < end) span.copy(start = start, end = end) else null
        }
        return resolveRichText(RichText(trimmed, adjusted))
    }

    private companion object {
        const val ENDPOINT = "bilibili.app.viewunite.v1.View/View"
        const val FROM_SCENE = "normal"
        const val DEFAULT_QN = 64L
        const val DEFAULT_FNVER = 0L
        const val DEFAULT_FNVAL = 272L
        const val DEFAULT_FORCE_HOST = 0L
        const val DEFAULT_VOICE_BALANCE = 1L
        const val DEFAULT_CLIENT_ATTR = 0L
        const val SHORT_EDGE = "1080"
        const val LONG_EDGE = "1920"
        val EXTRA_CONTENT = mapOf(
            "autoplay" to "0",
            "questionaire_info" to "",
            "nature_ad" to "",
            "is_from_ugc_season" to "false",
            "reply_down_style" to "0"
        )
    }
}
