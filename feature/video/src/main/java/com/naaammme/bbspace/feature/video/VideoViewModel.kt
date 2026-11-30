package com.naaammme.bbspace.feature.video

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import com.naaammme.bbspace.core.settings.DanmakuPrefs
import com.naaammme.bbspace.core.settings.PlaybackPrefs
import com.naaammme.bbspace.core.settings.VideoPlaybackMode
import com.naaammme.bbspace.core.settings.stateInWhileSubscribed
import com.naaammme.bbspace.core.video.playback.VideoPlaybackController
import com.naaammme.bbspace.core.video.playback.sponsorblock.SponsorBlockAction
import com.naaammme.bbspace.core.model.CommentSubject
import com.naaammme.bbspace.core.model.CommentSubjectTool
import com.naaammme.bbspace.core.model.DanmakuConfig
import com.naaammme.bbspace.core.model.PlaybackProgress
import com.naaammme.bbspace.core.model.VideoDownloadKind
import com.naaammme.bbspace.core.model.VideoDownloadMeta
import com.naaammme.bbspace.core.model.VideoDownloadRequest
import com.naaammme.bbspace.core.model.VideoPlaybackState
import com.naaammme.bbspace.core.model.VideoTarget
import com.naaammme.bbspace.core.model.isSameEntry
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class VideoViewModel @Inject constructor(
    private val playbackController: VideoPlaybackController,
    internal val playbackPrefs: PlaybackPrefs,
    private val danmakuPrefs: DanmakuPrefs
) : ViewModel() {

    private val _targetStack = MutableStateFlow<List<VideoTarget>>(emptyList())

    val player: StateFlow<Player?> = playbackController.player
    val videoState: StateFlow<VideoPlaybackState> = playbackController.videoState
    val playbackProgress: StateFlow<PlaybackProgress> = playbackController.playbackProgress
    val sleepTimer = playbackController.sleepTimer

    val autoRotateFullscreen: StateFlow<Boolean> =
        playbackPrefs.autoRotateFullscreen.stateIn(viewModelScope)

    val gestureSpeed: StateFlow<Float> =
        playbackPrefs.gestureSpeed.stateIn(viewModelScope)

    val doubleTapSeekSec: StateFlow<Int> =
        playbackPrefs.doubleTapSeekSec.stateIn(viewModelScope)

    val danmakuConfig: StateFlow<DanmakuConfig> = danmakuPrefs.config
        .stateInWhileSubscribed(viewModelScope, danmakuPrefs.currentConfig())

    val commentSubject: CommentSubject?
        get() {
            val src = currentTarget()?.src ?: return null
            val aid = videoState.value.ids.aid.takeIf { it > 0L } ?: return null
            return CommentSubjectTool.video(aid, src)
        }

    internal val danmakuState = playbackController.danmakuState
    internal val sponsorBlockState = playbackController.sponsorBlockState

    init {
        viewModelScope.launch {
            playbackController.playbackEnded.collect { handlePlaybackEnded() }
        }
    }

    fun performSponsorBlockAction(action: SponsorBlockAction) {
        playbackController.performSponsorBlockAction(action)
    }

    fun openRoot(target: VideoTarget) {
        _targetStack.value = listOf(target)
        playbackController.openVideo(target)
    }

    fun openTarget(target: VideoTarget) {
        val current = currentTarget()
        if (current == target) return
        _targetStack.value = when {
            current == null -> listOf(target)
            current.isSameEntry(target) -> _targetStack.value.dropLast(1) + target
            else -> _targetStack.value + target
        }
        playbackController.openVideo(target)
    }

    fun popPage(): Boolean {
        val stack = _targetStack.value
        if (stack.size <= 1) return false
        val nextStack = stack.dropLast(1)
        val nextTarget = nextStack.last()
        _targetStack.value = nextStack
        playbackController.openVideo(nextTarget)
        return true
    }

    fun togglePlayPause() {
        if (videoState.value.isPlaying) {
            playbackController.pause()
        } else {
            playbackController.play()
        }
    }

    fun switchQuality(quality: Int) {
        playbackController.switchVideoQuality(quality)
    }

    fun switchAudio(audioId: Int) {
        playbackController.switchVideoAudio(audioId)
    }

    fun seekTo(positionMs: Long) {
        playbackController.seekTo(positionMs)
    }

    fun setSpeed(speed: Float) {
        playbackController.setSpeed(speed)
    }

    fun setSleepTimer(durationMs: Long?) {
        playbackController.setSleepTimer(durationMs)
    }

    fun toggleDanmaku() {
        viewModelScope.launch {
            danmakuPrefs.enabled.update { !it }
        }
    }

    fun updateDanmaku(transform: (DanmakuConfig) -> DanmakuConfig) {
        viewModelScope.launch {
            danmakuPrefs.update(transform)
        }
    }

    fun switchPage(cid: Long) {
        val pageTarget = currentTarget() as? VideoTarget.Ugc ?: return
        val ids = videoState.value.ids
        if (ids.cid == cid) return
        if (ids.aid <= 0L || cid <= 0L) return
        val nextTarget = VideoTarget.Ugc(
            aid = ids.aid,
            cid = cid,
            bvid = ids.bvid,
            src = pageTarget.src
        )
        _targetStack.value = _targetStack.value.dropLast(1) + nextTarget
        playbackController.openVideo(nextTarget)
    }

    fun switchEpisode(target: VideoTarget) {
        val cur = currentTarget() ?: return
        if (cur == target) return
        _targetStack.value = _targetStack.value.dropLast(1) + target
        playbackController.openVideo(target)
    }

    private fun handlePlaybackEnded() {
        when (playbackPrefs.videoPlaybackMode.current) {
            VideoPlaybackMode.PauseAtEnd -> Unit
            VideoPlaybackMode.Loop -> {
                playbackController.seekTo(0L)
                playbackController.play()
            }
            VideoPlaybackMode.AutoNext -> {
                val target = currentTarget() ?: return
                val state = videoState.value
                val pages = state.detail?.pages.orEmpty()
                val pageIndex = pages.indexOfFirst { it.cid == state.ids.cid }
                val nextPage = pages.getOrNull(pageIndex + 1).takeIf { pageIndex >= 0 }
                if (target is VideoTarget.Ugc && nextPage != null) {
                    switchEpisode(target.copy(cid = nextPage.cid))
                    return
                }

                val episodes = state.detail?.season?.sections.orEmpty().asSequence()
                    .flatMap { it.eps.asSequence() }
                val nextEpisode = episodes
                    .dropWhile { episode ->
                        when (val episodeTarget = episode.target) {
                            is VideoTarget.Pgc -> target !is VideoTarget.Pgc || episodeTarget.epId != target.epId
                            is VideoTarget.Pugv -> target !is VideoTarget.Pugv || episodeTarget.epId != target.epId
                            is VideoTarget.Ugc -> target !is VideoTarget.Ugc || episodeTarget.aid != target.aid
                        }
                    }
                    .drop(1)
                    .firstOrNull()
                nextEpisode?.target?.let(::switchEpisode)
            }
        }
    }

    fun currentDownloadRequest(
        kind: VideoDownloadKind,
        videoQuality: Int,
        audioQuality: Int
    ): VideoDownloadRequest? {
        val state = videoState.value
        state.detail ?: return null
        currentTarget() ?: return null
        val ids = state.ids
        if (!ids.hasAny) return null
        val meta = buildDownloadMeta()
        return VideoDownloadRequest(
            biz = state.biz,
            aid = ids.aid,
            cid = ids.cid,
            bvid = ids.bvid,
            epId = ids.epId,
            seasonId = ids.seasonId,
            kind = kind,
            videoQuality = videoQuality,
            audioQuality = audioQuality,
            meta = meta
        )
    }

    private fun buildDownloadMeta(): VideoDownloadMeta {
        val detail = videoState.value.detail
        val cid = videoState.value.ids.cid.takeIf { it > 0L }
        val part = detail?.pages?.firstOrNull { it.cid == cid }
        val title = detail?.let {
            listOfNotNull(
                it.title.takeIf(String::isNotBlank),
                part?.part?.takeIf(String::isNotBlank)
            ).joinToString(" - ").takeIf(String::isNotBlank)
        }
        return VideoDownloadMeta(
            title = title,
            cover = detail?.cover,
            ownerUid = detail?.owner?.mid?.takeIf { it > 0L },
            ownerName = detail?.owner?.name?.takeIf(String::isNotBlank)
        )
    }

    private fun currentTarget(): VideoTarget? {
        return _targetStack.value.lastOrNull()
    }
}
