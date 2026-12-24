package com.naaammme.bbspace.infra.player.danmaku

import android.content.pm.PackageManager
import android.os.Build
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.naaammme.bbspace.core.model.DanmakuConfig
import com.naaammme.bbspace.core.model.DanmakuEvent
import com.naaammme.bbspace.core.model.DanmakuSessionState
import com.naaammme.bbspace.core.model.LiveRoomSessionState
import com.naaammme.bbspace.core.model.toDanmakuWindowId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

@Composable
private fun rememberHermesOverlay(host: FrameLayout): HermesSurfaceView {
    val context = LocalContext.current
    val view = remember(context, host) {
        val preferVulkan = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION)
        HermesSurfaceView(context, preferVulkan = preferVulkan)
    }

    DisposableEffect(view) {
        view.start()
        val fill = ViewGroup.LayoutParams.MATCH_PARENT
        host.addView(view, FrameLayout.LayoutParams(fill, fill))
        onDispose {
            host.removeView(view)
            view.release()
        }
    }
    return view
}

@Composable
fun VodDanmakuOverlay(
    host: FrameLayout,
    player: Player?,
    session: DanmakuSessionState,
    config: DanmakuConfig,
    progressMs: Long,
    seekEventId: Long,
    events: Flow<DanmakuEvent> = emptyFlow(),
) {
    if (!config.enabled || player == null) return
    val view = rememberHermesOverlay(host)
    SideEffect { view.applyConfig(config) }

    DisposableEffect(view, player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = view.syncPlayback(player)
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
                view.syncPlayback(player)
        }
        player.addListener(listener)
        view.syncPlayback(player)
        onDispose { player.removeListener(listener) }
    }
    var lastSourceKey by remember(view) { mutableStateOf<String?>(null) }
    var lastSeekEventId by remember(view) { mutableLongStateOf(Long.MIN_VALUE) }
    LaunchedEffect(view, player, session.sourceKey, session.window, seekEventId) {
        val position = player.currentPosition
        val needSeek = lastSourceKey != session.sourceKey || lastSeekEventId != seekEventId
        val matched = session.window?.takeIf { it.id == position.toDanmakuWindowId() }
        if (needSeek) {
            if (matched != null) {
                view.replaceWindow(matched, preserveActive = false)
            } else {
                view.clear()
            }
            view.seekTo(player.currentPosition)
        } else if (matched != null) {
            view.replaceWindow(matched, preserveActive = true)
        }
        lastSourceKey = session.sourceKey
        lastSeekEventId = seekEventId
    }
    LaunchedEffect(view, events) {
        events.collect { event ->
            when (event) {
                is DanmakuEvent.Sent -> view.appendSent(event)
            }
        }
    }
    LaunchedEffect(view, player, progressMs) {
        if (player.isPlaying) view.syncPlayback(player)
    }
}

@Composable
fun LiveDanmakuOverlay(
    host: FrameLayout,
    config: DanmakuConfig,
    playing: Boolean,
    roomId: Long,
    session: StateFlow<LiveRoomSessionState>
) {
    if (!config.enabled || roomId <= 0L) return
    val view = rememberHermesOverlay(host)
    SideEffect { view.applyConfig(config) }
    LaunchedEffect(view, playing) {
        view.syncPlayback(positionMs = -1L, playing = playing, speed = 1f)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val isPlaying by rememberUpdatedState(playing)
    LaunchedEffect(view, roomId, session, lifecycleOwner) {
        view.clear()
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var cursor: Long? = null
            session.collect { state ->
                if (state.roomId != roomId) {
                    cursor = null
                    return@collect
                }
                val messages = state.messages
                val last = messages.lastOrNull()?.localId ?: 0L
                val previous = cursor
                if (isPlaying && previous != null && last > previous) {
                    val first = messages.indexOfLast { it.localId <= previous } + 1
                    view.appendLive(messages.subList(first, messages.size))
                }
                cursor = last
            }
        }
    }
}

private fun HermesSurfaceView.syncPlayback(player: Player) =
    syncPlayback(player.currentPosition, player.isPlaying, player.playbackParameters.speed)
