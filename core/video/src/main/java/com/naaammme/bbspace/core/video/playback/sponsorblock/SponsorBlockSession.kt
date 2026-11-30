package com.naaammme.bbspace.core.video.playback.sponsorblock

import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.model.PlayBiz
import com.naaammme.bbspace.core.model.PlaybackProgress
import com.naaammme.bbspace.core.video.playback.PlayerSessionState
import com.naaammme.bbspace.core.settings.SponsorBlockCategory
import com.naaammme.bbspace.core.settings.SponsorBlockMode
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SponsorBlockRange(val startMs: Long, val endMs: Long, val category: SponsorBlockCategory) {
    internal operator fun contains(positionMs: Long): Boolean =
        positionMs >= startMs && positionMs < endMs
}

enum class SponsorBlockAction { Skip, Undo }

data class SponsorBlockState(
    val ranges: List<SponsorBlockRange> = emptyList(),
    val action: SponsorBlockAction? = null
)

internal class SponsorBlockSession(
    private val scope: CoroutineScope,
    private val client: SponsorBlockClient,
    private val seekTo: (Long) -> Unit
) {
    private data class Video(val bvid: String?, val cid: Long)

    private val _state = MutableStateFlow(SponsorBlockState())
    val state = _state.asStateFlow()

    private var mode = SponsorBlockMode.Off
    private var categories = 0
    private var video: Video? = null
    private var sourceDurationMs = 0L
    private var rangeDurationMs = 0L
    private var loadJob: Job? = null
    private var segments = emptyList<SponsorBlockSegment>()
    private var activeRanges = emptyList<SponsorBlockRange>()
    private var lastSeekMs: Long? = null
    private var undoPositionMs: Long? = null
    private var undoJob: Job? = null
    private var lastPositionMs = 0L
    private var lastPlaybackDurationMs = 0L
    private var lastPlaying = false

    fun setMedia(
        media: PlayerSessionState,
        initialSeekMs: Long?,
        mode: SponsorBlockMode,
        categories: Int
    ) {
        if (media.biz != PlayBiz.UGC || media.ids.cid <= 0L) {
            clear()
            return
        }
        val next = Video(media.ids.bvid?.takeIf(String::isNotBlank), media.ids.cid)
        if (video?.cid != next.cid) {
            clear()
            this.mode = mode
            this.categories = categories
            lastPositionMs = initialSeekMs?.coerceAtLeast(0L) ?: 0L
            lastSeekMs = initialSeekMs?.takeIf { it > 0L }
        }
        val changed = video != next
        video = next
        sourceDurationMs = media.playbackSource?.durationMs ?: 0L
        if (changed) {
            reloadSegments()
        } else {
            update(lastPositionMs, lastPlaybackDurationMs, lastPlaying)
        }
    }

    fun clear() {
        video = null
        sourceDurationMs = 0L
        rangeDurationMs = 0L
        lastSeekMs = null
        lastPositionMs = 0L
        lastPlaybackDurationMs = 0L
        lastPlaying = false
        clearUndo()
        loadJob?.cancel()
        loadJob = null
        segments = emptyList()
        activeRanges = emptyList()
        _state.value = SponsorBlockState()
    }

    fun onUserSeek(positionMs: Long) {
        if (video == null) return
        clearUndo()
        lastSeekMs = positionMs.coerceAtLeast(0L)
    }

    fun onPlaybackUpdate(progress: PlaybackProgress, playing: Boolean) {
        lastPositionMs = progress.positionMs
        lastPlaybackDurationMs = progress.durationMs
        lastPlaying = playing
        update(
            positionMs = progress.positionMs,
            playbackDurationMs = progress.durationMs,
            playing = playing
        )
    }

    fun performAction(action: SponsorBlockAction, progress: PlaybackProgress) {
        if (video == null || action != state.value.action) return
        when (action) {
            SponsorBlockAction.Skip -> {
                val positionMs = progress.positionMs
                val range = activeRanges.firstOrNull { positionMs in it } ?: return setAction(null)
                skip(range, positionMs, effectiveDurationMs(progress.durationMs))
            }

            SponsorBlockAction.Undo -> {
                val positionMs = undoPositionMs ?: return
                clearUndo()
                lastSeekMs = positionMs
                setAction(null)
                seekTo(positionMs)
            }
        }
    }

    private fun reloadSegments() {
        loadJob?.cancel()
        loadJob = null
        segments = emptyList()
        rebuildRanges()
        update(lastPositionMs, lastPlaybackDurationMs, lastPlaying)
        val video = video?.takeIf { mode != SponsorBlockMode.Off } ?: return
        val bvid = video.bvid ?: return
        loadJob = scope.launch {
            segments = try {
                client.fetch(bvid).filter { it.cid == video.cid }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Logger.w(TAG) { "片段加载失败 ${error.message}" }
                emptyList()
            }
            rebuildRanges()
            update(lastPositionMs, lastPlaybackDurationMs, lastPlaying)
        }
    }

    private fun update(positionMs: Long, playbackDurationMs: Long, playing: Boolean) {
        if (video == null || mode == SponsorBlockMode.Off) {
            setAction(null)
            return
        }
        val totalDurationMs = effectiveDurationMs(playbackDurationMs)
        if (totalDurationMs != rangeDurationMs) {
            rebuildRanges(totalDurationMs)
        }
        if (activeRanges.isEmpty() && undoPositionMs == null) {
            setAction(null)
            return
        }

        val currentRange = activeRanges.firstOrNull { positionMs in it }
        val exempt = currentRange != null && lastSeekMs?.let { it in currentRange } == true
        if (!exempt && segments.isNotEmpty()) lastSeekMs = null
        if (
            currentRange != null &&
            !exempt &&
            playing &&
            mode == SponsorBlockMode.Automatic &&
            skip(currentRange, positionMs, totalDurationMs)
        ) {
            return
        }
        val action = when (mode) {
            SponsorBlockMode.Manual -> currentRange?.let { SponsorBlockAction.Skip }
            SponsorBlockMode.Automatic -> undoPositionMs?.let { SponsorBlockAction.Undo }
            SponsorBlockMode.Off -> null
        }
        setAction(action)
    }

    private fun skip(range: SponsorBlockRange, fromMs: Long, totalDurationMs: Long): Boolean {
        val endMs = if (totalDurationMs > 0L) range.endMs.coerceAtMost(totalDurationMs) else range.endMs
        if (endMs <= fromMs) return false
        if (mode == SponsorBlockMode.Automatic) {
            clearUndo()
            undoPositionMs = fromMs
            setAction(SponsorBlockAction.Undo)
            undoJob = scope.launch {
                delay(3_000)
                undoPositionMs = null
                setAction(null)
            }
        }
        seekTo(endMs)
        return true
    }

    private fun rebuildRanges(totalDurationMs: Long = effectiveDurationMs(lastPlaybackDurationMs)) {
        rangeDurationMs = totalDurationMs
        val markers = segments.mapNotNull { (_, range, submittedDurationMs) ->
            if (totalDurationMs <= 0L || range.startMs >= totalDurationMs ||
                range.endMs > totalDurationMs + DURATION_TOLERANCE_MS ||
                (submittedDurationMs != null && abs(submittedDurationMs - totalDurationMs) > DURATION_TOLERANCE_MS)
            ) null else range.copy(endMs = range.endMs.coerceAtMost(totalDurationMs))
        }
        activeRanges = buildList {
            for (range in markers.filter { categories and it.category.bit != 0 }.sortedBy { it.startMs }) {
                val previous = lastOrNull()
                if (previous != null && range.startMs <= previous.endMs) {
                    this[lastIndex] = previous.copy(endMs = maxOf(previous.endMs, range.endMs))
                } else add(range)
            }
        }
        _state.update { it.copy(ranges = markers) }
    }

    private fun effectiveDurationMs(playbackDurationMs: Long): Long =
        playbackDurationMs.takeIf { it > 0L } ?: sourceDurationMs

    private fun setAction(action: SponsorBlockAction?) {
        if (_state.value.action == action) return
        _state.update { it.copy(action = action) }
    }

    private fun clearUndo() {
        undoJob?.cancel()
        undoJob = null
        undoPositionMs = null
    }

    private companion object {
        const val TAG = "SponsorBlock"
        const val DURATION_TOLERANCE_MS = 2_000L
    }
}
