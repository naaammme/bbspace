package com.naaammme.bbspace.feature.webview

import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.net.toUri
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Shared Bilibili JSBridge V2/V3 protocol endpoint. Page APIs register by namespace. */
internal class BiliJsBridge(
    private val webView: WebView
) {
    private val methods = ConcurrentHashMap<String, BiliJsBridgeHandler>()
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

    fun register(
        namespace: String,
        method: String,
        handler: BiliJsBridgeHandler
    ) {
        require(namespace.isNotBlank() && '.' !in namespace)
        require(method.isNotBlank() && '.' !in method)
        methods["$namespace.$method"] = handler
    }

    fun onPageStarted(url: String?) {
        val allowed = isAllowedUrl(url)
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
        val allowed = isAllowedUrl(url)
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
        methods.clear()
    }

    private fun dispatchLegacy(message: String?): String? {
        val requestGeneration = generation.get()
        if (destroyed || !pageAllowed || message.isNullOrBlank()) return null
        val request = runCatching { JSONTokener(message).nextValue() as? JSONObject }.getOrNull() ?: return null
        val method = (request.opt("method") as? String)?.takeIf(String::isNotBlank) ?: return null
        val data = request.optJSONObject("data")
        val callbackId = data?.opt("callbackId")?.takeUnless { it == JSONObject.NULL }?.toString()?.takeIf(String::isNotBlank)

        val handler = methods[method]
        val errorMsg = when (method) {
            "global.getAllSupport" -> {
                if (callbackId != null) {
                    val supported = (methods.keys + listOf("global.getAllSupport", "global.import")).distinct().sorted()
                    callbackLegacy(requestGeneration, callbackId, JSONArray(supported))
                }
                return null
            }

            "global.import" -> {
                val namespace = (data?.opt("namespace") as? String)?.takeIf(String::isNotBlank).orEmpty()
                val exists = namespace == "global" ||
                    (namespace.isNotEmpty() && methods.keys.any { it.substringBefore('.') == namespace })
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

        invokeHandler(requestGeneration, handler ?: return null, data, 500) { result ->
            if (callbackId != null) {
                val payload = if (result.code == 0) {
                    result.data
                } else {
                    JSONObject().put("error_code", result.code).put("error_msg", result.message)
                }
                callbackLegacy(requestGeneration, callbackId, "ok", payload)
            }
        }
        return null
    }

    private fun dispatchV3(message: String?) {
        val requestGeneration = generation.get()
        if (destroyed || !pageAllowed || message.isNullOrBlank()) return
        val request = runCatching { JSONTokener(message).nextValue() as? JSONObject }.getOrNull() ?: return
        val method = (request.opt("method") as? String)?.takeIf(String::isNotBlank) ?: return
        val callbackId = request.optInt("callbackId", -1)
        if (callbackId < 0) return
        val data = request.opt("data").takeUnless { it == JSONObject.NULL }

        val handler = if (method == "global.getAllSupport") null else methods[method]
        if (handler == null) {
            val result = if (method == "global.getAllSupport") {
                val supported = (methods.keys + "global.getAllSupport").distinct().sorted()
                BiliJsBridgeResult.success(JSONObject().put("methods", JSONArray(supported)))
            } else {
                BiliJsBridgeResult.error(103, "method not found: $method")
            }
            callbackV3(requestGeneration, callbackId, result)
            return
        }

        invokeHandler(requestGeneration, handler, data, 105) { result ->
            callbackV3(requestGeneration, callbackId, result)
        }
    }

    private fun invokeHandler(
        requestGeneration: Long,
        handler: BiliJsBridgeHandler,
        data: Any?,
        errorCode: Int,
        callback: (BiliJsBridgeResult) -> Unit
    ) {
        scope.launch(pageJob.get()) {
            if (!isCurrentPage(requestGeneration)) return@launch
            val result = try {
                handler.invoke(data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                BiliJsBridgeResult.error(errorCode, e.message ?: "bridge handler failed")
            }
            if (destroyed || !pageAllowed || generation.get() != requestGeneration) return@launch
            // 网络响应可能较大，回调 JSON 序列化和脚本转义放到后台。
            withContext(Dispatchers.Default) { callback(result) }
        }
    }

    private fun callbackV3(requestGeneration: Long, callbackId: Int, result: BiliJsBridgeResult) {
        val response = JSONObject()
            .put("code", result.code)
            .put("message", result.message)
            .put("data", result.data ?: JSONObject.NULL)
        evalJs(requestGeneration, V3_OBJECT_NAME, "window.$V3_OBJECT_NAME.biliCallbackReceived('$callbackId', $response);")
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
        !destroyed && pageAllowed && generation.get() == requestGeneration && isAllowedUrl(webView.url)

    private fun isAllowedUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = url.toUri()
        val authority = uri.authority.orEmpty()
        val port = uri.port
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.userInfo == null &&
            '\\' !in authority &&
            (port == -1 || port == 443) &&
            isBilibiliHost(uri.host.orEmpty().lowercase())
    }

    companion object {
        private const val LEGACY_OBJECT_NAME = "biliInject"
        private const val V3_OBJECT_NAME = "biliInjectV2"
    }
}

internal fun interface BiliJsBridgeHandler {
    suspend fun invoke(data: Any?): BiliJsBridgeResult
}

internal data class BiliJsBridgeResult(
    val code: Int,
    val message: String,
    val data: JSONObject? = null
) {
    companion object {
        fun success(data: JSONObject? = null) = BiliJsBridgeResult(0, "success", data)
        fun error(code: Int, message: String) = BiliJsBridgeResult(code, message)
    }
}
