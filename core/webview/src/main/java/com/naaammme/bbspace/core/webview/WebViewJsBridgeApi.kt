package com.naaammme.bbspace.core.webview

import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.auth.WebViewCookies
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.infra.crypto.AppSigner
import com.naaammme.bbspace.infra.crypto.BiliSessionId
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import com.naaammme.bbspace.infra.crypto.LegalRegionCache
import com.naaammme.bbspace.infra.crypto.RegionCodeCache
import com.naaammme.bbspace.infra.network.BiliHeaderBuilder
import com.naaammme.bbspace.infra.network.BiliSignKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.URLDecoder
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resumeWithException

// TODO 将带签/不带签的通用 HTTP 请求构造、签名与执行下沉到 infra:network-http，这里仅保留 JSBridge 协议参数解析与结果转换
@Singleton
class WebViewJsBridgeApi @Inject constructor(
    okHttpClient: OkHttpClient,
    private val headerBuilder: BiliHeaderBuilder,
    private val deviceIdentity: DeviceIdentity,
    private val regionCodeCache: RegionCodeCache,
    private val legalRegionCache: LegalRegionCache,
    private val webViewCookies: WebViewCookies,
    private val authRepository: AuthRepository
) {
    private val defaultClient = okHttpClient.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(DEFAULT_TIMEOUT_SEC, TimeUnit.SECONDS)
        .readTimeout(DEFAULT_TIMEOUT_SEC, TimeUnit.SECONDS)
        // 阻止站外或降级重定向携带手动注入的 Cookie
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            if (!request.url.isHttps || !isBilibiliHost(request.url.host)) {
                throw IOException("redirect to untrusted host blocked")
            }
            chain.proceed(request)
        }
        .build()

    fun registerHandlers(
        bridge: BiliJsBridge,
        isDarkTheme: () -> Boolean,
        onBack: () -> Unit
    ) {
        var closed = false
        val closeOnce = {
            if (!closed) {
                closed = true
                onBack()
            }
        }
        // Legacy (biliInject) 仅注册单回调通用接口，避免老 Bjax 误调 V3 协议的 net.requestWithSign 等接口
        bridge.registerLegacy("global", "closeBrowser") { _, reply ->
            reply?.invoke(null)
            closeOnce()
        }
        bridge.registerV3("global", "closeBrowser") {
            closeOnce()
            BiliJsBridgeResult.success()
        }
        bridge.registerLegacy("global", "getContainerInfo") { _, reply ->
            reply?.invoke(legacyContainerInfo())
        }
        bridge.registerV3("global", "getContainerInfo") {
            BiliJsBridgeResult.success(containerInfo())
        }
        /*
         * TODO 补齐大会员 H5 所需 bridge 能力，包括 ability.openScheme、auth.getUserInfo、
         * auth.getUserVipInfo、auth.login、auth.exchangeTicket 和 pay.openCashier。
         */
        bridge.registerLegacy("ability", "currentThemeType") { _, reply ->
            reply?.invoke(JSONObject().put("type", if (isDarkTheme()) 2 else 1))
        }
        bridge.registerV3("ability", "currentThemeType") {
            BiliJsBridgeResult.success(JSONObject().put("type", if (isDarkTheme()) "2" else "1"))
        }
        bridge.registerV3("net", "requestWithoutParams") { data ->
            val params = data as? JSONObject
                ?: return@registerV3 BiliJsBridgeResult.error(104, "invalid params")
            val rawUrl = params.optNonBlankString("url")
                ?: return@registerV3 BiliJsBridgeResult.error(104, "missing url")
            BiliJsBridgeResult.success(requestWithoutParams(rawUrl, params))
        }
        bridge.registerV3("net", "requestWithSign") { data ->
            val params = data as? JSONObject
                ?: return@registerV3 BiliJsBridgeResult.error(104, "invalid params")
            val rawUrl = params.optNonBlankString("url")
                ?: return@registerV3 BiliJsBridgeResult.error(104, "missing url")
            requestWithSign(rawUrl, params)
        }
        bridge.registerLegacy("net", "getCsrf") { _, reply ->
            reply?.invoke(csrfInfo())
        }
        bridge.registerV3("net", "getCsrf") {
            BiliJsBridgeResult.success(csrfInfo())
        }
        bridge.registerV3("auth", "refreshUserInfo") {
            refreshUserInfo()
        }
    }

    private fun csrfInfo(): JSONObject {
        val csrf = authRepository.getSavedCredential()?.cookies
            ?.firstOrNull { it.name == "bili_jct" }?.value.orEmpty()
        return JSONObject().put("csrf", csrf)
    }

    // 对齐官方 Legacy GetContainerInfoService (C41716d) 的附加字段
    private fun legacyContainerInfo(): JSONObject = containerInfo()
        .put("mobi_app", BiliConstants.MOBI_APP)
        .put("networkstate", 2)
        .put("brand", deviceIdentity.brand)
        .put("containerName", "mainsite web container 1.0")

    private fun containerInfo(): JSONObject {
        val deviceName = "${deviceIdentity.manufacturer}${deviceIdentity.model}"
        val devicePlatform = "Android${deviceIdentity.osVer}$deviceName"
        val timeZone = TimeZone.getDefault()
        val now = Date()
        return JSONObject()
            .put("platform", BiliConstants.PLATFORM)
            .put("device", "phone")
            .put("build", BiliConstants.BUILD)
            .put("modelName", deviceIdentity.model)
            .put("networkState", 2)
            .put("mobiApp", BiliConstants.MOBI_APP)
            .put("version", BiliConstants.VERSION)
            .put("channel", BiliConstants.CHANNEL)
            .put("osVer", deviceIdentity.osVer)
            .put("appKey", BiliConstants.APP_KEY)
            .put("buvid", deviceIdentity.buvid)
            // GlobalJsbService uses the local buvid for this field.
            .put("localFingerprint", deviceIdentity.localBuvid)
            .put("fingerprint", deviceIdentity.fp)
            .put("deviceName", deviceName)
            .put("devicePlatform", devicePlatform)
            .put("sessionID", BiliSessionId.current)
            .put("isPad", false)
            .put("extra", JSONObject())
            .put("containerStartTime", -1L)
            .put("containerShowTime", -1L)
            .put("loadStartTime", -1L)
            .put("loadFinishTime", -1L)
            .put("isNewInstalled", false)
            .put("firstStartTime", 0L)
            .put("webviewInitTime", -1L)
            .put("webviewLoadUrlTime", -1L)
            .put("timezone", timeZone.id)
            .put("utcOffset", timezoneOffset(timeZone, now))
            .put("isDaylightTime", timeZone.inDaylightTime(now))
            .put("alwaysTranslate", false)
            .put("ipRegion", regionCodeCache.get())
            .put("legalRegion", legalRegionCache.get())
    }

    private suspend fun requestWithoutParams(rawUrl: String, params: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            val httpUrl = parseBilibiliHttpsUrl(rawUrl)
            val headers = params.optJSONObject("header")
            val method = params.optNonBlankString("method")?.trim()?.uppercase(Locale.ROOT) ?: "GET"
            val mediaType = (headers?.findHeader("Content-Type") ?: DEFAULT_CONTENT_TYPE).toMediaTypeOrNull()
            val body = when {
                method == "GET" || method == "HEAD" -> null
                !params.isNull("data") -> params.get("data").toString().toRequestBody(mediaType)
                method == "POST" || method == "PUT" || method == "PATCH" ||
                    method == "PROPPATCH" || method == "REPORT" -> "".toRequestBody(mediaType)
                else -> null
            }
            executeHttpRequest(httpUrl, method, body, headers, params.optInt("timeout"))
        }

    // 对齐官方 NetJsbService.requestWithSign (C39440l + C39451b + DefaultRequestInterceptor)
    private suspend fun requestWithSign(rawUrl: String, params: JSONObject): BiliJsBridgeResult =
        withContext(Dispatchers.IO) {
            val httpUrl = parseBilibiliHttpsUrl(rawUrl)
            val headers = params.optJSONObject("header")
            val method = params.optNonBlankString("method")?.trim()?.uppercase(Locale.ROOT) ?: "GET"
            val (finalUrl, body) = when (method) {
                "GET" -> {
                    val url = if (httpUrl.queryParameter("sign") != null) {
                        httpUrl
                    } else {
                        val signParams = LinkedHashMap<String, String>()
                        for (i in 0 until httpUrl.querySize) {
                            putJoinedParam(signParams, httpUrl.queryParameterName(i), httpUrl.queryParameterValue(i).orEmpty())
                        }
                        httpUrl.newBuilder().encodedQuery(signJsBridgeParams(httpUrl, signParams)).build()
                    }
                    url to null
                }
                "POST" -> {
                    val contentType = headers?.findHeader("Content-Type")
                    val valid = contentType?.split(';')?.any {
                        it.trim().equals(DEFAULT_CONTENT_TYPE, ignoreCase = true)
                    } == true
                    if (!valid) {
                        return@withContext BiliJsBridgeResult.error(
                            1000,
                            "requestWithSignV2 only accept Content-Type: application/x-www-form-urlencoded"
                        )
                    }
                    val signParams = LinkedHashMap<String, String>()
                    if (!params.isNull("data")) {
                        parseFormParams(params.get("data").toString(), signParams)
                    }
                    for (i in 0 until httpUrl.querySize) {
                        putJoinedParam(signParams, httpUrl.queryParameterName(i), httpUrl.queryParameterValue(i).orEmpty())
                    }
                    httpUrl.newBuilder().query(null).build() to
                        signJsBridgeParams(httpUrl, signParams).toRequestBody(FORM_UTF8_MEDIA_TYPE)
                }
                else -> {
                    val rawBody = if (method == "HEAD" || params.isNull("data")) {
                        null
                    } else {
                        val mediaType = (headers?.findHeader("Content-Type") ?: DEFAULT_CONTENT_TYPE).toMediaTypeOrNull()
                        params.get("data").toString().toRequestBody(mediaType)
                    }
                    httpUrl to rawBody
                }
            }
            BiliJsBridgeResult.success(
                executeHttpRequest(finalUrl, method, body, headers, params.optInt("timeout"))
            )
        }

    private fun signJsBridgeParams(httpUrl: HttpUrl, signParams: MutableMap<String, String>): String {
        signParams.remove("sign")
        signParams.remove("access_key")

        // 对齐官方 C39455f (passport) / C39454e (非 passport) 及 app.bilowCustomParams (C63897c)
        val isPassport = httpUrl.host.equals("passport.bilibili.com", ignoreCase = true)
        val signKey = if (isPassport) BiliSignKey.PASSPORT else BiliSignKey.APP
        if (!isPassport) {
            signParams.putIfAbsent("platform", BiliConstants.PLATFORM)
            signParams.putIfAbsent("mobi_app", BiliConstants.MOBI_APP)
        }
        signParams["statistics"] = BiliConstants.STATISTICS_JSON
        signParams["disable_rcmd"] = "0"
        val accessToken = authRepository.getSavedCredential()?.accessToken.orEmpty()
        if (accessToken.isNotBlank()) {
            signParams["access_key"] = accessToken
        }
        return AppSigner.sign(signParams, signKey.appKey, signKey.appSec)
    }

    private suspend fun executeHttpRequest(
        httpUrl: HttpUrl,
        method: String,
        body: RequestBody?,
        headers: JSONObject?,
        timeoutSec: Int
    ): JSONObject {
        val requestBuilder = Request.Builder().url(httpUrl)
        // 官方 net JSB 注入 native_api_from=h5、Cookie 与全局元数据/风控头
        requestBuilder.addHeader("native_api_from", "h5")
        val cookieHeader = webViewCookies.accountCookieHeader()
        if (cookieHeader.isNotEmpty()) {
            requestBuilder.addHeader("Cookie", cookieHeader)
        }

        // 官方 JSBridge 用 addHeader 追加调用方请求头，保留同名请求头
        val callerHeaderNames = HashSet<String>()
        if (headers != null) {
            for (key in headers.keys()) {
                if (key.isBlank() || headers.isNull(key)) continue
                callerHeaderNames.add(key.lowercase(Locale.ROOT))
                requestBuilder.addHeader(key, headers.get(key).toString())
            }
        }
        // 补齐官方全局 OkHttp 拦截器注入的元数据/风控头，不覆盖 H5 传入头与 REST 专用头
        headerBuilder.build().forEach { (key, value) ->
            val lowerKey = key.lowercase(Locale.ROOT)
            if (value.isNotEmpty() && lowerKey !in REST_ONLY_HEADERS && lowerKey !in callerHeaderNames) {
                requestBuilder.addHeader(key, value)
            }
        }

        val request = requestBuilder.method(method, body).build()
        val timeout = if (timeoutSec > 0) timeoutSec.coerceAtMost(MAX_TIMEOUT_SEC).toLong() else DEFAULT_TIMEOUT_SEC
        val client = if (timeout == DEFAULT_TIMEOUT_SEC) {
            defaultClient
        } else {
            defaultClient.newBuilder()
                .connectTimeout(timeout, TimeUnit.SECONDS)
                .readTimeout(timeout, TimeUnit.SECONDS)
                .build()
        }

        return try {
            client.newCall(request).await().use { response ->
                val bodyText = if (response.isSuccessful) response.body?.string().orEmpty() else ""
                val header = JSONObject()
                for ((name, values) in response.headers.toMultimap()) {
                    header.put(name, values.joinToString(";"))
                }
                netResponse(response.code, bodyText, header)
            }
        } catch (e: IOException) {
            netResponse(-1, e.message ?: "io exception", JSONObject())
        }
    }

    private fun parseBilibiliHttpsUrl(rawUrl: String): HttpUrl {
        val trimmedUrl = rawUrl.trim()
        val normalizedUrl = if (trimmedUrl.startsWith("//")) "https:$trimmedUrl" else trimmedUrl
        return normalizedUrl.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && isBilibiliHost(it.host) }
            ?: throw IllegalArgumentException("unsupported url")
    }

    private fun parseFormParams(raw: String, out: MutableMap<String, String>) {
        if (raw.isEmpty()) return
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decodeFormPart(if (eq >= 0) pair.substring(0, eq) else pair)
            val value = if (eq >= 0) decodeFormPart(pair.substring(eq + 1)) else ""
            if (key.isNotEmpty()) putJoinedParam(out, key, value)
        }
    }

    private fun decodeFormPart(part: String): String =
        runCatching { URLDecoder.decode(part, "UTF-8") }.getOrDefault(part)

    private fun putJoinedParam(map: MutableMap<String, String>, key: String, value: String) {
        val existing = map[key]
        map[key] = if (existing == null) value else "$existing,$value"
    }

    private fun JSONObject.findHeader(name: String): String? {
        for (key in keys()) {
            if (key.equals(name, ignoreCase = true) && !isNull(key)) {
                return get(key).toString()
            }
        }
        return null
    }

    private suspend fun refreshUserInfo(): BiliJsBridgeResult {
        val credential = authRepository.getSavedCredential()
            ?: return BiliJsBridgeResult.error(1001, "not login")
        return authRepository.fetchMyInfo(credential).fold(
            onSuccess = { BiliJsBridgeResult.success(JSONObject()) },
            onFailure = { error ->
                if (error is CancellationException) throw error
                BiliJsBridgeResult.error(1000, "get account info failed")
            }
        )
    }

    private fun netResponse(status: Int, body: String, header: JSONObject) = JSONObject()
        .put("httpStatus", status)
        .put("response", body)
        .put("header", header)

    private fun JSONObject.optNonBlankString(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf(String::isNotBlank)

    private fun timezoneOffset(timeZone: TimeZone, date: Date): String {
        val offset = timeZone.getOffset(date.time)
        val minutes = kotlin.math.abs(offset) / 60_000
        val sign = if (offset < 0) "-" else "+"
        return String.format(Locale.US, "%s%02d:%02d", sign, minutes / 60, minutes % 60)
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resume(response) { _, value, _ -> value.close() }
            }
        })
    }

    private companion object {
        val REST_ONLY_HEADERS = setOf("accept", "app-key", "content-type", "env", "user-agent")
        val FORM_UTF8_MEDIA_TYPE = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
        const val DEFAULT_CONTENT_TYPE = "application/x-www-form-urlencoded"
        const val DEFAULT_TIMEOUT_SEC = 10L
        const val MAX_TIMEOUT_SEC = 60
    }
}
