package com.naaammme.bbspace.core.danmaku

import com.bapis.bilibili.community.service.dm.v1.DmSegMobileReply
import com.bapis.bilibili.community.service.dm.v1.DmSegMobileReq
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.common.AuthProvider
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.model.DanmakuItem
import com.naaammme.bbspace.core.model.DanmakuSendOptions
import com.naaammme.bbspace.core.model.MAX_VOD_DANMAKU_LENGTH
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_VIDEO_DANMAKU
import com.naaammme.bbspace.core.model.PublishedRecord
import com.naaammme.bbspace.core.model.PublishedRecordKeyTool
import com.naaammme.bbspace.core.model.ResolvedVideoIds
import com.naaammme.bbspace.core.model.VideoSrc
import com.naaammme.bbspace.core.model.VodDanmakuRequest
import com.naaammme.bbspace.core.model.VodDanmakuSegment
import com.naaammme.bbspace.core.published.PublishedRecordRepository
import com.naaammme.bbspace.core.settings.DanmakuPrefs
import com.naaammme.bbspace.infra.grpc.BiliGrpcClient
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import com.naaammme.bbspace.infra.network.BiliRestProfile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Singleton
class VodDanmakuRepository @Inject constructor(
    private val grpcClient: BiliGrpcClient,
    private val danmakuPrefs: DanmakuPrefs,
    private val restClient: BiliRestClient,
    private val restParams: BiliRestParamBuilder,
    private val authProvider: AuthProvider,
    private val authRepository: AuthRepository,
    private val publishedRecordRepository: PublishedRecordRepository
) {
    /** 返回实际发出的弹幕内容。 */
    suspend fun send(
        content: String,
        ids: ResolvedVideoIds,
        positionMs: Long,
        src: VideoSrc,
        pageActionId: String?,
        options: DanmakuSendOptions
    ): String {
        val accessToken = authProvider.accessToken.takeIf(String::isNotBlank)
            ?: throw IllegalStateException("请先登录后再发送弹幕")
        val senderMid = authProvider.mid
        check(senderMid > 0L) { "当前账号信息无效" }
        check(ids.danmakuReady) { "当前视频暂不支持发送弹幕" }
        val message = content.trim()
        require(message.isNotEmpty()) { "弹幕内容不能为空" }
        require(message.length <= MAX_VOD_DANMAKU_LENGTH) { "弹幕不能超过 $MAX_VOD_DANMAKU_LENGTH 个字符" }

        val response = restClient.postSignedQueryForm(
            url = "${BiliConstants.BASE_URL_API}$POST_ENDPOINT",
            query = restParams.app(BiliRestProfile.APP, System.currentTimeMillis() / 1000, accessToken) + mapOf(
                "aid" to ids.aid.toString(),
                "oid" to ids.cid.toString(),
                "spmid" to SPMID,
                "from_spmid" to src.fromSpmid
            ),
            fields = buildMap {
                put("type", "1")
                put("oid", ids.cid.toString())
                put("progress", positionMs.toString())
                put("color", options.color.toString())
                put("msg", message)
                put("fontsize", options.fontSize.toString())
                put("mode", options.mode.toString())
                put("pool", "0")
                put("plat", "2")
                put("checkbox_type", "0")
                put("avatar", "")
                put("rnd", (0..Int.MAX_VALUE).random().toString())
                pageActionId?.let { put("scm_action_id", it) }
            },
            profile = BiliRestProfile.APP
        )
        val data = response.optJSONObject("data")
        val dmId = data?.optLong("dmid")?.takeIf { it > 0L }
            ?: data?.optString("dmid_str")?.toLongOrNull()?.takeIf { it > 0L }
        if (dmId == null) {
            Logger.w(TAG) { "sent danmaku missing dmid aid=${ids.aid}, cid=${ids.cid}" }
            return message
        }
        runCatching {
            val sender = authRepository.getUserInfo()
            publishedRecordRepository.save(
                PublishedRecord(
                    key = PublishedRecordKeyTool.videoDanmaku(ids.cid, ids.aid, dmId),
                    kind = PUBLISHED_RECORD_KIND_VIDEO_DANMAKU,
                    itemId = dmId,
                    targetId = ids.aid,
                    targetType = ids.cid,
                    senderMid = senderMid,
                    senderName = sender?.name?.ifBlank { null } ?: "我",
                    senderAvatar = sender?.avatar.orEmpty(),
                    content = message,
                    ctime = System.currentTimeMillis() / 1000L,
                    progressMs = positionMs
                )
            )
        }.onFailure { err ->
            Logger.e(TAG, err) { "save published danmaku failed aid=${ids.aid}, cid=${ids.cid}, dmid=$dmId" }
        }
        return message
    }

    suspend fun fetchSegment(request: VodDanmakuRequest): VodDanmakuSegment {
        val reply = withContext(Dispatchers.IO) {
            grpcClient.call(
                endpoint = ENDPOINT,
                requestBytes = buildRequest(request).toByteArray(),
                parser = DmSegMobileReply.parser()
            )
        }
        val weightFilterLevel = danmakuPrefs.weightFilterLevel.get()
        return withContext(Dispatchers.Default) {
            mapReply(request, reply, weightFilterLevel)
        }
    }

    private fun buildRequest(request: VodDanmakuRequest): DmSegMobileReq {
        return DmSegMobileReq.newBuilder()
            .setPid(request.ids.aid)
            .setOid(request.ids.cid)
            .setType(TYPE_VIDEO)
            .setSegmentIndex(request.segmentIndex)
            .setTeenagersMode(0)
            .setPs(request.positionMs.coerceAtLeast(0L))
            .setPe(0L)
            .setPullMode(PULL_MODE)
            .setFromScene(FROM_SCENE)
            .setSpmid(SPMID)
            .setContextExt("""{"duration":${request.durationMs.coerceAtLeast(0L)}}""")
            .build()
    }

    private fun mapReply(
        request: VodDanmakuRequest,
        reply: DmSegMobileReply,
        weightFilterLevel: Int
    ): VodDanmakuSegment {
        val elems = reply.elemsList.asSequence()
            .filter { elem -> elem.weight >= weightFilterLevel }
            .map { elem ->
            DanmakuItem(
                id = elem.id,
                idStr = elem.idStr,
                progressMs = elem.progress,
                mode = elem.mode,
                fontSize = elem.fontsize,
                color = elem.color,
                midHash = elem.midHash,
                content = elem.content,
                createdAtEpochSecond = elem.ctime,
                weight = elem.weight,
                action = elem.action,
                pool = elem.pool,
                attr = elem.attr,
                likeCount = elem.likeCount,
                animation = elem.animation,
                extra = elem.extra,
                colorfulType = elem.colorfulValue,
                type = elem.type,
                oid = elem.oid,
                dmFromType = elem.dmFromValue
            )
        }.toList()

        Logger.d(TAG) {
            "Loaded danmaku segment aid=${request.ids.aid}, cid=${request.ids.cid}, segment=${request.segmentIndex}, elems=${elems.size}"
        }

        return VodDanmakuSegment(
            request = request,
            items = elems,
            state = reply.state,
            segmentRules = reply.segmentRulesList,
            colorfulSources = reply.colorfulSrcList.associate { colorful ->
                colorful.typeValue to colorful.src
            },
            contextSrc = reply.contextSrc
        )
    }

    private companion object {
        const val TAG = "VodDanmakuRepo"
        const val ENDPOINT = "bilibili.community.service.dm.v1.DM/DmSegMobile"
        const val TYPE_VIDEO = 1
        const val PULL_MODE = 1
        const val FROM_SCENE = 11
        const val SPMID = "united.player-video-detail.0.0"
        const val POST_ENDPOINT = "/x/v2/dm/post"
    }
}
