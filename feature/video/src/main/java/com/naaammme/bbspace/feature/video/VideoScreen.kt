package com.naaammme.bbspace.feature.video

import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.naaammme.bbspace.core.model.PlaybackSource
import com.naaammme.bbspace.core.model.PlaybackStream
import com.naaammme.bbspace.feature.video.detail.VideoDetailPage
import com.naaammme.bbspace.feature.video.interaction.VideoInteractionViewModel
import com.naaammme.bbspace.feature.video.player.VideoPlayerPane
import java.util.Locale

internal val speedOps = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)

@Suppress("UnsafeOptInUsageError")
@UnstableApi
@Composable
fun VideoScreen(
    onBack: () -> Unit,
    onGoHome: () -> Unit,
    downloadSheet: @Composable (onDismiss: () -> Unit) -> Unit,
    viewModel: VideoViewModel,
    interactionViewModel: VideoInteractionViewModel,
    hostExpanded: Boolean = true
) {
    val playback = viewModel.videoState.collectAsStateWithLifecycle()
    val autoRotateFullscreen by viewModel.autoRotateFullscreen.collectAsStateWithLifecycle()
    val act = LocalActivity.current
    val windowSizeClass = currentWindowAdaptiveInfo().windowSizeClass
    val isExpandedWidth = windowSizeClass.isWidthAtLeastBreakpoint(840)
    val themeUsesDarkSystemBarIcons = MaterialTheme.colorScheme.background.luminance() > 0.5f
    var isFull by rememberSaveable { mutableStateOf(false) }
    val downloadSheetOn = rememberSaveable { mutableStateOf(false) }
    val fullOn = hostExpanded && isFull
    val isPortraitVideo by remember(playback) {
        derivedStateOf(structuralEqualityPolicy()) {
            val stream = playback.value.currentStream
            (stream?.width ?: 0) in 1..<(stream?.height ?: 0)
        }
    }
    val downloadClick = remember { { downloadSheetOn.value = true } }
    val handleBack = {
        if (fullOn) {
            isFull = false
        } else if (!viewModel.popPage()) {
            onBack()
        } else {
            Unit
        }
    }

    if (hostExpanded) {
        BackHandler {
            handleBack()
        }
    }

    LaunchedEffect(hostExpanded) {
        if (!hostExpanded) {
            downloadSheetOn.value = false
        }
    }

    if (act != null) {
        val win = act.window
        val ctrl = remember(win) { WindowInsetsControllerCompat(win, win.decorView) }
        val restoreLightSystemBars by rememberUpdatedState(themeUsesDarkSystemBarIcons)

        LaunchedEffect(ctrl, fullOn, isExpandedWidth, themeUsesDarkSystemBarIcons) {
            ctrl.isAppearanceLightStatusBars =
                !fullOn && isExpandedWidth && themeUsesDarkSystemBarIcons
            ctrl.isAppearanceLightNavigationBars = !fullOn && themeUsesDarkSystemBarIcons

            if (fullOn) {
                ctrl.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctrl.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                ctrl.show(WindowInsetsCompat.Type.systemBars())
            }
        }

        DisposableEffect(ctrl) {
            onDispose {
                ctrl.isAppearanceLightStatusBars = restoreLightSystemBars
                ctrl.isAppearanceLightNavigationBars = restoreLightSystemBars
                ctrl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    val lockLandscape = fullOn && autoRotateFullscreen && !isPortraitVideo
    DisposableEffect(act, lockLandscape) {
        act?.requestedOrientation = if (lockLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        onDispose { }
    }

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize()
    ) {
        val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val playerTopPad = 16.dp
        val playerGap = 16.dp
        val compactVideoH = maxWidth * (9f / 16f)
        val compactPlayerSpaceH = statusTop + compactVideoH
        val expandedContentW = (maxWidth - (playerTopPad * 2) - playerGap).coerceAtLeast(0.dp)
        val expandedPlayerW = expandedContentW * 0.54f
        val expandedDetailW = (expandedContentW - expandedPlayerW).coerceAtLeast(0.dp)
        val expandedPlayerH = (maxHeight - statusTop - (playerTopPad * 2)).coerceAtLeast(0.dp)

        Box(modifier = Modifier.fillMaxSize()) {
            if (hostExpanded && !fullOn) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                )
            }

            if (hostExpanded && !fullOn && !isExpandedWidth) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(compactPlayerSpaceH)
                        .background(Color.Black)
                )
            }

            // 播放器宿主只在这里出现一次，进出全屏只改它的尺寸，避免重建 PlayerView 和弹幕会话
            VideoPlayerPane(
                modifier = when {
                    !hostExpanded || fullOn -> Modifier.fillMaxSize()
                    isExpandedWidth -> Modifier
                        .padding(start = playerTopPad, top = statusTop + playerTopPad)
                        .width(expandedPlayerW)
                        .height(expandedPlayerH)
                        .clip(MaterialTheme.shapes.extraLarge)

                    else -> Modifier
                        .fillMaxWidth()
                        .padding(top = statusTop)
                        .height(compactVideoH)
                },
                viewModel = viewModel,
                playback = playback,
                isFull = fullOn,
                onToggleFull = { isFull = !isFull },
                onBackClick = handleBack,
                onGoHome = onGoHome
            )

            if (hostExpanded && !fullOn) {
                VideoDetailPage(
                    modifier = if (isExpandedWidth) {
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = statusTop + playerTopPad, end = playerTopPad)
                            .width(expandedDetailW)
                            .height(expandedPlayerH)
                    } else {
                        Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .padding(top = compactVideoH)
                    },
                    playback = playback,
                    contentHorizontalPad = if (isExpandedWidth) 0.dp else 16.dp,
                    onDownloadClick = downloadClick,
                    onSwitchEpisode = viewModel::switchEpisode,
                    onSwitchPage = viewModel::switchPage,
                    onSeekTo = viewModel::seekTo,
                    interactionViewModel = interactionViewModel
                )
            }
        }
    }
    if (hostExpanded && downloadSheetOn.value) {
        downloadSheet { downloadSheetOn.value = false }
    }
}

