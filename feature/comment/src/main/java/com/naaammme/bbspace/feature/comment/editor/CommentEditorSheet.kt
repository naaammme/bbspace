package com.naaammme.bbspace.feature.comment.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.EmotePickerPanel
import com.naaammme.bbspace.core.designsystem.component.EmoteToggleButton
import com.naaammme.bbspace.core.designsystem.component.insertEmote
import com.naaammme.bbspace.core.model.EmotePackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

@Composable
internal fun CommentEditorFab(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier.navigationBarsPadding(),
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        elevation = FloatingActionButtonDefaults.elevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            focusedElevation = 0.dp,
            hoveredElevation = 0.dp
        )
    ) {
        Icon(
            imageVector = Icons.Default.Edit,
            contentDescription = contentDescription
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommentEditorSheet(
    state: CommentEditorState,
    emotePackages: StateFlow<List<EmotePackage>>,
    onDismiss: () -> Unit,
    onValueChange: (TextFieldValue) -> Unit,
    onSubmit: () -> Unit,
    onAddImages: (List<Uri>) -> Unit,
    onRemoveImage: (Int) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val busy = state.loading || state.uploading
    val focusRequester = remember { FocusRequester() }
    var showEmotePanel by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = COMMENT_EDITOR_MAX_IMAGE_COUNT)
    ) { uris ->
        if (uris.isNotEmpty()) {
            onAddImages(uris)
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (!busy) onDismiss()
        },
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets.navigationBars }
    ) {
        BackHandler(enabled = showEmotePanel) {
            showEmotePanel = false
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (state.target.isReply) "回复评论" else "发表评论",
                        style = MaterialTheme.typography.titleMedium
                    )
                    state.target.parentName?.takeIf(String::isNotBlank)?.let { name ->
                        Text(
                            text = "回复 @$name",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                EmoteToggleButton(
                    visible = showEmotePanel,
                    onVisibleChange = { showEmotePanel = it },
                    focusRequester = focusRequester,
                    enabled = !busy
                )
                IconButton(
                    onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    enabled = !busy && state.selectedImageUris.size < COMMENT_EDITOR_MAX_IMAGE_COUNT
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "添加图片",
                        tint = if (state.selectedImageUris.size < COMMENT_EDITOR_MAX_IMAGE_COUNT) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                        }
                    )
                }
            }
            if (state.selectedImageUris.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(
                        items = state.selectedImageUris,
                        key = { _, uri -> uri }
                    ) { index, uri ->
                        Box(
                            modifier = Modifier
                                .width(72.dp)
                                .height(72.dp)
                                .clip(MaterialTheme.shapes.small)
                        ) {
                            StaticPreviewImage(
                                uri = uri,
                                contentDescription = "图片${index + 1}",
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (!busy) {
                                IconButton(
                                    onClick = { onRemoveImage(index) },
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(20.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "移除图片",
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Layout(
                modifier = Modifier.fillMaxWidth(),
                content = {
                    TextField(
                        value = state.input,
                        onValueChange = onValueChange,
                        enabled = !busy,
                        modifier = Modifier
                            .focusRequester(focusRequester)
                            .onFocusChanged { if (it.isFocused) showEmotePanel = false },
                        shape = MaterialTheme.shapes.large,
                        minLines = 1,
                        maxLines = 8,
                        placeholder = {
                            Text(
                                if (state.target.isReply) {
                                    "输入你的回复"
                                } else {
                                    "发一条友善的评论"
                                }
                            )
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            errorContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                            errorIndicatorColor = Color.Transparent
                        )
                    )
                    Button(
                        onClick = onSubmit,
                        enabled = !busy && state.input.text.isNotBlank(),
                        modifier = Modifier.padding(start = 8.dp),
                        shape = MaterialTheme.shapes.extraLarge,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    ) {
                        Text(
                            when {
                                state.uploading -> "上传中"
                                state.loading -> "发送中"
                                else -> "发送"
                            }
                        )
                    }
                }
            ) { measurables, constraints ->
                val textFieldMeasurable = measurables[0]
                val buttonMeasurable = measurables[1]
                val buttonWidth = buttonMeasurable
                    .maxIntrinsicWidth(constraints.maxHeight)
                    .coerceAtMost(constraints.maxWidth)
                val textFieldWidth = if (constraints.hasBoundedWidth) {
                    (constraints.maxWidth - buttonWidth).coerceAtLeast(0)
                } else {
                    constraints.maxWidth
                }
                val textFieldPlaceable = textFieldMeasurable.measure(
                    constraints.copy(
                        minWidth = if (constraints.hasBoundedWidth) textFieldWidth else 0,
                        maxWidth = textFieldWidth,
                        minHeight = 0
                    )
                )
                val buttonPlaceable = buttonMeasurable.measure(
                    Constraints.fixed(
                        width = buttonWidth,
                        height = textFieldPlaceable.height
                    )
                )
                val totalWidth = (textFieldPlaceable.width + buttonPlaceable.width)
                    .coerceIn(constraints.minWidth, constraints.maxWidth)
                val totalHeight = textFieldPlaceable.height
                    .coerceIn(constraints.minHeight, constraints.maxHeight)
                layout(totalWidth, totalHeight) {
                    textFieldPlaceable.placeRelative(0, 0)
                    buttonPlaceable.placeRelative(textFieldPlaceable.width, 0)
                }
            }
            if (showEmotePanel) {
                val packages by emotePackages.collectAsStateWithLifecycle()
                EmotePickerPanel(
                    packages = packages,
                    onEmoteClick = { emote -> onValueChange(state.input.insertEmote(emote.text)) }
                )
            }
        }
    }
}

@Composable
private fun StaticPreviewImage(
    uri: Uri,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val preview by produceState<ImageBitmap?>(initialValue = null, context, uri) {
        value = withContext(Dispatchers.IO) {
            loadStaticPreview(context, uri)
        }
    }
    if (preview != null) {
        Image(
            bitmap = preview!!,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            modifier = modifier
                .height(72.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "图片",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun loadStaticPreview(
    context: Context,
    uri: Uri
): ImageBitmap? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
            var sample = 1
            while (info.size.width / sample > PREVIEW_SIZE_PX || info.size.height / sample > PREVIEW_SIZE_PX) {
                sample = sample shl 1
            }
            decoder.setTargetSampleSize(sample)
        }.asImageBitmap()
    } else {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        } ?: return null
        var sample = 1
        while (boundsOpts.outWidth / sample > PREVIEW_SIZE_PX || boundsOpts.outHeight / sample > PREVIEW_SIZE_PX) {
            sample = sample shl 1
        }
        val bitmapOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bitmapOpts)?.asImageBitmap()
        }
    }
}

private const val PREVIEW_SIZE_PX = 144
