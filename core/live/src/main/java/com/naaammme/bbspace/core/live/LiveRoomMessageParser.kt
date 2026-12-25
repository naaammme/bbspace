package com.naaammme.bbspace.core.live

import android.graphics.Color
import android.os.SystemClock
import com.naaammme.bbspace.core.common.media.httpsImageUrlOrNull
import com.naaammme.bbspace.core.model.LiveRoomMedal
import com.naaammme.bbspace.core.model.LiveRoomMessage
import com.naaammme.bbspace.core.model.LiveRoomPanelState
import com.naaammme.bbspace.core.model.LiveRoomSuperChat
import com.naaammme.bbspace.core.model.LiveRoomUser
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

internal sealed interface ParsedLiveEvent {
    data class Message(val message: LiveRoomMessage) : ParsedLiveEvent
    data class SuperChat(val superChat: LiveRoomSuperChat) : ParsedLiveEvent
    data class SuperChatDelete(val ids: List<Long>) : ParsedLiveEvent
    data class PanelPatch(val patch: LiveRoomPanelState) : ParsedLiveEvent
}

internal object LiveRoomMessageParser {
    private const val CMD_DANMU = "DANMU_MSG"
    private const val CMD_DANMU_MIRROR = "DANMU_MSG_MIRROR"
    private const val CMD_SUPER_CHAT = "SUPER_CHAT_MESSAGE"
    private const val CMD_SUPER_CHAT_DELETE = "SUPER_CHAT_MESSAGE_DELETE"
    private const val CMD_ONLINE_RANK_COUNT = "ONLINE_RANK_COUNT"
    private const val CMD_RANK_CHANGED = "RANK_CHANGED_V2"

    fun parseEvent(
        json: JSONObject,
        localIdGen: AtomicLong
    ): ParsedLiveEvent? {
        val cmd = json.optString("cmd").substringBefore(':')
        return when (cmd) {
            CMD_DANMU, CMD_DANMU_MIRROR -> parseDanmuMessage(json, cmd, localIdGen)
                ?.let(ParsedLiveEvent::Message)
            CMD_SUPER_CHAT -> parseSuperChat(json, localIdGen)
                ?.let(ParsedLiveEvent::SuperChat)
            CMD_SUPER_CHAT_DELETE -> parseSuperChatDeleteIds(json)
                ?.let(ParsedLiveEvent::SuperChatDelete)
            CMD_ONLINE_RANK_COUNT, CMD_RANK_CHANGED -> parsePanelPatch(json, cmd)
                ?.let(ParsedLiveEvent::PanelPatch)
            else -> null
        }
    }

    private fun parseDanmuMessage(
        json: JSONObject,
        cmd: String,
        localIdGen: AtomicLong
    ): LiveRoomMessage? {
        val info = json.optJSONArray("info") ?: return null
        val meta = info.optJSONArray(0)
        val content = info.optString(1).takeIf(String::isNotBlank) ?: return null
        val uinfo = meta?.optJSONObject(15)?.optJSONObject("user")
        return LiveRoomMessage(
            localId = localIdGen.incrementAndGet(),
            msgId = json.optString("msg_id").takeIf(String::isNotBlank),
            cmd = cmd,
            content = content,
            user = parseUser(uinfo = uinfo),
            medal = parseMedal(uinfoMedal = uinfo?.optJSONObject("medal")),
            mode = meta?.optInt(1) ?: 1,
            fontSize = meta?.optInt(2) ?: 25,
            color = meta?.optInt(3) ?: 0xFFFFFF,
            sendTimeMs = json.optLong("send_time").takeIf { it > 0L }
                ?: meta?.optLong(4)?.takeIf { it > 0L }
                ?: 0L
        )
    }

