package com.naaammme.bbspace.feature.auth.sms

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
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
import com.naaammme.bbspace.core.designsystem.theme.LocalBiliDarkTheme
import com.naaammme.bbspace.core.webview.BiliJsBridge
import com.naaammme.bbspace.core.webview.configureBiliDefaults
import com.naaammme.bbspace.core.webview.isAllowedBilibiliHttpsUrl
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/**
 * 直接加载接口返回的 recaptcha_url，通过 BiliJsBridge 的 legacy secure 命名空间透传验证参数。
 */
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
    val pendingImageCallback = remember { AtomicReference<((Any?) -> Unit)?>(null) }

    LaunchedEffect(imageCaptchaCallback) {
        imageCaptchaCallback.collect { (code, message) ->
            val reply = pendingImageCallback.getAndSet(null) ?: return@collect
            val payload = JSONObject()
                .put("code", code.toString())
                .put("message", message)
                .toString()
            reply(payload)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        key(url, darkTheme) {
            val bridgeRef = remember { AtomicReference<BiliJsBridge?>(null) }
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    pendingImageCallback.set(null)
                    WebView(context).apply {
                        configureBiliDefaults()
                        setBackgroundColor(Color.TRANSPARENT)
                        val bridge = BiliJsBridge(this, allowBiligame = false).apply {
                            registerLegacy("secure", "captcha") { data, _ ->
                                val params = data?.toStringParamMap() ?: return@registerLegacy
                                currentOnResult(params, false)
                            }
                            registerLegacy("secure", "imageCaptcha") { data, reply ->
                                val json = data ?: return@registerLegacy
                                pendingImageCallback.set(reply)
                                currentOnResult(json.toStringParamMap(), true)
                            }
                            registerLegacy("secure", "closeCaptcha") { _, _ ->
                                currentOnDismiss()
                            }
                            install()
                        }
                        bridgeRef.getAndSet(bridge)?.destroy()
                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                                bridge.onPageStarted(pageUrl)
                            }

                            override fun onPageCommitVisible(view: WebView?, pageUrl: String?) {
                                bridge.onPageCommitVisible(pageUrl)
                            }
                        }

                        val targetUrl = if (darkTheme) {
                            Uri.parse(url).buildUpon()
                                .appendQueryParameter("night", "true")
                                .build()
                                .toString()
                        } else {
                            url
                        }
                        if (isAllowedBilibiliHttpsUrl(targetUrl, allowBiligame = false)) {
                            loadUrl(targetUrl)
                        } else {
                            post { currentOnDismiss() }
                        }
                    }
                },
                onRelease = { view ->
                    bridgeRef.getAndSet(null)?.destroy()
                    view.stopLoading()
                    view.destroy()
                }
            )
        }
    }
}

private fun JSONObject.toStringParamMap(): Map<String, String> = buildMap {
    for (key in keys()) {
        if (key == "callbackId") continue
        put(key, if (isNull(key)) "" else optString(key))
    }
}
