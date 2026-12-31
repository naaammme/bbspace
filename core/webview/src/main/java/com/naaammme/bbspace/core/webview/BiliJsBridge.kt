package com.naaammme.bbspace.core.webview

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.net.toUri
import com.naaammme.bbspace.core.common.UserAgentBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

fun isBilibiliHost(host: String, allowBiligame: Boolean = true): Boolean {
    val normalized = host.lowercase(Locale.ROOT)
    return normalized == "bilibili.com" || normalized.endsWith(".bilibili.com") ||
        (allowBiligame && (normalized == "biligame.com" || normalized.endsWith(".biligame.com")))
}

fun isAllowedBilibiliHttpsUrl(url: String?, allowBiligame: Boolean = true): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = url.toUri()
    val authority = uri.authority.orEmpty()
    val port = uri.port
    return uri.scheme.equals("https", ignoreCase = true) &&
        uri.userInfo == null &&
        '\\' !in authority &&
        (port == -1 || port == 443) &&
        isBilibiliHost(uri.host.orEmpty(), allowBiligame)
}

@SuppressLint("SetJavaScriptEnabled")
fun WebView.configureBiliDefaults() {
    // Chromium 会把 WRAP_CONTENT 的网页布局高度设为 0
    layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
    with(settings) {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        useWideViewPort = true
        loadWithOverviewMode = true
        setSupportZoom(true)
        builtInZoomControls = true
        displayZoomControls = false
        userAgentString = UserAgentBuilder.buildEmbeddedWebUserAgent(userAgentString)
    }
    removeJavascriptInterface("searchBoxJavaBridge_")
    removeJavascriptInterface("accessibility")
    removeJavascriptInterface("accessibilityTraversal")
    val cookieManager = CookieManager.getInstance()
    cookieManager.setAcceptCookie(true)
    cookieManager.setAcceptThirdPartyCookies(this, true)
}

