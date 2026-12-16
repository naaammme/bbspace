package com.naaammme.bbspace.feature.im.conversation

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.designsystem.component.EmotePickerPanel
import com.naaammme.bbspace.core.designsystem.component.EmoteToggleButton
import com.naaammme.bbspace.core.designsystem.component.insertEmote
import com.naaammme.bbspace.core.model.EmotePackage

@Composable
internal fun ImConversationComposer(
    emotePackages: List<EmotePackage>,
    errorMessage: String?,
    onClearError: () -> Unit,
    onSend: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    var showEmotePanel by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    var textValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(""))
    }
    var localError by remember { mutableStateOf<String?>(null) }
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    LaunchedEffect(ime, density) {
        var imeWasVisible = false
        snapshotFlow { ime.getBottom(density) > 0 }.collect { imeVisible ->
            if (imeWasVisible && !imeVisible && isFocused) {
                focusManager.clearFocus(force = true)
            }
            imeWasVisible = imeVisible
        }
    }
    BackHandler(enabled = showEmotePanel) {
        showEmotePanel = false
    }
    val onSubmit: () -> Unit = {
        val trimmed = textValue.text.trimEnd()
        if (trimmed.isEmpty()) {
            localError = "消息不能为空"
        } else {
            onSend(trimmed)
            textValue = TextFieldValue("")
            localError = null
            showEmotePanel = false
            focusManager.clearFocus(force = true)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val displayError = localError ?: errorMessage
        if (!displayError.isNullOrBlank()) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Text(
                    text = displayError,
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BasicTextField(
                            value = textValue,
                            onValueChange = { updated ->
                                textValue = updated
                                localError = null
                                if (errorMessage != null) onClearError()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)
                                .focusRequester(focusRequester)
                                .onFocusChanged {
                                    isFocused = it.isFocused
                                    if (it.isFocused) showEmotePanel = false
                                },
                            singleLine = true,
                            minLines = 1,
                            maxLines = 1,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(onSend = { onSubmit() }),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            decorationBox = { innerTextField ->
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (textValue.text.isEmpty()) {
                                        Text(
                                            text = "发消息",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    innerTextField()
                                }
                            }
                        )
                        EmoteToggleButton(
                            visible = showEmotePanel,
                            onVisibleChange = { showEmotePanel = it },
                            focusRequester = focusRequester
                        )
                    }
                }
                IconButton(onClick = onSubmit) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "发送消息",
                        tint = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
        if (showEmotePanel) {
            EmotePickerPanel(
                packages = emotePackages,
                onEmoteClick = { emote ->
                    textValue = textValue.insertEmote(emote.text)
                    localError = null
                    if (errorMessage != null) onClearError()
                }
            )
        }
    }
}
