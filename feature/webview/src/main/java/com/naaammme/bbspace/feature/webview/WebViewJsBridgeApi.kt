package com.naaammme.bbspace.feature.webview

import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.auth.WebViewCookies
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import com.naaammme.bbspace.infra.crypto.GuestIdGenerator
import com.naaammme.bbspace.infra.crypto.LegalRegionCache
import com.naaammme.bbspace.infra.crypto.RegionCodeCache
import com.naaammme.bbspace.infra.network.BiliHeaderBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resumeWithException

internal fun isBilibiliHost(host: String): Boolean {
    val normalized = host.lowercase(Locale.ROOT)
    return normalized == "bilibili.com" || normalized.endsWith(".bilibili.com") ||
        normalized == "biligame.com" || normalized.endsWith(".biligame.com")
}

@Singleton
class WebViewJsBridgeApi @Inject constructor(
    okHttpClient: OkHttpClient,
    private val headerBuilder: BiliHeaderBuilder,
    private val deviceIdentity: DeviceIdentity,
    private val guestIdGenerator: GuestIdGenerator,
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

    internal fun registerHandlers(bridge: BiliJsBridge, onBack: () -> Unit) {
        var closed = false
        bridge.register("global", "closeBrowser") {
            if (!closed) {
                closed = true
                onBack()
            }
            BiliJsBridgeResult.success()
        }
        bridge.register("global", "getContainerInfo") {
            BiliJsBridgeResult.success(containerInfo())
        }
        bridge.register("net", "requestWithoutParams") { data ->
            val params = data as? JSONObject
                ?: return@register BiliJsBridgeResult.error(104, "invalid params")
            val rawUrl = params.optNonBlankString("url")
                ?: return@register BiliJsBridgeResult.error(104, "missing url")
            BiliJsBridgeResult.success(requestWithoutParams(rawUrl, params))
        }
        bridge.register("auth", "refreshUserInfo") {
            refreshUserInfo()
        }
    }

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
            .put("sessionID", guestIdGenerator.getCachedSessionId())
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
            val trimmedUrl = rawUrl.trim()
            val normalizedUrl = if (trimmedUrl.startsWith("//")) "https:$trimmedUrl" else trimmedUrl
            val httpUrl = normalizedUrl.toHttpUrlOrNull()
                ?.takeIf { it.isHttps && isBilibiliHost(it.host) }
                ?: throw IllegalArgumentException("unsupported url")

            val requestBuilder = Request.Builder().url(httpUrl)
            // 官方 net.requestWithoutParams 对应 C37736l.m128822m + OkHttpClientWrapper 全局头，不注入公参
            requestBuilder.addHeader("native_api_from", "h5")
            val cookieHeader = webViewCookies.accountCookieHeader()
            if (cookieHeader.isNotEmpty()) {
                requestBuilder.addHeader("Cookie", cookieHeader)
            }

            // 官方 JSBridge 用 addHeader 追加调用方请求头，保留同名请求头
            var contentType: String? = null
            val callerHeaderNames = HashSet<String>()
            val headers = params.optJSONObject("header")
            if (headers != null) {
                for (key in headers.keys()) {
                    if (key.isBlank() || headers.isNull(key)) continue
                    val value = headers.get(key).toString()
                    callerHeaderNames.add(key.lowercase(Locale.ROOT))
                    if (contentType == null && key.equals("Content-Type", ignoreCase = true)) {
                        contentType = value
                    }
                    requestBuilder.addHeader(key, value)
                }
            }
            // 补齐官方全局 OkHttp 拦截器注入的元数据/风控头，不覆盖 H5 传入头与 REST 专用头
            headerBuilder.build().forEach { (key, value) ->
                val lowerKey = key.lowercase(Locale.ROOT)
                if (value.isNotEmpty() && lowerKey !in REST_ONLY_HEADERS && lowerKey !in callerHeaderNames) {
                    requestBuilder.addHeader(key, value)
                }
            }

            val method = params.optNonBlankString("method")?.trim()?.uppercase(Locale.ROOT) ?: "GET"
            val mediaType = (contentType ?: DEFAULT_CONTENT_TYPE).toMediaTypeOrNull()
            val body = when {
                method == "GET" || method == "HEAD" -> null
                !params.isNull("data") -> params.get("data").toString().toRequestBody(mediaType)
                method == "POST" || method == "PUT" || method == "PATCH" ||
                    method == "PROPPATCH" || method == "REPORT" -> "".toRequestBody(mediaType)
                else -> null
            }
            val request = requestBuilder.method(method, body).build()
            val timeoutSec = params.optInt("timeout")
            val timeout = if (timeoutSec > 0) timeoutSec.coerceAtMost(MAX_TIMEOUT_SEC).toLong() else DEFAULT_TIMEOUT_SEC
            val client = if (timeout == DEFAULT_TIMEOUT_SEC) {
                defaultClient
            } else {
                defaultClient.newBuilder()
                    .connectTimeout(timeout, TimeUnit.SECONDS)
                    .readTimeout(timeout, TimeUnit.SECONDS)
                    .build()
            }

            try {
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
        const val DEFAULT_CONTENT_TYPE = "application/x-www-form-urlencoded"
        const val DEFAULT_TIMEOUT_SEC = 10L
        const val MAX_TIMEOUT_SEC = 60
    }
}
