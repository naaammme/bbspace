package com.naaammme.bbspace.feature.auth.sms

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.naaammme.bbspace.core.common.UserAgentBuilder
import com.naaammme.bbspace.core.designsystem.theme.LocalBiliDarkTheme
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 直接加载接口返回的 recaptcha_url，通过 biliInject 的 secure 命名空间透传验证参数。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun WebCaptchaDialog(
    url: String,
    imageCaptchaCallback: Flow<Pair<Int, String>>,
    onResult: (params: Map<String, String>, keepOpen: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val darkTheme = LocalBiliDarkTheme.current
    val currentOnResult by rememberUpdatedState(onResult)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val webViewRef = remember { AtomicReference<WebView?>(null) }
    val pendingImageCallbackId = remember { AtomicReference<String?>(null) }

    LaunchedEffect(imageCaptchaCallback) {
        imageCaptchaCallback.collect { (code, message) ->
            val callbackId = pendingImageCallbackId.getAndSet(null) ?: return@collect
            val view = webViewRef.get() ?: return@collect
            val payload = JSONObject()
                .put("code", code.toString())
                .put("message", message)
                .toString()
            callbackLegacy(view, callbackId, JSONObject.quote(payload))
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        key(url, darkTheme) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    val pageAllowed = AtomicBoolean(false)
                    WebView(context).apply {
                        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                        setBackgroundColor(Color.TRANSPARENT)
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
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                                pageAllowed.set(isBilibiliCaptchaUrl(pageUrl))
                            }

                            override fun onPageCommitVisible(view: WebView?, pageUrl: String?) {
                                pageAllowed.set(isBilibiliCaptchaUrl(pageUrl))
                            }
                        }
                        addJavascriptInterface(
                            object {
                                @Suppress("unused")
                                @JavascriptInterface
                                fun postMessage(message: String?): String? {
                                    if (!pageAllowed.get() || message.isNullOrBlank()) return null
                                    val request = runCatching {
                                        JSONTokener(message).nextValue() as? JSONObject
                                    }.getOrNull() ?: return null
                                    val method = (request.opt("method") as? String)
                                        ?.takeIf(String::isNotBlank) ?: return null
                                    val data = request.optJSONObject("data")
                                    val callbackId = data?.opt("callbackId")
                                        ?.takeUnless { it == JSONObject.NULL }
                                        ?.toString()
                                        ?.takeIf(String::isNotBlank)

                                    when (method) {
                                        "global.getAllSupport" -> callbackId?.let {
                                            callbackLegacy(
                                                this@apply,
                                                it,
                                                JSONArray(SUPPORTED_METHODS).toString()
                                            )
                                        }

                                        "global.import" -> {
                                            val namespace = (data?.opt("namespace") as? String).orEmpty()
                                            if (namespace == "global" || namespace == "secure") {
                                                callbackId?.let {
                                                    callbackLegacy(
                                                        this@apply,
                                                        it,
                                                        JSONObject.quote("import namespace success")
                                                    )
                                                }
                                            }
                                        }

                                        "secure.captcha", "secure.imageCaptcha" -> {
                                            if (data == null) return null
                                            val isImageCaptcha = method == "secure.imageCaptcha"
                                            val params = buildMap {
                                                for (key in data.keys()) {
                                                    if (key == "callbackId") continue
                                                    val value = if (data.isNull(key)) "" else data.optString(key)
                                                    put(key, value)
                                                }
                                            }
                                            post {
                                                if (isBilibiliCaptchaUrl(this@apply.url)) {
                                                    if (isImageCaptcha) {
                                                        pendingImageCallbackId.set(callbackId)
                                                    }
                                                    currentOnResult(params, isImageCaptcha)
                                                }
                                            }
                                        }

                                        "secure.closeCaptcha" -> post { currentOnDismiss() }
                                    }
                                    return null
                                }
                            },
                            BRIDGE_OBJECT_NAME
                        )

                        val targetUrl = if (darkTheme) {
                            Uri.parse(url).buildUpon()
                                .appendQueryParameter("night", "true")
                                .build()
                                .toString()
                        } else {
                            url
                        }
                        if (isBilibiliCaptchaUrl(targetUrl)) {
                            loadUrl(targetUrl)
                        } else {
                            post { currentOnDismiss() }
                        }
                    }.also { webViewRef.set(it) }
                },
                onRelease = { view ->
                    if (webViewRef.compareAndSet(view, null)) {
                        pendingImageCallbackId.set(null)
                    }
                    view.stopLoading()
                    view.removeJavascriptInterface(BRIDGE_OBJECT_NAME)
                    view.destroy()
                }
            )
        }
    }
}

private fun callbackLegacy(webView: WebView, callbackId: String, payloadJs: String) {
    val script = "try{window.$BRIDGE_OBJECT_NAME.biliCallbackReceived(${JSONObject.quote(callbackId)},$payloadJs);}catch(e){}"
    webView.post { webView.evaluateJavascript(script, null) }
}

private fun isBilibiliCaptchaUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = Uri.parse(url)
    val host = uri.host.orEmpty().lowercase(Locale.ROOT)
    return uri.scheme.equals("https", ignoreCase = true) &&
        uri.userInfo == null &&
        (host == "bilibili.com" || host.endsWith(".bilibili.com"))
}

private const val BRIDGE_OBJECT_NAME = "biliInject"
private val SUPPORTED_METHODS = listOf(
    "global.getAllSupport",
    "global.import",
    "secure.captcha",
    "secure.closeCaptcha",
    "secure.imageCaptcha"
)
