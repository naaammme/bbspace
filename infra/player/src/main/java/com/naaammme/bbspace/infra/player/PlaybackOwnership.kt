package com.naaammme.bbspace.infra.player

import androidx.annotation.MainThread
import androidx.media3.common.Player
import com.naaammme.bbspace.core.model.PlayerConfig
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

// 播放引擎同一时刻只能有一个 owner；claim 后由 owner 自己启停观察者，所有写引擎的入口先用 owns 守卫
@Singleton
class PlaybackOwnership @Inject constructor(
    private val engine: PlayerEngine
) {
    private val _owner = MutableStateFlow<Any?>(null)
    private var onClose: (() -> Unit)? = null

    val hasOwner: Flow<Boolean> = _owner.map { it != null }

    @MainThread
    fun prepare(config: PlayerConfig) {
        if (_owner.value == null && engine.player.value == null) engine.updateConfig(config)
    }

    @MainThread
    fun claim(owner: Any, onClose: () -> Unit) {
        if (owns(owner)) return
        if (clear()) engine.stopForReuse()
        this.onClose = onClose
        _owner.value = owner
    }

    @MainThread
    fun owns(owner: Any): Boolean = _owner.value === owner

    @MainThread
    fun player(owner: Any, scope: CoroutineScope): StateFlow<Player?> =
        combine(_owner, engine.player) { current, player ->
            player.takeIf { current === owner }
        }.stateIn(scope, SharingStarted.Eagerly, engine.player.value.takeIf { owns(owner) })

    @MainThread
    fun release(owner: Any) {
        if (owns(owner) && clear()) engine.release()
    }

    @MainThread
    fun releaseCurrent() {
        _owner.value?.let(::release)
    }

    private fun clear(): Boolean {
        val close = onClose ?: return false
        onClose = null
        _owner.value = null
        close()
        return true
    }
}
