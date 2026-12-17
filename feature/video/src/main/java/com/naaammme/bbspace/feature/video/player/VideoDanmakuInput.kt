package com.naaammme.bbspace.feature.video.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.model.DanmakuSendOptions
import com.naaammme.bbspace.core.model.MAX_VOD_DANMAKU_LENGTH
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoDanmakuSheet(
    onSend: suspend (String, DanmakuSendOptions) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var content by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var options by remember { mutableStateOf(DanmakuSendOptions()) }
    var showStyleOptions by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun send() {
        if (sending || content.isBlank()) return
        sending = true
        error = null
        scope.launch {
            try {
                onSend(content, options)
                content = ""
                onDismiss()
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                error = exception.message ?: "发送弹幕失败"
            } finally {
                sending = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!sending) onDismiss() },
        sheetState = sheetState
    ) {
        val controlsEnabled = !sending
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextField(
                    value = content,
                    onValueChange = {
                        content = it.replace("\r", "").replace("\n", "").take(MAX_VOD_DANMAKU_LENGTH)
                        if (error != null) error = null
                    },
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.large,
                    placeholder = { Text("发送弹幕") },
                    enabled = controlsEnabled,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent
                    )
                )
                IconButton(
                    onClick = { showStyleOptions = !showStyleOptions },
                    enabled = controlsEnabled
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "弹幕样式",
                        tint = if (showStyleOptions) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                IconButton(
                    onClick = ::send,
                    enabled = controlsEnabled && content.isNotBlank()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = if (sending) "发送中" else "发送弹幕"
                    )
                }
            }
            error?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (showStyleOptions) {
                DanmakuStyleOptions(
                    options = options,
                    enabled = controlsEnabled,
                    onOptionsChange = { options = it }
                )
            }
        }
    }
}

@Composable
private fun DanmakuStyleOptions(
    options: DanmakuSendOptions,
    enabled: Boolean,
    onOptionsChange: (DanmakuSendOptions) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DANMAKU_MODES.forEach { (mode, label) ->
            FilterChip(
                selected = options.mode == mode,
                onClick = { onOptionsChange(options.copy(mode = mode)) },
                label = { Text(label) },
                enabled = enabled
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DANMAKU_COLORS.forEach { (color, label) ->
            FilterChip(
                selected = options.color == color,
                onClick = { onOptionsChange(options.copy(color = color)) },
                label = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            Modifier
                                .size(16.dp)
                                .background(Color(color or 0xFF000000.toInt()), CircleShape)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                        )
                        Text(label)
                    }
                },
                enabled = enabled
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DANMAKU_SIZES.forEach { (size, label) ->
            FilterChip(
                selected = options.fontSize == size,
                onClick = { onOptionsChange(options.copy(fontSize = size)) },
                label = { Text(label) },
                enabled = enabled
            )
        }
    }
}

private val DANMAKU_MODES = listOf(1 to "滚动", 4 to "底端", 5 to "顶端", 6 to "逆向滚动")
private val DANMAKU_COLORS = listOf(
    0xFFFFFF to "白",
    0xFF6699 to "粉",
    0xFFE600 to "黄",
    0x00A1D6 to "蓝",
    0x7ACD56 to "绿",
    0x000000 to "黑"
)
private val DANMAKU_SIZES = listOf(18 to "小", 25 to "标准")
