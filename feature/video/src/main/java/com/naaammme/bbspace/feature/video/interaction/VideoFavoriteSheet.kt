package com.naaammme.bbspace.feature.video.interaction

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.model.VideoDetail

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoFavoriteSheet(viewModel: VideoInteractionViewModel, detail: VideoDetail?) {
    DisposableEffect(viewModel, detail) {
        onDispose { viewModel.dismissFavorites() }
    }
    val editor = viewModel.favoriteEditor?.takeIf { it.detail === detail } ?: return
    val saving = viewModel.savingFavorite

    ModalBottomSheet(
        onDismissRequest = viewModel::dismissFavorites,
        modifier = Modifier.fillMaxHeight(),
        sheetState = rememberModalBottomSheetState()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("选择收藏夹", modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(
                onClick = viewModel::saveFavorites,
                enabled = !saving && editor.toggledIds.isNotEmpty()
            ) {
                Text("保存")
            }
        }
        editor.error?.let {
            Text(it, modifier = Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val folders = editor.folders ?: return@LazyColumn
            if (folders.isEmpty()) item { Text("还没有收藏夹") }
            items(folders, key = { it.id }) { folder ->
                val checked = folder.isSelected != (folder.id in editor.toggledIds)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(checked, enabled = !saving, role = Role.Checkbox) {
                            viewModel.toggleFavoriteFolder(folder.id)
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = folder.title,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Checkbox(checked = checked, onCheckedChange = null, enabled = !saving)
                }
            }
        }
    }
}
