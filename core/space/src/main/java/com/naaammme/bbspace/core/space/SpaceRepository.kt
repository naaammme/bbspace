package com.naaammme.bbspace.core.space

import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.media.httpsImageUrl
import com.naaammme.bbspace.core.auth.AuthStore
import com.naaammme.bbspace.core.model.SpaceArchivePage
import com.naaammme.bbspace.core.model.SpaceHome
import com.naaammme.bbspace.core.model.SpaceLevelExp
import com.naaammme.bbspace.core.model.SpaceLiveEntry
import com.naaammme.bbspace.core.model.SpaceOrderOption
import com.naaammme.bbspace.core.model.SpaceProfile
import com.naaammme.bbspace.core.model.SpaceRoute
import com.naaammme.bbspace.core.model.SpaceVideo
import com.naaammme.bbspace.core.model.RelationUser
import com.naaammme.bbspace.core.model.VideoTarget
import com.naaammme.bbspace.core.model.VideoTargetTool
import com.naaammme.bbspace.infra.crypto.BiliSessionId
import com.naaammme.bbspace.infra.grpc.BiliGrpcClient
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import com.naaammme.bbspace.infra.network.BiliRestProfile
import com.bapis.bilibili.app.archive.middleware.v1.PlayerArgs
import com.bapis.bilibili.app.archive.middleware.v1.QnPolicy
import com.bapis.bilibili.app.interfaces.v1.Arc as SpaceSearchArc
import com.bapis.bilibili.app.interfaces.v1.SearchArchiveReply
import com.bapis.bilibili.app.interfaces.v1.SearchArchiveReq
import com.bapis.bilibili.relation.interfaces.Act
import com.bapis.bilibili.relation.interfaces.FollowingReq
import com.bapis.bilibili.relation.interfaces.ModifyRelationReply
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Singleton
class SpaceRepository @Inject constructor(
    private val restClient: BiliRestClient,
    private val restParamBuilder: BiliRestParamBuilder,
    private val authStore: AuthStore,
    private val grpcClient: BiliGrpcClient
) {

    // 空间页专用的关系操作与空间数据请求放在同一职责模块，避免为薄封装增加独立模块。
    private suspend fun modifyRelationAct(fid: Long, act: Act) {
        val req = FollowingReq.newBuilder()
            .setFid(fid)
            .setAct(act)
            .setSource(31)
            .setSpmid("main.space.0.0")
            .setExtendContent("{\"entity\":\"user\",\"entity_id\":\"$fid\"}")
            .setActionId(BiliSessionId.polarisAction())
            .build()
        grpcClient.call(
            endpoint = MODIFY_RELATION_ENDPOINT,
            requestBytes = req.toByteArray(),
            parser = ModifyRelationReply.parser()
        )
    }

    suspend fun modifyRelation(fid: Long, isFollow: Boolean) {
        modifyRelationAct(fid, if (isFollow) Act.ACT_ADD_FOLLOWING else Act.ACT_DEL_FOLLOWING)
    }

    suspend fun modifyBlacklist(fid: Long, isBlack: Boolean) {
        modifyRelationAct(fid, if (isBlack) Act.ACT_ADD_BLACK else Act.ACT_DEL_BLACK)
    }

    suspend fun fetchHome(route: SpaceRoute): SpaceHome {
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_APP}$SPACE_HOME_ENDPOINT",
            params = buildHomeParams(route),
            profile = BiliRestProfile.APP
        )
        return withContext(Dispatchers.Default) {
            parseHome(route, json)
        }
    }

    suspend fun fetchArchive(
        mid: Long,
        order: String,
        cursorAid: Long? = null,
        fromViewAid: Long? = null
    ): SpaceArchivePage {
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_APP}$SPACE_ARCHIVE_CURSOR_ENDPOINT",
            params = buildArchiveParams(mid, order, cursorAid, fromViewAid),
            profile = BiliRestProfile.APP
        )
        return withContext(Dispatchers.Default) {
            parseArchivePage(json)
        }
    }

    suspend fun searchArchive(
        mid: Long,
        keyword: String,
        page: Int = 1
    ): SpaceArchivePage {
        val req = SearchArchiveReq.newBuilder()
            .setKeyword(keyword)
            .setMid(mid)
            .setPn(page.toLong())
            .setPs(PAGE_SIZE.toLong())
            .setPlayerArgs(SEARCH_PLAYER_ARGS)
            .build()
        val resp = grpcClient.call(
            endpoint = SEARCH_ARCHIVE_ENDPOINT,
            requestBytes = req.toByteArray(),
            parser = SearchArchiveReply.parser()
        )
        return withContext(Dispatchers.Default) {
            SpaceArchivePage(
                videos = resp.archivesList.mapNotNull(::mapSearchArchive),
                orders = emptyList(),
                hasMore = resp.archivesList.isNotEmpty() && page.toLong() * PAGE_SIZE < resp.total
            )
        }
    }

    private fun mapSearchArchive(item: SpaceSearchArc): SpaceVideo? {
        if (!item.hasArchive()) return null
        val arc = item.archive
        val uri = item.uri
        val aid = arc.aid.takeIf { it > 0L } ?: VideoTargetTool.aid(uri) ?: return null
        val cid = arc.firstCid.takeIf { it > 0L } ?: VideoTargetTool.cid(uri) ?: return null
        val title = arc.title.ifBlank { return null }
        val cover = arc.pic.httpsImageUrl().ifBlank { return null }
        return SpaceVideo(
            aid = aid,
            cid = cid,
            target = VideoTarget.Ugc(
                aid = aid,
                cid = cid,
                bvid = VideoTargetTool.bvid(arc.shortLinkV2) ?: VideoTargetTool.bvid(uri),
                src = VideoTargetTool.space()
            ),
            title = title,
            cover = cover,
            author = arc.author.name.ifBlank { null },
            categoryName = arc.typeName.ifBlank { null },
            durationSec = arc.duration.coerceAtLeast(0L),
            viewText = item.viewContent.ifBlank { arc.stat.view.toString() },
            danmakuText = arc.stat.danmaku.takeIf { it > 0 }?.toString(),
            publishTimeText = item.publishTimeText.ifBlank { null }
        )
    }

    private fun buildHomeParams(route: SpaceRoute): Map<String, String> = buildMap {
        putCommonParams(route.fromViewAid)
        if (route.mid > 0L) {
            put("vmid", route.mid.toString())
            put("from", route.from.toString())
        } else {
            val name = route.name?.takeIf(String::isNotBlank)
                ?: throw IllegalArgumentException("space name is required when mid <= 0")
            put("name", name)
        }
    }

    private fun buildArchiveParams(
        mid: Long,
        order: String,
        cursorAid: Long?,
        fromViewAid: Long?
    ): Map<String, String> = buildMap {
        putCommonParams(fromViewAid)
        put("vmid", mid.toString())
        put("ps", PAGE_SIZE.toString())
        put("order", order.ifBlank { DEFAULT_ORDER })
        put("sort", SORT_DESC)
        put("include_cursor", FALSE)
        cursorAid?.takeIf { it > 0L }?.let { put("aid", it.toString()) }
    }

    private fun MutableMap<String, String>.putCommonParams(fromViewAid: Long?) {
        val ts = System.currentTimeMillis() / 1000L
        putAll(restParamBuilder.app(BiliRestProfile.APP, ts, authStore.accessToken))
        put("client_attr", ZERO)
        put("fnval", FNVAL)
        put("fnver", FNVER)
        put("force_host", ZERO)
        put("fourk", ZERO)
        put("local_time", localTime().toString())
        put("player_extra_content", PLAYER_EXTRA_CONTENT)
        put("player_net", PLAYER_NET)
        put("qn", QN)
        put("qn_policy", QN_POLICY)
        put("voice_balance", VOICE_BALANCE)
        fromViewAid?.takeIf { it > 0L }?.let { put("from_view_aid", it.toString()) }
    }

    private fun parseHome(
        route: SpaceRoute,
        json: JSONObject
    ): SpaceHome {
        val data = json.optJSONObject("data")
            ?: throw IllegalStateException("个人空间首页缺少 data")
        return SpaceHome(
            profile = parseProfile(route, data),
            bannerUrl = data.optJSONObject("images")
                ?.optString("imgUrl")
                .orEmpty()
                .httpsImageUrl()
                .ifBlank { null }
        )
    }

    private fun parseArchivePage(json: JSONObject): SpaceArchivePage {
        val data = json.optJSONObject("data")
            ?: throw IllegalStateException("个人空间投稿列表缺少 data")
        return SpaceArchivePage(
            videos = parseVideos(data.optJSONArray("item")),
            orders = parseOrders(data.optJSONArray("order")),
            hasMore = data.optBoolean("has_next")
        )
    }

    private fun parseProfile(
        route: SpaceRoute,
        data: JSONObject
    ): SpaceProfile {
        val card = data.optJSONObject("card")
        val archive = data.optJSONObject("archive")
        val article = data.optJSONObject("article")
        val season = data.optJSONObject("ugc_season")
        val series = data.optJSONObject("series")
        val vip = card?.optJSONObject("vip")
        val levelInfo = card?.optJSONObject("level_info")
        val level = levelInfo?.optInt("current_level") ?: 0
        val likeCount = card?.optJSONObject("likes")?.optLong("like_num") ?: 0L
        val name = card?.optString("name")
            ?.takeIf(String::isNotBlank)
            ?: route.name?.takeIf(String::isNotBlank)
            ?: "个人空间"
        return SpaceProfile(
            mid = card.optLongCompat("mid"),
            name = name,
            face = card?.optString("face").orEmpty().httpsImageUrl().ifBlank { null },
            sign = card?.optString("sign").orEmpty(),
            level = level,
            levelExp = parseLevelExp(levelInfo),
            vipLabel = vip?.takeIf { it.optInt("vipStatus") > 0 }
                ?.optJSONObject("label")
                ?.optString("text")
                ?.takeIf(String::isNotBlank),
            fansCount = card?.optLong("fans") ?: 0L,
            followingCount = card?.optLong("attention") ?: 0L,
            likeCount = likeCount,
            videoCount = archive?.optInt("count") ?: 0,
            articleCount = article?.optInt("count") ?: 0,
            seasonCount = season?.optInt("count") ?: 0,
            seriesCount = series?.optInt("count") ?: 0,
            tags = parseTagTitles(card?.optJSONArray("space_tag")),
            relation = data.optInt("relation", -999),
            guestRelation = data.optInt("guest_relation", -999),
            liveEntry = data.optJSONObject("live")
                ?.takeIf { it.optInt("roomStatus") == 1 }
                ?.let { live ->
                    val isLiving = live.optInt("liveStatus") == 1
                    SpaceLiveEntry(
                        roomId = live.optLongCompat("roomid"),
                        isLiving = isLiving
                    )
                }
        )
    }

    private fun parseLevelExp(levelInfo: JSONObject?): SpaceLevelExp? {
        levelInfo ?: return null
        val current = levelInfo.optInt("current_exp", -1)
        val next = if (levelInfo.isNull("next_exp")) "" else levelInfo.optString("next_exp")
        if (current < 0 || next.isBlank() || (current == 0 && next == "0")) return null
        return SpaceLevelExp(current = current, next = next)
    }

    private fun parseOrders(arr: JSONArray?): List<SpaceOrderOption> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val value = item.optString("value").ifBlank { continue }
                add(
                    SpaceOrderOption(
                        title = item.optString("title").ifBlank { value },
                        value = value
                    )
                )
            }
        }
    }

    private fun parseVideos(arr: JSONArray?): List<SpaceVideo> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val uri = item.optString("uri")
                val aid = item.optLongCompat("param")
                    .takeIf { it > 0L }
                    ?: VideoTargetTool.aid(uri)
                    ?: continue
                val cid = item.optLong("first_cid")
                    .takeIf { it > 0L }
                    ?: VideoTargetTool.cid(uri)
                    ?: continue
                val title = item.optString("title").ifBlank { continue }
                val cover = item.optString("cover").httpsImageUrl().ifBlank { continue }
                val target = VideoTarget.Ugc(
                    aid = aid,
                    cid = cid,
                    bvid = item.optString("bvid").ifBlank { null }
                        ?: VideoTargetTool.bvid(uri),
                    src = VideoTargetTool.space()
                )
                add(
                    SpaceVideo(
                        aid = aid,
                        cid = cid,
                        target = target,
                        title = title,
                        cover = cover,
                        author = item.optString("author").ifBlank { null },
                        badge = item.optJSONArray("badges")?.let { badges ->
                            (0 until badges.length()).firstNotNullOfOrNull { index ->
                                badges.optJSONObject(index)?.optString("text")?.ifBlank { null }
                            }
                        },
                        categoryName = item.optString("tname").ifBlank { null },
                        durationSec = item.optLong("duration").coerceAtLeast(0L),
                        viewText = item.optString("view_content").ifBlank {
                            item.optLong("play").toString()
                        },
                        danmakuText = item.optLong("danmaku")
                            .takeIf { it > 0L }
                            ?.toString(),
                        publishTimeText = item.optString("publish_time_text").ifBlank { null }
                    )
                )
            }
        }
    }

    private fun parseTagTitles(arr: JSONArray?): List<String> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val title = item.optString("title").ifBlank { continue }
                add(title)
            }
        }.distinct()
    }

    private fun localTime(): Int {
        return TimeZone.getDefault().rawOffset / 3_600_000
    }

    private fun JSONObject?.optLongCompat(key: String): Long {
        this ?: return 0L
        return when (val value = opt(key)) {
            is Number -> value.toLong()
            is String -> value.toLongOrNull() ?: 0L
            else -> 0L
        }
    }

    suspend fun fetchRelationUsers(vmid: Long, page: Int, isFans: Boolean): List<RelationUser> {
        val ts = System.currentTimeMillis() / 1000L
        val endpoint = if (isFans) FANS_ENDPOINT else FOLLOWINGS_ENDPOINT
        val params = restParamBuilder.app(BiliRestProfile.APP, ts, authStore.accessToken) + buildMap {
            put("vmid", vmid.toString())
            put("pn", page.toString())
            put("ps", PAGE_SIZE.toString())
            put("scene", "1")
        }
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_API}$endpoint",
            params = params,
            profile = BiliRestProfile.APP
        )
        return withContext(Dispatchers.Default) {
            parseRelationUsers(json)
        }
    }

    private fun parseRelationUsers(json: JSONObject): List<RelationUser> {
        val data = json.optJSONObject("data") ?: return emptyList()
        val list = data.optJSONArray("list") ?: return emptyList()
        if (list.length() == 0) return emptyList()
        var dateFormat: SimpleDateFormat? = null
        return buildList {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val mid = item.optLongCompat("mid")
                if (mid <= 0L) continue
                val uname = item.optString("uname")
                val face = item.optString("face").httpsImageUrl()
                val sign = item.optString("sign")
                val vipObj = item.optJSONObject("vip")
                val isVip = (vipObj?.optInt("vipStatus") ?: 0) > 0
                val vipLabel = vipObj
                    ?.takeIf { isVip }
                    ?.optJSONObject("label")
                    ?.optString("text")
                    ?.takeIf(String::isNotBlank)
                val followTimeText = item.optLongCompat("mtime")
                    .takeIf { it > 0L }
                    ?.let { ts ->
                        val fmt = dateFormat ?: SimpleDateFormat(FOLLOW_TIME_PATTERN, Locale.ROOT).also {
                            dateFormat = it
                        }
                        fmt.format(Date(ts * 1000L))
                    }
                add(
                    RelationUser(
                        mid = mid,
                        uname = uname,
                        face = face,
                        sign = sign,
                        isVip = isVip,
                        vipLabel = vipLabel,
                        followTimeText = followTimeText
                    )
                )
            }
        }
    }
    private companion object {
        const val SPACE_HOME_ENDPOINT = "/x/v2/space"
        const val SPACE_ARCHIVE_CURSOR_ENDPOINT = "/x/v2/space/archive/cursor"
        const val FOLLOWINGS_ENDPOINT = "/x/relation/followings"
        const val FANS_ENDPOINT = "/x/relation/fans"
        const val MODIFY_RELATION_ENDPOINT = "bilibili.relation.interface.v1.RelationInterface/ModifyRelation"
        const val SEARCH_ARCHIVE_ENDPOINT = "bilibili.app.interface.v1.Space/SearchArchive"
        const val PAGE_SIZE = 20
        val SEARCH_PLAYER_ARGS: PlayerArgs = PlayerArgs.newBuilder()
            .setQn(32L)
            .setFnver(0L)
            .setFnval(272L)
            .setForceHost(0L)
            .setVoiceBalance(1L)
            .setQnPolicy(QnPolicy.QN_POLICY_AUTO_QN_ENABLE)
            .setClientAttr(0L)
            .putExtraContent("short_edge", "1080")
            .putExtraContent("long_edge", "1920")
            .build()
        const val DEFAULT_ORDER = "pubdate"
        const val SORT_DESC = "desc"
        const val FALSE = "false"
        const val ZERO = "0"
        const val FNVAL = "272"
        const val FNVER = "0"
        const val PLAYER_NET = "1"
        const val PLAYER_EXTRA_CONTENT = "{\"short_edge\":\"1080\",\"long_edge\":\"1920\"}"
        const val QN = "80"
        const val QN_POLICY = "0"
        const val VOICE_BALANCE = "1"
        const val FOLLOW_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss"
    }
}
