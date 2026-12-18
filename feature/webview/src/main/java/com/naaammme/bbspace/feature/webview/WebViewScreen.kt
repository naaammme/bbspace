package com.naaammme.bbspace.feature.webview

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.Toast
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.naaammme.bbspace.core.auth.WebViewCookies
import com.naaammme.bbspace.core.common.UserAgentBuilder
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.designsystem.theme.LocalBiliDarkTheme
import com.naaammme.bbspace.core.model.LiveRoute
import com.naaammme.bbspace.core.model.LiveRouteTool
import com.naaammme.bbspace.core.model.SpaceRoute
import com.naaammme.bbspace.core.model.WebLinkParser
import com.naaammme.bbspace.core.model.WebLinkTarget
import com.naaammme.bbspace.core.navigation.LocalContentNavigator
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import java.util.concurrent.atomic.AtomicReference

internal fun isBilibiliHost(host: String): Boolean =
    host == "bilibili.com" || host.endsWith(".bilibili.com") ||
        host == "biligame.com" || host.endsWith(".biligame.com")

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface WebViewCookieEntryPoint {
    fun webViewCookies(): WebViewCookies
}

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebViewScreen(
    url: String,
    onBack: () -> Unit,
    onOpenExternal: (String) -> Unit
) {
    val navigator = LocalContentNavigator.current
    val applicationContext = LocalContext.current.applicationContext
    val cookies = remember(applicationContext) {
        EntryPointAccessors.fromApplication(applicationContext, WebViewCookieEntryPoint::class.java)
            .webViewCookies()
    }
    val activity = LocalActivity.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val darkTheme by rememberUpdatedState(LocalBiliDarkTheme.current)
    var title by remember { mutableStateOf("") }
    var progress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    var canGoBack by remember { mutableStateOf(false) }
    val webView = remember { MutableStateFlow<WebView?>(null) }
    val biliJsBridge = remember { AtomicReference<BiliJsBridge?>(null) }
    var forceLandscape by rememberSaveable { mutableStateOf(false) }
    var immersive by rememberSaveable { mutableStateOf(false) }
    var toyUnlockEnabled by rememberSaveable(url) { mutableStateOf(isToyPage(url)) }
    var toyUnlockToastShown by rememberSaveable(url) { mutableStateOf(false) }
    val currentToyUnlockEnabled by rememberUpdatedState(toyUnlockEnabled)
    val currentToyUnlockToastShown by rememberUpdatedState(toyUnlockToastShown)
    val currentOnBack by rememberUpdatedState(onBack)
    val currentNavigator by rememberUpdatedState(navigator)
    val currentOnOpenExternal by rememberUpdatedState(onOpenExternal)

    BackHandler(enabled = immersive || canGoBack) {
        when {
            immersive -> immersive = false
            webView.value?.canGoBack() == true -> webView.value?.goBack()
            else -> currentOnBack()
        }
    }

    if (immersive && activity != null) {
        val window = activity.window
        DisposableEffect(window) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            val previousBehavior = controller.systemBarsBehavior
            val systemBars = WindowInsetsCompat.Type.systemBars()
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(systemBars)
            onDispose {
                controller.systemBarsBehavior = previousBehavior
                controller.show(systemBars)
            }
        }
    }

    if (forceLandscape && activity != null) {
        DisposableEffect(activity) {
            val previous = activity.requestedOrientation
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            onDispose { activity.requestedOrientation = previous }
        }
    }

    val client = remember {
        fun routeUrl(requestUrl: String): Boolean {
            return when (val target = WebLinkParser.parse(requestUrl)) {
                is WebLinkTarget.Stay -> {
                    val scheme = requestUrl.toUri().scheme.orEmpty().lowercase()
                    if (scheme.isNotEmpty() && scheme != "http" && scheme != "https") {
                        currentOnOpenExternal(requestUrl)
                        true
                    } else {
                        false
                    }
                }

                is WebLinkTarget.ToVideo -> {
                    currentNavigator.openVideo(target.target)
                    true
                }

                is WebLinkTarget.ToSpace -> {
                    currentNavigator.openSpace(
                        SpaceRoute(mid = target.mid)
                    )
                    true
                }

                is WebLinkTarget.ToLive -> {
                    currentNavigator.openLive(
                        LiveRoute(
                            roomId = target.roomId,
                            jumpFrom = LiveRouteTool.JUMP_FROM_UNKNOWN
                        )
                    )
                    true
                }

                is WebLinkTarget.External -> {
                    currentOnOpenExternal(requestUrl)
                    true
                }
            }
        }

        fun showLoadError(request: WebResourceRequest, message: String) {
            isLoading = false
            loadError = message
            Logger.w("WebViewScreen") { "${request.url.host.orEmpty()} $message" }
        }

        fun injectToyUnlockIfNeeded(view: WebView?, pageUrl: String?) {
            if (!currentToyUnlockEnabled || view == null || !isToyPage(pageUrl ?: view.url)) return
            view.evaluateJavascript(TOY_UNLOCK_SCRIPT) { result ->
                if (result == "\"loaded\"" &&
                    webView.value === view &&
                    !currentToyUnlockToastShown
                ) {
                    toyUnlockToastShown = true
                    Toast.makeText(applicationContext, "脚本加载成功", Toast.LENGTH_SHORT).show()
                }
            }
        }

        object : WebViewClient() {
            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                biliJsBridge.get()?.onPageStarted(pageUrl)
                isLoading = true
                progress = 0
                loadError = null
                canGoBack = view?.canGoBack() == true
                injectToyUnlockIfNeeded(view, pageUrl)
            }

            override fun onPageCommitVisible(view: WebView?, pageUrl: String?) {
                biliJsBridge.get()?.onPageCommitVisible(pageUrl)
            }

            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                isLoading = false
                canGoBack = view?.canGoBack() == true
            }

            override fun doUpdateVisitedHistory(view: WebView?, pageUrl: String?, isReload: Boolean) {
                canGoBack = view?.canGoBack() == true
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest,
                error: WebResourceError
            ) {
                if (request.isForMainFrame && error.description?.toString() != "net::ERR_ABORTED") {
                    showLoadError(request, "网页加载失败（${error.description}）")
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse
            ) {
                if (request.isForMainFrame) {
                    showLoadError(request, "网页加载失败（HTTP ${errorResponse.statusCode}）")
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean =
                request.isForMainFrame && routeUrl(request.url.toString())
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> webView.value?.onResume()
                Lifecycle.Event.ON_PAUSE -> webView.value?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(url) {
        webView.collectLatest { view ->
            view ?: return@collectLatest
            val pageUrl = url.withBiliTheme(darkTheme)
            cookies.sync()
            if (webView.value === view) view.loadUrl(pageUrl)
        }
    }

    LaunchedEffect(loadError) {
        val message = loadError ?: return@LaunchedEffect
        snackbar.showSnackbar(message, withDismissAction = true)
        loadError = null
    }

    Scaffold(
        contentWindowInsets = if (immersive) WindowInsets(0) else ScaffoldDefaults.contentWindowInsets,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (!immersive) {
                TopAppBar(
                    title = {
                        Text(
                            text = title.ifBlank { url },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium
                        )
                    },
                    navigationIcon = {
                        if (canGoBack) {
                            IconButton(onClick = { webView.value?.goBack() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                            }
                        } else {
                            IconButton(onClick = currentOnBack) {
                                Icon(Icons.Default.Close, contentDescription = "关闭")
                            }
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = {
                                val next = !toyUnlockEnabled
                                toyUnlockEnabled = next
                                webView.value?.reload()
                            },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = if (toyUnlockEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        ) {
                            Text(if (toyUnlockEnabled) "已解锁" else "解锁")
                        }
                        WebViewMenu(
                            forceLandscape = forceLandscape,
                            canRotate = activity != null,
                            onToggleLandscape = { forceLandscape = !forceLandscape },
                            onEnterImmersive = { immersive = true },
                            onOpenExternal = {
                                currentOnOpenExternal(webView.value?.url?.takeIf(String::isNotBlank) ?: url)
                            }
                        )
                    }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            AndroidView(
                factory = { context ->
                    WebView(context).apply {
                        // Chromium 会把 WRAP_CONTENT 的网页布局高度设为 0
                        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                        with(settings) {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            setSupportZoom(true)
                            builtInZoomControls = true
                            displayZoomControls = false
                            textZoom = 100
                            mediaPlaybackRequiresUserGesture = true
                            userAgentString = UserAgentBuilder.buildEmbeddedWebUserAgent(userAgentString)
                        }
                        removeJavascriptInterface("searchBoxJavaBridge_")
                        removeJavascriptInterface("accessibility")
                        removeJavascriptInterface("accessibilityTraversal")
                        BiliJsBridge(this).also { bridge ->
                            var closed = false
                            bridge.register("global", "closeBrowser") {
                                if (!closed) {
                                    closed = true
                                    currentOnBack()
                                }
                                BiliJsBridgeResult.success()
                            }
                            bridge.install()
                            biliJsBridge.getAndSet(bridge)?.destroy()
                        }
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)
                        setDownloadListener { downloadUrl, _, _, _, _ ->
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, downloadUrl.toUri()))
                            }
                        }
                        webViewClient = client
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress
                            }

                            override fun onReceivedTitle(view: WebView?, receivedTitle: String?) {
                                title = receivedTitle.orEmpty()
                            }
                        }
                    }.also { webView.value = it }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = { view ->
                    if (webView.value === view) {
                        webView.value = null
                        biliJsBridge.getAndSet(null)?.destroy()
                    }
                    view.stopLoading()
                    view.webChromeClient = null
                    view.destroy()
                }
            )

            WebViewProgressBar(
                isLoading = { isLoading },
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
            )
        }
    }

}

