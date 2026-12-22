package com.naaammme.bbspace.core.auth

import androidx.core.net.toUri
import com.naaammme.bbspace.core.common.log.ErrorCollector
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.model.AnswerEntry
import com.naaammme.bbspace.core.model.Cookie
import com.naaammme.bbspace.core.model.HdAccessGrant
import com.naaammme.bbspace.core.model.LoginCredential
import com.naaammme.bbspace.core.model.CountryCode
import com.naaammme.bbspace.core.model.CountryListResponse
import com.naaammme.bbspace.core.model.QrCodeData
import com.naaammme.bbspace.core.model.SmsCodeResult
import com.naaammme.bbspace.core.model.User
import java.security.MessageDigest
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import com.naaammme.bbspace.infra.crypto.GuestIdGenerator
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.infra.network.BiliApiException
import com.naaammme.bbspace.infra.network.BiliRestClient
import com.naaammme.bbspace.infra.network.BiliRestParamBuilder
import com.naaammme.bbspace.infra.network.BiliRestProfile
import com.naaammme.bbspace.infra.crypto.LegalRegionCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AuthRepository @Inject constructor(
    private val restClient: BiliRestClient,
    private val authStore: AuthStore,
    private val guestIdGenerator: GuestIdGenerator,
    private val deviceIdentity: DeviceIdentity,
    private val restParamBuilder: BiliRestParamBuilder,
    private val cacheManager: CacheManager,
    private val legalRegionCache: LegalRegionCache
) {

    private val _currentMidFlow = MutableStateFlow(authStore.mid)
    val currentMidFlow: StateFlow<Long> = _currentMidFlow.asStateFlow()
    private val credentialRequestMutex = Mutex()

    companion object {
        private const val TAG = "AuthRepository"

        private const val QR_AUTH_CODE_ENDPOINT = "/x/passport-tv-login/qrcode/auth_code"
        private const val QR_POLL_ENDPOINT = "/x/passport-tv-login/qrcode/poll"
        private const val REVOKE_ENDPOINT = "/x/passport-login/revoke"
        private const val REVOKE_API_OAUTH = "account_validate"
        private const val OAUTH_INFO_ENDPOINT = "/x/passport-login/oauth2/info"
        private const val TIMESTAMP_ENDPOINT = "/x/passport-login/timestamp"
        private const val REFRESH_ENDPOINT = "/x/passport-login/oauth2/refresh_token"
        private const val CONFIRM_REFRESH_ENDPOINT = "/x/passport-login/confirm/refresh"
        private const val TOKEN_INVALID = 61000
        private const val MY_INFO_ENDPOINT = "/x/v2/account/myinfo"
        private const val MINE_IPAD_ENDPOINT = "/x/v2/account/mine"
        private const val ANSWER_DEFAULT_URL = "https://www.bilibili.com/h5/newbie/entry?navhide=1"
        private const val ANSWER_SPM_ID = "main.my-page.answer.0"

        private const val SMS_SEND_ENDPOINT = "/x/passport-login/sms/send"
        private const val SMS_LOGIN_ENDPOINT = "/x/passport-login/login/sms"
        private const val SMS_REGISTER_ENDPOINT = "/x/passport-user/reg/sms"
        private const val WEB_KEY_ENDPOINT = "/x/passport-login/web/key"
        private const val ACCESS_TOKEN_ENDPOINT = "/x/passport-login/oauth2/access_token"
        private const val COUNTRY_CODE_ENDPOINT = "/x/passport-login/country"
        private const val DEFAULT_SMS_SPM_ID = "main.homepage.bottombar.myinfo"
    }

    var guestMode: Boolean
        get() = authStore.guestMode
        set(value) = synchronized(this) {
            authStore.guestMode = value
            _currentMidFlow.value = authStore.mid
        }

    suspend fun refreshSavedAccounts(): Int {
        val current = authStore.getSavedCredential() ?: return 0
        val accounts = (listOf(current) + authStore.getAllAccounts()).distinctBy { it.mid }
        for (account in accounts) {
            val isCurrent = account.mid == current.mid
            credentialRequestMutex.withLock {
                val saved = if (isCurrent) {
                    authStore.getSavedCredential()?.takeIf { it.mid == account.mid }
                } else {
                    authStore.getAccount(account.mid)
                }
                if (saved != account || account.accessToken.isBlank()) return@withLock

                val currentMidBefore = authStore.mid
                val currentAccessToken = authStore.accessToken
                val params = credentialParams(account.accessToken, currentAccessToken)
                val info = passportAttempt("校验登录凭据", account.mid) {
                    restClient.getSigned(
                        url = "${BiliConstants.BASE_URL_PASSPORT}$OAUTH_INFO_ENDPOINT",
                        params = params,
                        profile = BiliRestProfile.SMS
                    ).getJSONObject("data")
                }
                val invalidTokenError = info.exceptionOrNull() as? BiliApiException
                if (invalidTokenError?.code == TOKEN_INVALID) {
                    val currentMidAfter = authStore.mid
                    val removed = if (isCurrent) {
                        passportAttempt("吊销失效凭据", account.mid) {
                            revokeCredential(
                                mid = account.mid,
                                accessToken = account.accessToken,
                                cookies = account.cookies,
                                revokeType = "1",
                                revokeApi = REVOKE_API_OAUTH
                            )
                        }
                        clearInvalidAccount(account)
                    } else {
                        false
                    }
                    val serverMessage = invalidTokenError.message
                        ?.replace(Regex("\\s+"), " ")
                        ?.take(256)
                        .orEmpty()
                    ErrorCollector.record(
                        tag = TAG,
                        message = "启动账号校验返回 code=$TOKEN_INVALID，endpoint=$OAUTH_INFO_ENDPOINT，" +
                            "checkedMid=${account.mid}，isCurrent=$isCurrent，" +
                            "currentMidBefore=$currentMidBefore，currentMidAfter=$currentMidAfter，" +
                            "fromAccessKeyPresent=${currentAccessToken.isNotBlank()}，" +
                            "fromAccessKeyMatchesChecked=${currentAccessToken == account.accessToken}，" +
                            "removed=$removed，" +
                            "message=${serverMessage.ifBlank { "<empty>" }}"
                    )
                    if (isCurrent) return if (removed) 1 else 0
                    return@withLock
                }
                if (info.getOrNull()?.optBoolean("refresh") == true) {
                    passportAttempt("刷新登录凭据", account.mid) {
                        refreshCredential(account)
                    }.onFailure { error ->
                        val detail = when (error) {
                            is BiliApiException -> "code=${error.code}，message=${error.message.orEmpty().ifBlank { "<empty>" }}"
                            else -> "${error.javaClass.simpleName}：${error.message.orEmpty().ifBlank { "<empty>" }}"
                        }
                        ErrorCollector.record(
                            tag = TAG,
                            message = "启动账号刷新凭据失败，endpoint=$REFRESH_ENDPOINT，" +
                                "mid=${account.mid}，isCurrent=$isCurrent，$detail"
                        )
                    }
                }
            }
        }
        return 0
    }

    private suspend fun refreshCredential(credential: LoginCredential) {
        if (credential.refreshToken.isBlank()) {
            Logger.w(TAG) { "缺少 refresh_token，mid=${credential.mid}" }
            return
        }

        val profile = BiliRestProfile.SMS
        val sts = passportAttempt("获取刷新时间戳", credential.mid) {
            restClient.getSigned(
                url = "${BiliConstants.BASE_URL_PASSPORT}$TIMESTAMP_ENDPOINT",
                params = restParamBuilder.passport(
                    profile,
                    System.currentTimeMillis() / 1000,
                    includeDeviceDetails = false
                ),
                profile = profile
            ).getJSONObject("data").getLong("timestamp")
        }.getOrDefault(-1L)
        val refreshParams = mapOf("refresh_token" to credential.refreshToken)
        val (json, date) = restClient.postSignedReadHeader(
            url = "${BiliConstants.BASE_URL_PASSPORT}$REFRESH_ENDPOINT",
            params = credentialParams(credential.accessToken) + refreshParams + ("sts" to sts.toString()),
            headerName = "Date",
            profile = profile
        )
        val data = json.getJSONObject("data")
        val updated = parseCredential(data, data.getJSONObject("cookie_info").getJSONArray("cookies"))
        if (updated.mid != credential.mid || updated.accessToken.isBlank() || updated.refreshToken.isBlank()) {
            throw JSONException("刷新响应凭据无效")
        }
        val issuedAt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US)
            .parse(date, ParsePosition(0))?.time ?: System.currentTimeMillis()
        if (!authStore.replaceCredential(credential, updated, issuedAt)) return

        Logger.d(TAG) { "登录凭据已刷新，mid=${updated.mid}" }
        val confirmParams = buildMap {
            put("revoke_api", "REFRESH_CONFIRM_REVOKE")
            putAll(sessionParams(authStore.getSavedCredential()?.cookies.orEmpty()))
            if (sts > 0) put("sts", sts.toString())
        }
        passportAttempt("确认刷新", updated.mid) {
            restClient.postSigned(
                url = "${BiliConstants.BASE_URL_PASSPORT}$CONFIRM_REFRESH_ENDPOINT",
                params = credentialParams(credential.accessToken) + refreshParams + confirmParams,
                profile = profile
            )
        }
    }

    private suspend fun revokeCredential(
        mid: Long,
        accessToken: String,
        cookies: List<Cookie>,
        revokeType: String,
        revokeApi: String? = null
    ) {
        val params = credentialParams(accessToken, accessToken) +
            sessionParams(cookies) + buildMap {
                put("mid", mid.toString())
                put("revoke_type", revokeType)
                if (!revokeApi.isNullOrBlank()) put("revoke_api", revokeApi)
            }
        restClient.postSigned(
            url = "${BiliConstants.BASE_URL_PASSPORT}$REVOKE_ENDPOINT",
            params = params,
            profile = BiliRestProfile.SMS
        )
    }

    @Synchronized
    private fun clearInvalidAccount(credential: LoginCredential): Boolean {
        val previousMid = authStore.mid
        if (!authStore.clearInvalidCredential(credential)) return false
        if (previousMid != authStore.mid) {
            cacheManager.clearSession()
            legalRegionCache.clear()
            _currentMidFlow.value = authStore.mid
        }
        return true
    }

    private fun sessionParams(cookies: List<Cookie>): Map<String, String> = buildMap {
        cookies.firstOrNull { it.name == "DedeUserID" }?.let { put("mid", it.value) }
        cookies.firstOrNull { it.name == "SESSDATA" }?.let { put("session", it.value) }
    }

    private fun credentialParams(
        accessKey: String,
        fromAccessKey: String = authStore.accessToken
    ): Map<String, String> = buildMap {
        putAll(restParamBuilder.passport(BiliRestProfile.SMS, System.currentTimeMillis() / 1000, accessKey))
        fromAccessKey.takeIf { it.isNotBlank() }?.let { put("from_access_key", it) }
    }

    private inline fun <T> passportAttempt(action: String, mid: Long, request: () -> T): Result<T> =
        runCatching(request).onFailure { error ->
            val reason = when (error) {
                is BiliApiException -> "code=${error.code}"
                is IOException, is JSONException -> error.javaClass.simpleName
                else -> throw error
            }
            Logger.w(TAG) { "$action 失败，mid=$mid，$reason" }
        }

    suspend fun getQrCode(): Result<QrCodeData> = runCatching {
        val guestId = cacheManager.guestId
        val sessionId = cacheManager.sessionId

        val loginSessionId = cacheManager.generateLoginSessionId()
        cacheManager.saveSession(guestId, sessionId, loginSessionId)

        val ts = System.currentTimeMillis() / 1000
        val json = restClient.postSigned(
            url = "${BiliConstants.BASE_URL_PASSPORT}$QR_AUTH_CODE_ENDPOINT",
            params = restParamBuilder.passport(BiliRestProfile.HD, ts) + mapOf(
                "app_id" to "",
                "code" to "",
                "device_tourist_id" to guestId,
                "extend" to "",
                "gourl" to "",
                "login_session_id" to loginSessionId,
                "spm_id" to "from_spmid"
            ),
            profile = BiliRestProfile.HD
        )

        val data = json.getJSONObject("data")
        QrCodeData(url = data.getString("url"), authCode = data.getString("auth_code"))
    }

    suspend fun pollQrCode(authCode: String): Result<Pair<Int, HdAccessGrant?>> = runCatching {
        val ts = System.currentTimeMillis() / 1000
        val loginSessionId = cacheManager.loginSessionId

        val (dt, deviceMeta) = guestIdGenerator.generateLoginDtAndDeviceMeta(loginSessionId)
            ?: throw Exception("生成 dt 和 device_meta 失败")

        val json = restClient.postSignedRaw(
            url = "${BiliConstants.BASE_URL_PASSPORT}$QR_POLL_ENDPOINT",
            params = restParamBuilder.passport(BiliRestProfile.HD, ts) + mapOf(
                "auth_code" to authCode,
                "device_tourist_id" to cacheManager.guestId,
                "device_meta" to deviceMeta,
                "dt" to dt,
                "extend" to "",
                "login_session_id" to loginSessionId,
                "spm_id" to "from_spmid"
            ),
            profile = BiliRestProfile.HD
        )

        val code = json.getInt("code")
        Logger.d(TAG) { "Poll response code: $code" }

        when (code) {
            86039 -> 0 to null
            86090 -> 1 to null
            0 -> {
                val data = json.getJSONObject("data")
                val mid = data.getLong("mid")
                val accessToken = data.getString("access_token")
                val expiresIn = data.optLong("expires_in", 0)

                Logger.d(TAG) { "扫码登录成功, 提取 HD key: mid=$mid" }

                2 to HdAccessGrant(
                    mid = mid,
                    accessKey = accessToken,
                    expiresIn = expiresIn
                )
            }
            else -> throw Exception(json.optString("message", "Unknown error (code=$code)"))
        }
    }

    suspend fun logout(credential: LoginCredential): Result<Unit> = credentialRequestMutex.withLock {
        val current = authStore.getSavedCredential()?.takeIf { it.mid == credential.mid }
        val accessToken = current?.accessToken ?: credential.accessToken
        val cookies = current?.cookies ?: credential.cookies

        passportAttempt<Unit>("退出登录", credential.mid) {
            revokeCredential(
                mid = credential.mid,
                accessToken = accessToken,
                cookies = cookies,
                revokeType = "2"
            )

            Logger.d(TAG) { "退出登录成功" }
            synchronized(this) {
                authStore.clearUserInfo(credential.mid)
                if (current != null && authStore.getSavedCredential() == current) {
                    authStore.clearCredential()
                    cacheManager.clearSession()
                    legalRegionCache.clear()
                    _currentMidFlow.value = authStore.mid
                }
            }
        }
    }

    fun saveHdAccessKey(mid: Long, key: String, expiresIn: Long) =
        authStore.saveHdAccessKey(mid, key, expiresIn)
    fun hasHdAccessKeyForCurrent(): Boolean = authStore.hasHdAccessKeyForCurrent()
    @Synchronized
    fun saveCredential(credential: LoginCredential) {
        authStore.saveCredential(credential)
        _currentMidFlow.value = authStore.mid
    }
    fun getSavedCredential(): LoginCredential? = authStore.getSavedCredential()
    fun getAllAccounts(): List<LoginCredential> = authStore.getAllAccounts()
    @Synchronized
    fun switchAccount(mid: Long): LoginCredential? {
        val result = authStore.switchAccount(mid)
        _currentMidFlow.value = authStore.mid
        return result
    }

    @Synchronized
    fun removeAccount(mid: Long) {
        authStore.removeAccount(mid)
        _currentMidFlow.value = authStore.mid
    }

    fun getUserInfo(): User? = authStore.getUserInfo()
    fun getAllUserInfos(): Map<Long, User> = authStore.getAllUserInfos()

    suspend fun fetchMyInfo(credential: LoginCredential): Result<User> = runCatching {
        val ts = System.currentTimeMillis() / 1000
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_APP}$MY_INFO_ENDPOINT",
            params = restParamBuilder.app(BiliRestProfile.APP, ts, credential.accessToken) + mapOf(
                "buvid" to deviceIdentity.buvid,
                "local_id" to deviceIdentity.buvid
            ),
            profile = BiliRestProfile.APP
        )
        val data = json.getJSONObject("data")
        val vip = data.optJSONObject("vip")
        val official = data.optJSONObject("official")
        val user = User(
            mid = data.getLong("mid"),
            name = data.getString("name"),
            avatar = data.getString("face"),
            sign = data.optString("sign"),
            level = data.optInt("level"),
            coins = data.optDouble("coins"),
            sex = data.optInt("sex"),
            birthday = data.optString("birthday"),
            vipType = vip?.optInt("type") ?: 0,
            vipStatus = vip?.optInt("status") ?: 0,
            emailVerified = data.optInt("email_status") == 1,
            phoneVerified = data.optInt("tel_status") == 1,
            officialRole = official?.optInt("role") ?: 0,
            silence = data.optInt("silence") == 1
        )
        authStore.saveUserInfo(user)
        Logger.d(TAG) { "获取用户信息成功: mid=${user.mid} name=${user.name}" }
        user
    }

    suspend fun fetchMineInfo(credential: LoginCredential): Result<User> = runCatching {
        val ts = System.currentTimeMillis() / 1000
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_APP}$MINE_IPAD_ENDPOINT",
            params = restParamBuilder.app(BiliRestProfile.APP, ts, credential.accessToken),
            profile = BiliRestProfile.APP
        )
        val data = json.getJSONObject("data")
        val vip = data.optJSONObject("vip")
        val user = User(
            mid = data.getLong("mid"),
            name = data.getString("name"),
            avatar = data.getString("face"),
            level = data.optInt("level"),
            coins = data.optDouble("coin"),
            vipType = vip?.optInt("type") ?: 0,
            vipStatus = vip?.optInt("status") ?: 0,
            silence = data.optInt("silence") == 1,
            dynamic = data.optInt("dynamic"),
            following = data.optInt("following"),
            follower = data.optInt("follower"),
            answer = parseAnswerEntry(data.optJSONObject("answer"), data.optInt("answer_status"))
        )
        Logger.d(TAG) { "获取 mine/ipad 成功: mid=${user.mid} following=${user.following} follower=${user.follower}" }
        user
    }

    private fun parseAnswerEntry(answerObj: JSONObject?, answerStatus: Int): AnswerEntry? {
        answerObj ?: return null
        val activity = answerObj.optJSONObject("activity_answer")
        val rawText = activity?.optNonBlankString("text")
            ?: answerObj.optNonBlankString("text")
        val rawUrl = activity?.optNonBlankString("url")
            ?: answerObj.optNonBlankString("url")
        if (activity == null && rawText == null && rawUrl == null && answerStatus !in 1..2) {
            return null
        }
        val progress = if (activity == null) {
            answerObj.optNonBlankString("progress")?.trim()?.takeIf { raw ->
                raw.removeSuffix("%").toIntOrNull() != 0
            }?.let { raw -> if (raw.endsWith("%")) raw else "$raw%" }.orEmpty()
        } else {
            activity.optNonBlankString("badge")?.trim().orEmpty()
        }
        val uri = (rawUrl ?: ANSWER_DEFAULT_URL).toUri()
        val url = if (uri.getQueryParameter("spm_id").isNullOrBlank()) {
            uri.buildUpon().appendQueryParameter("spm_id", ANSWER_SPM_ID).build().toString()
        } else {
            uri.toString()
        }
        return AnswerEntry(
            progress = progress,
            text = rawText ?: "答题成为正式会员",
            url = url
        )
    }

    private fun JSONObject.optNonBlankString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)

    // ── 短信登录 ──

    suspend fun sendSmsCode(
        tel: String,
        cid: Int,
        loginSessionId: String,
        captcha: Map<String, String>
    ): Result<SmsCodeResult> = runCatching {
        val commonParams = restParamBuilder.passport(
            BiliRestProfile.SMS,
            System.currentTimeMillis() / 1000,
            includeDeviceDetails = false
        )
        val json = restClient.postSigned(
            url = "${BiliConstants.BASE_URL_PASSPORT}$SMS_SEND_ENDPOINT",
            params = captcha + smsParams(tel, cid, loginSessionId) + commonParams,
            profile = BiliRestProfile.SMS
        )

        val data = json.getJSONObject("data")
        SmsCodeResult(
            captchaKey = data.optString("captcha_key"),
            recaptchaUrl = data.optString("recaptcha_url"),
            isNew = data.optBoolean("is_new")
        )
    }

    suspend fun loginBySms(
        tel: String,
        cid: Int,
        code: String,
        loginSessionId: String,
        sms: SmsCodeResult
    ): Result<LoginCredential> = runCatching {
        val profile = BiliRestProfile.SMS
        val baseUrl = BiliConstants.BASE_URL_PASSPORT
        val key = restClient.getSigned(
            url = "$baseUrl$WEB_KEY_ENDPOINT",
            params = restParamBuilder.passport(
                profile,
                System.currentTimeMillis() / 1000,
                includeDeviceDetails = false
            ),
            profile = profile
        ).getJSONObject("data").getString("key")
        val (dt, deviceMeta) = guestIdGenerator.encryptLoginDeviceMeta(key, cacheManager.guestId)
            ?: throw Exception("生成 dt 和 device_meta 失败")
        val fromAccessKey = authStore.accessToken
        val deviceParams = buildMap {
            putAll(restParamBuilder.passport(profile, System.currentTimeMillis() / 1000))
            if (fromAccessKey.isNotEmpty()) put("from_access_key", fromAccessKey)
        }

        val params = deviceParams + smsParams(tel, cid, loginSessionId) + mapOf(
            "captcha_key" to sms.captchaKey,
            "code" to code,
            "device_meta" to deviceMeta,
            "dt" to dt,
            "from_pv" to "",
            "from_url" to "",
            "scene" to ""
        )

        val (url, loginParams) = if (sms.isNew) {
            val registration = restClient.postSigned(
                url = "$baseUrl$SMS_REGISTER_ENDPOINT",
                params = params,
                profile = profile
            )
            val authorizationCode = registration.getJSONObject("data").getString("code")
            "$baseUrl$ACCESS_TOKEN_ENDPOINT" to (
                deviceParams + mapOf(
                    "code" to authorizationCode,
                    "grant_type" to "authorization_code",
                    "ts" to (System.currentTimeMillis() / 1000).toString()
                )
            )
        } else {
            "$baseUrl$SMS_LOGIN_ENDPOINT" to params
        }
        val (json, legalRegion) = restClient.postSignedReadHeader(
            url = url,
            params = loginParams,
            headerName = "x-bili-metadata-legal-region",
            profile = profile
        )
        legalRegionCache.set(legalRegion)

        val data = json.getJSONObject("data")
        // TODO 根据 status 和 url 处理短信登录二次验证
        parseCredential(data, data.optJSONObject("cookie_info")?.optJSONArray("cookies")).also { credential ->
            Logger.d(TAG) { "短信登录成功: mid=${credential.mid}" }
        }
    }

    private fun smsParams(tel: String, cid: Int, loginSessionId: String) = buildMap {
        put("cid", cid.toString())
        put("tel", tel)
        put("login_session_id", loginSessionId)
        put("device_tourist_id", cacheManager.guestId)
        put("spm_id", DEFAULT_SMS_SPM_ID)
        put("extend", "")
    }

    private fun parseCredential(data: JSONObject, cookies: JSONArray?): LoginCredential {
        val tokenInfo = data.getJSONObject("token_info")
        return LoginCredential(
            mid = tokenInfo.getLong("mid"),
            accessToken = tokenInfo.getString("access_token"),
            refreshToken = tokenInfo.getString("refresh_token"),
            expiresIn = tokenInfo.optLong("expires_in", 0),
            cookies = cookies?.let { array ->
                List(array.length()) { index ->
                    val cookie = array.getJSONObject(index)
                    Cookie(
                        name = cookie.getString("name"),
                        value = cookie.getString("value"),
                        httpOnly = cookie.optInt("http_only", 0) == 1,
                        expires = cookie.optLong("expires", 0),
                        secure = cookie.optInt("secure", 0) == 1
                    )
                }
            }.orEmpty()
        )
    }

    suspend fun getCountryCodes(): Result<CountryListResponse> = runCatching {
        val ts = System.currentTimeMillis() / 1000
        val json = restClient.getSigned(
            url = "${BiliConstants.BASE_URL_PASSPORT}$COUNTRY_CODE_ENDPOINT",
            params = restParamBuilder.passport(BiliRestProfile.SMS, ts, includeDeviceDetails = false),
            profile = BiliRestProfile.SMS
        )
        val data = json.getJSONObject("data")
        val defaultJson = data.getJSONObject("default")
        val default = CountryCode(
            countryCode = defaultJson.getInt("country_code"),
            cname = defaultJson.getString("cname")
        )
        val listArray = data.getJSONArray("list")
        val list = (0 until listArray.length()).map { i ->
            val item = listArray.getJSONObject(i)
            CountryCode(
                countryCode = item.getInt("country_code"),
                cname = item.getString("cname")
            )
        }
        CountryListResponse(default = default, list = list)
    }

    fun newSmsLoginSessionId(): String {
        val buvid = deviceIdentity.buvid
        val tsMs = System.currentTimeMillis().toString()
        val input = buvid + tsMs
        val md = MessageDigest.getInstance("MD5")
        return md.digest(input.toByteArray()).joinToString("") { "%02x".format(it) }
    }

}
