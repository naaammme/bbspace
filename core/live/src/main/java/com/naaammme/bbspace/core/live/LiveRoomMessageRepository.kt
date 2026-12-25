package com.naaammme.bbspace.core.live

import android.os.SystemClock
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.common.AuthProvider
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.model.LiveRoomMessage
import com.naaammme.bbspace.core.model.LiveRoomPanelState
import com.naaammme.bbspace.core.model.LiveRoomSessionState
import com.naaammme.bbspace.core.model.LiveRoomSuperChat
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_LIVE_DANMAKU
import com.naaammme.bbspace.core.model.PublishedRecord
import com.naaammme.bbspace.core.model.PublishedRecordKeyTool
import com.naaammme.bbspace.core.model.merge
import com.naaammme.bbspace.core.published.PublishedRecordRepository
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import com.naaammme.bbspace.infra.crypto.HwIdGenerator
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import com.naaammme.bbspace.infra.network.BiliRestProfile
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Singleton
class LiveRoomMessageRepository @Inject constructor(
    private val restClient: BiliRestClient,
    private val restParamBuilder: BiliRestParamBuilder,
    private val authRepository: AuthRepository,
    private val authProvider: AuthProvider,
    private val publishedRecordRepo: PublishedRecordRepository,
    private val deviceIdentity: DeviceIdentity,
    private val hwIdGenerator: HwIdGenerator
) {

    fun observeRoomSession(roomId: Long): Flow<LiveRoomSessionState> = flow {
        if (roomId <= 0L) {
            emit(
                LiveRoomSessionState(
                    roomId = roomId,
                    lastError = "直播间 roomId 无效"
                )
            )
            return@flow
        }

        coroutineScope {
            val localIdGen = AtomicLong(0L)
            val ackDeduper = AckDeduper()
            val activeSocket = AtomicReference<Socket?>(null)
            val stateFlow = MutableStateFlow(LiveRoomSessionState(roomId = roomId))
            val superChatChanged = Channel<Unit>(Channel.CONFLATED)
            var retryCount = 0

            fun pushState(transform: (LiveRoomSessionState) -> LiveRoomSessionState) {
                while (true) {
                    val current = stateFlow.value
                    val next = transform(current)
                    if (stateFlow.compareAndSet(current, next)) {
                        if (next.superChats !== current.superChats) {
                            superChatChanged.trySend(Unit)
                        }
                        return
                    }
                }
            }

            suspend fun runLoop(scope: CoroutineScope) {
                while (scope.isActive) {
                    val danmuInfo = try {
                        pushState { it.copy(lastError = null) }
                        fetchDanmuInfo(roomId)
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        val msg = t.message ?: "获取直播弹幕配置失败"
                        Logger.e(TAG, t) { "fetch danmu info failed roomId=$roomId msg=$msg" }
                        pushState { it.copy(lastError = msg) }
                        retryCount += 1
                        delay(nextRetryDelayMs(retryCount))
                        continue
                    }

                    try {
                        connectAndConsume(
                            roomId = roomId,
                            info = danmuInfo,
                            localIdGen = localIdGen,
                            ackDeduper = ackDeduper,
                            activeSocket = activeSocket,
                            emitState = ::pushState,
                            onAuthSuccess = { retryCount = 0 }
                        )
                        if (!scope.isActive) return
                        retryCount = 0
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        val msg = t.message ?: "直播消息连接断开"
                        Logger.w(TAG) { "live room session break roomId=$roomId msg=$msg retry=$retryCount" }
                        pushState { it.copy(lastError = msg) }
                        retryCount += 1
                        delay(nextRetryDelayMs(retryCount))
                    }
                }
            }

            val sessionJob = launch(Dispatchers.IO) { runLoop(this) }
            val superChatExpiryJob = launch(Dispatchers.Default) {
                superChatChanged.receiveAsFlow().collectLatest {
                    while (true) {
                        val nextExpireAtMs = stateFlow.value.superChats
                            .minOfOrNull(LiveRoomSuperChat::expireAtMs)
                            ?: break
                        val remainMs = nextExpireAtMs - SystemClock.elapsedRealtime()
                        if (remainMs > 0L) {
                            delay(remainMs)
                            continue
                        }
                        val nowMs = SystemClock.elapsedRealtime()
                        stateFlow.update { state ->
                            val active = state.superChats.filter { it.expireAtMs > nowMs }
                            if (active.size == state.superChats.size) {
                                state
                            } else {
                                state.copy(superChats = active)
                            }
                        }
                    }
                }
            }
            try {
                emitAll(stateFlow)
            } finally {
                sessionJob.cancel()
                superChatExpiryJob.cancel()
                superChatChanged.close()
                activeSocket.getAndSet(null)?.let { socket ->
                    withContext(Dispatchers.IO + NonCancellable) {
                        socket.closeQuietly()
                    }
                }
            }
        }
    }

    suspend fun sendDanmaku(
        roomId: Long,
        content: String,
        jumpFrom: Int
    ) {
        require(roomId > 0L) { "直播间 roomId 无效" }
        val msg = content.trim()
        require(msg.isNotEmpty()) { "弹幕内容不能为空" }
        val accessToken = authProvider.accessToken.takeIf(String::isNotBlank)
            ?: throw IllegalStateException("请先登录后再发送弹幕")
        val mid = authProvider.mid.takeIf { it > 0L }
            ?: throw IllegalStateException("当前账号信息无效")
        val sentAtMs = System.currentTimeMillis()
        val ts = sentAtMs / 1000L
        val dataExtend = buildBasicDataExtend()
        val liveStatistics = buildBasicLiveStatistics(
            roomId = roomId,
            jumpFrom = jumpFrom,
            dataExtend = dataExtend
        )
        restClient.postSigned(
            url = "${BiliConstants.BASE_URL_LIVE_API}$SEND_DANMAKU_ENDPOINT",
            params = buildMap {
                putAll(restParamBuilder.app(BiliRestProfile.APP, ts, accessToken))
                put("actionKey", "appkey")
                put("av_id", UNKNOWN_EXT_VALUE)
                put("bubble", "0")
                put("bussiness_extend", DEFAULT_BUSSINESS_EXTEND)
                put("cid", roomId.toString())
                put("color", DEFAULT_DANMAKU_COLOR.toString())
                put("data_extend", dataExtend)
                put("device", BiliConstants.PLATFORM)
                put("dm_type", "0")
                put("flow_extend", DEFAULT_FLOW_EXTEND)
                put("fontsize", DEFAULT_DANMAKU_FONT_SIZE.toString())
                put("jumpfrom", jumpFrom.toString())
                put("jumpfrom_extend", UNKNOWN_EXT_VALUE)
                put("launch_id", DEFAULT_LAUNCH_ID)
                put("live_statistics", liveStatistics)
                put("live_status", DEFAULT_LIVE_STATUS)
                put("mid", mid.toString())
                put("mode", DEFAULT_DANMAKU_MODE.toString())
                put("msg", msg)
                put("msg_type", "0")
                put("playTime", DEFAULT_PLAY_TIME)
                put("pool", "0")
                put("reply_attr", "0")
                put("reply_mid", "0")
                put("reply_type", "0")
                put("reply_uname", "")
                put("rnd", randomDanmakuSeed())
                put("room_type", "0")
                put("screen_status", DEFAULT_SCREEN_STATUS)
                put("session_id", UNKNOWN_EXT_VALUE)
                put("type", "json")
            },
            profile = BiliRestProfile.APP
        )
        runCatching {
            publishedRecordRepo.save(
                buildLiveDanmakuRecord(
                    roomId = roomId,
                    senderMid = mid,
                    content = msg,
                    sentAtMs = sentAtMs
                )
            )
        }.onFailure { err ->
            Logger.e(TAG, err) { "save live danmaku record failed roomId=$roomId" }
        }
    }

    private fun buildLiveDanmakuRecord(
        roomId: Long,
        senderMid: Long,
        content: String,
        sentAtMs: Long
    ): PublishedRecord {
        val user = authRepository.getUserInfo()
        return PublishedRecord(
            key = PublishedRecordKeyTool.liveDanmaku(
                roomId = roomId,
                senderMid = senderMid,
                itemId = sentAtMs
            ),
            kind = PUBLISHED_RECORD_KIND_LIVE_DANMAKU,
            itemId = sentAtMs,
            targetId = roomId,
            targetType = 0L,
            senderMid = senderMid,
            senderName = user?.name?.ifBlank { null } ?: "用户$senderMid",
            senderAvatar = user?.avatar.orEmpty(),
            content = content,
            ctime = sentAtMs / 1000L
        )
    }

    private suspend fun fetchDanmuInfo(roomId: Long): DanmuInfo {
        val ts = System.currentTimeMillis() / 1000L
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_LIVE_API}$DANMU_INFO_ENDPOINT",
            params = buildMap {
                putAll(restParamBuilder.app(BiliRestProfile.APP, ts, authProvider.accessToken))
                put("actionKey", "appkey")
                put("device", BiliConstants.PLATFORM)
                put("free_type", "0")
                put("is_anchor", "0")
                put("room_id", roomId.toString())
                put("version", BiliConstants.VERSION)
            },
            profile = BiliRestProfile.APP
        )
        val data = json.optJSONObject("data")
            ?: throw IllegalStateException("直播弹幕配置缺少 data")
        val token = data.optString("token")
            .takeIf(String::isNotBlank)
            ?: throw IllegalStateException("直播弹幕配置缺少 token")
        val hosts = parseHosts(data.optJSONArray("ip_list"))
        if (hosts.isEmpty()) throw IllegalStateException("直播弹幕配置缺少 ip_list")
        return DanmuInfo(token = token, hosts = hosts)
    }

    private suspend fun connectAndConsume(
        roomId: Long,
        info: DanmuInfo,
        localIdGen: AtomicLong,
        ackDeduper: AckDeduper,
        activeSocket: AtomicReference<Socket?>,
        emitState: ((LiveRoomSessionState) -> LiveRoomSessionState) -> Unit,
        onAuthSuccess: () -> Unit
    ) {
        var lastError: Throwable? = null
        for (host in info.hosts) {
            currentCoroutineContext().ensureActive()
            val queueId = UUID.randomUUID().toString()
            val socket = Socket()
            val writeLock = Any()
            activeSocket.set(socket)
            try {
                currentCoroutineContext().ensureActive()
                ackDeduper.clear()
                emitState { it.copy(lastError = null) }
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.connect(InetSocketAddress(host.host, host.port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = AUTH_TIMEOUT_MS
                socket.getOutputStream().use { output ->
                    DataInputStream(BufferedInputStream(socket.getInputStream())).use { input ->
                        LiveRoomPacketCodec.sendPacket(
                            output = output,
                            writeLock = writeLock,
                            op = LiveRoomPacketCodec.OP_AUTH,
                            payload = buildAuthPayload(roomId, info.token, queueId).toByteArray()
                        )
                        consumeSocket(
                            socket = socket,
                            input = input,
                            output = output,
                            writeLock = writeLock,
                            localIdGen = localIdGen,
                            ackDeduper = ackDeduper,
                            emitState = emitState,
                            onAuthSuccess = onAuthSuccess
                        )
                    }
                }
                return
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                currentCoroutineContext().ensureActive()
                lastError = t
                Logger.w(TAG) {
                    "live socket host failed roomId=$roomId host=${host.host}:${host.port} msg=${t.message}"
                }
            } finally {
                activeSocket.compareAndSet(socket, null)
                socket.closeQuietly()
            }
        }
        throw lastError ?: IllegalStateException("直播消息连接失败")
    }

    private suspend fun consumeSocket(
        socket: Socket,
        input: DataInputStream,
        output: OutputStream,
        writeLock: Any,
        localIdGen: AtomicLong,
        ackDeduper: AckDeduper,
        emitState: ((LiveRoomSessionState) -> LiveRoomSessionState) -> Unit,
        onAuthSuccess: () -> Unit
    ) = coroutineScope {
        var authOk = false
        var heartbeatJob: Job? = null

        try {
            while (isActive) {
                val packet = LiveRoomPacketCodec.readPacket(input)
                handlePacket(
                    packet = packet,
                    output = output,
                    writeLock = writeLock,
                    localIdGen = localIdGen,
                    ackDeduper = ackDeduper,
                    emitState = emitState,
                    onAuthSuccess = {
                        authOk = true
                        onAuthSuccess()
                        socket.soTimeout = READ_TIMEOUT_MS
                        if (heartbeatJob == null) {
                            heartbeatJob = launch {
                                try {
                                    while (isActive) {
                                        delay(HEARTBEAT_INTERVAL_MS)
                                        LiveRoomPacketCodec.sendPacket(
                                            output = output,
                                            writeLock = writeLock,
                                            op = LiveRoomPacketCodec.OP_HEARTBEAT,
                                            payload = LiveRoomPacketCodec.EMPTY_BYTES
                                        )
                                    }
                                } catch (t: Throwable) {
                                    if (t !is CancellationException) {
                                        socket.closeQuietly()
                                    }
                                    throw t
                                }
                            }
                        }
                        emitState { it.copy(lastError = null) }
                    }
                )
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            ensureActive()
            if (!authOk && t !is EOFException) {
                throw IllegalStateException("直播消息认证失败: ${t.message}", t)
            }
            throw t
        } finally {
            heartbeatJob?.cancel()
        }
    }

    private fun handlePacket(
        packet: LivePacket,
        output: OutputStream,
        writeLock: Any,
        localIdGen: AtomicLong,
        ackDeduper: AckDeduper,
        emitState: ((LiveRoomSessionState) -> LiveRoomSessionState) -> Unit,
        onAuthSuccess: () -> Unit
    ) {
        when (packet.op) {
            LiveRoomPacketCodec.OP_AUTH_REPLY -> {
                val json = LiveRoomPacketCodec.parseJsonOrNull(packet.payload)
                    ?: throw IllegalStateException("直播消息 JSON 非法")
                val code = json.optInt("code", -1)
                if (code != 0) {
                    throw IllegalStateException("直播消息认证返回 code=$code")
                }
                onAuthSuccess()
            }

            LiveRoomPacketCodec.OP_MESSAGE -> {
                var batchMessages: MutableList<LiveRoomMessage>? = null
                var batchSuperChats: MutableList<LiveRoomSuperChat>? = null
                var deletedSuperChatIds: MutableSet<Long>? = null
                var panelPatch: LiveRoomPanelState? = null
                LiveRoomPacketCodec.forEachBusinessJson(packet) { json ->
                    LiveRoomPacketCodec.sendAckIfNeeded(json, output, writeLock)
                    if (ackDeduper.shouldDrop(json)) return@forEachBusinessJson
                    when (val event = LiveRoomMessageParser.parseEvent(json, localIdGen)) {
                        is ParsedLiveEvent.Message -> {
                            val list = batchMessages ?: ArrayList<LiveRoomMessage>().also { batchMessages = it }
                            list.add(event.message)
                        }

                        is ParsedLiveEvent.SuperChat -> {
                            val scList = batchSuperChats ?: ArrayList<LiveRoomSuperChat>().also { batchSuperChats = it }
                            scList.add(event.superChat)
                        }

                        is ParsedLiveEvent.SuperChatDelete -> {
                            val set = deletedSuperChatIds ?: HashSet<Long>().also { deletedSuperChatIds = it }
                            set.addAll(event.ids)
                        }

                        is ParsedLiveEvent.PanelPatch -> {
                            panelPatch = panelPatch?.merge(event.patch) ?: event.patch
                        }

                        null -> Unit
                    }
                }
                val incoming = batchMessages
                val incomingSuperChats = batchSuperChats
                val deletedIds = deletedSuperChatIds
                val mergedPanel = panelPatch
                if (incoming != null || incomingSuperChats != null || deletedIds != null || mergedPanel != null) {
                    val nowMs = SystemClock.elapsedRealtime()
                    emitState { state ->
                        state.copy(
                            panel = if (mergedPanel != null) state.panel.merge(mergedPanel) else state.panel,
                            messages = if (incoming != null) {
                                appendMessages(state.messages, incoming)
                            } else {
                                state.messages
                            },
                            superChats = if (incomingSuperChats != null || deletedIds != null) {
                                mergeSuperChats(state.superChats, incomingSuperChats, deletedIds, nowMs)
                            } else {
                                state.superChats
                            }
                        )
                    }
                }
            }
        }
    }

    private fun mergeSuperChats(
        current: List<LiveRoomSuperChat>,
        incoming: List<LiveRoomSuperChat>?,
        deletedIds: Set<Long>?,
        nowMs: Long
    ): List<LiveRoomSuperChat> {
        if (incoming.isNullOrEmpty()) {
            if (current.isEmpty()) return current
            val hasRemoval = current.any {
                it.expireAtMs <= nowMs || (deletedIds != null && it.id in deletedIds)
            }
            if (!hasRemoval) return current
        }
        val merged = LinkedHashMap<Long, LiveRoomSuperChat>()
        for (item in current) {
            if (item.expireAtMs <= nowMs) continue
            if (deletedIds != null && item.id in deletedIds) continue
            merged[item.id] = item
        }
        if (incoming != null) {
            for (item in incoming) {
                if (item.expireAtMs <= nowMs) continue
                if (deletedIds != null && item.id in deletedIds) continue
                merged[item.id] = item
            }
        }
        if (merged.isEmpty()) return emptyList()
        return merged.values.sortedByDescending { it.price }
    }

    private fun appendMessages(
        messages: List<LiveRoomMessage>,
        incoming: List<LiveRoomMessage>
    ): List<LiveRoomMessage> {
        if (incoming.isEmpty()) return messages
        if (incoming.size >= MAX_MESSAGE_COUNT) {
            return ArrayList(incoming.subList(incoming.size - MAX_MESSAGE_COUNT, incoming.size))
        }
        val total = messages.size + incoming.size
        val dropCount = (total - MAX_MESSAGE_COUNT).coerceAtLeast(0)
        val keepCount = messages.size - dropCount
        return ArrayList<LiveRoomMessage>(keepCount + incoming.size).apply {
            if (keepCount > 0) {
                addAll(messages.subList(dropCount, messages.size))
            }
            addAll(incoming)
        }
    }

    private fun buildAuthPayload(
        roomId: Long,
        token: String,
        queueId: String
    ): String {
        return JSONObject().apply {
            put("app_id", BiliConstants.APP_ID)
            put("brand", deviceIdentity.brand)
            put("build", BiliConstants.BUILD)
            put("buvid", deviceIdentity.buvid)
            put("channel", BiliConstants.CHANNEL)
            put("clientver", "${BiliConstants.VERSION}.${BiliConstants.BUILD}")
            put("device", BiliConstants.PLATFORM)
            put("fp_local", deviceIdentity.fp)
            put("fp_remote", deviceIdentity.fp)
            put("group", "")
            hwIdGenerator.build()?.takeIf(String::isNotBlank)?.let { put("hwid", it) }
            put("key", token)
            put("mobi_app", BiliConstants.MOBI_APP)
            put("model", deviceIdentity.model)
            put("osver", deviceIdentity.osVer)
            put("platform", BiliConstants.PLATFORM)
            put("protover", 3)
            put("queue_uuid", queueId)
            put("roomid", roomId)
            put("scene", "room")
            put("support_ack", true)
            put("uid", authProvider.mid)
            put("version_name", BiliConstants.VERSION)
        }.toString()
    }

    private fun parseHosts(arr: JSONArray?): List<HostPort> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val host = item.optString("host")
                val port = item.optInt("port")
                if (host.isBlank() || port <= 0) continue
                add(HostPort(host, port))
            }
        }
    }

    private fun nextRetryDelayMs(retryCount: Int): Long {
        val step = min(retryCount, MAX_RETRY_STEP)
        return RETRY_BASE_DELAY_MS * step
    }

    private fun buildBasicDataExtend(): String {
        return JSONObject().apply {
            put("from_launch_id", DEFAULT_LAUNCH_ID)
            put("from_session_id", UNKNOWN_EXT_VALUE)
            put("live_key", UNKNOWN_EXT_VALUE)
            put("sub_session_key", UNKNOWN_EXT_VALUE)
        }.toString()
    }

    private fun buildBasicLiveStatistics(
        roomId: Long,
        jumpFrom: Int,
        dataExtend: String
    ): String {
        return JSONObject().apply {
            put("buvid", deviceIdentity.buvid.ifBlank { UNKNOWN_EXT_VALUE })
            put("session_id", UNKNOWN_EXT_VALUE)
            put("launch_id", DEFAULT_LAUNCH_ID)
            put("jumpfrom", jumpFrom.toString())
            put("jumpfrom_extend", UNKNOWN_EXT_VALUE)
            put("screen_status", DEFAULT_SCREEN_STATUS)
            put("live_status", DEFAULT_LIVE_STATUS)
            put("av_id", UNKNOWN_EXT_VALUE)
            put("flow_extend", DEFAULT_FLOW_EXTEND)
            put("bussiness_extend", DEFAULT_BUSSINESS_EXTEND)
            put("data_extend", dataExtend)
            put("spm_id", UNKNOWN_EXT_VALUE)
            put("up_id", UNKNOWN_EXT_VALUE)
            put("room_id", roomId.toString())
            put("parent_area_id", UNKNOWN_EXT_VALUE)
            put("area_id", UNKNOWN_EXT_VALUE)
            put("simple_id", UNKNOWN_EXT_VALUE)
            put("room_category", "0")
            put("official_channel", UNKNOWN_EXT_VALUE)
            put("if_dual_screen", "0")
            put("subscreen_scale", "0")
            put("dual_screen_model", "0")
            put("gift_method", UNKNOWN_EXT_VALUE)
            put("gift_position", UNKNOWN_EXT_VALUE)
            put("gift_subname", UNKNOWN_EXT_VALUE)
        }.toString()
    }

    private fun randomDanmakuSeed(): String {
        return (UUID.randomUUID().mostSignificantBits.toInt()).toString()
    }

    private fun Socket.closeQuietly() {
        runCatching { close() }
    }

    private data class DanmuInfo(
        val token: String,
        val hosts: List<HostPort>
    )

    private data class HostPort(
        val host: String,
        val port: Int
    )

    private companion object {
        const val TAG = "LiveRoomMsg"
        const val DANMU_INFO_ENDPOINT = "/xlive/app-room/v1/index/getDanmuInfo"
        const val SEND_DANMAKU_ENDPOINT = "/xlive/app-room/v1/dM/sendmsg"
        const val DEFAULT_DANMAKU_MODE = 1
        const val DEFAULT_DANMAKU_FONT_SIZE = 25
        const val DEFAULT_DANMAKU_COLOR = 0xFFFFFF
        const val DEFAULT_LAUNCH_ID = "-99998"
        const val DEFAULT_LIVE_STATUS = "live"
        const val DEFAULT_PLAY_TIME = "0.0"
        const val DEFAULT_SCREEN_STATUS = "2"
        const val UNKNOWN_EXT_VALUE = "-99998"
        const val DEFAULT_FLOW_EXTEND = """{"position":"1","s_position":"1","slide_direction":"-99998"}"""
        const val DEFAULT_BUSSINESS_EXTEND = """{"broadcast_type":"1","stream_scale":"1","watch_ui_type":"3"}"""
        const val HEARTBEAT_INTERVAL_MS = 30_000L
        const val CONNECT_TIMEOUT_MS = 3_000
        const val AUTH_TIMEOUT_MS = 6_000
        const val READ_TIMEOUT_MS = 65_000
        const val RETRY_BASE_DELAY_MS = 2_000L
        const val MAX_RETRY_STEP = 5
        const val MAX_MESSAGE_COUNT = 200
    }
}