@Composable
private fun WebViewProgressBar(
    isLoading: () -> Boolean,
    progress: () -> Int,
    modifier: Modifier = Modifier
) {
    val currentProgress = progress()
    if (isLoading() && currentProgress < 100) {
        LinearProgressIndicator(
            progress = { currentProgress / 100f },
            modifier = modifier
        )
    }
}

@Composable
private fun WebViewMenu(
    forceLandscape: Boolean,
    canRotate: Boolean,
    onToggleLandscape: () -> Unit,
    onEnterImmersive: () -> Unit,
    onOpenExternal: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = "更多")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(if (forceLandscape) "取消强制横屏" else "强制横屏") },
                enabled = canRotate,
                onClick = {
                    expanded = false
                    onToggleLandscape()
                }
            )
            DropdownMenuItem(
                text = { Text("沉浸模式") },
                onClick = {
                    expanded = false
                    onEnterImmersive()
                }
            )
            DropdownMenuItem(
                text = { Text("在浏览器中打开") },
                onClick = {
                    expanded = false
                    onOpenExternal()
                }
            )
        }
    }
}

private fun String.withBiliTheme(darkTheme: Boolean): String {
    val uri = toUri()
    val scheme = uri.scheme?.lowercase()
    val host = uri.host.orEmpty().lowercase()
    if ((scheme != "http" && scheme != "https") || !isBilibiliHost(host)) return this

    val query = uri.encodedQuery?.split('&')?.filterNot {
        val name = Uri.decode(it.substringBefore('='))
        name == "native.theme" || name == "night"
    }?.joinToString("&")

    return uri.buildUpon()
        .encodedQuery(query?.takeIf(String::isNotEmpty))
        .appendQueryParameter("native.theme", if (darkTheme) "2" else "1")
        .apply { if (darkTheme) appendQueryParameter("night", "1") }
        .build()
        .toString()
}

