package com.naaammme.bbspace.core.video.playback

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import com.naaammme.bbspace.core.common.AuthProvider
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.danmaku.VodDanmakuRepository
import com.naaammme.bbspace.core.model.DanmakuEvent
import com.naaammme.bbspace.core.model.DanmakuSendOptions
import com.naaammme.bbspace.core.model.DanmakuSessionState
import com.naaammme.bbspace.core.model.PlayBiz
import com.naaammme.bbspace.core.model.PlayReportParams
import com.naaammme.bbspace.core.model.PlaybackAudio
import com.naaammme.bbspace.core.model.PlaybackError
import com.naaammme.bbspace.core.model.PlaybackProgress
import com.naaammme.bbspace.core.model.PlaybackRequest
import com.naaammme.bbspace.core.model.PlaybackSource
import com.naaammme.bbspace.core.model.PlaybackState
import com.naaammme.bbspace.core.model.PlaybackStream
import com.naaammme.bbspace.core.model.ResolvedVideoIds
import com.naaammme.bbspace.core.model.SleepTimerState
import com.naaammme.bbspace.core.model.VideoCdnMode
import com.naaammme.bbspace.core.model.VideoDetail
import com.naaammme.bbspace.core.model.VideoDetailResult
import com.naaammme.bbspace.core.model.VideoPlaybackState
import com.naaammme.bbspace.core.model.VideoTarget
import com.naaammme.bbspace.core.model.selectPlaybackCdn
import com.naaammme.bbspace.core.model.toPlaybackRequest
import com.naaammme.bbspace.core.model.toReportParams
import com.naaammme.bbspace.core.settings.DanmakuPrefs
import com.naaammme.bbspace.core.settings.PlaybackPrefs
import com.naaammme.bbspace.core.video.VideoDetailRepository
import com.naaammme.bbspace.core.video.playback.repository.VideoPlayerRepository
import com.naaammme.bbspace.core.video.playback.sponsorblock.SponsorBlockAction
import com.naaammme.bbspace.core.video.playback.sponsorblock.SponsorBlockClient
import com.naaammme.bbspace.core.video.playback.sponsorblock.SponsorBlockSession
import com.naaammme.bbspace.core.video.playback.sponsorblock.SponsorBlockState
import com.naaammme.bbspace.infra.crypto.BiliSessionId
import com.naaammme.bbspace.infra.player.EngineSource
import com.naaammme.bbspace.infra.player.PlaybackOwnership
import com.naaammme.bbspace.infra.player.PlayerEngine
import com.naaammme.bbspace.infra.player.PlayerPlaybackState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