    private fun parseSuperChat(
        json: JSONObject,
        localIdGen: AtomicLong
    ): LiveRoomSuperChat? {
        val data = json.optJSONObject("data") ?: return null
        val content = data.optString("message").takeIf(String::isNotBlank) ?: return null
        val durationSec = data.optLong("time").takeIf { it > 0L }
            ?: (data.optLong("end_time") - data.optLong("start_time")).coerceAtLeast(0L)
        if (durationSec <= 0L) return null
        val scId = data.optLong("id").takeIf { it > 0L } ?: localIdGen.incrementAndGet()
        val uinfo = data.optJSONObject("uinfo")
        val user = parseUser(
            uinfo = uinfo,
            fallbackUid = data.optLong("uid"),
            legacyUserInfo = data.optJSONObject("user_info")
        )
        val medal = parseMedal(
            uinfoMedal = uinfo?.optJSONObject("medal"),
            legacyMedal = data.optJSONObject("medal_info")
        )
        return LiveRoomSuperChat(
            id = scId,
            price = data.optInt("price").coerceAtLeast(0),
            message = content,
            user = user,
            medal = medal,
            backgroundColor = parseColorOrNull(data.optString("background_color")),
            backgroundBottomColor = parseColorOrNull(data.optString("background_bottom_color")),
            expireAtMs = SystemClock.elapsedRealtime() + durationSec * 1000L
        )
    }

    private fun parseSuperChatDeleteIds(json: JSONObject): List<Long>? {
        val ids = json.optJSONObject("data")?.optJSONArray("ids") ?: return null
        if (ids.length() == 0) return null
        return buildList(ids.length()) {
            for (i in 0 until ids.length()) {
                val id = ids.optLong(i)
                if (id > 0L) add(id)
            }
        }.takeIf { it.isNotEmpty() }
    }

    private fun parsePanelPatch(
        json: JSONObject,
        cmd: String
    ): LiveRoomPanelState? {
        return when (cmd) {
            CMD_ONLINE_RANK_COUNT -> {
                val data = json.optJSONObject("data") ?: return null
                val content = data.optString("count_text")
                    .ifBlank { data.optString("count") }
                    .takeIf(String::isNotBlank)
                    ?.let { "在线榜 $it" }
                    ?: return null
                LiveRoomPanelState(onlineRankText = content)
            }

            CMD_RANK_CHANGED -> {
                val data = json.optJSONObject("data") ?: return null
                val rankName = data.optString("rank_name_by_type")
                    .ifBlank { data.optString("on_rank_name_by_type") }
                    .ifBlank { "排名变化" }
                val rank = data.optInt("rank")
                LiveRoomPanelState(
                    rankChangedText = if (rank > 0) "$rankName 第 $rank 名" else rankName
                )
            }

            else -> null
        }
    }

    private fun parseUser(
        uinfo: JSONObject? = null,
        fallbackUid: Long = 0L,
        legacyUserInfo: JSONObject? = null
    ): LiveRoomUser? {
        val baseObj = uinfo?.optJSONObject("base")
        val uid = uinfo?.optLong("uid")?.takeIf { it > 0L } ?: fallbackUid
        val name = baseObj?.optString("name")?.takeIf(String::isNotBlank)
            ?: legacyUserInfo?.optString("uname").orEmpty()
        val avatar = (baseObj?.optString("face")?.takeIf(String::isNotBlank)
            ?: legacyUserInfo?.optString("face")?.takeIf(String::isNotBlank))
            .httpsImageUrlOrNull()
        val nameColor = baseObj?.optString("name_color_str")?.takeIf(String::isNotBlank)
            ?: legacyUserInfo?.optString("name_color")?.takeIf(String::isNotBlank)
        return LiveRoomUser(
            uid = uid,
            name = name,
            avatar = avatar,
            nameColor = nameColor
        ).takeIf { it.uid > 0L || it.name.isNotBlank() }
    }

    private fun parseMedal(
        uinfoMedal: JSONObject? = null,
        legacyMedal: JSONObject? = null
    ): LiveRoomMedal? {
        val medal = if (uinfoMedal != null) {
            LiveRoomMedal(
                name = uinfoMedal.optString("name"),
                level = uinfoMedal.optInt("level"),
                colorStart = uinfoMedal.optString("v2_medal_color_start").takeIf(String::isNotBlank),
                colorEnd = uinfoMedal.optString("v2_medal_color_end").takeIf(String::isNotBlank),
                colorBorder = uinfoMedal.optString("v2_medal_color_border").takeIf(String::isNotBlank)
            )
        } else {
            legacyMedal?.let {
                LiveRoomMedal(
                    name = it.optString("medal_name"),
                    level = it.optInt("medal_level"),
                    colorStart = it.optString("medal_color").takeIf(String::isNotBlank)
                )
            }
        }
        return medal?.takeIf { it.name.isNotBlank() || it.level > 0 }
    }

    private fun parseColorOrNull(raw: String?): Int? {
        val hex = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return runCatching { Color.parseColor(hex) }.getOrNull()
    }
}
