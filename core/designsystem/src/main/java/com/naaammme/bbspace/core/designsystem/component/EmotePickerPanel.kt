package com.naaammme.bbspace.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Face
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.designsystem.icon.AppIcons
import com.naaammme.bbspace.core.model.EmoteItem
import com.naaammme.bbspace.core.model.EmotePackage
import kotlinx.coroutines.launch

@Composable
fun EmoteToggleButton(
    visible: Boolean,
    onVisibleChange: (Boolean) -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    IconButton(
        onClick = {
            if (visible) {
                onVisibleChange(false)
                scope.launch {
                    focusRequester.requestFocus()
                    withFrameNanos {}
                    keyboardController?.show()
                }
            } else {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
                onVisibleChange(true)
            }
        },
        enabled = enabled,
        modifier = modifier
    ) {
        Icon(
            imageVector = if (visible) AppIcons.Keyboard else Icons.Default.Face,
            contentDescription = if (visible) "切换键盘" else "选择表情",
            tint = if (visible) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}

@Composable
fun EmotePickerPanel(
    packages: List<EmotePackage>,
    onEmoteClick: (EmoteItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedPackage = packages.firstOrNull { it.key == selectedKey } ?: packages.firstOrNull()
    val gridState = rememberLazyGridState()
    LaunchedEffect(selectedPackage?.key) {
        if (selectedPackage != null) {
            selectedKey = selectedPackage.key
            gridState.scrollToItem(0)
        }
    }
    val panelHeight =
        if (currentWindowAdaptiveInfo().windowSizeClass.isHeightAtLeastBreakpoint(480)) {
            240.dp
        } else {
            168.dp
        }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(panelHeight)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(packages, key = { it.key }) { pkg ->
                val selected = pkg == selectedPackage
                Box(
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .background(
                            if (selected) {
                                MaterialTheme.colorScheme.secondaryContainer
                            } else {
                                Color.Transparent
                            }
                        )
                        .clickable { selectedKey = pkg.key }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (pkg.iconUrl.isNotBlank()) {
                        BiliAsyncImage(
                            url = pkg.iconUrl,
                            contentDescription = pkg.name,
                            variant = BiliImageVariant.Original,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(22.dp)
                        )
                    } else {
                        Text(
                            text = pkg.name.ifBlank { "表情" }.take(2),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (selectedPackage == null) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "暂无可用表情",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val isText = selectedPackage.isTextPackage
            val isBig = !isText && selectedPackage.size >= 2
            val minCellSize = when {
                isText -> 88.dp
                isBig -> 72.dp
                else -> 48.dp
            }
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Adaptive(minSize = minCellSize),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(selectedPackage.emotes, key = { it.text }) { emote ->
                    EmoteGridItem(
                        emote = emote,
                        isText = isText,
                        isBig = isBig,
                        onEmoteClick = onEmoteClick
                    )
                }
            }
        }
    }
}

private val EmotePackage.key: String get() = "${id}_$type"

@Composable
private fun EmoteGridItem(
    emote: EmoteItem,
    isText: Boolean,
    isBig: Boolean,
    onEmoteClick: (EmoteItem) -> Unit,
) {
    if (isText) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .clickable { onEmoteClick(emote) }
                .padding(horizontal = 6.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = emote.text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable { onEmoteClick(emote) }
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        BiliAsyncImage(
            url = emote.url,
            contentDescription = emote.text,
            variant = BiliImageVariant.Original,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(if (isBig) 48.dp else 32.dp)
        )
        if (isBig) {
            Text(
                text = emote.text.removeSurrounding("[", "]"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

fun TextFieldValue.insertEmote(token: String): TextFieldValue {
    val start = selection.min
    return copy(
        text = text.replaceRange(start, selection.max, token),
        selection = TextRange(start + token.length),
        composition = null
    )
}