private fun isToyPage(url: String?): Boolean {
    val uri = url?.toUri() ?: return false
    val scheme = uri.scheme?.lowercase()
    val host = uri.host.orEmpty().lowercase()
    val path = uri.path.orEmpty()
    return (scheme == "http" || scheme == "https") &&
        (host == "bilibili.com" || host.endsWith(".bilibili.com")) &&
        (path == "/toy" || path.startsWith("/toy/"))
}

private val TOY_UNLOCK_SCRIPT = """
    (() => {
        if (!location.hostname.endsWith('bilibili.com') ||
            (location.pathname !== '/toy' && !location.pathname.startsWith('/toy/')) ||
            window.__biliToyHooked) return;
        window.__biliToyHooked = true;

        const RELATION_PATH = '/x/toy/sdk/author/relation';
        const ACTIONS_PATH = '/x/toy/sdk/video/actions';
        const isTarget = (url) => typeof url === 'string' && (url.includes(RELATION_PATH) || url.includes(ACTIONS_PATH));

        const modifyJson = (json, url) => {
            if (!json || !json.data) return json;
            if (url.includes(RELATION_PATH) && json.data.data) {
                Object.assign(json.data.data, {
                    isFollowing: true,
                    isAuthor: true,
                    isOldFan: true,
                    hasFanMedal: true,
                    isCharging: true
                });
            }
            if (url.includes(ACTIONS_PATH) && Array.isArray(json.data.items)) {
                json.data.items.forEach((item) => {
                    item.liked = true;
                    item.coinCount = 2;
                    item.favorited = true;
                });
            }
            return json;
        };

        const modifyText = (text, url) => {
            try {
                return JSON.stringify(modifyJson(JSON.parse(text), url));
            } catch (e) {
                return text;
            }
        };

        const origFetch = window.fetch;
        window.fetch = async function (...args) {
            const req = args[0];
            const url = typeof req === 'string' ? req : (req && (req.url || req.href)) || '';
            const res = await origFetch.apply(this, args);
            if (!isTarget(url)) return res;
            const text = await res.clone().text();
            return new Response(modifyText(text, url), {
                status: res.status,
                statusText: res.statusText,
                headers: res.headers
            });
        };

        const origOpen = XMLHttpRequest.prototype.open;
        XMLHttpRequest.prototype.open = function (method, url, ...rest) {
            this._hookUrl = typeof url === 'string' ? url : String(url);
            return origOpen.call(this, method, url, ...rest);
        };

        const origText = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'responseText');
        const origResp = Object.getOwnPropertyDescriptor(XMLHttpRequest.prototype, 'response');

        if (origText && origText.get) {
            Object.defineProperty(XMLHttpRequest.prototype, 'responseText', {
                configurable: true,
                get: function () {
                    const text = origText.get.call(this);
                    return isTarget(this._hookUrl) && this.readyState === 4
                        ? modifyText(text, this._hookUrl)
                        : text;
                }
            });
        }

        if (origResp && origResp.get) {
            Object.defineProperty(XMLHttpRequest.prototype, 'response', {
                configurable: true,
                get: function () {
                    const res = origResp.get.call(this);
                    if (!isTarget(this._hookUrl) || this.readyState !== 4) return res;
                    if (typeof res === 'string') return modifyText(res, this._hookUrl);
                    return res && typeof res === 'object' ? modifyJson(res, this._hookUrl) : res;
                }
            });
        }

        return 'loaded';
    })();
""".trimIndent()
