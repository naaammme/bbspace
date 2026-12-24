package com.naaammme.bbspace.feature.bbspace.note

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.AvatarImage
import com.naaammme.bbspace.core.designsystem.component.SearchCapsuleField
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.core.space.SpaceNoteEntity

@Composable
internal fun SpaceNoteManagePane(
    onOpenSpace: (uid: Long, name: String?) -> Unit,
    modifier: Modifier = Modifier,
    vm: SpaceNoteManageViewModel = hiltViewModel()
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    var pendingDelete by remember { mutableStateOf<SpaceNoteEntity?>(null) }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SearchCapsuleField(
            value = state.keyword,
            onValueChange = vm::updateKeyword,
            placeholder = "搜索昵称、UID 或备注内容",
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() })
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            when {
                state.totalCount == 0 -> {
                    item(key = "empty") {
                        StateMessageCard(
                            text = "还没有 UP 主备注",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                state.items.isEmpty() -> {
                    item(key = "no_match") {
                        StateMessageCard(
                            text = "没有匹配的备注",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                else -> {
                    items(
                        items = state.items,
                        key = { it.uid }
                    ) { item ->
                        SpaceNoteCard(
                            item = item,
                            onOpenSpace = {
                                onOpenSpace(item.uid, item.name.takeIf(String::isNotBlank))
                            },
                            onDelete = { pendingDelete = item }
                        )
                    }
                }
            }
        }
    }

    pendingDelete?.let { note ->
        val displayName = note.name.ifBlank { "UID ${note.uid}" }
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除备注") },
            text = { Text("删除 $displayName 的备注？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        vm.deleteNote(note.uid)
                    }
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpaceNoteCard(
    item: SpaceNoteEntity,
    onOpenSpace: () -> Unit,
    onDelete: () -> Unit
) {
    val displayName = item.name.ifBlank { "UID ${item.uid}" }

    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onOpenSpace,
                    onLongClick = onDelete,
                    onLongClickLabel = "删除备注"
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AvatarImage(
                    url = item.face,
                    contentDescription = displayName,
                    modifier = Modifier.size(44.dp),
                    fallbackText = displayName
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "UID ${item.uid}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = item.content,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
