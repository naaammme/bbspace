package com.naaammme.bbspace.playback

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.live.LivePlaybackController
import com.naaammme.bbspace.core.settings.PlaybackPrefs
import com.naaammme.bbspace.core.settings.stateInWhileSubscribed
import com.naaammme.bbspace.core.video.playback.VideoPlaybackController
import com.naaammme.bbspace.infra.player.PlaybackOwnership
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PlaybackHostViewModel @Inject constructor(
    private val video: VideoPlaybackController,
    private val live: LivePlaybackController,
    private val ownership: PlaybackOwnership,
    playbackPrefs: PlaybackPrefs
) : ViewModel() {

    val player = combine(video.player, live.player) { videoPlayer, livePlayer ->
        videoPlayer ?: livePlayer
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val videoSession = combine(video.target, video.videoState) { target, state ->
        if (!ownership.owns(video) || target == null) {
            null
        } else {
            StreamPlaybackSessionState(
                target = StreamPlaybackTarget.Video(target),
                isPreparing = state.isPreparing,
                isPlaying = state.isPlaying,
                playWhenReady = state.playWhenReady,
                title = state.detail?.title.orEmpty(),
                subtitle = state.detail?.owner?.name,
                hasRenderedFirstFrame = state.hasRenderedFirstFrame
            )
        }
    }

    private val liveSession = combine(live.route, live.liveState) { route, state ->
        if (!ownership.owns(live) || route == null) {
            null
        } else {
            StreamPlaybackSessionState(
                target = StreamPlaybackTarget.Live(route),
                isPreparing = state.isPreparing,
                isPlaying = state.isPlaying,
                playWhenReady = state.playWhenReady,
                title = route.title.orEmpty(),
                subtitle = route.ownerName,
                hasRenderedFirstFrame = state.hasRenderedFirstFrame
            )
        }
    }

    internal val sessionState = combine(videoSession, liveSession) { videoState, liveState ->
        videoState ?: liveState ?: StreamPlaybackSessionState()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, StreamPlaybackSessionState())

    internal val currentTarget
        get() = sessionState.value.target
    internal val isVideoActive: Boolean
        get() = currentTarget is StreamPlaybackTarget.Video
    val backgroundPlaybackEnabled = playbackPrefs.backgroundPlayback.stateIn(viewModelScope)
    val miniPlayerAvailable = playbackPrefs.inAppMiniPlayer.flow
        .combine(sessionState) { enabled, session ->
            enabled && session.target != null
        }
        .stateInWhileSubscribed(
            viewModelScope,
            playbackPrefs.inAppMiniPlayer.current && currentTarget != null
        )

    private val _hostMode = mutableStateOf(PlaybackHostMode.Hidden)
    val hostMode: PlaybackHostMode
        get() = _hostMode.value
    private var shouldResumeAfterBackgroundPause = false

    init {
        viewModelScope.launch {
            combine(sessionState, miniPlayerAvailable) { session, enabled ->
                session.target to enabled
            }.collect { (target, enabled) ->
                if (target == null) {
                    shouldResumeAfterBackgroundPause = false
                    _hostMode.value = PlaybackHostMode.Hidden
                    return@collect
                }
                if (_hostMode.value == PlaybackHostMode.Mini && !enabled) {
                    _hostMode.value = PlaybackHostMode.Hidden
                }
            }
        }
    }

    fun expand() {
        _hostMode.value = PlaybackHostMode.Expanded
    }

    fun minimize() {
        if (!miniPlayerAvailable.value) return
        if (currentTarget == null) return
        _hostMode.value = PlaybackHostMode.Mini
    }

    fun togglePlayPause() {
        if (sessionState.value.isPlaying) {
            shouldResumeAfterBackgroundPause = false
            pauseCurrent()
        } else {
            playCurrent()
        }
    }

    fun onEnterBackground() {
        if (!sessionState.value.playWhenReady) {
            shouldResumeAfterBackgroundPause = false
            return
        }
        shouldResumeAfterBackgroundPause = true
        pauseCurrent()
    }

    fun onReturnForeground() {
        if (!shouldResumeAfterBackgroundPause) return
        shouldResumeAfterBackgroundPause = false
        if (currentTarget != null && !sessionState.value.playWhenReady) {
            playCurrent()
        }
    }

    fun close() {
        shouldResumeAfterBackgroundPause = false
        _hostMode.value = PlaybackHostMode.Hidden
        closeCurrent()
    }

    private fun playCurrent() {
        when (currentTarget) {
            is StreamPlaybackTarget.Video -> video.play()
            is StreamPlaybackTarget.Live -> live.play()
            null -> Unit
        }
    }

    private fun pauseCurrent() {
        when (currentTarget) {
            is StreamPlaybackTarget.Video -> video.pause()
            is StreamPlaybackTarget.Live -> live.pause()
            null -> Unit
        }
    }

    private fun closeCurrent() {
        when (currentTarget) {
            is StreamPlaybackTarget.Video -> video.close()
            is StreamPlaybackTarget.Live -> live.close()
            null -> Unit
        }
    }
}
