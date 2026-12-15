package com.naaammme.bbspace.feature.bbspace.historyname

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.naaammme.bbspace.core.designsystem.component.FilledTabRow
import com.naaammme.bbspace.core.designsystem.component.SearchCapsuleField
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard

private val tabLabels = HistoryNameTab.entries.map { it.label }

@Composable
internal fun HistoryNamePane(
    onOpenSpace: (uid: Long, name: String?) -> Unit,
    modifier: Modifier = Modifier,
    vm: HistoryNameViewModel = viewModel()
) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val triggerSearch = remember(focusManager, vm) {
        {
            focusManager.clearFocus()
            vm.search()
        }
    }
    val keyboardOptions = remember(state.tab) {
        KeyboardOptions(
            keyboardType = if (state.tab == HistoryNameTab.UID_TO_NAME) {
                KeyboardType.Number
            } else {
                KeyboardType.Text
            },
            imeAction = ImeAction.Search
        )
    }
    val keyboardActions = remember(triggerSearch) {
        KeyboardActions(onSearch = { triggerSearch() })
    }

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        FilledTabRow(
            tabs = tabLabels,
            selectedIndex = state.tab.ordinal,
            onSelect = { vm.selectTab(HistoryNameTab.entries[it]) }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SearchCapsuleField(
                value = state.input,
                onValueChange = vm::updateInput,
                placeholder = when (state.tab) {
                    HistoryNameTab.UID_TO_NAME -> "输入纯数字 UID"
                    HistoryNameTab.NAME_TO_UID -> "输入历史昵称"
                },
                modifier = Modifier.weight(1f),
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions
            )
            FilledTonalButton(
                onClick = triggerSearch,
                enabled = !state.isLoading
            ) {
                Text("查询")
            }
        }

        if (state.tab == HistoryNameTab.NAME_TO_UID) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !state.prefixMode,
                    onClick = { vm.setPrefixMode(false) },
                    label = { Text("精确匹配") }
                )
                FilterChip(
                    selected = state.prefixMode,
                    onClick = { vm.setPrefixMode(true) },
                    label = { Text("前缀匹配") }
                )
            }
        }

        if (state.isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        state.error?.let { error ->
            StateMessageCard(
                text = error,
                isError = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            when (val result = state.result) {
                is HistoryNameResult.Names -> {
                    item(key = "names_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "UID ${result.uid} · 共 ${result.names.size} 个历史昵称",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { onOpenSpace(result.uid, null) }) {
                                Text("查看空间")
                            }
                        }
                    }
                    if (result.names.isEmpty()) {
                        item(key = "names_empty") {
                            StateMessageCard(
                                text = "未查到历史昵称",
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    } else {
                        items(items = result.names, key = { "${result.uid}:$it" }) { name ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    context.getSystemService(ClipboardManager::class.java)
                                        ?.setPrimaryClip(ClipData.newPlainText("nickname", name))
                                    Toast.makeText(context, "已复制昵称", Toast.LENGTH_SHORT).show()
                                }
                            ) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                )
                            }
                        }
                    }
                }

                is HistoryNameResult.Uids -> {
                    item(key = "uids_header") {
                        Text(
                            text = "共匹配 ${result.items.size} 条记录",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (result.items.isEmpty()) {
                        item(key = "uids_empty") {
                            StateMessageCard(
                                text = "未查到匹配 UID",
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    } else {
                        items(
                            items = result.items,
                            key = { "${it.uid}:${it.userName}" }
                        ) { item ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { onOpenSpace(item.uid, item.userName) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.userName,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "UID ${item.uid}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        text = "空间",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                null -> Unit
            }
        }
    }
}
