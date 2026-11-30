package com.naaammme.bbspace.core.download

import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.naaammme.bbspace.core.model.DownloadPlaybackState
import com.naaammme.bbspace.core.model.DownloadPlaybackStatus
import com.naaammme.bbspace.core.model.PlaybackState
import com.naaammme.bbspace.core.model.VideoDownloadTask
import com.naaammme.bbspace.core.model.summaryLabel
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@Singleton
class DownloadPlaybackController @Inject constructor(
    private val downloadRepository: VideoDownloadRepository,
    private val playerEngine: PlayerEngine,
    private val ownership: PlaybackOwnership
) {

    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player: StateFlow<Player?> = ownership.player(this, runtimeScope)
    private val session = MutableStateFlow(DownloadPlaybackSession())
    private val _state = MutableStateFlow(DownloadPlaybackState())
    val state: StateFlow<DownloadPlaybackState> = _state.asStateFlow()
    private var openJob: Job? = null
    private var stateJob: Job? = null

    private fun startStateCollection() {
        stateJob?.cancel()
        stateJob = runtimeScope.launch {
            combine(session, playerEngine.playbackState, playerEngine.playbackProgress) { session, state, progress ->
                Triple(session, state, progress)
            }.distinctUntilChanged { old, new ->
                old.first === new.first && old.second == new.second && old.third == new.third
            }.collect { (session, state, progress) ->
                if (!ownership.owns(this@DownloadPlaybackController)) return@collect
                val task = session.task
                _state.value = DownloadPlaybackState(
                    taskId = task?.id,
                    title = task?.title.orEmpty(),
                    subtitle = task?.summaryLabel(),
                    isPreparing = session.isPreparing,
                    isPlaying = state.isPlaying,
                    playWhenReady = state.playWhenReady,
                    playbackStatus = state.playbackState.toModel(),
                    positionMs = progress.positionMs,
                    durationMs = if (progress.durationMs > 0L) {
                        progress.durationMs
                    } else {
                        task?.durationMs ?: 0L
                    },
                    speed = state.speed,
                    seekEventId = state.seekEventSeq,
                    error = session.error ?: state.errorMessage
                )
            }
        }
    }

    fun open(taskId: Long) {
        openJob?.cancel()
        openJob = null
        session.value = DownloadPlaybackSession()
        if (taskId <= 0L) {
            _state.value = DownloadPlaybackState(error = "缓存任务无效")
            return
        }
        ownership.claim(this, ::onClose)
        startStateCollection()
        openJob = runtimeScope.launch { openInternal(taskId) }
    }

    private suspend fun openInternal(taskId: Long) {
        val task = downloadRepository.getTask(taskId)
        if (!ownership.owns(this)) return
        if (task == null) {
            session.value = DownloadPlaybackSession(error = "缓存不存在")
            return
        }
        if (!task.isPlayable) {
            session.value = DownloadPlaybackSession(task = task, error = "缓存未完成")
            return
        }
        session.value = DownloadPlaybackSession(task = task, isPreparing = true)
        try {
            playerEngine.setSource(
                source = task.toEngineSource(),
                startPositionMs = 0L,
                playWhenReady = true,
                metadata = MediaMetadata.Builder()
                    .setTitle(task.title.takeIf(String::isNotBlank))
                    .setArtist(task.summaryLabel().takeIf(String::isNotBlank))
                    .build()
            )
            if (!ownership.owns(this)) return
            session.value = DownloadPlaybackSession(task = task)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Exception) {
            if (!ownership.owns(this)) return
            session.value = DownloadPlaybackSession(
                task = task,
                error = t.message ?: "打开缓存失败"
            )
        }
    }

    fun play() {
        if (ownership.owns(this) && session.value.task?.isPlayable == true) playerEngine.play()
    }

    fun pause() {
        if (ownership.owns(this)) playerEngine.pause()
    }

    fun seekTo(positionMs: Long) {
        if (ownership.owns(this)) playerEngine.seekTo(positionMs)
    }

    fun setSpeed(speed: Float) {
        if (ownership.owns(this)) playerEngine.setSpeed(speed)
    }

    fun close() {
        ownership.release(this)
    }

    private fun onClose() {
        openJob?.cancel()
        openJob = null
        stateJob?.cancel()
        stateJob = null
        // TODO 处理外链抢占后返回离线页的播放恢复
        session.value = DownloadPlaybackSession()
        _state.value = DownloadPlaybackState()
    }

    private fun VideoDownloadTask.toEngineSource(): EngineSource {
        val videoUri = videoPath?.let { Uri.fromFile(java.io.File(it)).toString() }
        val audioUri = audioPath?.let { Uri.fromFile(java.io.File(it)).toString() }
        return when {
            !videoUri.isNullOrBlank() -> EngineSource.LocalMerged(
                videoUrl = videoUri,
                audioUrl = audioUri
            )
            !audioUri.isNullOrBlank() -> EngineSource.Progressive(
                segments = listOf(EngineSource.ProgressiveSegment(audioUri, durationMs))
            )
            else -> error("缓存文件不存在")
        }
    }

    private fun PlaybackState.toModel(): DownloadPlaybackStatus {
        return when (this) {
            PlaybackState.Buffering -> DownloadPlaybackStatus.BUFFERING
            PlaybackState.Ready -> DownloadPlaybackStatus.READY
            PlaybackState.Ended -> DownloadPlaybackStatus.ENDED
            PlaybackState.Idle -> DownloadPlaybackStatus.IDLE
        }
    }
}

private data class DownloadPlaybackSession(
    val task: VideoDownloadTask? = null,
    val isPreparing: Boolean = false,
    val error: String? = null
)
