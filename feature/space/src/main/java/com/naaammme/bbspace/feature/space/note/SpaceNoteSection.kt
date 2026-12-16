package com.naaammme.bbspace.feature.space.note

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun SpaceNoteTitleButton(
    uid: Long,
    name: String,
    face: String?,
    viewModel: SpaceNoteViewModel = hiltViewModel()
) {
    LaunchedEffect(uid) {
        viewModel.observeNote(uid)
    }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showDialog by rememberSaveable { mutableStateOf(false) }

    TextButton(
        onClick = { showDialog = true },
        contentPadding = PaddingValues(0.dp)
    ) {
        Text(
            text = state.content.ifBlank { "备注" }.replace('\n', ' '),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }

    if (showDialog) {
        SpaceNoteDialog(
            content = state.content,
            onDismiss = { showDialog = false },
            onSave = { content ->
                viewModel.saveNote(
                    uid = uid,
                    name = name,
                    face = face,
                    content = content
                )
            }
        )
    }
}

@Composable
private fun SpaceNoteDialog(
    content: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    var input by rememberSaveable(content) { mutableStateOf(content) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = null,
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 6,
                placeholder = {
                    Text(text = "输入备注内容")
                }
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(input)
                    onDismiss()
                }
            ) {
                Text(text = "保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消")
            }
        }
    )
}
