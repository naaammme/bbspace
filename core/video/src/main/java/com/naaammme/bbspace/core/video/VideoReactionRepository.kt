package com.naaammme.bbspace.core.video

import com.naaammme.bbspace.core.auth.AuthStore
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.model.VideoSrc
import com.naaammme.bbspace.core.model.VideoTargetTool
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import com.naaammme.bbspace.infra.network.BiliRestProfile
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

data class VideoInteractionTarget(val aid: Long, val src: VideoSrc, val actionId: String?)

class VideoReactionRepository @Inject constructor(
    private val restClient: BiliRestClient,
    private val restParams: BiliRestParamBuilder,
    private val authStore: AuthStore
) {
    data class LikeResult(val needLogin: Boolean, val toast: String?)

    data class TripleResult(
        val liked: Boolean,
        val coined: Boolean,
        val favorited: Boolean,
        val coinCount: Int,
        val toast: String?
    )

    suspend fun toggleLike(target: VideoInteractionTarget, wasLiked: Boolean): Result<LikeResult> {
        val accessToken = authStore.accessToken
        val guest = accessToken.isBlank()
        return post(
            path = if (guest) GUEST_LIKE else LIKE,
            target = target,
            accessToken = accessToken,
            fields = buildMap {
                put("like", stateFlag(wasLiked))
                if (guest) put("action", "like") else put("ogv_type", "0")
                put("source", VALIDATION_SOURCE)
                target.src.trackId?.let { put("track_id", it) }
            }
        ).map { data ->
            LikeResult(
                needLogin = guest && data?.optInt("need_login") == 1,
                toast = data?.takeUnless { it.isNull("toast") }?.optString("toast")
                    ?.takeIf(String::isNotBlank)
            )
        }
    }

    suspend fun toggleDislike(target: VideoInteractionTarget, wasDisliked: Boolean): Result<Unit> =
        post(DISLIKE, target, authStore.accessToken, mapOf("dislike" to stateFlag(wasDisliked))).map { Unit }

    suspend fun addCoins(target: VideoInteractionTarget, count: Int): Result<Boolean> =
        post(
            path = COIN,
            target = target,
            accessToken = authStore.accessToken,
            fields = mapOf(
                "multiply" to count.toString(),
                "select_like" to "0",
                "avtype" to "1",
                "upid" to "0",
                "source" to VALIDATION_SOURCE
            )
        ).map { it?.optBoolean("like") == true }

    suspend fun triple(target: VideoInteractionTarget): Result<TripleResult> =
        post(
            path = TRIPLE,
            target = target,
            accessToken = authStore.accessToken,
            fields = mapOf(
                "track_id" to target.src.trackId.orEmpty(),
                "goto" to "",
                "source" to VALIDATION_SOURCE,
                "token" to "",
                "action_id" to target.actionId.orEmpty()
            )
        ).mapCatching { data ->
            checkNotNull(data) { "三连响应缺少结果" }
            TripleResult(
                liked = data.optBoolean("like"),
                coined = data.optBoolean("coin"),
                favorited = data.optBoolean("fav"),
                coinCount = data.optInt("multiply"),
                toast = data.takeUnless { it.isNull("toast") }?.optString("toast")
                    ?.takeIf(String::isNotBlank)
            )
        }

    private suspend fun post(
        path: String,
        target: VideoInteractionTarget,
        accessToken: String,
        fields: Map<String, String>
    ): Result<JSONObject?> = runCatching {
        check(path == GUEST_LIKE || accessToken.isNotBlank()) { "请先登录" }
        val params = buildMap {
            putAll(restParams.app(BiliRestProfile.APP, System.currentTimeMillis() / 1000, accessToken))
            put("aid", target.aid.toString())
            put("from", target.src.from)
            put("from_spmid", target.src.fromSpmid)
            put("spmid", VideoTargetTool.SPMID)
            target.actionId?.let { put("action_id", it) }
            putAll(fields)
        }
        val data = restClient.postSigned(
            url = "${BiliConstants.BASE_URL_APP}$path",
            params = params,
            profile = BiliRestProfile.APP
        ).optJSONObject("data")
        val voucher = data?.takeUnless { it.isNull("v_voucher") }?.optString("v_voucher")
        check(voucher.isNullOrBlank()) { "此操作需要额外验证" }
        data
    }.onFailure {
        if (it is CancellationException) throw it
    }

    private fun stateFlag(selected: Boolean): String = if (selected) "1" else "0"

    private companion object {
        const val LIKE = "/x/v2/view/like"
        const val DISLIKE = "/x/v2/view/dislike"
        const val GUEST_LIKE = "/x/v2/view/like/nologin"
        const val COIN = "/x/v2/view/coin/add"
        const val TRIPLE = "/x/v2/view/like/triple"
        const val VALIDATION_SOURCE = "view_vvoucher"
    }
}