/** Shared Bilibili JSBridge endpoint: Legacy (biliInject) and V3 (biliInjectV2) use separate registries. */
class BiliJsBridge(
    private val webView: WebView,
    private val allowBiligame: Boolean = true
) {
    private val legacyMethods = ConcurrentHashMap<String, BiliJsBridgeLegacyHandler>()
    private val v3Methods = ConcurrentHashMap<String, BiliJsBridgeV3Handler>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pageJob = AtomicReference<Job>(SupervisorJob(scope.coroutineContext[Job]))
    private val generation = AtomicLong()
    @Volatile private var destroyed = false
    @Volatile private var pageAllowed = false
    @Volatile private var untrustedActive = false

    // WebView 通过反射扫描 @JavascriptInterface 调用 postMessage；R8 依赖 proguard-android-optimize.txt 默认规则保留方法与注解
    fun install() {
        webView.addJavascriptInterface(
            object {
                @Suppress("unused")
                @JavascriptInterface
                fun postMessage(message: String?): String? = dispatchLegacy(message)
            },
            LEGACY_OBJECT_NAME
        )
        if (v3Methods.isNotEmpty()) {
            webView.addJavascriptInterface(
                object {
                    @Suppress("unused")
                    @JavascriptInterface
                    fun postMessage(message: String?) {
                        dispatchV3(message)
                    }
                },
                V3_OBJECT_NAME
            )
        }
    }

    fun registerLegacy(namespace: String, method: String, handler: BiliJsBridgeLegacyHandler) {
        legacyMethods[methodKey(namespace, method)] = handler
    }

    fun registerV3(namespace: String, method: String, handler: BiliJsBridgeV3Handler) {
        v3Methods[methodKey(namespace, method)] = handler
    }

    private fun methodKey(namespace: String, method: String): String {
        require(namespace.isNotBlank() && '.' !in namespace)
        require(method.isNotBlank() && '.' !in method)
        return "$namespace.$method"
    }

    fun onPageStarted(url: String?) {
        val allowed = isAllowedBilibiliHttpsUrl(url, allowBiligame)
        if (!allowed) {
            pageAllowed = false
            untrustedActive = true
        } else if (!untrustedActive) {
            pageAllowed = true
        }
        generation.incrementAndGet()
        pageJob.getAndSet(SupervisorJob(scope.coroutineContext[Job])).cancel()
    }

    fun onPageCommitVisible(url: String?) {
        val allowed = isAllowedBilibiliHttpsUrl(url, allowBiligame)
        untrustedActive = !allowed
        pageAllowed = allowed
    }

    fun destroy() {
        destroyed = true
        pageAllowed = false
        untrustedActive = true
        generation.incrementAndGet()
        scope.cancel()
        webView.removeJavascriptInterface(LEGACY_OBJECT_NAME)
        webView.removeJavascriptInterface(V3_OBJECT_NAME)
        legacyMethods.clear()
        v3Methods.clear()
    }

    private fun dispatchLegacy(message: String?): String? {
        val requestGeneration = generation.get()
        val request = parseRequest(message) ?: return null
        val method = (request.opt("method") as? String)?.takeIf(String::isNotBlank) ?: return null
        val data = request.optJSONObject("data")
        val callbackId = data?.opt("callbackId")
            ?.takeUnless { it == JSONObject.NULL }
            ?.toString()
            ?.takeIf(String::isNotBlank)

        val handler = legacyMethods[method]
        val errorMsg = when (method) {
            "global.getAllSupport" -> {
                callbackId?.let {
                    val supported = (legacyMethods.keys + listOf("global.getAllSupport", "global.import")).distinct().sorted()
                    callbackLegacy(requestGeneration, it, JSONArray(supported))
                }
                return null
            }

            "global.import" -> {
                val namespace = (data?.opt("namespace") as? String)?.takeIf(String::isNotBlank).orEmpty()
                val exists = namespace == "global" ||
                    (namespace.isNotEmpty() && legacyMethods.keys.any { it.substringBefore('.') == namespace })
                if (exists) {
                    callbackId?.let { callbackLegacy(requestGeneration, it, "import namespace success") }
                    return null
                }
                "namespace not found: $namespace"
            }

            else -> if (handler != null) null else "method not found: $method"
        }

        if (errorMsg != null) {
            val error = JSONObject().put("error_code", 404).put("error_msg", errorMsg)
            callbackId?.let { callbackLegacy(requestGeneration, it, "ok", error) }
            return error.toString()
        }

        val reply: ((Any?) -> Unit)? = callbackId?.let { id ->
            { value -> callbackLegacy(requestGeneration, id, value) }
        }
        scope.launch(pageJob.get()) {
            if (!isCurrentPage(requestGeneration)) return@launch
            try {
                handler!!.invoke(data, reply)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = JSONObject().put("error_code", 500).put("error_msg", e.message ?: "bridge handler failed")
                callbackId?.let { callbackLegacy(requestGeneration, it, "ok", error) }
            }
        }
        return null
    }

    private fun dispatchV3(message: String?) {
        val requestGeneration = generation.get()
        val request = parseRequest(message) ?: return
        val method = (request.opt("method") as? String)?.takeIf(String::isNotBlank) ?: return
        val callbackId = request.optInt("callbackId", -1)
        if (callbackId < 0) return
        val data = request.opt("data").takeUnless { it == JSONObject.NULL }

        val handler = if (method == "global.getAllSupport") null else v3Methods[method]
        if (handler == null) {
            val result = if (method == "global.getAllSupport") {
                val supported = (v3Methods.keys + "global.getAllSupport").distinct().sorted()
                BiliJsBridgeResult.success(JSONObject().put("methods", JSONArray(supported)))
            } else {
                BiliJsBridgeResult.error(103, "method not found: $method")
            }
            callbackV3(requestGeneration, callbackId, result)
            return
        }

        scope.launch(pageJob.get()) {
            if (!isCurrentPage(requestGeneration)) return@launch
            val result = try {
                handler.invoke(data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BiliJsBridgeResult.error(105, e.message ?: "bridge handler failed")
            }
            if (destroyed || !pageAllowed || generation.get() != requestGeneration) return@launch
            // 网络响应可能较大，回调 JSON 序列化和脚本转义放到后台。
            withContext(Dispatchers.Default) { callbackV3(requestGeneration, callbackId, result) }
        }
    }

    private fun parseRequest(message: String?): JSONObject? {
        if (destroyed || !pageAllowed || message.isNullOrBlank()) return null
        return runCatching { JSONTokener(message).nextValue() as? JSONObject }.getOrNull()
    }

    private fun callbackLegacy(requestGeneration: Long, callbackId: String, vararg values: Any?) {
        val script = buildString {
            append("window.").append(LEGACY_OBJECT_NAME).append(".biliCallbackReceived(")
            append(JSONObject.quote(callbackId))
            for (value in values) {
                append(',')
                when (value) {
                    null, JSONObject.NULL -> append("null")
                    is String -> append(JSONObject.quote(value))
                    is JSONObject, is JSONArray, is Number, is Boolean -> append(value.toString())
                    else -> append(JSONObject.quote(value.toString()))
                }
            }
            append(");")
        }
        evalJs(requestGeneration, LEGACY_OBJECT_NAME, script)
    }

    private fun callbackV3(requestGeneration: Long, callbackId: Int, result: BiliJsBridgeResult) {
        val response = JSONObject()
            .put("code", result.code)
            .put("message", result.message)
            .put("data", result.data ?: JSONObject.NULL)
        evalJs(requestGeneration, V3_OBJECT_NAME, "window.$V3_OBJECT_NAME.biliCallbackReceived('$callbackId', $response);")
    }

    private fun evalJs(requestGeneration: Long, objectName: String, script: String) {
        if (destroyed || !pageAllowed || generation.get() != requestGeneration) return
        val safeScript = script
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        val js = "try{$safeScript}catch(error){console.error('$objectName:'+error.message);}"
        webView.post {
            if (isCurrentPage(requestGeneration)) webView.evaluateJavascript(js, null)
        }
    }

    private fun isCurrentPage(requestGeneration: Long): Boolean =
        !destroyed &&
            pageAllowed &&
            generation.get() == requestGeneration &&
            isAllowedBilibiliHttpsUrl(webView.url, allowBiligame)

    companion object {
        private const val LEGACY_OBJECT_NAME = "biliInject"
        private const val V3_OBJECT_NAME = "biliInjectV2"
    }
}

fun interface BiliJsBridgeLegacyHandler {
    suspend fun invoke(data: JSONObject?, reply: ((Any?) -> Unit)?)
}

fun interface BiliJsBridgeV3Handler {
    suspend fun invoke(data: Any?): BiliJsBridgeResult
}

data class BiliJsBridgeResult(
    val code: Int,
    val message: String,
    val data: JSONObject? = null
) {
    companion object {
        fun success(data: JSONObject? = null) = BiliJsBridgeResult(0, "success", data)
        fun error(code: Int, message: String) = BiliJsBridgeResult(code, message)
    }
}
