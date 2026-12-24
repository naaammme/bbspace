package com.naaammme.bbspace.feature.live.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.core.model.LivePlaybackViewState
import com.naaammme.bbspace.core.model.LiveRoomMessage
import com.naaammme.bbspace.core.model.LiveRoomSessionState
import com.naaammme.bbspace.feature.live.toUiMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private const val MAX_UNREAD_BADGE = 999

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
        key(roomId) {
            LiveDetailMessageList(
                roomId = roomId,
                playbackState = playbackState,
                roomSessionState = roomSessionState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            )
        }

        key(roomId) {
            LiveDanmakuInputBar(
                enabled = roomId > 0L,
                onSendDanmaku = onSendDanmaku
            )
        }
    }
}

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
private fun LiveDanmakuBubble(message: LiveRoomMessage) {
    val medalColor = MaterialTheme.colorScheme.tertiary
    val nameColor = MaterialTheme.colorScheme.primary
    val contentColor = MaterialTheme.colorScheme.onSurface
    val medalFontSize = MaterialTheme.typography.labelSmall.fontSize
    val styledText = remember(
        message,
        medalColor,
        nameColor,
        contentColor,
        medalFontSize
    ) {
        val userName = message.user?.name?.takeIf(String::isNotBlank) ?: "匿名用户"
        val medal = message.medal
        buildAnnotatedString {
            if (medal != null) {
                withStyle(
                    SpanStyle(
                        color = medalColor,
                        fontSize = medalFontSize,
                        fontWeight = FontWeight.Medium
                    )
                ) {
                    append("[${medal.name} ${medal.level}] ")
                }
            }
            withStyle(
                SpanStyle(
                    color = nameColor,
                    fontWeight = FontWeight.Medium
                )
            ) {
                append(userName)
                append("：")
            }
            withStyle(SpanStyle(color = contentColor)) {
                append(message.content)
            }
        }
    }
    Box(
        modifier = Modifier
            .background(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.large
            )
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = styledText,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun LiveUnreadBadge(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (count <= 0) return
    Box(
        modifier = modifier
            .padding(bottom = 4.dp)
            .clip(MaterialTheme.shapes.extraLarge)
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = if (count >= MAX_UNREAD_BADGE) "999+ 条新弹幕" else "$count 条新弹幕",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer
        )
    }
}

@Composable
private fun LiveDetailMessageList(
    roomId: Long,
    playbackState: LivePlaybackViewState,
    roomSessionState: StateFlow<LiveRoomSessionState>,
    modifier: Modifier = Modifier
) {
    val roomSession by roomSessionState.collectAsStateWithLifecycle()
    val fromRoom = roomSession.roomId == roomId
    val messages = if (fromRoom) roomSession.messages else emptyList()
    val lastError = if (fromRoom) roomSession.lastError else null
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val atBottom by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
    val latestId = messages.lastOrNull()?.localId ?: 0L
    var lastSeenId by remember { mutableLongStateOf(0L) }
    LaunchedEffect(atBottom, latestId) {
        if (atBottom || latestId < lastSeenId) lastSeenId = latestId
    }
    val unreadCount = if (atBottom) 0 else messages.count { it.localId > lastSeenId }

    val errorMessages = remember(
        playbackState.error,
        playbackState.playerError,
        lastError
    ) {
        listOfNotNull(
            playbackState.error?.toUiMessage(),
            playbackState.playerError?.takeIf(String::isNotBlank),
            lastError?.takeIf(String::isNotBlank)
        )
    }

    Box(modifier = modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)
        ) {
            item(key = "bottom_anchor", contentType = "anchor") {
                Box(modifier = Modifier)
            }

            if (messages.isEmpty() && playbackState.playbackSource != null && playbackState.error == null) {
                item(key = "empty_msg", contentType = "state") {
                    StateMessageCard(text = "暂时还没有收到弹幕")
                }
            } else if (messages.isNotEmpty()) {
                items(
                    items = messages.asReversed(),
                    key = { it.localId },
                    contentType = { "live_message" }
                ) { message ->
                    LiveDanmakuBubble(message = message)
                }
            }

            if (errorMessages.isNotEmpty()) {
                item(key = "errors", contentType = "errors") {
                    LiveErrorSection(errorMessages)
                }
            }
        }

        LiveUnreadBadge(
            count = unreadCount,
            onClick = { scope.launch { listState.scrollToItem(0) } },
            modifier = Modifier.align(Alignment.BottomStart)
        )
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
