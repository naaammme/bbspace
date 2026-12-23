package com.naaammme.bbspace.feature.live.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.core.model.LivePlaybackViewState
import com.naaammme.bbspace.core.model.LiveRoomMessage
import com.naaammme.bbspace.core.model.LiveRoomSessionState
import com.naaammme.bbspace.feature.live.toUiMessage
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

@Composable
internal fun LiveDetailPane(
    roomId: Long,
    playbackState: LivePlaybackViewState,
    roomSessionState: StateFlow<LiveRoomSessionState>,
    onSendDanmaku: suspend (String) -> Unit,
    modifier: Modifier = Modifier,
    horizontalPad: Dp = 16.dp
) {
    Column(
        modifier = modifier
            .navigationBarsPadding()
            .imePadding()
            .padding(start = horizontalPad, end = horizontalPad, top = 12.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LiveDetailMessageList(
            playbackState = playbackState,
            roomSessionState = roomSessionState,
            modifier = Modifier.weight(1f)
        )

        key(roomId) {
            LiveDanmakuInputBar(
                enabled = roomId > 0L,
                onSendDanmaku = onSendDanmaku
            )
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.liveMessageItems(
    messages: List<LiveRoomMessage>,
    timeFmt: DateFormat
) {
    items(
        items = messages,
        key = { it.msgId ?: "live_msg_${it.localId}" },
        contentType = { "live_message" }
    ) { msg ->
        val timeText = remember(msg.sendTimeMs) {
            if (msg.sendTimeMs <= 0L) {
                "--:--"
            } else {
                timeFmt.format(Date(msg.sendTimeMs))
            }
        }
        LiveMessageCard(
            message = msg,
            timeText = timeText
        )
    }
}

private const val AUTO_SCROLL_COALESCE_MS = 80L

@Composable
private fun LiveErrorSection(errors: List<String>) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        errors.forEach { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun LiveMessageCard(
    message: LiveRoomMessage,
    timeText: String
) {
    val user = message.user
    val headText = remember(
        user?.name,
        message.medal?.name,
        message.medal?.level
    ) {
        listOfNotNull(
            user?.name?.takeIf(String::isNotBlank),
            message.medal?.let { "${it.name} ${it.level}" }
        ).joinToString(" · ").ifBlank { "匿名用户" }
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = MaterialTheme.shapes.medium
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = headText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = timeText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = message.content,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun LiveDetailMessageList(
    playbackState: LivePlaybackViewState,
    roomSessionState: StateFlow<LiveRoomSessionState>,
    modifier: Modifier = Modifier
) {
    val roomSession by roomSessionState.collectAsStateWithLifecycle()
    val timeFmt = remember {
        DateFormat.getTimeInstance(DateFormat.SHORT)
    }
    val listState = rememberLazyListState()
    val messages = roomSession.messages
    val errorMessages = remember(
        playbackState.error,
        playbackState.playerError,
        roomSession.lastError
    ) {
        listOfNotNull(
            playbackState.error?.toUiMessage(),
            playbackState.playerError?.takeIf(String::isNotBlank),
            roomSession.lastError?.takeIf(String::isNotBlank)
        )
    }
    var followNew by remember { mutableStateOf(true) }
    val currentMessages by rememberUpdatedState(messages)

    LaunchedEffect(listState) {
        snapshotFlow { currentMessages.lastOrNull()?.localId }
            .conflate()
            .collect { id ->
                if (id != null && followNew) {
                    delay(AUTO_SCROLL_COALESCE_MS)
                    if (!followNew || listState.isScrollInProgress) return@collect
                    val total = listState.layoutInfo.totalItemsCount
                    if (total > 0) {
                        listState.scrollToItem(total - 1)
                    }
                }
            }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .collect { scrolling ->
                if (!scrolling) {
                    val layout = listState.layoutInfo
                    val lastVisibleIdx = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
                    followNew = lastVisibleIdx >= layout.totalItemsCount - 1
                }
            }
    }

    LazyColumn(
        state = listState,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (errorMessages.isNotEmpty()) {
            item("errors") {
                LiveErrorSection(errorMessages)
            }
        }

        if (messages.isEmpty() && playbackState.playbackSource != null && playbackState.error == null) {
            item("empty_msg") {
                StateMessageCard(text = "暂时还没有收到弹幕")
            }
        } else if (messages.isNotEmpty()) {
            liveMessageItems(
                messages = messages,
                timeFmt = timeFmt
            )
        }
    }
}

@Composable
private fun LiveDanmakuInputBar(
    enabled: Boolean,
    onSendDanmaku: suspend (String) -> Unit
) {
    val maxLen = 40
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val ime = WindowInsets.ime
    var input by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(ime, density) {
        var imeWasVisible = false
        snapshotFlow { ime.getBottom(density) > 0 }.collect { imeVisible ->
            if (imeWasVisible && !imeVisible) {
                focusManager.clearFocus(force = true)
            }
            imeWasVisible = imeVisible
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
    }

    fun send() {
        val draft = input.trim()
        if (!enabled || sending || draft.isEmpty()) return
        scope.launch {
            sending = true
            error = null
            try {
                onSendDanmaku(draft)
                input = ""
                focusManager.clearFocus(force = true)
                keyboard?.hide()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: "发送弹幕失败"
            } finally {
                sending = false
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        error?.takeIf(String::isNotBlank)?.let { err ->
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.tertiaryContainer
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surface
                ) {
                    BasicTextField(
                        value = input,
                        onValueChange = {
                            input = it.take(maxLen)
                            if (error != null) {
                                error = null
                            }
                        },
                        enabled = enabled,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send() }),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        decorationBox = { innerTextField ->
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (input.isEmpty()) {
                                    Text(
                                        text = "发个弹幕",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                innerTextField()
                            }
                        }
                    )
                }
                IconButton(
                    onClick = ::send,
                    enabled = enabled && !sending && input.isNotBlank(),
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = if (sending) "发送中" else "发送弹幕"
                    )
                }
            }
        }
    }
}
