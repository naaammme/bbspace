package com.naaammme.bbspace.core.im

import android.content.Context
import androidx.core.content.edit
import com.bapis.bilibili.app.im.v1.MsgSummary
import com.bapis.bilibili.app.im.v1.Offset
import com.bapis.bilibili.app.im.v1.PaginationParams
import com.bapis.bilibili.app.im.v1.Session
import com.bapis.bilibili.app.im.v1.SessionFilterType
import com.bapis.bilibili.app.im.v1.SessionMainReply
import com.bapis.bilibili.app.im.v1.SessionMainReq
import com.bapis.bilibili.app.im.v1.SessionPageType
import com.bapis.bilibili.app.im.v1.SessionSecondaryReply
import com.bapis.bilibili.app.im.v1.SessionSecondaryReq
import com.bapis.bilibili.app.im.v1.SessionType
import com.bapis.bilibili.app.im.v1.Unread
import com.bapis.bilibili.app.im.v1.UnreadStyle
import com.bapis.bilibili.dagw.component.avatar.common.ResourceSource
import com.bapis.bilibili.dagw.component.avatar.v1.AvatarItem
import com.bapis.bilibili.im.interfaces.v1.ReqSendMsg
import com.bapis.bilibili.im.interfaces.v1.ReqSessionMsg
import com.bapis.bilibili.im.interfaces.v1.ReqUpdateAck
import com.bapis.bilibili.im.interfaces.v1.RspSendMsg
import com.bapis.bilibili.im.interfaces.v1.RspSessionMsg
import com.bapis.bilibili.im.type.Msg
import com.google.protobuf.MessageLite
import com.google.protobuf.Parser
import com.bapis.bilibili.app.dynamic.v2.TextNode
import com.bapis.bilibili.im.gateway.interfaces.v1.Cursor
import com.bapis.bilibili.im.gateway.interfaces.v1.MsgFeedFilterType
import com.bapis.bilibili.im.gateway.interfaces.v1.MsgListReq
import com.bapis.bilibili.im.gateway.interfaces.v1.MsgListRsp
import com.bapis.bilibili.im.gateway.interfaces.v1.MsgTabType
import com.naaammme.bbspace.core.model.User
import com.naaammme.bbspace.core.model.im.MsgFeedCursor
import com.naaammme.bbspace.core.model.im.MsgFeedItem
import com.naaammme.bbspace.core.model.im.MsgFeedPage
import com.naaammme.bbspace.core.model.im.MsgFeedReplyDetails
import com.naaammme.bbspace.core.model.im.MsgFeedTarget
import com.naaammme.bbspace.core.model.MsgFeedFilter
import com.naaammme.bbspace.core.model.MsgFeedTab
import com.naaammme.bbspace.core.model.VideoTarget
import com.naaammme.bbspace.core.model.VideoTargetTool
import com.naaammme.bbspace.core.common.AuthProvider
import com.naaammme.bbspace.core.common.media.httpsImageUrlOrNull
import com.naaammme.bbspace.core.model.ImConversationPage
import com.naaammme.bbspace.core.model.ImMessage
import com.naaammme.bbspace.core.model.ImPage
import com.naaammme.bbspace.core.model.ImPaginationOffset
import com.naaammme.bbspace.core.model.ImPaginationParams
import com.naaammme.bbspace.core.model.ImMsgType
import com.naaammme.bbspace.core.model.ImSessionItem
import com.naaammme.bbspace.core.model.ImSessionTab
import com.naaammme.bbspace.infra.grpc.BiliGrpcClient
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Random
import java.util.UUID

