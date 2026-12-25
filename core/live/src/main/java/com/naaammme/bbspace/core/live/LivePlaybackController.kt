package com.naaammme.bbspace.core.live

import android.net.Uri
import androidx.media3.common.MediaMetadata
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.model.LivePlaybackError
import com.naaammme.bbspace.core.model.LivePlaybackViewState
import com.naaammme.bbspace.core.model.LiveRoute
import com.naaammme.bbspace.core.settings.PlaybackPrefs
import com.naaammme.bbspace.infra.player.EngineSource
import com.naaammme.bbspace.infra.player.PlaybackOwnership
import com.naaammme.bbspace.infra.player.PlayerEngine
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Singleton
class LivePlaybackController @Inject constructor(
    private val repository: LiveRepository,
    private val playbackPrefs: PlaybackPrefs,
    private val playerEngine: PlayerEngine,
    private val ownership: PlaybackOwnership
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player = ownership.player(this, scope)
    private val _route = MutableStateFlow<LiveRoute?>(null)
    val route = _route.asStateFlow()
    private val _liveState = MutableStateFlow(LivePlaybackViewState())
    val liveState = _liveState.asStateFlow()
    private var openJob: Job? = null
    private var playbackStateJob: Job? = null

    private fun startPlaybackObserver() {
        playbackStateJob?.cancel()
        playbackStateJob = scope.launch {
            playerEngine.playbackState.collect { state ->
                if (!ownership.owns(this@LivePlaybackController)) return@collect
                _liveState.update {
                    it.copy(
                        isPlaying = state.isPlaying,
                        playWhenReady = state.playWhenReady,
                        playbackState = state.playbackState,
                        videoWidth = state.videoWidth,
                        videoHeight = state.videoHeight,
                        hasRenderedFirstFrame = state.firstFrameSeq > 0L,
                        playerError = state.errorMessage
                    )
                }
            }
        }
    }

    fun openLive(route: LiveRoute) {
        val state = _liveState.value
        if (_route.value?.roomId == route.roomId && state.error == null &&
            (state.playbackSource != null || state.isPreparing)
        ) {
            _route.value = route
            return
        }
        ownership.claim(this, ::onClose)
        startPlaybackObserver()
        open(route, preferredQuality = 0, reportEntry = true)
    }

    fun play() {
        if (ownership.owns(this)) playerEngine.play()
    }

    fun pause() {
        if (ownership.owns(this)) playerEngine.pause()
    }

    fun switchLiveQuality(quality: Int) {
        val route = _route.value ?: return
        if (_liveState.value.playbackSource?.currentQn != quality) {
            open(route, preferredQuality = quality, reportEntry = false)
        }
    }

    fun retry() {
        val route = _route.value ?: return
        open(route, preferredQuality = _liveState.value.playbackSource?.currentQn ?: 0, reportEntry = false)
    }

    fun ensureStarted() {
        val route = _route.value ?: return
        val state = _liveState.value
        if (!state.isPreparing && state.playbackSource == null) {
            open(route, preferredQuality = 0, reportEntry = true)
        }
    }

    fun close() = ownership.release(this)

    private fun onClose() {
        playbackStateJob?.cancel()
        playbackStateJob = null
        openJob?.cancel()
        openJob = null
        _route.value = null
        _liveState.value = LivePlaybackViewState()
    }

    private fun open(route: LiveRoute, preferredQuality: Int, reportEntry: Boolean) {
        openJob?.cancel()
        val previous = _liveState.value
        // 同房间切质量或重试时保留旧流状态，失败后播放状态仍以引擎为准
        _liveState.value = previous
            .takeIf { it.playbackSource?.roomId == route.roomId }
            ?.copy(isPreparing = true, error = null)
            ?: LivePlaybackViewState(isPreparing = true)
        _route.value = route
        openJob = scope.launch {
            try {
                val config = playbackPrefs.readPlayerConfig()
                ensureActive()
                playerEngine.updateConfig(config)
                val source = repository.fetchPlaybackSource(route.roomId, preferredQuality)
                ensureActive()
                playerEngine.setSource(
                    source = EngineSource.LiveFlv(source.primaryUrl),
                    playWhenReady = true,
                    metadata = MediaMetadata.Builder()
                        .setTitle(route.title?.takeIf(String::isNotBlank))
                        .setArtist(source.currentDescription.takeIf(String::isNotBlank))
                        .setArtworkUri(route.cover?.takeIf(String::isNotBlank)?.let(Uri::parse))
                        .build()
                )
                ensureActive()
                _liveState.update { it.copy(isPreparing = false, playbackSource = source) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ensureActive()
                Logger.e(TAG, error) {
                    "load live source failed roomId=${route.roomId} qn=$preferredQuality msg=${error.message}"
                }
                val message = error.message ?: "直播取流失败"
                _liveState.update {
                    it.copy(
                        isPreparing = false,
                        playbackSource = it.playbackSource?.takeIf { source -> source.roomId == route.roomId },
                        error = if (error is IllegalStateException) {
                            LivePlaybackError.NoPlayableStream(message)
                        } else {
                            LivePlaybackError.RequestFailed(message, error)
                        }
                    )
                }
                // 失败且没有同房间旧流可保留时停掉引擎，避免界面报错但还在播上一个房间
                if (_liveState.value.playbackSource == null) playerEngine.stopForReuse()
                return@launch
            }
            if (reportEntry && playbackPrefs.reportLiveEntry.get()) {
                reportRoomEntryAction(route)
                fetchRoomUserInfo(route)
            }
        }
    }

    private suspend fun reportRoomEntryAction(route: LiveRoute) {
        runCatching {
            repository.reportRoomEntryAction(roomId = route.roomId, jumpFrom = route.jumpFrom)
        }.onFailure { error ->
            if (error is CancellationException) throw error
            Logger.w(TAG) {
                "report room entry failed roomId=${route.roomId} jumpFrom=${route.jumpFrom} msg=${error.message}"
            }
        }
    }

    private suspend fun fetchRoomUserInfo(route: LiveRoute) {
        runCatching {
            repository.fetchRoomUserInfo(roomId = route.roomId, jumpFrom = route.jumpFrom)
        }.onFailure { error ->
            if (error is CancellationException) throw error
            Logger.w(TAG) {
                "fetch room user info failed roomId=${route.roomId} jumpFrom=${route.jumpFrom} msg=${error.message}"
            }
        }
    }

    private companion object {
        const val TAG = "LivePlayback"
    }
}
