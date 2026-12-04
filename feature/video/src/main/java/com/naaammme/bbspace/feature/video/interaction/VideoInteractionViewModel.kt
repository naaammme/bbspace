package com.naaammme.bbspace.feature.video.interaction

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.core.favorite.FavoriteRepository
import com.naaammme.bbspace.core.favorite.FavoriteRequestContext
import com.naaammme.bbspace.core.favorite.FavoriteResourceType
import com.naaammme.bbspace.core.model.FavoriteFolderSelection
import com.naaammme.bbspace.core.model.PlayBiz
import com.naaammme.bbspace.core.model.VideoDetail
import com.naaammme.bbspace.core.model.VideoTargetTool
import com.naaammme.bbspace.core.video.VideoInteractionTarget
import com.naaammme.bbspace.core.video.VideoReactionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

internal data class VideoFavoriteUiState(
    val detail: VideoDetail,
    val aid: Long,
    val type: FavoriteResourceType,
    val context: FavoriteRequestContext,
    val folders: List<FavoriteFolderSelection>? = null,
    val toggledIds: Set<Long> = emptySet(),
    val error: String? = null
)

@HiltViewModel
class VideoInteractionViewModel @Inject constructor(
    private val favorites: FavoriteRepository,
    private val reactionRepository: VideoReactionRepository
) : ViewModel() {
    internal var favoriteEditor by mutableStateOf<VideoFavoriteUiState?>(null)
        private set
    internal var savingFavorite by mutableStateOf(false)
        private set
    internal var detail by mutableStateOf<VideoDetail?>(null)
        private set
    private var sourceDetail: VideoDetail? = null
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 1)
    internal val messages = _messages.asSharedFlow()

    internal fun bindDetail(detail: VideoDetail?) {
        if (sourceDetail === detail) return
        sourceDetail = detail
        this.detail = detail
    }

    internal fun toggleLike(target: VideoInteractionTarget) {
        val source = sourceDetail ?: return
        val wasLiked = (detail ?: source).isLiked
        viewModelScope.launch {
            reactionRepository.toggleLike(target, wasLiked).onSuccess { result ->
                updateDetail(source) { withLiked(!wasLiked) }
                if (sourceDetail === source) {
                    val message = result.toast ?: if (result.needLogin) "请先登录" else null
                    message?.let { _messages.tryEmit(it) }
                }
            }.onFailure { e ->
                Logger.e(TAG, e) { "点赞操作失败" }
                if (sourceDetail === source) _messages.tryEmit(e.message ?: "点赞操作失败")
            }
        }
    }

    internal fun toggleDislike(target: VideoInteractionTarget) {
        val source = sourceDetail ?: return
        val wasDisliked = (detail ?: source).isDisliked
        viewModelScope.launch {
            reactionRepository.toggleDislike(target, wasDisliked).onSuccess {
                updateDetail(source) {
                    if (wasDisliked) copy(isDisliked = false) else withLiked(false).copy(isDisliked = true)
                }
            }.onFailure { e ->
                Logger.e(TAG, e) { "点踩操作失败" }
                if (sourceDetail === source) _messages.tryEmit(e.message ?: "点踩操作失败")
            }
        }
    }

    internal fun addCoins(target: VideoInteractionTarget, count: Int) {
        val source = sourceDetail ?: return
        viewModelScope.launch {
            reactionRepository.addCoins(target, count).onSuccess { liked ->
                updateDetail(source) {
                    val result = copy(hasCoin = true, stat = stat?.let { it.copy(coin = it.coin.addCount(count)) })
                    if (liked) result.withLiked(true) else result
                }
            }.onFailure { e ->
                Logger.e(TAG, e) { "投币失败" }
                if (sourceDetail === source) _messages.tryEmit(e.message ?: "投币失败")
            }
        }
    }

    internal fun triple(target: VideoInteractionTarget) {
        val source = sourceDetail ?: return
        viewModelScope.launch {
            reactionRepository.triple(target).onSuccess { result ->
                if (sourceDetail !== source) return@onSuccess
                updateDetail(source) {
                    val updated = if (result.liked) withLiked(true) else this
                    val updatedStat = updated.stat?.let {
                        it.copy(
                            coin = if (result.coined) it.coin.addCount(result.coinCount) else it.coin,
                            fav = if (result.favorited && !isFavorite) it.fav.addCount(1) else it.fav
                        )
                    }
                    updated.copy(
                        hasCoin = hasCoin || result.coined,
                        isFavorite = isFavorite || result.favorited,
                        stat = updatedStat
                    )
                }
                result.toast?.let { _messages.tryEmit(it) }
            }.onFailure { e ->
                Logger.e(TAG, e) { "三连失败" }
                if (sourceDetail === source) _messages.tryEmit(e.message ?: "三连失败")
            }
        }
    }

    internal fun openFavorites(biz: PlayBiz, target: VideoInteractionTarget) {
        val source = sourceDetail ?: return
        if (savingFavorite || favoriteEditor?.detail === source) return
        val type = when (biz) {
            PlayBiz.UGC -> FavoriteResourceType.UGC
            PlayBiz.PGC -> FavoriteResourceType.PGC
            PlayBiz.PUGV -> return
        }
        val actionId = target.actionId ?: return
        val editor = VideoFavoriteUiState(
            source, target.aid, type,
            FavoriteRequestContext(target.src.from, target.src.fromSpmid, VideoTargetTool.SPMID, actionId)
        )
        favoriteEditor = editor
        viewModelScope.launch {
            try {
                val folders = favorites.fetchResourceFolders(editor.aid, type, editor.context)
                if (favoriteEditor === editor) favoriteEditor = editor.copy(folders = folders)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.e(TAG, e) { "加载收藏夹失败" }
                if (favoriteEditor === editor) {
                    favoriteEditor = editor.copy(error = e.message ?: "加载收藏夹失败")
                }
            }
        }
    }

    internal fun toggleFavoriteFolder(id: Long) {
        val editor = favoriteEditor ?: return
        if (savingFavorite) return
        val toggledIds = editor.toggledIds
        favoriteEditor = editor.copy(toggledIds = if (id in toggledIds) toggledIds - id else toggledIds + id, error = null)
    }

    internal fun saveFavorites() {
        val editor = favoriteEditor?.takeIf { it.toggledIds.isNotEmpty() } ?: return
        val folders = editor.folders ?: return
        if (savingFavorite) return
        savingFavorite = true
        viewModelScope.launch {
            try {
                val selected = favorites.saveResourceFolders(
                    editor.aid, editor.type, editor.context, folders, editor.toggledIds
                )
                updateDetail(editor.detail) { copy(isFavorite = selected) }
                if (favoriteEditor === editor) dismissFavorites()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Logger.e(TAG, e) { "保存收藏夹失败" }
                if (favoriteEditor === editor) {
                    favoriteEditor = editor.copy(error = e.message ?: "保存收藏夹失败")
                }
            } finally {
                savingFavorite = false
            }
        }
    }

    internal fun dismissFavorites() {
        favoriteEditor = null
    }

    private fun updateDetail(source: VideoDetail, update: VideoDetail.() -> VideoDetail) {
        if (sourceDetail === source) detail = detail?.update()
    }

    private fun VideoDetail.withLiked(liked: Boolean): VideoDetail {
        val updatedStat = if (isLiked == liked) stat else {
            stat?.let { it.copy(like = it.like.addCount(if (liked) 1 else -1)) }
        }
        return copy(isLiked = liked, isDisliked = isDisliked && !liked, stat = updatedStat)
    }

    private fun String.addCount(delta: Int): String =
        toLongOrNull()?.let { (it + delta).coerceAtLeast(0L).toString() } ?: this

    private companion object {
        const val TAG = "VideoInteraction"
    }
}