@Singleton
class ImRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val grpcClient: BiliGrpcClient,
    private val authProvider: AuthProvider
) {

    suspend fun fetchSessions(
        tab: ImSessionTab = ImSessionTab.DEFAULT,
        paginationParams: ImPaginationParams? = null
    ): ImPage {
        return when (tab) {
            ImSessionTab.DEFAULT,
            ImSessionTab.FOLLOW -> fetchSessionPage(
                tab = tab,
                endpoint = MAIN_ENDPOINT,
                requestBytes = SessionMainReq.newBuilder()
                    .setFilterType(tab.toFilterType())
                    .apply {
                        paginationParams?.toProto()?.let(::setPaginationParams)
                    }
                    .build()
                    .toByteArray(),
                parser = SessionMainReply.parser(),
                pagination = { it.paginationParams },
                sessions = { it.sessionsList }
            )
            ImSessionTab.STRANGER -> fetchSessionPage(
                tab = tab,
                endpoint = SECONDARY_ENDPOINT,
                requestBytes = SessionSecondaryReq.newBuilder()
                    .setPageType(tab.toPageType())
                    .apply {
                        paginationParams?.toProto()?.let(::setPaginationParams)
                    }
                    .build()
                    .toByteArray(),
                parser = SessionSecondaryReply.parser(),
                pagination = { it.paginationParams },
                sessions = { it.sessionsList }
            )
        }
    }

    suspend fun fetchConversation(
        talkerId: Long,
        sessionType: Int
    ): ImConversationPage {
        val reply = fetchSessionMsgs(
            talkerId = talkerId,
            sessionType = sessionType,
            beginSeqNo = null,
            endSeqNo = null,
            size = DEFAULT_PAGE_SIZE,
            order = ORDER_DESC
        )
        return withContext(Dispatchers.Default) {
            reply.toConversationPage()
        }
    }

    suspend fun fetchOlderMessages(
        talkerId: Long,
        sessionType: Int,
        beforeSeqNo: Long,
        size: Int = 20
    ): ImConversationPage {
        val reply = fetchSessionMsgs(
            talkerId = talkerId,
            sessionType = sessionType,
            beginSeqNo = 0L,
            endSeqNo = beforeSeqNo,
            size = size,
            order = ORDER_DESC
        )
        return withContext(Dispatchers.Default) {
            reply.toConversationPage()
        }
    }

    suspend fun sendConversationMessage(
        talkerId: Long,
        sessionType: Int,
        text: String
    ): ImMessage {
        val mid = authProvider.mid
        require(mid > 0L) { "请先登录" }
        val cliMsgId = buildCliMsgId()
        val req = ReqSendMsg.newBuilder()
            .setMsg(
                Msg.newBuilder()
                    .setSenderUid(mid)
                    .setReceiverType(sessionType)
                    .setReceiverId(talkerId)
                    .setCliMsgId(cliMsgId)
                    .setMsgType(ImMsgType.TEXT)
                    .setContent(JSONObject().put("content", text).toString())
                    .setNewFaceVersion(1)
                    .build()
            )
            .setCookie("")
            .setCookie2("")
            .setErrorCode(0)
            .setDevId(getDeviceId(authProvider.mid))
            .build()
        val reply = grpcClient.call(
            endpoint = SEND_MSG_ENDPOINT,
            requestBytes = req.toByteArray(),
            parser = RspSendMsg.parser()
        )
        return withContext(Dispatchers.Default) {
            reply.toSentMessage(
                talkerId = talkerId,
                fallbackText = text,
                cliMsgId = cliMsgId
            )
        }
    }

    suspend fun updateAck(
        talkerId: Long,
        sessionType: Int,
        ackSeqNo: Long
    ) {
        if (ackSeqNo <= 0L) return
        grpcClient.call(
            endpoint = UPDATE_ACK_ENDPOINT,
            requestBytes = ReqUpdateAck.newBuilder()
                .setTalkerId(talkerId)
                .setSessionType(sessionType)
                .setAckSeqno(ackSeqNo)
                .build()
                .toByteArray(),
            parser = com.bapis.bilibili.im.interfaces.v1.DummyRsp.parser()
        )
    }

    suspend fun fetchMsgFeedList(
        tab: MsgFeedTab = MsgFeedTab.COMMENTS,
        filterType: MsgFeedFilter = MsgFeedFilter.ALL,
        cursor: MsgFeedCursor? = null,
        pageSize: Long = 20,
        includeReplyDetails: Boolean = false
    ): MsgFeedPage {
        require(authProvider.mid > 0L) { "请先登录" }
        val req = MsgListReq.newBuilder()
            .setTabType(if (tab == MsgFeedTab.LIKES) MsgTabType.ReceiveLike else MsgTabType.ReceiveReply)
            .setFilterType(
                if (tab == MsgFeedTab.LIKES) {
                    MsgFeedFilterType.MsgFeed_All
                } else {
                    when (filterType) {
                        MsgFeedFilter.ALL -> MsgFeedFilterType.MsgFeed_All
                        MsgFeedFilter.FOLLOWING -> MsgFeedFilterType.MsgFeed_Following
                    }
                }
            )
            .setPagesize(pageSize)
        
        cursor?.let {
            req.cursor = Cursor.newBuilder()
                .setId(it.id)
                .setTime(it.time)
                .setReplymsgid(it.replymsgid)
                .setIsEnd(it.isEnd)
                .build()
        }

        val reply = grpcClient.call(
            endpoint = MSG_FEED_LIST_ENDPOINT,
            requestBytes = req.build().toByteArray(),
            parser = MsgListRsp.parser()
        )
        return withContext(Dispatchers.Default) {
            val mappedCards = reply.msgCardsList.mapNotNull { card ->
                val id = card.msgId
                val time = card.msgTime
                val item = card.msgItem
                val msg = when {
                    item.hasReplyCard() -> item.replyCard.replyMsg
                    item.hasLikeCard() -> item.likeCard.likeMsg
                    item.hasFavoriteCard() -> item.favoriteCard.favMsg
                    item.hasCoinCard() -> item.coinCard.coinMsg
                    else -> return@mapNotNull null
                }
                val biz = if (item.hasReplyCard()) item.replyCard.replyBiz else null
                val isCommentLike = item.hasLikeCard() && msg.bizType == "reply"
                val isComment = item.hasReplyCard() || isCommentLike
                val actionText = msg.richTextContent.paragraphsList
                    .firstOrNull { it.hasText() }
                    ?.text
                    ?.nodesList
                    ?.lastOrNull()
                    ?.takeIf { it.nodeType == TextNode.TextNodeType.WORDS }
                    ?.rawText
                    ?.trim()
                    .orEmpty()
                MsgFeedItem(
                    msgId = id,
                    msgTime = time,
                    isUnread = msg.isUnread,
                    canOpenDetail = isComment,
                    actionText = actionText,
                    users = msg.usersList.map { u ->
                        User(
                            mid = u.mid,
                            name = u.nickname,
                            avatar = u.avatar.httpsImageUrlOrNull() ?: ""
                        )
                    },
                    coverImage = msg.coverImage.httpsImageUrlOrNull(),
                    subjectId = biz?.subjectId?.takeIf { it > 0L }
                        ?: msg.originId.takeIf { isComment && it > 0L }
                        ?: extractSubjectId(msg.nativeUri),
                    rootId = biz?.rootId ?: extractCommentRootId(msg.nativeUri, msg.itemId),
                    sourceId = biz?.sourceId ?: msg.itemId,
                    businessId = if (isCommentLike) {
                        extractCommentType(msg.nativeUri) ?: if (msg.nativeUri.startsWith("bilibili://video/")) 1L else 17L
                    } else msg.businessId,
                    sourceContent = biz?.sourceContent?.takeIf { it.isNotBlank() } ?: msg.coverText,
                    rootReplyContent = biz?.rootReplyContent.orEmpty(),
                    targetReplyContent = biz?.targetReplyContent.orEmpty(),
                    replyDetails = if (includeReplyDetails && biz != null) {
                        MsgFeedReplyDetails(
                            targetId = biz.targetId,
                            content = biz.sourceContent
                        )
                    } else null,
                    danmakuUri = msg.nativeUri.takeIf { item.hasLikeCard() && msg.bizType == "danmu" },
                    target = if (isComment) null else parseMsgFeedTarget(msg.nativeUri)
                )
            }
            MsgFeedPage(
                cursor = if (reply.hasCursor()) {
                    val c = reply.cursor
                    MsgFeedCursor(
                        id = c.id,
                        time = c.time,
                        replymsgid = c.replymsgid,
                        isEnd = c.isEnd
                    )
                } else null,
                msgCards = mappedCards,
                limitMessage = reply.limit.takeIf { it.limit }?.desc?.ifBlank { "服务端限制了通知读取" }
            )
        }
    }

    private suspend fun fetchSessionMsgs(
        talkerId: Long,
        sessionType: Int,
        beginSeqNo: Long?,
        endSeqNo: Long?,
        size: Int,
        order: Int
    ): RspSessionMsg {
        val req = ReqSessionMsg.newBuilder()
            .setTalkerId(talkerId)
            .setSessionType(sessionType)
            .setSize(size)
            .setOrder(order)
            .setDevId(getDeviceId(authProvider.mid, isFetch = true))
            .apply {
                beginSeqNo?.let(::setBeginSeqno)
                endSeqNo?.let(::setEndSeqno)
            }
            .build()
        return grpcClient.call(
            endpoint = FETCH_SESSION_MSGS_ENDPOINT,
            requestBytes = req.toByteArray(),
            parser = RspSessionMsg.parser()
        )
    }

    private suspend fun <Resp : MessageLite> fetchSessionPage(
        tab: ImSessionTab,
        endpoint: String,
        requestBytes: ByteArray,
        parser: Parser<Resp>,
        pagination: (Resp) -> PaginationParams,
        sessions: (Resp) -> List<Session>
    ): ImPage {
        val reply = grpcClient.call(
            endpoint = endpoint,
            requestBytes = requestBytes,
            parser = parser
        )
        return withContext(Dispatchers.Default) {
            ImPage(
                tabs = IM_TABS,
                currentTab = tab,
                paginationParams = pagination(reply).toModel(),
                sessions = sessions(reply).map(::mapSession)
            )
        }
    }

    private fun mapSession(session: Session): ImSessionItem {
        val talkerId = when (session.id.idCase) {
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.PRIVATE_ID -> session.id.privateId.talkerUid
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.GROUP_ID -> session.id.groupId.groupId
            else -> null
        }
        return ImSessionItem(
            key = buildKey(session, talkerId),
            talkerId = talkerId,
            sessionType = session.toLegacyConversationType(),
            sessionTypeLabel = sessionTypeLabel(session),
            name = session.sessionInfo.sessionName.ifBlank { "未命名会话" },
            avatar = session.sessionInfo.avatar.avatarUrl(),
            summary = session.msgSummary.summaryText(),
            unreadText = session.unread.unreadText(),
            unreadCount = session.unread.number,
            timeMicros = session.timestamp,
            isPinned = session.isPinned,
            isMuted = session.isMuted
        )
    }

    private fun mapMessage(msg: Msg): ImMessage {
        val senderUid = msg.senderUid
        val receiverId = if (msg.receiverType == CONVERSATION_TYPE_SINGLE && senderUid != authProvider.mid) {
            senderUid
        } else {
            msg.receiverId
        }
        val content = msg.parseContent()
        return ImMessage(
            key = msg.msgKey,
            seqNo = msg.msgSeqno,
            senderUid = senderUid,
            receiverId = receiverId,
            msgType = msg.msgType,
            content = content.text,
            imageUrl = content.imageUrl,
            imageWidth = content.imageWidth,
            imageHeight = content.imageHeight,
            timestampSec = msg.timestamp,
            isSelf = senderUid == authProvider.mid,
            isRecalled = msg.sysCancel || msg.msgStatus == RECALL_MSG_STATUS,
            shareCoverUrl = content.shareCoverUrl,
            shareViewCount = content.shareViewCount,
            shareAid = content.shareAid,
            noticeTitle = content.noticeTitle,
            noticeText = content.noticeText,
            noticeActionText = content.noticeActionText,
            noticeCoverUrl = content.noticeCoverUrl,
            noticeDetailText = content.noticeDetailText
        )
    }

    private fun Msg.parseContent(): ImMessageContent {
        if (content.isBlank()) return ImMessageContent("")
        return when (msgType) {
            ImMsgType.TEXT -> ImMessageContent(JSONObject(content).optString("content"))
            ImMsgType.IMAGE -> content.readImageContent()
            in ImMsgType.SHARE_TYPES -> content.readVideoCardContent()
            ImMsgType.NOTICE,
            ImMsgType.SYSTEM_NOTICE -> content.readNoticeContent()
            else -> ImMessageContent("")
        }
    }

    private fun String.readImageContent(): ImMessageContent {
        val obj = JSONObject(this)
        return ImMessageContent(
            text = "",
            imageUrl = obj.optString("url").takeIf(String::isNotBlank),
            imageWidth = obj.optInt("width"),
            imageHeight = obj.optInt("height")
        )
    }

    private fun String.readVideoCardContent(): ImMessageContent {
        val obj = JSONObject(this)
        return ImMessageContent(
            text = obj.optString("title"),
            shareCoverUrl = obj.optString("cover").takeIf(String::isNotBlank)?.httpsImageUrlOrNull(),
            shareViewCount = obj.optLong("view"),
            shareAid = obj.optLong("rid")
        )
    }

    private fun String.readNoticeContent(): ImMessageContent {
        val raw = trim()
        if (raw.isEmpty()) return ImMessageContent("")
        if (raw[0] == '[') return parseNoticeTextArray(raw)
        if (raw[0] != '{') return ImMessageContent("")

        val body = JSONObject(raw).optString("content").takeIf(String::isNotBlank)?.trim() ?: raw
        if (body[0] == '[') return parseNoticeTextArray(body)
        if (body[0] != '{') return ImMessageContent("")

        val obj = JSONObject(body)
        val title = obj.optString("title").takeIf(String::isNotBlank)
        val text = obj.optString("text").takeIf(String::isNotBlank)
        val actionText = obj.optString("jump_text").takeIf(String::isNotBlank)
        val coverUrl = obj.optString("cover").takeIf(String::isNotBlank)
            ?: obj.optJSONObject("biz_content")?.optString("backup_cover")?.takeIf(String::isNotBlank)
        val detailText = obj.optJSONArray("modules")?.let { modules ->
            buildString {
                for (i in 0 until modules.length()) {
                    val module = modules.optJSONObject(i) ?: continue
                    val mt = module.optString("title").takeIf(String::isNotBlank)
                    val md = module.optString("detail").takeIf(String::isNotBlank)
                    if (mt == null && md == null) continue
                    if (isNotEmpty()) append('\n')
                    mt?.let(::append)
                    if (mt != null && md != null) append(' ')
                    md?.let(::append)
                }
            }.takeIf(String::isNotBlank)
        }
        return ImMessageContent(
            text = title ?: text.orEmpty(),
            noticeTitle = title,
            noticeText = text,
            noticeActionText = actionText,
            noticeCoverUrl = coverUrl.httpsImageUrlOrNull(),
            noticeDetailText = detailText
        )
    }

    private fun parseNoticeTextArray(raw: String): ImMessageContent {
        val arr = JSONArray(raw)
        val text = buildString {
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i)?.optString("text")?.takeIf(String::isNotBlank) ?: continue
                if (isNotEmpty()) append('\n')
                append(t)
            }
        }
        return ImMessageContent(
            text = text,
            noticeText = text.takeIf(String::isNotBlank)
        )
    }

    /**
     * B 站服务端在 SyncFetchSessionMsgs 时，会自动过滤掉同 dev_id 发出的消息（默认客户端已有本地记录）。
     * 本项目无本地消息数据库，为避免自己刚发的消息被过滤，必须隔离发送和拉取的设备 ID：
     * - 发送消息：使用主设备 ID
     * - 拉取消息：使用独立的伪造设备 ID，伪装成多端拉取。
     */
    private fun getDeviceId(mid: Long, isFetch: Boolean = false): String {
        val prefs = context.getSharedPreferences("IMFieldsCache$mid", Context.MODE_PRIVATE)
        val key = if (isFetch) "key_fetch_device_id_v2" else "key_device_id_v2"
        return prefs.getString(key, null) ?: UUID.randomUUID().toString().also {
            prefs.edit { putString(key, it) }
        }
    }

    private fun buildCliMsgId(): Long {
        return Random(System.nanoTime()).nextInt(Int.MAX_VALUE - 1).toLong() + 1L
    }

    private data class ImMessageContent(
        val text: String,
        val imageUrl: String? = null,
        val imageWidth: Int = 0,
        val imageHeight: Int = 0,
        val shareCoverUrl: String? = null,
        val shareViewCount: Long = 0L,
        val shareAid: Long = 0L,
        val noticeTitle: String? = null,
        val noticeText: String? = null,
        val noticeActionText: String? = null,
        val noticeCoverUrl: String? = null,
        val noticeDetailText: String? = null
    )

    private fun RspSessionMsg.toMessages(): List<ImMessage> {
        return messagesList
            .filterNot { it.msgType == RECALL_MSG_TYPE && it.msgStatus != RECALL_MSG_STATUS }
            .map(::mapMessage)
    }

    private fun RspSessionMsg.toConversationPage(): ImConversationPage {
        return ImConversationPage(
            messages = toMessages(),
            hasMoreHistory = hasMore == 1
        )
    }

    private fun RspSendMsg.toSentMessage(
        talkerId: Long,
        fallbackText: String,
        cliMsgId: Long
    ): ImMessage {
        return ImMessage(
            key = msgKey.takeIf { it > 0L } ?: cliMsgId,
            seqNo = seqno.takeIf { it > 0L } ?: cliMsgId,
            senderUid = authProvider.mid,
            receiverId = talkerId,
            msgType = ImMsgType.TEXT,
            content = fallbackText,
            timestampSec = System.currentTimeMillis() / 1000L,
            isSelf = true,
            isRecalled = false
        )
    }

    private fun buildKey(
        session: Session,
        talkerId: Long?
    ): String {
        return when (session.id.idCase) {
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.PRIVATE_ID -> "private:${talkerId ?: 0L}"
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.GROUP_ID -> "group:${session.id.groupId.groupId}"
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.FOLD_ID -> "fold:${session.id.foldId.typeValue}"
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.SYSTEM_ID -> "system:${session.id.systemId.typeValue}"
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.CUSTOMER_ID -> {
                "customer:${session.id.customerId.shopType}:${session.id.customerId.shopId}"
            }
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.ID_NOT_SET,
            null -> "unknown:${session.sequenceNumber}:${session.timestamp}"
        }
    }

    private fun Session.toLegacyConversationType(): Int? {
        return when (id.idCase) {
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.PRIVATE_ID -> CONVERSATION_TYPE_SINGLE
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.GROUP_ID -> CONVERSATION_TYPE_GROUP
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.CUSTOMER_ID -> CONVERSATION_TYPE_CUSTOMER
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.SYSTEM_ID -> when (id.systemId.type) {
                SessionType.SESSION_TYPE_UNFOLLOWED -> CONVERSATION_TYPE_UNFOLLOW
                SessionType.SESSION_TYPE_STRANGER -> CONVERSATION_TYPE_STRANGER
                SessionType.SESSION_TYPE_GROUP_FOLD -> CONVERSATION_TYPE_GROUP_FOLD
                SessionType.SESSION_TYPE_AI_FOLD -> CONVERSATION_TYPE_AI
                else -> null
            }
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.FOLD_ID -> when (id.foldId.type) {
                SessionType.SESSION_TYPE_UNFOLLOWED -> CONVERSATION_TYPE_UNFOLLOW
                SessionType.SESSION_TYPE_STRANGER -> CONVERSATION_TYPE_STRANGER
                SessionType.SESSION_TYPE_GROUP_FOLD -> CONVERSATION_TYPE_GROUP_FOLD
                SessionType.SESSION_TYPE_AI_FOLD -> CONVERSATION_TYPE_AI
                else -> null
            }
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.ID_NOT_SET,
            null -> null
        }
    }

    private fun sessionTypeLabel(session: Session): String? {
        val type = when (session.id.idCase) {
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.SYSTEM_ID -> session.id.systemId.type
            com.bapis.bilibili.app.im.v1.SessionId.IdCase.FOLD_ID -> session.id.foldId.type
            else -> SessionType.SESSION_TYPE_UNKNOWN
        }
        return when (type) {
            SessionType.SESSION_TYPE_SYSTEM -> "系统"
            SessionType.SESSION_TYPE_GROUP,
            SessionType.SESSION_TYPE_GROUP_FOLD -> "群聊"
            SessionType.SESSION_TYPE_CUSTOMER_ACCOUNT,
            SessionType.SESSION_TYPE_CUSTOMER_FOLD -> "客服"
            SessionType.SESSION_TYPE_AI_FOLD -> "AI"
            else -> null
        }
    }

    private fun MsgSummary.summaryText(): String {
        val prefix = prefixText.ifBlank { "" }
        val body = rawMsg.ifBlank { "暂无消息" }
        return if (prefix.isBlank()) body else "$prefix $body"
    }

    private fun Unread.unreadText(): String? {
        if (style == UnreadStyle.UNREAD_STYLE_DOT) return "•"
        if (number <= 0L) return null
        return numberShow.ifBlank {
            if (number > MAX_UNREAD_COUNT) {
                "${MAX_UNREAD_COUNT}+"
            } else {
                number.toString()
            }
        }
    }

    private fun AvatarItem.avatarUrl(): String? {
        layersList.firstNotNullOfOrNull { it.imageUrl() }?.let { return it }
        fallbackLayers.imageUrl()?.let { return it }
        return null
    }

    private fun com.bapis.bilibili.dagw.component.avatar.v1.LayerGroup.imageUrl(): String? {
        return layersList.firstNotNullOfOrNull { layer ->
            val resource = layer.resource
            if (resource.resType != com.bapis.bilibili.dagw.component.avatar.v1.BasicLayerResource.ResType.RES_TYPE_IMAGE) {
                return@firstNotNullOfOrNull null
            }
            val imageSrc = resource.resImage.imageSrc
            if (imageSrc.srcType != ResourceSource.SourceType.SRC_TYPE_URL) {
                return@firstNotNullOfOrNull null
            }
            imageSrc.remote.url.takeIf { it.isNotBlank() }.httpsImageUrlOrNull()
        }
    }

    private fun ImSessionTab.toFilterType(): SessionFilterType {
        return when (this) {
            ImSessionTab.DEFAULT -> SessionFilterType.FILTER_DEFAULT
            ImSessionTab.FOLLOW -> SessionFilterType.FILTER_FOLLOW
            ImSessionTab.STRANGER -> error("陌生人页不走 SessionMain")
        }
    }

    private fun ImSessionTab.toPageType(): SessionPageType {
        return when (this) {
            ImSessionTab.STRANGER -> SessionPageType.SESSION_PAGE_TYPE_STRANGER
            else -> error("$title 不走 SessionSecondary")
        }
    }

    private fun PaginationParams.toModel(): ImPaginationParams {
        return ImPaginationParams(
            offsets = offsetsMap.mapValues { (_, offset) ->
                ImPaginationOffset(
                    normalOffset = offset.normalOffset,
                    topOffset = offset.topOffset
                )
            },
            hasMore = hasMore
        )
    }

    private fun ImPaginationParams.toProto(): PaginationParams {
        return PaginationParams.newBuilder()
            .putAllOffsets(
                offsets.mapValues { (_, offset) ->
                    Offset.newBuilder()
                        .setNormalOffset(offset.normalOffset)
                        .setTopOffset(offset.topOffset)
                        .build()
                }
            )
            .setHasMore(hasMore)
            .build()
    }

    private companion object {
        const val MAIN_ENDPOINT = "bilibili.app.im.v1.im/SessionMain"
        const val SECONDARY_ENDPOINT = "bilibili.app.im.v1.im/SessionSecondary"
        const val FETCH_SESSION_MSGS_ENDPOINT = "bilibili.im.interface.v1.ImInterface/SyncFetchSessionMsgs"
        const val SEND_MSG_ENDPOINT = "bilibili.im.interface.v1.ImInterface/SendMsg"
        const val UPDATE_ACK_ENDPOINT = "bilibili.im.interface.v1.ImInterface/UpdateAck"
        const val MSG_FEED_LIST_ENDPOINT = "bilibili.im.gateway.interface.v1.ImGatewayApi/MsgFeedMsgList"
        const val MAX_UNREAD_COUNT = 99
        const val DEFAULT_PAGE_SIZE = 20
        const val ORDER_DESC = 0
        const val CONVERSATION_TYPE_SINGLE = 1
        const val CONVERSATION_TYPE_GROUP = 2
        const val CONVERSATION_TYPE_UNFOLLOW = 102
        const val CONVERSATION_TYPE_GROUP_FOLD = 103
        const val CONVERSATION_TYPE_CUSTOMER = 106
        const val CONVERSATION_TYPE_AI = 107
        const val CONVERSATION_TYPE_STRANGER = 108
        const val RECALL_MSG_STATUS = 1
        const val RECALL_MSG_TYPE = 5

        val IM_TABS = listOf(
            ImSessionTab.DEFAULT,
            ImSessionTab.FOLLOW,
            ImSessionTab.STRANGER
        )

        private val SUBJECT_ID_REGEX = """bilibili://(?:opus/detail|video)/(\d+)""".toRegex()
        private val COMMENT_URI_REGEX = """bilibili://comment/detail/(\d+)/(\d+)/""".toRegex()
        private val COMMENT_ROOT_ID_REGEX = """[?&]comment_root_id=(\d+)""".toRegex()

        private fun parseMsgFeedTarget(nativeUri: String): MsgFeedTarget? {
            val uri = runCatching { URI(nativeUri) }.getOrNull()
                ?.takeIf { it.scheme == "bilibili" }
                ?: return null
            val path = uri.path.orEmpty().trimEnd('/')
            return when (uri.host) {
                "video" -> {
                    val aid = VideoTargetTool.aid(nativeUri)?.takeIf { it > 0L } ?: 0L
                    val bvid = VideoTargetTool.bvid(nativeUri)
                    if (aid <= 0L && bvid == null) return null
                    MsgFeedTarget.Video(
                        target = VideoTarget.Ugc(
                            aid = aid,
                            cid = VideoTargetTool.cid(nativeUri)?.takeIf { it > 0L } ?: 0L,
                            bvid = bvid
                        ),
                        seekToMs = VideoTargetTool.arg(nativeUri, "dm_progress")?.toLongOrNull()?.takeIf { it > 0L }
                    )
                }
                "opus" -> path.removePrefix("/detail/")
                    .takeIf { path.startsWith("/detail/") }
                    ?.toLongOrNull()?.takeIf { it > 0L }
                    ?.let {
                        val opusType = if (VideoTargetTool.arg(nativeUri, "opus_type") == "article") 1 else 0
                        MsgFeedTarget.Dynamic(it.toString(), opusType)
                    }
                "following" -> path.removePrefix("/detail/")
                    .takeIf { path.startsWith("/detail/") }
                    ?.toLongOrNull()?.takeIf { it > 0L }
                    ?.let { MsgFeedTarget.Dynamic(it.toString()) }
                "article" -> path.removePrefix("/v2/").removePrefix("/")
                    .toLongOrNull()?.takeIf { it > 0L }
                    ?.let { MsgFeedTarget.Dynamic(it.toString(), opusType = 1) }
                else -> null
            }
        }

        private fun extractSubjectId(nativeUri: String): Long = SUBJECT_ID_REGEX
            .find(nativeUri)
            ?.groupValues?.get(1)?.toLongOrNull()
            ?: COMMENT_URI_REGEX.find(nativeUri)?.groupValues?.get(2)?.toLongOrNull()
            ?: 0L

        private fun extractCommentType(nativeUri: String): Long? = COMMENT_URI_REGEX
            .find(nativeUri)
            ?.groupValues?.get(1)?.toLongOrNull()

        private fun extractCommentRootId(nativeUri: String, itemId: Long): Long = COMMENT_ROOT_ID_REGEX
            .find(nativeUri)
            ?.groupValues?.get(1)?.toLongOrNull()
            ?: itemId.takeIf { nativeUri.contains("comment") }
            ?: 0L
    }
}
