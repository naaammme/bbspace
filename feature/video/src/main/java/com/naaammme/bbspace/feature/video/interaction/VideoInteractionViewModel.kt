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
import com.naaammme.bbspace.core.model.VideoSrc
import com.naaammme.bbspace.core.model.VideoTargetTool
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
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
    private val favorites: FavoriteRepository
) : ViewModel() {
    internal var favoriteEditor by mutableStateOf<VideoFavoriteUiState?>(null)
        private set
    internal var savingFavorite by mutableStateOf(false)
        private set
    private var savedFavorite by mutableStateOf<SavedFavorite?>(null)

    internal fun isFavorite(detail: VideoDetail): Boolean =
        savedFavorite?.takeIf { it.detail === detail }?.selected
            ?: detail.isFavorite

    internal fun openFavorites(biz: PlayBiz, aid: Long, src: VideoSrc, actionId: String, detail: VideoDetail) {
        if (savingFavorite || favoriteEditor?.detail === detail) return
        val type = when (biz) {
            PlayBiz.UGC -> FavoriteResourceType.UGC
            PlayBiz.PGC -> FavoriteResourceType.PGC
            PlayBiz.PUGV -> return
        }
        val editor = VideoFavoriteUiState(
            detail, aid, type, FavoriteRequestContext(src.from, src.fromSpmid, VideoTargetTool.SPMID, actionId)
        )
        favoriteEditor = editor
        viewModelScope.launch {
            try {
                val folders = favorites.fetchResourceFolders(aid, type, editor.context)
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
                savedFavorite = SavedFavorite(editor.detail, selected)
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

    private class SavedFavorite(val detail: VideoDetail, val selected: Boolean)

    private companion object {
        const val TAG = "VideoInteraction"
    }
}
