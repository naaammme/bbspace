package com.naaammme.bbspace.core.comment

import android.text.format.DateFormat
import com.bapis.bilibili.main.community.reply.v1.DetailListReply
import com.bapis.bilibili.main.community.reply.v1.DetailListReq
import com.bapis.bilibili.main.community.reply.v1.DialogListReply
import com.bapis.bilibili.main.community.reply.v1.DialogListReq
import com.bapis.bilibili.main.community.reply.v1.MainListReply
import com.bapis.bilibili.main.community.reply.v1.MainListReq
import com.bapis.bilibili.main.community.reply.v1.Mode
import com.bapis.bilibili.main.community.reply.v1.ReplyInfo
import com.bapis.bilibili.main.community.reply.v1.ReplyInfoReply
import com.bapis.bilibili.main.community.reply.v1.ReplyInfoReq
import com.bapis.bilibili.main.community.reply.v1.TranslateReplyReq
import com.bapis.bilibili.main.community.reply.v1.TranslateReplyResp
import com.bapis.bilibili.main.community.reply.v1.WordSearchParam
import com.bapis.bilibili.pagination.FeedPagination
import com.google.protobuf.MessageLite
import com.google.protobuf.Parser
import com.naaammme.bbspace.core.common.AuthProvider
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.media.httpsImageUrl
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.published.PublishedRecordRepository
import com.naaammme.bbspace.core.model.COMMENT_FILTER_ALL
import com.naaammme.bbspace.core.model.CommentDialogPage
import com.naaammme.bbspace.core.model.CommentFilterTag
import com.naaammme.bbspace.core.model.CommentMedal
import com.naaammme.bbspace.core.model.CommentPage
import com.naaammme.bbspace.core.model.CommentPicture
import com.naaammme.bbspace.core.model.CommentReply
import com.naaammme.bbspace.core.model.CommentReplyDetailPage
import com.naaammme.bbspace.core.model.CommentSort
import com.naaammme.bbspace.core.model.CommentSubject
import com.naaammme.bbspace.core.model.CommentUser
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_COMMENT
import com.naaammme.bbspace.core.model.PublishedRecord
import com.naaammme.bbspace.core.model.PublishedRecordKeyTool
import com.naaammme.bbspace.core.model.RichText
import com.naaammme.bbspace.core.model.RichTextContent
import com.naaammme.bbspace.core.model.RichTextTarget
import com.naaammme.bbspace.core.model.resolveRichText
import com.naaammme.bbspace.infra.grpc.BiliGrpcClient
import com.naaammme.bbspace.infra.grpc.GrpcFrameCodec
import com.naaammme.bbspace.infra.grpc.GrpcHeaderBuilder
import com.naaammme.bbspace.infra.network.BiliApiException
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import com.naaammme.bbspace.infra.network.BiliRestProfile
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Calendar

