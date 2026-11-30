package com.naaammme.bbspace.playback

import androidx.compose.runtime.Immutable
import com.naaammme.bbspace.core.model.LiveRoute
import com.naaammme.bbspace.core.model.VideoTarget

internal sealed interface StreamPlaybackTarget {
    @Immutable
    data class Video(
        val target: VideoTarget
    ) : StreamPlaybackTarget

    @Immutable
    data class Live(
        val route: LiveRoute
    ) : StreamPlaybackTarget
}

@Immutable
internal data class StreamPlaybackSessionState(
    val target: StreamPlaybackTarget? = null,
    val isPreparing: Boolean = false,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val title: String = "",
    val subtitle: String? = null,
    val hasRenderedFirstFrame: Boolean = false
)
