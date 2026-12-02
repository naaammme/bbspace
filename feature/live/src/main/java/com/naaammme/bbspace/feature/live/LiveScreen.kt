package com.naaammme.bbspace.feature.live

import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.feature.live.component.LiveDetailPane
import com.naaammme.bbspace.feature.live.player.LivePlayerPane

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(
    onBack: () -> Unit,
    viewModel: LiveViewModel = hiltViewModel(),
    hostExpanded: Boolean = true
) {
    val route by viewModel.route.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val popularCount by viewModel.popularCount.collectAsStateWithLifecycle()
    val roomPanel by viewModel.roomPanel.collectAsStateWithLifecycle()
    val player by viewModel.player.collectAsStateWithLifecycle()
    val autoRotateFullscreen by viewModel.autoRotateFullscreen.collectAsStateWithLifecycle()
    val danmakuConfig by viewModel.danmakuConfig.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    val act = LocalActivity.current
    val windowSizeClass = currentWindowAdaptiveInfo().windowSizeClass
    var isFull by rememberSaveable { mutableStateOf(false) }
    val fullOn = hostExpanded && isFull
    val isExpanded = hostExpanded && windowSizeClass.isWidthAtLeastBreakpoint(840) && !fullOn

    val toggleFull = { isFull = !isFull }
    val handleBack = {
        if (fullOn) {
            isFull = false
        } else {
            onBack()
        }
    }

    if (hostExpanded) {
        BackHandler(onBack = handleBack)
    }

    LaunchedEffect(hostExpanded) {
        if (!hostExpanded) {
            isFull = false
        }
    }

    DisposableEffect(owner, viewModel) {
        val lifecycle = owner.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) viewModel.ensureStarted()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    DisposableEffect(act, fullOn) {
        if (act == null) {
            onDispose { }
        } else {
            val win = act.window
            val ctrl = WindowInsetsControllerCompat(win, win.decorView)
            if (fullOn) {
                ctrl.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctrl.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                ctrl.show(WindowInsetsCompat.Type.systemBars())
            }
            onDispose {
                ctrl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    DisposableEffect(act, fullOn, autoRotateFullscreen) {
        act?.requestedOrientation = if (fullOn && autoRotateFullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        onDispose { }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        val playerGap = 16.dp
        val playerTopPad = 16.dp
        val compactVideoH = maxWidth * (9f / 16f)
        val expandedContentW = (maxWidth - (playerTopPad * 2) - playerGap).coerceAtLeast(0.dp)
        val expandedPlayerW = expandedContentW * 0.54f
        val expandedDetailW = (expandedContentW - expandedPlayerW).coerceAtLeast(0.dp)

        Column(modifier = Modifier.fillMaxSize()) {
            if (!fullOn) {
                TopAppBar(
                    title = {
                        TopBarPanel(
                            popularCount = popularCount,
                            watchedText = roomPanel.watchedText,
                            onlineRankText = roomPanel.onlineRankText,
                            rankChangedText = roomPanel.rankChangedText
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = handleBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回"
                            )
                        }
                    }
                )
            }

            // 播放器宿主固定在这里，进出全屏只改它的尺寸，避免重建 PlayerView 和弹幕会话
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f)
            ) {
                LivePlayerPane(
                    route = route,
                    player = player,
                    playbackState = playbackState,
                    roomSessionState = viewModel.roomSession,
                    isFull = fullOn,
                    onToggleFull = toggleFull,
                    onTogglePlay = viewModel::togglePlayPause,
                    onToggleDanmaku = viewModel::setDanmakuEnabled,
                    onRetry = viewModel::retry,
                    onSwitchQuality = viewModel::switchQuality,
                    danmakuConfig = danmakuConfig,
                    modifier = when {
                        fullOn -> Modifier.fillMaxSize()
                        isExpanded -> Modifier
                            .padding(playerTopPad)
                            .width(expandedPlayerW)
                            .fillMaxHeight()
                            .clip(MaterialTheme.shapes.extraLarge)

                        else -> Modifier
                            .fillMaxWidth()
                            .height(compactVideoH)
                    }
                )

                if (!fullOn) {
                    LiveDetailPane(
                        route = route,
                        playbackState = playbackState,
                        roomSessionState = viewModel.roomSession,
                        onSendDanmaku = viewModel::sendDanmaku,
                        showHeader = true,
                        horizontalPad = if (isExpanded) 0.dp else 16.dp,
                        modifier = if (isExpanded) {
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(playerTopPad)
                                .width(expandedDetailW)
                                .fillMaxHeight()
                        } else {
                            Modifier
                                .fillMaxSize()
                                .padding(top = compactVideoH)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun TopBarPanel(
    popularCount: Long,
    watchedText: String?,
    onlineRankText: String?,
    rankChangedText: String?
) {
    val parts = listOfNotNull(
        popularCount.takeIf { it > 0L }?.let { "人气 $it" },
        watchedText?.takeIf(String::isNotBlank),
        onlineRankText?.takeIf(String::isNotBlank),
        rankChangedText?.takeIf(String::isNotBlank)
    )
    if (parts.isEmpty()) return
    Text(
        text = parts.joinToString(" · "),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}