@Singleton
class VideoPlaybackController @Inject internal constructor(
    private val videoRepository: VideoPlayerRepository,
    private val detailRepository: VideoDetailRepository,
    private val danmakuRepository: VodDanmakuRepository,
    private val playbackPrefs: PlaybackPrefs,
    private val danmakuPrefs: DanmakuPrefs,
    private val reporter: PlaybackReporter,
    private val authProvider: AuthProvider,
    private val playbackHistoryRepo: PlaybackHistoryRepository,
    private val playerEngine: PlayerEngine,
    private val ownership: PlaybackOwnership,
    okHttpClient: OkHttpClient
) {

    // 播放引擎
    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player: StateFlow<Player?> = ownership.player(this, runtimeScope)

    // 弹幕
    private val danmakuSession = VodDanmakuSession(scope = runtimeScope, repository = danmakuRepository)
    val danmakuState: StateFlow<DanmakuSessionState> = danmakuSession.state
    private val sponsorBlock = SponsorBlockSession(
        scope = runtimeScope,
        client = SponsorBlockClient(okHttpClient),
        seekTo = ::seekInternal
    )
    val sponsorBlockState: StateFlow<SponsorBlockState> = sponsorBlock.state

    // 点播状态
    private val vodSession = MutableStateFlow(PlayerSessionState(biz = PlayBiz.UGC))

    private val _videoState = MutableStateFlow(VideoPlaybackState(biz = PlayBiz.UGC))
    val videoState: StateFlow<VideoPlaybackState> = _videoState.asStateFlow()
    val playbackProgress: StateFlow<PlaybackProgress> = playerEngine.playbackProgress
    private val _playbackEnded = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val playbackEnded: SharedFlow<Unit> = _playbackEnded.asSharedFlow()
    // 即时弹幕事件单独走事件流，不并入会话状态。
    private val _danmakuEvents = MutableSharedFlow<DanmakuEvent>(extraBufferCapacity = 1)
    val danmakuEvents: SharedFlow<DanmakuEvent> = _danmakuEvents.asSharedFlow()
    private val _sleepTimer = MutableStateFlow<SleepTimerState?>(null)
    val sleepTimer: StateFlow<SleepTimerState?> = _sleepTimer.asStateFlow()
    private var openId = 0L
    private var openJob: Job? = null
    private var selectionJob: Job? = null
    private var playbackStateJob: Job? = null
    private var playbackProgressJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var danmakuPrefsJob: Job? = null
    private var videoCdnModeJob: Job? = null
    private var lastDiscontinuitySeq = 0L
    private var wasEnded = false
    private var nextPlayWhenReady = true
    private var currentVideoCdnMode = VideoCdnMode.Backup2

    private val _target = MutableStateFlow<VideoTarget?>(null)
    val target: StateFlow<VideoTarget?> = _target.asStateFlow()

    private fun startPlaybackObservers() {
        stopPlaybackObservers()
        playbackStateJob = runtimeScope.launch {
            playerEngine.playbackState.collect { state ->
                if (!ownership.owns(this@VideoPlaybackController) || _target.value == null) return@collect
                onVideoPlayerState(state)
                val ended = state.playbackState == PlaybackState.Ended
                val justEnded = ended && !wasEnded
                wasEnded = ended
                val token = openId
                val progress = currentPlaybackProgress()
                sponsorBlock.onPlaybackUpdate(progress, state.isPlaying)
                reporter.onPlaybackState(vodSession.value, state, progress)
                if (justEnded && openId == token) _playbackEnded.tryEmit(Unit)
            }
        }
        playbackProgressJob = runtimeScope.launch {
            playerEngine.playbackProgress.collect { progress ->
                if (_target.value != null) {
                    danmakuSession.onProgress(progress.positionMs)
                    sponsorBlock.onPlaybackUpdate(progress, playerEngine.playbackState.value.isPlaying)
                }
            }
        }
        danmakuPrefsJob = runtimeScope.launch {
            danmakuPrefs.enabled.flow.collect { enabled ->
                if (_target.value == null) return@collect
                if (!enabled) {
                    danmakuSession.clear()
                    return@collect
                }
                syncDanmakuSource(vodSession.value)
            }
        }
        videoCdnModeJob = runtimeScope.launch {
            playbackPrefs.videoCdnMode.flow.collect { mode ->
                if (currentVideoCdnMode == mode) return@collect
                currentVideoCdnMode = mode
                if (_target.value == null) return@collect
                val state = vodSession.value
                if (state.playbackSource == null || state.currentStream == null) return@collect
                applyVideoSelection(state)
            }
        }
    }

    private fun stopPlaybackObservers() {
        playbackStateJob?.cancel()
        playbackStateJob = null
        playbackProgressJob?.cancel()
        playbackProgressJob = null
        danmakuPrefsJob?.cancel()
        danmakuPrefsJob = null
        videoCdnModeJob?.cancel()
        videoCdnModeJob = null
    }

    // 生命周期
    private suspend fun applyPlayerConfig(lowFps: Boolean, token: Long) {
        val config = playbackPrefs.readPlayerConfig()
        currentCoroutineContext().ensureActive()
        if (openId != token) return
        playerEngine.updateConfig(
            if (lowFps) {
                config.copy(
                    minBufferMs = maxOf(config.minBufferMs, 35_000),
                    maxBufferMs = maxOf(config.maxBufferMs, 50_000)
                )
            } else {
                config
            }
        )
    }

    fun openVideo(target: VideoTarget, seekToMs: Long? = null) {
        val current = vodSession.value
        if (_target.value == target && current.error == null) {
            if (current.playbackSource != null) {
                if (seekToMs != null) seekTo(seekToMs)
                return
            }
            if (current.isPreparing && seekToMs == null) return
        }
        ownership.claim(this, ::onClose)
        startPlaybackObservers()
        openJob?.cancel()
        openJob = runtimeScope.launch { openVideoInternal(target, seekToMs) }
    }

    fun close() {
        ownership.release(this)
    }

    private fun onClose() {
        clearSleepTimer()
        openId++
        stopPlaybackObservers()
        openJob?.cancel()
        openJob = null
        finishVideoPlayback()
    }

    // 播放控制
    fun play() {
        if (_target.value == null) return
        nextPlayWhenReady = true
        playerEngine.play()
    }

    fun pause() {
        if (_target.value == null) return
        nextPlayWhenReady = false
        playerEngine.pause()
    }

    fun seekTo(positionMs: Long) {
        if (_target.value == null) return
        sponsorBlock.onUserSeek(positionMs)
        seekInternal(positionMs)
    }

    fun performSponsorBlockAction(action: SponsorBlockAction) {
        if (_target.value == null) return
        sponsorBlock.performAction(action, currentPlaybackProgress())
    }

    suspend fun sendDanmaku(content: String, options: DanmakuSendOptions) {
        val session = vodSession.value
        val src = session.request?.src ?: throw IllegalStateException("视频信息尚未就绪")
        val message = danmakuRepository.send(
            content = content,
            ids = session.ids,
            positionMs = currentPlaybackProgress().positionMs,
            src = src,
            pageActionId = session.pageActionId,
            options = options
        )
        if (vodSession.value.ids == session.ids) {
            _danmakuEvents.tryEmit(DanmakuEvent.Sent(message, options))
        }
    }

    private fun seekInternal(positionMs: Long) {
        if (!ownership.owns(this)) return
        playerEngine.seekTo(positionMs)
        danmakuSession.seekTo(positionMs)
    }

    fun setSpeed(speed: Float) {
        if (_target.value == null) return
        playerEngine.setSpeed(speed)
    }

    fun setSleepTimer(durationMs: Long?) {
        clearSleepTimer()
        val duration = durationMs?.takeIf { it > 0L } ?: return
        _sleepTimer.value = SleepTimerState(
            durationMs = duration,
            deadlineElapsedRealtimeMs = SystemClock.elapsedRealtime() + duration
        )
        sleepTimerJob = runtimeScope.launch {
            delay(duration)
            sleepTimerJob = null
            _sleepTimer.value = null
            // 到期直接关闭，避免暂停后前台服务和通知残留，也避免回前台被自动恢复
            close()
        }
    }

    private fun clearSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimer.value = null
    }

    // 视频流切换
    fun switchVideoQuality(quality: Int) {
        if (_target.value == null) return
        val state = vodSession.value
        val source = state.playbackSource ?: return
        val stream = source.streams.firstOrNull { it.quality == quality } ?: return
        val audio = selectAudio(stream, source.audios, state.currentAudio?.id ?: 0)
        applyVideoSelection(state = state.copy(currentStream = stream, currentAudio = audio))
    }

    fun switchVideoAudio(audioId: Int) {
        if (_target.value == null) return
        val state = vodSession.value
        val source = state.playbackSource ?: return
        val audio = source.audios.firstOrNull { it.id == audioId } ?: return
        applyVideoSelection(state = state.copy(currentAudio = audio))
    }

    // 打开视频
    private suspend fun openVideoInternal(
        target: VideoTarget,
        seekToMs: Long? = null
    ) {
        if (!ownership.owns(this)) return
        val request = target.toPlaybackRequest(seekToMs)
        val currentVideoTarget = _target.value
        val currentState = vodSession.value
        val reuseDetail = currentState.takeIf {
            it.detail != null &&
                currentVideoTarget is VideoTarget.Ugc &&
                target is VideoTarget.Ugc &&
                currentVideoTarget.aid > 0L &&
                currentVideoTarget.aid == target.aid
        }

        val token = ++openId
        nextPlayWhenReady = true
        val initState = PlayerSessionState(
            request = request,
            biz = reuseDetail?.biz ?: request.biz.biz,
            pageActionId = BiliSessionId.polarisAction(),
            ids = ResolvedVideoIds(
                aid = request.ids.aid,
                cid = request.ids.cid,
                epId = request.ids.epId,
                seasonId = request.ids.seasonId,
                bvid = request.ids.bvid?.takeIf(String::isNotBlank) ?: reuseDetail?.ids?.bvid
            ),
            detail = reuseDetail?.detail,
            detailLoading = reuseDetail == null,
            isPreparing = true
        )
        finishVideoPlayback(nextTarget = target, nextState = initState)
        reporter.bindOwner(token)

        try {
            coroutineScope {
                val sourceJob = async { videoRepository.fetchPlaybackSource(request) }
                val localResumeJob = async(Dispatchers.IO) { readLocalResumeIfResolvable(request) }
                val openSettingsJob = async { playbackPrefs.readOpenVideoSettings() }

                val source = sourceJob.await()
                val openSettings = openSettingsJob.await()
                val preferredQualityValue =
                    request.preferredQuality ?: openSettings.defaultVideoQuality
                val preferredAudioId = openSettings.defaultAudioQuality
                val localResume = localResumeJob.await()
                val cdnMode = openSettings.videoCdnMode
                if (openId != token) return@coroutineScope

                val stream = source.streams.firstOrNull { it.quality == preferredQualityValue }
                    ?: source.streams.firstOrNull()
                val audio = selectAudio(stream, source.audios, preferredAudioId)
                currentVideoCdnMode = cdnMode
                val engineSource = buildVideoEngineSource(
                    stream = stream,
                    audio = audio,
                    cdnMode = cdnMode,
                    durationMs = source.durationMs
                )
                    ?: throw NoPlayableStreamException("暂无可用播放流")
                val startMs = resolveStartMs(request, source, localResume)
                applyPlayerConfig(
                    lowFps = isLowFrameRateStream(stream),
                    token = token
                )
                if (openId != token) return@coroutineScope

                val playbackState = vodSession.value.copy(
                    biz = source.biz,
                    ids = vodSession.value.ids.copy(
                        aid = vodSession.value.ids.aid.takeIf { it > 0L } ?: source.aid,
                        cid = vodSession.value.ids.cid.takeIf { it > 0L } ?: source.cid
                    ),
                    playbackSource = source,
                    currentStream = stream,
                    currentAudio = audio,
                    error = null
                )
                vodSession.value = playbackState.copy(isPreparing = true)
                playerEngine.setSource(
                    source = engineSource,
                    startPositionMs = startMs,
                    playWhenReady = nextPlayWhenReady
                )
                if (openId != token) return@coroutineScope

                vodSession.value = vodSession.value.copy(isPreparing = false)
                refreshVideoState()
                sponsorBlock.setMedia(
                    media = vodSession.value,
                    initialSeekMs = startMs,
                    mode = openSettings.sponsorBlockMode,
                    categories = openSettings.sponsorBlockCategories
                )
                if (reuseDetail != null) {
                    startReportingAndDanmaku(token)
                    return@coroutineScope
                }

                val detailResult = runCatching {
                    withContext(Dispatchers.IO) {
                        detailRepository.fetchVideoDetail(
                            ids = request.ids,
                            src = target.src,
                            playbackAid = source.aid,
                            playbackCid = source.cid
                        )
                    }
                }.getOrElse { error ->
                    if (error is CancellationException) throw error
                    if (openId != token) return@coroutineScope
                    val currentTarget = _target.value
                    if (currentTarget != target) return@coroutineScope
                    vodSession.value = vodSession.value.copy(
                        detail = null,
                        detailLoading = false,
                        detailError = error.message ?: "加载视频详情失败"
                    )
                    refreshVideoState()
                    return@coroutineScope
                }
                if (openId != token) return@coroutineScope
                val currentTarget = _target.value
                if (currentTarget != target) return@coroutineScope
                applyDetailResult(detailResult)
                startReportingAndDanmaku(token)
                sponsorBlock.setMedia(
                    media = vodSession.value,
                    initialSeekMs = startMs,
                    mode = openSettings.sponsorBlockMode,
                    categories = openSettings.sponsorBlockCategories
                )
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Exception) {
            if (openId != token) return

            nextPlayWhenReady = true
            sponsorBlock.clear()
            Logger.e(TAG, t) {
                "load playback source failed biz=${request.biz.biz} " +
                    "aid=${request.ids.aid} cid=${request.ids.cid} " +
                    "epId=${request.ids.epId} seasonId=${request.ids.seasonId} " +
                    "q=${request.preferredQuality} msg=${t.message}"
            }
            vodSession.value = vodSession.value.copy(
                isPreparing = false,
                error = when (t) {
                    is NoPlayableStreamException -> PlaybackError.NoPlayableStream(
                        t.message ?: "暂无可用播放流"
                    )
                    else -> PlaybackError.RequestFailed(
                        t.message ?: "Failed to load playback source",
                        t
                    )
                }
            )
            refreshVideoState()
        }
    }

    private fun finishVideoPlayback(
        nextTarget: VideoTarget? = null,
        nextState: PlayerSessionState? = null
    ) {
        selectionJob?.cancel()
        val playbackState = playerEngine.playbackState.value
        val progress = currentPlaybackProgress()
        val detached = reporter.detachSession(playbackState.playbackState, progress.positionMs)
        _target.value = nextTarget
        wasEnded = false
        nextPlayWhenReady = true
        sponsorBlock.clear()
        danmakuSession.clear()
        vodSession.value = nextState ?: PlayerSessionState(biz = PlayBiz.UGC)
        _videoState.value = nextState?.toVideoPlaybackState(
            state = playbackState,
            prev = _videoState.value,
            isNewSeekEvent = false
        ) ?: VideoPlaybackState(biz = PlayBiz.UGC)
        if (nextTarget != null && playerEngine.currentSource.value != null) {
            playerEngine.stopForReuse()
        }
        if (detached != null) {
            runtimeScope.launch(Dispatchers.IO) { reporter.finalizeSession(detached) }
        }
    }

    private fun currentPlaybackProgress(): PlaybackProgress {
        val currentPlayer = playerEngine.player.value
        val progress = playerEngine.playbackProgress.value
        return PlaybackProgress(
            positionMs = currentPlayer?.currentPosition?.coerceAtLeast(0L)
                ?: progress.positionMs,
            bufferedPositionMs = currentPlayer?.bufferedPosition?.coerceAtLeast(0L)
                ?: progress.bufferedPositionMs,
            durationMs = currentPlayer?.duration?.takeIf { it > 0L } ?: progress.durationMs
        )
    }

    private fun currentPlayWhenReady(): Boolean {
        return playerEngine.player.value?.playWhenReady ?: playerEngine.playbackState.value.playWhenReady
    }

    private fun applyDetailResult(detailResult: VideoDetailResult) {
        val current = vodSession.value
        val updatedRequest = current.request?.let { req ->
            val subType = req.biz.subType ?: detailResult.subType
            if (subType == req.biz.subType) req else req.copy(biz = req.biz.copy(subType = subType))
        }
        vodSession.value = current.copy(
            request = updatedRequest,
            biz = detailResult.biz,
            ids = detailResult.ids,
            detail = detailResult.detail,
            detailLoading = false,
            detailError = null
        )
        playerEngine.setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(detailResult.detail.title.takeIf(String::isNotBlank))
                .setArtist(detailResult.detail.owner?.name?.takeIf(String::isNotBlank))
                .setArtworkUri(
                    detailResult.detail.cover?.takeIf(String::isNotBlank)?.let(android.net.Uri::parse)
                )
                .build()
        )
        refreshVideoState()
    }

    private fun startReportingAndDanmaku(token: Long) {
        val state = vodSession.value
        runtimeScope.launch {
            if (openId != token) return@launch
            startReportIfReady(state, token)
            if (openId == token) syncDanmakuSource(state)
        }
    }

    private fun applyVideoSelection(
        state: PlayerSessionState
    ) {
        val source = buildVideoEngineSource(
            stream = state.currentStream,
            audio = state.currentAudio,
            cdnMode = currentVideoCdnMode,
            durationMs = state.playbackSource?.durationMs
        ) ?: return
        val token = openId
        selectionJob?.cancel()
        selectionJob = runtimeScope.launch {
            try {
                if (openId != token) return@launch
                val resumePositionMs = currentPlaybackProgress().positionMs
                val playWhenReady = currentPlayWhenReady()
                applyPlayerConfig(
                    lowFps = isLowFrameRateStream(state.currentStream),
                    token = token
                )
                ensureActive()
                if (openId != token) return@launch
                playerEngine.setSource(
                    source,
                    resumePositionMs,
                    playWhenReady
                )
                ensureActive()
                if (openId != token) return@launch
                vodSession.value = vodSession.value.copy(
                    currentStream = state.currentStream,
                    currentAudio = state.currentAudio
                )
                refreshVideoState()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (openId != token) return@launch
                Logger.e(TAG, t) { "apply video selection failed msg=${t.message}" }
                refreshVideoState()
            }
        }
    }

    // 媒体源选择
    private fun selectAudio(
        stream: PlaybackStream?,
        audios: List<PlaybackAudio>,
        preferredId: Int
    ): PlaybackAudio? {
        if (audios.isEmpty()) return null
        val linkedId = (stream as? PlaybackStream.Dash)?.audioId
        return audios.firstOrNull { it.id == preferredId && preferredId > 0 }
            ?: audios.firstOrNull { it.id == linkedId }
            ?: audios.firstOrNull()
    }

    private fun buildVideoEngineSource(
        stream: PlaybackStream?,
        audio: PlaybackAudio?,
        cdnMode: VideoCdnMode,
        durationMs: Long?
    ): EngineSource? {
        return when (stream) {
            is PlaybackStream.Dash -> {
                val cdn = selectPlaybackCdn(stream, audio, cdnMode) ?: return null
                EngineSource.SingleFileDash(
                    videoUrl = cdn.videoUrl,
                    audioUrl = cdn.audioUrl,
                    videoSampleMimeType = resolveVideoSampleMimeType(stream.codecId),
                    audioSampleMimeType = audio?.let { resolveAudioSampleMimeType(it.id) },
                    durationMs = durationMs
                )
            }

            is PlaybackStream.Progressive -> {
                EngineSource.Progressive(
                    segments = stream.segments.map {
                        EngineSource.ProgressiveSegment(it.url, it.durationMs)
                    }
                )
            }

            null -> null
        }
    }

    // B站 codec/audio id 映射为 Media3 sampleMimeType
    // TODO: 未来需要为 eac3 提供软解 ?
    private fun resolveVideoSampleMimeType(codecId: Int): String = when (codecId) {
        12 -> MimeTypes.VIDEO_H265
        13 -> MimeTypes.VIDEO_AV1
        else -> MimeTypes.VIDEO_H264
    }

    private fun resolveAudioSampleMimeType(audioId: Int): String = when (audioId) {
        30250 -> MimeTypes.AUDIO_E_AC3
        30251 -> MimeTypes.AUDIO_FLAC
        else -> MimeTypes.AUDIO_AAC
    }

    // TODO: 当前仅通过放大低帧率缓冲窗口规避卡死，后续改由播放器底层控制解码管线喂帧与按字节缓冲判定
    private fun isLowFrameRateStream(stream: PlaybackStream?): Boolean {
        val raw = (stream as? PlaybackStream.Dash)?.frameRate?.trim() ?: return false
        val fps = if ('/' in raw) {
            val num = raw.substringBefore('/').toFloatOrNull() ?: return false
            val den = raw.substringAfter('/').toFloatOrNull()?.takeIf { it > 0f } ?: return false
            num / den
        } else {
            raw.toFloatOrNull() ?: return false
        }
        return fps > 0f && fps <= 2f
    }

    // 播放历史和续播
    private suspend fun resolveStartMs(
        request: PlaybackRequest,
        source: PlaybackSource,
        prefetchedLocal: PlaybackHistory?
    ): Long? {
        request.seekToMs?.let { return it }
        val report = request.toInitialReportParams() ?: return source.resumePositionMs ?: 0L
        val key = PlaybackHistoryKey.video(report)
        val local = when {
            prefetchedLocal?.key == key -> prefetchedLocal
            else -> playbackHistoryRepo.getVideo(authProvider.mid, key)
        }
        if (local != null && canResume(local.progressMs, local.finished, source.durationMs)) {
            return local.progressMs
        }
        if (canResume(source.resumePositionMs, finished = false, durationMs = source.durationMs)) {
            return source.resumePositionMs
        }
        return 0L
    }

    private suspend fun readLocalResumeIfResolvable(request: PlaybackRequest): PlaybackHistory? {
        if (request.seekToMs != null) return null
        val report = request.toInitialReportParams() ?: return null
        val key = PlaybackHistoryKey.video(report)
        return playbackHistoryRepo.getVideo(authProvider.mid, key)
    }

    private fun PlaybackRequest.toInitialReportParams(): PlayReportParams? {
        val reqIds = ids
        val resolved = ResolvedVideoIds(
            aid = reqIds.aid,
            cid = reqIds.cid,
            epId = reqIds.epId,
            seasonId = reqIds.seasonId,
            bvid = reqIds.bvid
        )
        if (!resolved.danmakuReady) return null
        return resolved.toReportParams(
            biz = this.biz.biz,
            subType = this.biz.subType
        )
    }

    private suspend fun startReportIfReady(state: PlayerSessionState, token: Long) {
        if (state.detail == null) return
        val request = state.request ?: return
        val ids = state.ids.takeIf { it.danmakuReady } ?: return
        if (state.playbackSource == null) return
        val biz = state.biz
        reporter.startSession(
            ownerId = token,
            request = request,
            state = state,
            report = ids.toReportParams(
                biz = biz,
                subType = request.biz.subType
            ),
            startPositionMs = currentPlaybackProgress().positionMs
        )
        if (openId != token) return
        reporter.onPlaybackState(
            state = vodSession.value,
            playbackState = playerEngine.playbackState.value,
            progress = currentPlaybackProgress()
        )
    }

    private suspend fun syncDanmakuSource(state: PlayerSessionState) {
        if (state.detail == null) return
        val ids = state.ids.takeIf { it.danmakuReady } ?: return
        val source = state.playbackSource ?: return
        val token = openId
        if (!danmakuPrefs.enabled.get() || openId != token) return
        danmakuSession.setSource(ids, source.durationMs)
    }

    private fun canResume(
        progressMs: Long?,
        finished: Boolean,
        durationMs: Long
    ): Boolean {
        val progress = progressMs?.coerceAtLeast(0L) ?: return false
        if (progress <= 0L || finished) return false
        if (durationMs <= 0L) return true
        return durationMs - progress > COMPLETE_THRESHOLD_MS
    }

    // 页面播放状态
    private fun refreshVideoState(isNewSeekEvent: Boolean = false) {
        _videoState.value = vodSession.value.toVideoPlaybackState(
            state = playerEngine.playbackState.value,
            prev = _videoState.value,
            isNewSeekEvent = isNewSeekEvent
        )
    }

    private fun PlayerSessionState.toVideoPlaybackState(
        state: PlayerPlaybackState,
        prev: VideoPlaybackState,
        isNewSeekEvent: Boolean
    ): VideoPlaybackState {
        return VideoPlaybackState(
            biz = biz,
            ids = ids,
            src = request?.src,
            pageActionId = pageActionId,
            detail = detail,
            detailLoading = detailLoading,
            detailError = detailError,
            isPreparing = isPreparing,
            playbackSource = playbackSource,
            currentStream = currentStream,
            currentAudio = currentAudio,
            error = error,
            isPlaying = state.isPlaying,
            playWhenReady = state.playWhenReady,
            speed = state.speed,
            videoDecoderName = state.videoDecoderName,
            audioDecoderName = state.audioDecoderName,
            hasRenderedFirstFrame = state.firstFrameSeq > 0L,
            seekEventId = if (isNewSeekEvent) prev.seekEventId + 1L else prev.seekEventId,
            playerError = state.errorMessage
        )
    }

    private fun onVideoPlayerState(state: PlayerPlaybackState) {
        val isNewSeekEvent = state.seekEventSeq != lastDiscontinuitySeq
        lastDiscontinuitySeq = state.seekEventSeq
        refreshVideoState(isNewSeekEvent = isNewSeekEvent)
    }

    private companion object {
        const val TAG = "VideoPlayback"
        const val COMPLETE_THRESHOLD_MS = 3_000L
    }
}

@Immutable
internal data class PlayerSessionState(
    val request: PlaybackRequest? = null,
    val biz: PlayBiz,
    val ids: ResolvedVideoIds = ResolvedVideoIds(),
    val pageActionId: String? = null,
    val detail: VideoDetail? = null,
    val detailLoading: Boolean = false,
    val detailError: String? = null,
    val playbackSource: PlaybackSource? = null,
    val currentStream: PlaybackStream? = null,
    val currentAudio: PlaybackAudio? = null,
    val isPreparing: Boolean = false,
    val error: PlaybackError? = null
)

private class NoPlayableStreamException(
    message: String
) : IllegalStateException(message)