@Singleton
class CommentRepository @Inject constructor(
    private val grpcClient: BiliGrpcClient,
    private val okHttpClient: OkHttpClient,
    private val grpcHeaderBuilder: GrpcHeaderBuilder,
    private val restClient: BiliRestClient,
    private val restParamBuilder: BiliRestParamBuilder,
    private val authProvider: AuthProvider,
    private val publishedRecordRepo: PublishedRecordRepository
) {

    suspend fun setReplyLiked(
        subject: CommentSubject,
        rpid: Long,
        liked: Boolean,
        sort: CommentSort
    ) {
        val accessToken = authProvider.accessToken
        check(accessToken.isNotBlank()) { "请先登录" }
        val source = subject.source
        val ts = System.currentTimeMillis() / 1000L
        restClient.postSigned(
            url = "${BiliConstants.BASE_URL_API}$ACTION_ENDPOINT",
            params = restParamBuilder.app(BiliRestProfile.APP, ts, accessToken) + buildMap {
                put("oid", subject.oid.toString())
                put("type", subject.type.toString())
                put("rpid", rpid.toString())
                put("action", if (liked) "1" else "0")
                put("from", source.from)
                put("scene", source.scene)
                put("ordering", if (source.scene == "main") sort.toOrdering() else "")
                put("spmid", source.spmid)
                source.fromSpmid?.let { put("from_spmid", it) }
            },
            profile = BiliRestProfile.APP
        )
    }

    suspend fun deleteReply(
        subject: CommentSubject,
        rpid: Long
    ) {
        val accessToken = authProvider.accessToken
        check(accessToken.isNotBlank()) { "请先登录" }
        val ts = System.currentTimeMillis() / 1000L
        restClient.postSigned(
            url = "${BiliConstants.BASE_URL_API}$DEL_ENDPOINT",
            params = restParamBuilder.app(BiliRestProfile.APP, ts, accessToken) + mapOf(
                "oid" to subject.oid.toString(),
                "type" to subject.type.toString(),
                "rpid" to rpid.toString()
            ),
            profile = BiliRestProfile.APP
        )
    }

    suspend fun publishReply(
        subject: CommentSubject,
        message: String,
        rootRpid: Long = 0L,
        parentRpid: Long = 0L,
        sort: CommentSort = CommentSort.HOT,
        scene: String = if (rootRpid > 0L || parentRpid > 0L) "detail" else subject.source.scene,
        pictures: String? = null
    ): CommentReply {
        val accessToken = authProvider.accessToken
        check(accessToken.isNotBlank()) { "请先登录" }
        val ts = System.currentTimeMillis() / 1000L
        val json = restClient.postSigned(
            url = "${BiliConstants.BASE_URL_API}$ADD_ENDPOINT",
            params = restParamBuilder.app(BiliRestProfile.APP, ts, accessToken) + buildMap {
                put("oid", subject.oid.toString())
                put("type", subject.type.toString())
                put("plat", "2")
                put("from", subject.source.from)
                put("message", message.trim())
                put("ordering", sort.toOrdering())
                put("scene", scene)
                put("sync_to_dynamic", "false")
                put("has_vote_option", "false")
                if (rootRpid > 0L) {
                    put("root", rootRpid.toString())
                }
                if (parentRpid > 0L) {
                    put("parent", parentRpid.toString())
                }
                subject.source.goTo?.takeIf(String::isNotBlank)?.let { value ->
                    put("goto", value)
                }
                put("spmid", subject.source.spmid)
                put("from_spmid", subject.source.fromSpmid.orEmpty())
                subject.source.trackId?.takeIf(String::isNotBlank)?.let { value ->
                    put("track_id", value)
                }
                if (pictures != null) {
                    put("pictures", pictures)
                }
            },
            profile = BiliRestProfile.APP
        )
        val reply = json.optJSONObject("data")
            ?.optJSONObject("reply")
            ?: error("发评响应缺少评论数据")
        runCatching {
            publishedRecordRepo.save(mapPublishedRecord(reply))
        }.onFailure { err ->
            Logger.e(TAG, err) { "save published record failed" }
        }
        return mapPublishedReply(reply)
    }

    suspend fun fetchMainPage(
        subject: CommentSubject,
        sort: CommentSort = CommentSort.HOT,
        filterTag: String = COMMENT_FILTER_ALL,
        offset: String = ""
    ): CommentPage {
        val reply = callCommentGrpc(
            endpoint = ENDPOINT,
            requestBytes = buildReq(subject, sort, filterTag, offset).toByteArray(),
            parser = MainListReply.parser()
        )
        return withContext(Dispatchers.Default) {
            mapPage(
                subject = subject,
                reqSort = sort,
                filterTag = filterTag,
                reply = reply
            )
        }
    }

    suspend fun fetchReplyDetail(
        subject: CommentSubject,
        rootRpid: Long,
        rpid: Long,
        sort: CommentSort = CommentSort.HOT,
        offset: String = ""
    ): CommentReplyDetailPage {
        val reply = callCommentGrpc(
            endpoint = DETAIL_ENDPOINT,
            requestBytes = buildDetailReq(
                subject = subject,
                rootRpid = rootRpid,
                rpid = rpid,
                sort = sort,
                offset = offset
            ).toByteArray(),
            parser = DetailListReply.parser()
        )
        return withContext(Dispatchers.Default) {
            val nextOffset = reply.paginationReply.nextOffset.ifBlank { null }
            val root = mapReply(reply.root) ?: error("评论详情缺少根评论")
            CommentReplyDetailPage(
                root = root,
                upMid = reply.subjectControl.upMid,
                count = root.replyCount,
                sort = sort,
                canSwitchSort = reply.subjectControl.switcherType > 0L,
                items = mapChildReplies(reply.root.repliesList),
                nextOffset = nextOffset
            )
        }
    }

    suspend fun fetchReplyDialog(
        subject: CommentSubject,
        rootRpid: Long,
        dialogId: Long,
        offset: String = ""
    ): CommentDialogPage {
        val reply = callCommentGrpc(
            endpoint = DIALOG_ENDPOINT,
            requestBytes = DialogListReq.newBuilder()
                .setOid(subject.oid)
                .setType(subject.type)
                .setRoot(rootRpid)
                .setDialog(dialogId)
                .setPagination(FeedPagination.newBuilder().setOffset(offset).build())
                .setExtra(buildExtra(subject))
                .setAdExtra("")
                .build()
                .toByteArray(),
            parser = DialogListReply.parser()
        )
        return withContext(Dispatchers.Default) {
            CommentDialogPage(
                items = mapChildReplies(reply.repliesList),
                nextOffset = reply.paginationReply.nextOffset.ifBlank { null }
            )
        }
    }

    suspend fun fetchTranslatedReply(
        subject: CommentSubject,
        rpid: Long
    ): String? {
        val reply = callCommentGrpc(
            endpoint = TRANSLATE_ENDPOINT,
            requestBytes = TranslateReplyReq.newBuilder()
                .setType(subject.type)
                .setOid(subject.oid)
                .addRpids(rpid)
                .build()
                .toByteArray(),
            parser = TranslateReplyResp.parser()
        )
        return withContext(Dispatchers.Default) {
            reply.translatedRepliesMap[rpid]?.translatedContent?.message?.trim()
        }
    }

    suspend fun fetchReplyInfo(rpid: Long): CommentReply? {
        val reply = callCommentGrpc(
            endpoint = REPLY_INFO_ENDPOINT,
            requestBytes = ReplyInfoReq.newBuilder()
                .setRpid(rpid)
                .setScene(ReplyInfoReq.ReplyInfoScene.Insert)
                .build()
                .toByteArray(),
            parser = ReplyInfoReply.parser()
        )
        val info = withContext(Dispatchers.Default) {
            if (!reply.hasReply()) return@withContext null
            mapReply(reply.reply) ?: error("ReplyInfo 缺少评论数据")
        }
        publishedRecordRepo.setCommentBanStatus(rpid, info == null)
        return info
    }

    private suspend fun <Resp : MessageLite> callCommentGrpc(
        endpoint: String,
        requestBytes: ByteArray,
        parser: Parser<Resp>
    ): Resp {
        if (authProvider.accessToken.isNotBlank()) {
            return grpcClient.call(
                endpoint = endpoint,
                requestBytes = requestBytes,
                parser = parser
            )
        }
        val encodeResult = GrpcFrameCodec.encode(requestBytes)
        val headers = grpcHeaderBuilder.build(compressed = encodeResult.compressed).toMutableMap().apply {
            // B站未登录时带上这两个头会拿不全评论，这里对评论接口单独去掉
            remove("x-bili-device-bin")
            remove("x-bili-metadata-bin")
        }
        val requestBuilder = Request.Builder()
            .url("${BiliConstants.BASE_URL_APP}/$endpoint")
            .post(encodeResult.frame.toRequestBody(null))
        headers.forEach { (key, value) ->
            requestBuilder.addHeader(key, value)
        }
        return withContext(Dispatchers.IO) {
            okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (response.code != 200) {
                    throw BiliApiException(response.code, "HTTP ${response.code}: ${response.message}")
                }
                val responseBytes = response.body?.bytes()
                    ?: throw BiliApiException(-1, "Empty gRPC response")
                val payload = GrpcFrameCodec.decode(responseBytes, response.header("grpc-encoding"))
                parser.parseFrom(payload)
            }
        }
    }

    private fun buildReq(
        subject: CommentSubject,
        sort: CommentSort,
        filterTag: String,
        offset: String
    ): MainListReq {
        return MainListReq.newBuilder()
            .setOid(subject.oid)
            .setType(subject.type)
            .setExtra(buildExtra(subject))
            .setAdExtra("")
            .setRpid(0L)
            .setSeekRpid(0L)
            .setFilterTagName(filterTag.ifBlank { COMMENT_FILTER_ALL })
            .setMode(sort.toProto())
            .setPagination(
                FeedPagination.newBuilder()
                    .setOffset(offset)
                    .build()
            )
            .setWordSearchParam(
                WordSearchParam.newBuilder()
                    .setShownCount(0L)
                    .build()
            )
            .build()
    }

    private fun buildDetailReq(
        subject: CommentSubject,
        rootRpid: Long,
        rpid: Long,
        sort: CommentSort,
        offset: String
    ): DetailListReq {
        return DetailListReq.newBuilder()
            .setOid(subject.oid)
            .setType(subject.type)
            .setRoot(rootRpid)
            .setRpid(rpid)
            .setMode(sort.toDetailProto())
            .setPagination(
                FeedPagination.newBuilder()
                    .setOffset(offset)
                    .build()
            )
            .setExtra(buildExtra(subject))
            .setAdExtra("")
            .setNeedSubjectTitle(false)
            .build()
    }

    private fun mapPage(
        subject: CommentSubject,
        reqSort: CommentSort,
        filterTag: String,
        reply: MainListReply
    ): CommentPage {
        val pinned = buildPinned(reply)
        val pinnedIds = pinned.mapTo(linkedSetOf()) { it.rpid }
        val items = pinned + reply.repliesList
            .mapNotNull { info -> mapReply(info, includeSubReplies = true) }
            .filterNot { it.rpid in pinnedIds }
        val filterTags = reply.subjectControl.supportFilterTagsList
            .mapNotNull { tag ->
                tag.name.takeIf(String::isNotBlank)?.let(::CommentFilterTag)
            }
        val tags = if (filterTags.isEmpty()) {
            emptyList()
        } else {
            buildList {
                add(CommentFilterTag(COMMENT_FILTER_ALL))
                addAll(filterTags.filterNot { it.name == COMMENT_FILTER_ALL })
            }
        }
        val nextOffset = reply.paginationReply.nextOffset.ifBlank { null }
        return CommentPage(
            subject = subject,
            upMid = reply.subjectControl.upMid,
            title = reply.subjectControl.title.ifBlank { "评论" },
            count = reply.subjectControl.count,
            sort = reqSort,
            canSwitchSort = reply.subjectControl.switcherType > 0L,
            filterTags = tags,
            selectedFilter = filterTag.ifBlank { COMMENT_FILTER_ALL },
            items = items,
            nextOffset = nextOffset,
            endText = reply.paginationEndText.ifBlank { null }
        )
    }

    private fun buildPinned(reply: MainListReply): List<CommentReply> {
        return uniqueReplies(buildList {
            reply.upTop.toReplyIfPresent("UP置顶")?.let(::add)
            reply.adminTop.toReplyIfPresent("官方置顶")?.let(::add)
            reply.voteTop.toReplyIfPresent("投票置顶")?.let(::add)
            reply.topRepliesList.forEach { info ->
                info.toReplyIfPresent(info.topLabel())?.let(::add)
            }
        })
    }

    private fun uniqueReplies(items: List<CommentReply>): List<CommentReply> {
        if (items.size < 2) return items
        val map = LinkedHashMap<Long, CommentReply>(items.size)
        items.forEach { reply ->
            map.putIfAbsent(reply.rpid, reply)
        }
        return map.values.toList()
    }

    private fun ReplyInfo.toReplyIfPresent(topLabel: String?): CommentReply? {
        if (id <= 0L) return null
        return mapReply(
            info = this,
            topLabel = topLabel,
            includeSubReplies = true
        )
    }

    private fun mapReply(
        info: ReplyInfo,
        topLabel: String? = null,
        includeSubReplies: Boolean = false
    ): CommentReply? {
        if (info.id <= 0L) return null
        val user = info.member
        val name = user.name.ifBlank {
            if (info.mid > 0L) {
                "用户${info.mid}"
            } else {
                "匿名用户"
            }
        }
        val pictures = info.content.picturesList.mapNotNull { picture ->
            picture.imgSrc.takeIf(String::isNotBlank)?.let { url ->
                CommentPicture(
                    url = url.httpsImageUrl(),
                    width = picture.imgWidth.toFloat(),
                    height = picture.imgHeight.toFloat()
                )
            }
        }
        val medal = user.fansMedalName.takeIf(String::isNotBlank)?.let { medalName ->
            CommentMedal(
                name = medalName,
                level = user.fansMedalLevel.toInt()
            )
        }
        val content = info.content
        val parent = info.parentReplyMember
        val emotes = buildMap {
            content.emotesMap.forEach { (token, emote) ->
                replyEmote(emote.webpUrl, emote.gifUrl, emote.url, emote.size)
                    ?.let { put(emote.text.ifBlank { token }, it) }
            }
        }
        val links = buildMap {
            content.urlsMap.forEach { (token, link) ->
                if (!link.extra.isWordSearch) {
                    put(token, replyLink(token, link.appUrlSchema, link.pcUrl, link.title))
                }
            }
        }
        val richContent = resolveRichText(
            content = RichText(content.message.trim()),
            emotes = emotes,
            links = links,
            mentions = content.atNameToMidMap
        )
        return CommentReply(
            rpid = info.id,
            rootRpid = info.root,
            parentRpid = info.parent,
            dialogId = info.dialog,
            content = richContent,
            likeCount = info.like,
            isLiked = info.replyControl.action == 1L,
            replyCount = info.count,
            timeText = formatReplyTime(info.ctime),
            locationText = formatReplyLocation(info.replyControl.location),
            topLabel = topLabel ?: info.topLabel(),
            replyEntryText = info.replyControl.subReplyEntryText.ifBlank { null },
            parentUser = parent.name.takeIf(String::isNotBlank)?.let { CommentUser(parent.mid, it) },
            user = CommentUser(
                mid = info.mid,
                name = name,
                face = user.face.httpsImageUrl().ifBlank { null },
                level = user.level.toInt().takeIf { it > 0 },
                vipLabel = user.vipLabelText.ifBlank { null },
                medal = medal
            ),
            pictures = pictures,
            subReplies = if (includeSubReplies) mapChildReplies(info.repliesList) else emptyList()
        )
    }

    private fun mapPublishedReply(reply: JSONObject): CommentReply {
        val member = reply.optJSONObject("member")
        val content = reply.optJSONObject("content")
        val parent = reply.optJSONObject("parent_reply_member")
        val replyControl = reply.optJSONObject("reply_control")
        val vip = member?.optJSONObject("vip")
        val emotes = mapReplyEmotes(content?.optJSONObject("emotes"))
        val mentions = content?.optJSONObject("at_name_to_mid")?.let { atMap ->
            buildMap {
                atMap.keys().forEach { atName ->
                    atMap.optString(atName).toLongOrNull()?.let { put(atName, it) }
                }
            }
        }.orEmpty()
        val links = content?.optJSONObject("jump_url")?.let { jumpMap ->
            buildMap {
                jumpMap.keys().forEach { token ->
                    val link = jumpMap.optJSONObject(token) ?: return@forEach
                    put(token, replyLink(token, link.optString("app_url_schema"), link.optString("pc_url"), link.optString("title")))
                }
            }
        }.orEmpty()
        val richContent = resolveRichText(
            content = RichText(content?.optString("message").orEmpty().trim()),
            emotes = emotes,
            links = links,
            mentions = mentions
        )
        val mid = reply.optLong("mid").takeIf { it > 0L }
            ?: member?.optString("mid")?.toLongOrNull()
            ?: 0L
        val name = member?.optString("uname").orEmpty().ifBlank {
            if (mid > 0L) {
                "用户$mid"
            } else {
                "匿名用户"
            }
        }
        return CommentReply(
            rpid = reply.optLong("rpid"),
            rootRpid = reply.optLong("root"),
            parentRpid = reply.optLong("parent"),
            dialogId = reply.optLong("dialog"),
            content = richContent,
            likeCount = reply.optLong("like"),
            isLiked = reply.optInt("action") == 1,
            replyCount = reply.optLong("count"),
            timeText = formatReplyTime(reply.optLong("ctime")),
            locationText = formatReplyLocation(replyControl?.optString("location").orEmpty()),
            parentUser = parent?.let { parentObj ->
                parentObj.optString("name").takeIf(String::isNotBlank)?.let { parentName ->
                    CommentUser(parentObj.optString("mid").toLongOrNull() ?: 0L, parentName)
                }
            },
            user = CommentUser(
                mid = mid,
                name = name,
                face = member?.optString("avatar").orEmpty().httpsImageUrl().ifBlank { null },
                level = member?.optJSONObject("level_info")
                    ?.optInt("current_level")
                    ?.takeIf { it > 0 },
                vipLabel = vip?.optJSONObject("label")
                    ?.optString("text")
                    ?.takeIf(String::isNotBlank)
            )
        )
    }

    private fun mapPublishedRecord(reply: JSONObject): PublishedRecord {
        val member = reply.getJSONObject("member")
        val content = reply.getJSONObject("content")
        val pictures = content.optJSONArray("pictures")
        val itemId = reply.getLong("rpid")
        return PublishedRecord(
            key = PublishedRecordKeyTool.comment(itemId),
            kind = PUBLISHED_RECORD_KIND_COMMENT,
            itemId = itemId,
            targetId = reply.getLong("oid"),
            targetType = reply.getLong("type"),
            senderMid = reply.getLong("mid"),
            senderName = member.getString("uname"),
            senderAvatar = member.getString("avatar"),
            content = content.getString("message").trim(),
            ctime = reply.getLong("ctime"),
            rootId = reply.getLong("root"),
            parentId = reply.getLong("parent"),
            imageListJson = pictures?.takeIf { it.length() > 0 }?.toString()
                ?.replace("\\/", "/") // JSON toString 会把 / 转义为 \/，去掉
        )
    }

    private fun mapChildReplies(items: List<ReplyInfo>): List<CommentReply> {
        return items.asSequence()
            .filter { info ->
                info.id > 0L &&
                    !info.replyControl.invisible &&
                    !info.replyControl.blocked
            }
            .mapNotNull(::mapReply)
            .toList()
    }

    private fun ReplyInfo.topLabel(): String? {
        return when {
            replyControl.isUpTop -> "UP置顶"
            replyControl.isAdminTop -> "官方置顶"
            replyControl.isVoteTop -> "投票置顶"
            else -> null
        }
    }

    private fun CommentSort.toProto(): Mode {
        return when (this) {
            CommentSort.HOT -> Mode.DEFAULT
            CommentSort.TIME -> Mode.MAIN_LIST_TIME
        }
    }

    private fun CommentSort.toDetailProto(): Mode {
        return when (this) {
            CommentSort.HOT -> Mode.DEFAULT
            // 评论详情接口的时间排序枚举和主评论相反,不知道是不是b站程序员搞出来的bug?这里客户端需要兼容
            CommentSort.TIME -> Mode.MAIN_LIST_HOT
        }
    }

    private fun CommentSort.toOrdering(): String {
        return when (this) {
            CommentSort.HOT -> "heat"
            CommentSort.TIME -> "time"
        }
    }

    private fun buildExtra(subject: CommentSubject): String {
        val spmid = subject.source.spmid.jsonEscape()
        val fromSpmid = subject.source.fromSpmid.orEmpty().jsonEscape()
        val trackId = subject.source.trackId.orEmpty().jsonEscape()
        return "{\"spmid\":\"$spmid\",\"from_spmid\":\"$fromSpmid\",\"track_id\":\"$trackId\"}"
    }

    private fun String.jsonEscape(): String {
        return buildString(length) {
            this@jsonEscape.forEach { ch ->
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
        }
    }

    private fun formatReplyTime(ctime: Long): String {
        if (ctime <= 0L) return ""
        val timeMs = ctime * 1000L
        val diffMs = (System.currentTimeMillis() - timeMs).coerceAtLeast(0L)
        if (diffMs < MINUTE_MS) return "刚刚"
        if (diffMs < HOUR_MS) return "${diffMs / MINUTE_MS}分钟前"
        if (diffMs < DAY_MS) return "${diffMs / HOUR_MS}小时前"
        val nowCal = Calendar.getInstance()
        val targetCal = Calendar.getInstance().apply {
            timeInMillis = timeMs
        }
        val dayDiff = dayDiff(targetCal, nowCal)
        return when {
            dayDiff == 1 -> "昨天 ${DateFormat.format("HH:mm", timeMs)}"
            dayDiff in 2..3 -> "${dayDiff}天前"
            nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR) -> {
                DateFormat.format("MM-dd", timeMs).toString()
            }
            else -> DateFormat.format("yyyy-MM-dd", timeMs).toString()
        }
    }

    private fun formatReplyLocation(raw: String): String {
        return raw.trim()
            .replace("IP属地：", "")
            .replace("IP属地:", "")
            .trim()
    }

    private fun mapReplyEmotes(emotes: JSONObject?): Map<String, RichTextContent.Emote> =
        if (emotes == null) emptyMap() else buildMap {
            emotes.keys().forEach { token ->
                val emote = emotes.optJSONObject(token) ?: return@forEach
                replyEmote(emote.optString("webp_url"), emote.optString("gif_url"), emote.optString("url"), emote.optLong("size"))
                    ?.let { put(emote.optString("text").ifBlank { token }, it) }
            }
        }

    private fun replyEmote(webp: String, gif: String, url: String, size: Long): RichTextContent.Emote? =
        webp.ifBlank { gif }.ifBlank { url }.httpsImageUrl().ifBlank { null }
            ?.let { RichTextContent.Emote(it, if (size > 1L) 1.5f else 1f) }

    private fun replyLink(token: String, schema: String, pcUrl: String, title: String): RichTextContent.Link {
        val url = schema.ifBlank { pcUrl }.ifBlank {
            if (BV_AV_REGEX.matches(token)) "https://www.bilibili.com/video/$token" else token
        }
        return RichTextContent.Link(RichTextTarget.Url(url), title.takeIf(String::isNotBlank))
    }

    private fun dayDiff(
        from: Calendar,
        to: Calendar
    ): Int {
        val fromDay = (from.clone() as Calendar).apply { clearTime() }.timeInMillis
        val toDay = (to.clone() as Calendar).apply { clearTime() }.timeInMillis
        return ((toDay - fromDay) / DAY_MS).toInt()
    }

    private fun Calendar.clearTime() {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    suspend fun uploadImage(
        imageData: ByteArray,
        pos: Int,
        mimeType: String
    ): JSONObject {
        val accessKey = authProvider.accessToken
        check(accessKey.isNotBlank()) { "请先登录" }
        val ext = when {
            mimeType.contains("png", ignoreCase = true) -> "png"
            mimeType.contains("gif", ignoreCase = true) -> "gif"
            mimeType.contains("webp", ignoreCase = true) -> "webp"
            else -> "jpg"
        }
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("biz", "new_dyn")
            .addFormDataPart("pos", pos.toString())
            .addFormDataPart("access_key", accessKey)
            .addFormDataPart("category", "daily")
            .addFormDataPart("file_up", "image_$pos.$ext", imageData.toRequestBody(mimeType.toMediaType()))
            .build()
        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url("${BiliConstants.BASE_URL_API}$UPLOAD_ENDPOINT")
                .post(body)
                .build()
            okHttpClient.newCall(request).execute().use { resp ->
                val json = JSONObject(resp.body?.string() ?: throw BiliApiException(-1, "Empty upload response"))
                val code = json.optInt("code", -1)
                if (code != 0) {
                    throw BiliApiException(code, json.optString("message", "图片上传失败"))
                }
                json
            }
        }
    }

    private companion object {
        const val MINUTE_MS = 60_000L
        const val HOUR_MS = 3_600_000L
        const val DAY_MS = 86_400_000L
        const val ENDPOINT = "bilibili.main.community.reply.v1.Reply/MainList"
        const val DETAIL_ENDPOINT = "bilibili.main.community.reply.v1.Reply/DetailList"
        const val DIALOG_ENDPOINT = "bilibili.main.community.reply.v1.Reply/DialogList"
        const val REPLY_INFO_ENDPOINT = "bilibili.main.community.reply.v1.Reply/ReplyInfo"
        const val TRANSLATE_ENDPOINT = "bilibili.main.community.reply.v1.Reply/TranslateReply"
        const val ADD_ENDPOINT = "/x/v2/reply/add"
        const val ACTION_ENDPOINT = "/x/v2/reply/action"
        const val DEL_ENDPOINT = "/x/v2/reply/del"
        const val UPLOAD_ENDPOINT = "/x/dynamic/feed/draw/upload_bfs"
        const val TAG = "CommentRepo"
        val BV_AV_REGEX = Regex("""^(?:BV[0-9A-Za-z]+|av\d+)$""")
    }
}
