package com.naaammme.bbspace.core.feed

import android.content.Context
import com.naaammme.bbspace.core.auth.AuthStore
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.infra.crypto.AppSigner
import com.naaammme.bbspace.infra.crypto.BiliSessionId
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import com.naaammme.bbspace.infra.crypto.GuestIdGenerator
import com.naaammme.bbspace.infra.network.BiliApiException
import com.naaammme.bbspace.infra.network.BiliHeaderBuilder
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

enum class HdFeedState {
    UNBOUND, DISABLED, ENABLED
}

data class HdQrSession(
    val url: String,
    val authCode: String,
    val sessionId: String
)

sealed interface HdQrPollState {
    data object Waiting : HdQrPollState
    data object Scanned : HdQrPollState
    data object Bound : HdQrPollState
}

/**
 * HD 推荐专用客户端与鉴权存储，独立于粉版网络与账号登录主链路
 */
@Singleton
class HdFeedClient @Inject constructor(
    @ApplicationContext context: Context,
    private val okHttpClient: OkHttpClient,
    private val restClient: BiliRestClient,
    private val headerBuilder: BiliHeaderBuilder,
    private val restParamBuilder: BiliRestParamBuilder,
    private val authStore: AuthStore,
    private val guestIdGenerator: GuestIdGenerator,
    private val deviceIdentity: DeviceIdentity
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    @Volatile
    private var cachedHdUserAgent: String? = null

    @Synchronized
    fun stateForCurrent(): HdFeedState {
        val mid = authStore.mid
        return when {
            getKeyFor(mid).isEmpty() -> HdFeedState.UNBOUND
            prefs.getBoolean("$ENABLED_PREFIX$mid", false) -> HdFeedState.ENABLED
            else -> HdFeedState.DISABLED
        }
    }

    @Synchronized
    fun setEnabledForCurrent(enabled: Boolean): HdFeedState {
        val mid = authStore.mid
        if (getKeyFor(mid).isEmpty()) return HdFeedState.UNBOUND
        prefs.edit().putBoolean("$ENABLED_PREFIX$mid", enabled).apply()
        return if (enabled) HdFeedState.ENABLED else HdFeedState.DISABLED
    }

    @Synchronized
    fun clearKeyForCurrent() {
        val currentMid = authStore.mid
        if (currentMid > 0L) clearKeyFor(currentMid)
    }

    suspend fun requestQrCode(): HdQrSession {
        check(authStore.mid > 0L) { "请先登录账号后再绑定 HD 鉴权" }
        val sessionId = BiliSessionId.login(deviceIdentity.buvid)
        val params = restParamBuilder.passport(System.currentTimeMillis() / 1000) + mapOf(
            "app_id" to "",
            "code" to "",
            "device_tourist_id" to guestIdGenerator.getCachedGuestId(),
            "extend" to "",
            "gourl" to "",
            "login_session_id" to sessionId,
            "spm_id" to "from_spmid"
        )
        val data = postSigned("${BiliConstants.BASE_URL_PASSPORT}$QR_AUTH_CODE_ENDPOINT", params)
            .getJSONObject("data")
        return HdQrSession(
            url = data.getString("url"),
            authCode = data.getString("auth_code"),
            sessionId = sessionId
        )
    }

    suspend fun pollQrCode(session: HdQrSession): HdQrPollState {
        val (dt, deviceMeta) = guestIdGenerator.generateLoginDtAndDeviceMeta(authStore.mid)
            ?: throw IllegalStateException("生成 dt 和 device_meta 失败")
        val params = restParamBuilder.passport(System.currentTimeMillis() / 1000) + mapOf(
            "auth_code" to session.authCode,
            "device_tourist_id" to guestIdGenerator.getCachedGuestId(),
            "device_meta" to deviceMeta,
            "dt" to dt,
            "extend" to "",
            "login_session_id" to session.sessionId,
            "spm_id" to "from_spmid"
        )
        val json = try {
            postSigned("${BiliConstants.BASE_URL_PASSPORT}$QR_POLL_ENDPOINT", params)
        } catch (e: BiliApiException) {
            return when (e.code) {
                86039 -> HdQrPollState.Waiting
                86090 -> HdQrPollState.Scanned
                else -> throw e
            }
        }
        val data = json.getJSONObject("data")
        val status = data.optInt("status", 0)
        if (status != 0) {
            val message = (if (data.isNull("message")) null else data.optString("message").takeIf(String::isNotBlank))
                ?: "登录需要二次验证 (status=$status)"
            throw IllegalStateException(message)
        }
        val tokenInfo = data.optJSONObject("token_info") ?: data
        val mid = tokenInfo.getLong("mid")
        val accessToken = tokenInfo.getString("access_token")
        val expiresIn = tokenInfo.optLong("expires_in", 0)
        if (mid <= 0L || accessToken.isBlank()) {
            throw IllegalStateException("HD 鉴权响应缺少有效凭证")
        }
        val currentMid = authStore.mid
        if (currentMid <= 0L) {
            throw IllegalStateException("请先登录账号后再绑定 HD 鉴权")
        }
        if (currentMid != mid) {
            throw IllegalStateException("扫码账号（UID: $mid）与当前登录账号（UID: $currentMid）不一致")
        }
        synchronized(this) {
            val expiresAt = if (expiresIn > 0L) System.currentTimeMillis() + expiresIn * 1000 else 0L
            prefs.edit()
                .putString("$KEY_PREFIX$mid", accessToken)
                .putLong("$EXP_PREFIX$mid", expiresAt)
                .apply()
        }
        Logger.d(TAG) { "HD 鉴权绑定成功: mid=$mid" }
        return HdQrPollState.Bound
    }

    /**
     * 请求前按当前账号的 HD 开关和有效凭证选择通道
     */
    suspend fun getSigned(
        url: String,
        buildParams: (accessKey: String) -> Map<String, String>
    ): JSONObject {
        val hdKey = synchronized(this) {
            val mid = authStore.mid
            if (mid > 0L && prefs.getBoolean("$ENABLED_PREFIX$mid", false)) getKeyFor(mid) else ""
        }
        if (hdKey.isEmpty()) {
            return restClient.getSigned(url, buildParams(authStore.accessToken))
        }
        val signedQuery = AppSigner.sign(hdParams(buildParams(hdKey)), APP_KEY_HD, APP_SEC_HD)
        return executeSigned(Request.Builder().url("$url?$signedQuery").get().withHdHeaders().build())
    }

    private suspend fun postSigned(url: String, params: Map<String, String>): JSONObject {
        val signedBody = AppSigner.sign(hdParams(params), APP_KEY_HD, APP_SEC_HD)
        val requestBody = signedBody.toRequestBody(null)
        return executeSigned(Request.Builder().url(url).post(requestBody).withHdHeaders().build())
    }

    private suspend fun executeSigned(request: Request): JSONObject = withContext(Dispatchers.IO) {
        okHttpClient.newCall(request).execute().use { resp ->
            val json = JSONObject(resp.body?.string() ?: throw BiliApiException(-1, "Empty response"))
            val code = json.optInt("code", -1)
            if (code != 0) {
                throw BiliApiException(code, json.optString("message", "Unknown error"))
            }
            json
        }
    }

    private fun hdParams(params: Map<String, String>): Map<String, String> = params + mapOf(
        "build" to BUILD_STR_HD,
        "mobi_app" to MOBI_APP_HD,
        "statistics" to STATISTICS_JSON_HD
    )

    private fun Request.Builder.withHdHeaders(): Request.Builder {
        headerBuilder.build().forEach { (key, value) ->
            val headerValue = when (key) {
                "app-key" -> APP_KEY_NAME_HD
                "user-agent" -> cachedHdUserAgent ?: value
                    .replace("BiliDroid/${BiliConstants.VERSION}", "BiliDroid/$VERSION_HD")
                    .replace("mobi_app/${BiliConstants.MOBI_APP}", "mobi_app/$MOBI_APP_HD")
                    .replace("build/${BiliConstants.BUILD_STR}", "build/$BUILD_STR_HD")
                    .replace("innerVer/${BiliConstants.BUILD_STR}", "innerVer/$BUILD_STR_HD")
                    .also { cachedHdUserAgent = it }
                else -> value
            }
            addHeader(key, headerValue)
        }
        return this
    }

    private fun getKeyFor(mid: Long): String {
        if (mid <= 0L) return ""
        val key = prefs.getString("$KEY_PREFIX$mid", "") ?: ""
        if (key.isEmpty()) return ""
        val expiresAt = prefs.getLong("$EXP_PREFIX$mid", 0L)
        if (expiresAt > 0L && System.currentTimeMillis() >= expiresAt) {
            clearKeyFor(mid)
            return ""
        }
        return key
    }

    private fun clearKeyFor(mid: Long) {
        prefs.edit()
            .remove("$KEY_PREFIX$mid")
            .remove("$EXP_PREFIX$mid")
            .remove("$ENABLED_PREFIX$mid")
            .apply()
    }

    private companion object {
        const val TAG = "HdFeedClient"
        const val PREFS_NAME = "hd_feed_auth"
        const val KEY_PREFIX = "key_"
        const val EXP_PREFIX = "exp_"
        const val ENABLED_PREFIX = "enabled_"

        const val APP_KEY_HD = "dfca71928277209b"
        const val APP_SEC_HD = "b5475a8825547a4fc26c7d518eaaa02e"
        const val APP_KEY_NAME_HD = "android_hd"
        const val BUILD_STR_HD = "2031100"
        const val VERSION_HD = "2.3.1"
        const val MOBI_APP_HD = "android_hd"
        const val STATISTICS_JSON_HD = """{"appId":5,"platform":3,"version":"2.3.1","abtest":""}"""

        const val QR_AUTH_CODE_ENDPOINT = "/x/passport-tv-login/qrcode/auth_code"
        const val QR_POLL_ENDPOINT = "/x/passport-tv-login/qrcode/poll"
    }
}