internal fun formatDuration(ms: Long): String {
    val sec = (ms + 500L) / 1000L
    val min = sec / 60
    val hour = min / 60
    return if (hour > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hour, min % 60, sec % 60)
    } else {
        String.format(Locale.ROOT, "%d:%02d", min, sec % 60)
    }
}

internal fun formatPlaybackTime(
    posMs: Long,
    durMs: Long
): String {
    return "${formatDuration(posMs)} / ${formatDuration(durMs)}"
}

internal fun formatSpeed(speed: Float): String {
    val num = if (speed % 1f == 0f) {
        String.format(Locale.ROOT, "%.1f", speed)
    } else {
        String.format(Locale.ROOT, "%.2f", speed).trimEnd('0').trimEnd('.')
    }
    return "${num}x"
}

internal fun getCodecName(codecId: Int): String {
    return when (codecId) {
        7 -> "AVC/H.264"
        12 -> "HEVC/H.265"
        13 -> "AV1"
        else -> "未知 $codecId"
    }
}

internal fun getAudioName(
    audioId: Int,
    short: Boolean = false
): String {
    return when (audioId) {
        30216 -> "64K"
        30232 -> "132K"
        30280 -> "192K"
        30250 -> if (short) "杜比" else "杜比全景声"
        30251 -> if (short) "无损" else "Hi-Res 无损"
        else -> if (short) "音频" else "音频 $audioId"
    }
}

internal fun getQualityName(
    source: PlaybackSource?,
    stream: PlaybackStream?
): String {
    source ?: return "画质"
    stream ?: return "画质"
    val option = source.qualityOptions.firstOrNull { it.quality == stream.quality }
    val label = option?.displayDescription?.takeIf(String::isNotBlank)
        ?: option?.description?.takeIf(String::isNotBlank)
        ?: stream.description.takeIf(String::isNotBlank)
        ?: "画质"
    return label.substringBefore(' ').ifBlank { label }
}
