package com.naaammme.bbspace.infra.player

import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import com.naaammme.bbspace.core.model.PlayerConfig
import com.naaammme.bbspace.core.model.PlaybackProgress
import kotlinx.coroutines.flow.StateFlow

interface PlayerEngine {
    val player: StateFlow<Player?>
    val currentSource: StateFlow<EngineSource?>
    val playbackState: StateFlow<PlayerPlaybackState>
    val playbackProgress: StateFlow<PlaybackProgress>

    fun updateConfig(config: PlayerConfig)
    suspend fun setSource(
        source: EngineSource,
        startPositionMs: Long? = null,
        playWhenReady: Boolean = true,
        metadata: MediaMetadata? = null
    )
    fun play()
    fun pause()
    fun setSpeed(speed: Float)
    fun seekTo(positionMs: Long)
    fun setMediaMetadata(metadata: MediaMetadata)
    fun stopForReuse()
    fun release()
}
