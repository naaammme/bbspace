package com.naaammme.bbspace.feature.comment.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.designsystem.component.AvatarImage
import com.naaammme.bbspace.core.designsystem.component.BiliRichText
import com.naaammme.bbspace.core.designsystem.component.PreviewImage
import com.naaammme.bbspace.core.designsystem.component.PreviewImageGrid
import com.naaammme.bbspace.core.designsystem.component.copyTextOnLongPress
import com.naaammme.bbspace.core.designsystem.icon.AppIcons
import com.naaammme.bbspace.core.model.CommentReply
import com.naaammme.bbspace.core.model.CommentUser
import com.naaammme.bbspace.core.model.RichTextTarget
import com.naaammme.bbspace.core.model.resolveRichText

val LocalCommentVideoSeek = compositionLocalOf<((Long) -> Unit)?> { null }

internal sealed interface CommentReplyAction {
    data class Check(val rpid: Long) : CommentReplyAction
    data class Translate(val rpid: Long) : CommentReplyAction
    data class Delete(val reply: CommentReply) : CommentReplyAction
    data class ToggleLike(val reply: CommentReply) : CommentReplyAction
    data class Reply(val reply: CommentReply) : CommentReplyAction
    data class OpenReplies(val reply: CommentReply) : CommentReplyAction
    data class OpenDialog(val reply: CommentReply) : CommentReplyAction
    data class OpenUser(val user: CommentUser) : CommentReplyAction
    data class OpenWeb(val url: String) : CommentReplyAction
    data class OpenOriginalContent(val reply: CommentReply) : CommentReplyAction
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CommentCard(
    reply: CommentReply,
    currentMid: Long,
    upMid: Long,
    isBusy: Boolean,
    onAction: (CommentReplyAction) -> Unit
) {
    val hasReplies = reply.replyCount > 0L
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column {
            ReplyBody(
                reply = reply,
                currentMid = currentMid,
                upMid = upMid,
                isBusy = isBusy,
                onAction = onAction,
                modifier = Modifier.padding(
                    start = 16.dp,
                    top = 16.dp,
                    end = 16.dp,
                    bottom = if (hasReplies) 8.dp else 16.dp
                )
            )

            if (hasReplies) {
                Surface(
                    onClick = { onAction(CommentReplyAction.OpenReplies(reply)) },
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        reply.subReplies.forEach { sub ->
                            SubReplyPreviewLine(sub)
                        }
                        Text(
                            text = reply.replyEntryText
                                ?.takeIf(String::isNotBlank)
                                ?: "查看 ${reply.replyCount} 条回复",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubReplyPreviewLine(reply: CommentReply) {
    val nameColor = MaterialTheme.colorScheme.primary
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val preview = remember(reply, nameColor, textColor) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = nameColor)) {
                append(reply.user.name)
            }
            withStyle(SpanStyle(color = textColor)) {
                append("：")
                append(reply.content.text.replace('\n', ' '))
            }
        }
    }
    Text(
        text = preview,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThreadReplyCard(
    reply: CommentReply,
    currentMid: Long,
    upMid: Long,
    isBusy: Boolean,
    onAction: (CommentReplyAction) -> Unit,
    modifier: Modifier = Modifier,
    canLike: Boolean = true,
    showViewDialog: Boolean = false
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = MaterialTheme.shapes.large,
        modifier = modifier.fillMaxWidth()
    ) {
        ReplyBody(
            reply = reply,
            currentMid = currentMid,
            upMid = upMid,
            isBusy = isBusy,
            canLike = canLike,
            showViewDialog = showViewDialog,
            onAction = onAction,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReplyBody(
    reply: CommentReply,
    currentMid: Long,
    upMid: Long,
    isBusy: Boolean,
    onAction: (CommentReplyAction) -> Unit,
    modifier: Modifier = Modifier,
    canLike: Boolean = true,
    showViewDialog: Boolean = false
) {
    val previewImages = remember(reply.pictures) {
        reply.pictures.map { picture ->
            PreviewImage(
                url = picture.url,
                width = picture.width,
                height = picture.height
            )
        }
    }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Surface(
            onClick = { onAction(CommentReplyAction.OpenUser(reply.user)) },
            modifier = Modifier.size(44.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface
        ) {
            AvatarImage(
                url = reply.user.face,
                contentDescription = reply.user.name,
                modifier = Modifier.fillMaxSize(),
                fallbackContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                fallbackContent = {
                    Text(
                        text = reply.user.name.take(1).ifBlank { "?" },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        modifier = Modifier.clickable {
                            onAction(CommentReplyAction.OpenUser(reply.user))
                        },
                        text = reply.user.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        reply.user.level?.let { level ->
                            MiniChip("Lv.$level")
                        }
                        if (upMid > 0L && reply.user.mid == upMid) {
                            MiniChip(
                                text = "UP",
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        reply.user.vipLabel?.takeIf(String::isNotBlank)?.let { vip ->
                            MiniChip(vip)
                        }
                        reply.user.medal?.let { medal ->
                            MiniChip(
                                if (medal.level > 0) {
                                    "${medal.name} ${medal.level}"
                                } else {
                                    medal.name
                                }
                            )
                        }
                    }
                }
                reply.topLabel?.let { label ->
                    MiniChip(label)
                }
            }

            ReplyMessage(
                reply = reply,
                onAction = onAction,
                showViewDialog = showViewDialog
            )

            if (previewImages.isNotEmpty()) {
                PreviewImageGrid(
                    images = previewImages
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val isSelf = currentMid > 0L && reply.user.mid == currentMid
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = reply.timeText.ifBlank { "刚刚" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    reply.locationText.takeIf(String::isNotBlank)?.let { location ->
                        Text(
                            text = location,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val likeColor = with(MaterialTheme.colorScheme) {
                        if (reply.isLiked) primary else onSurfaceVariant
                    }
                    Row(
                        modifier = Modifier
                            .clickable(
                                enabled = canLike && !isBusy,
                                onClickLabel = if (reply.isLiked) "取消点赞" else "点赞",
                                role = Role.Button,
                                onClick = { onAction(CommentReplyAction.ToggleLike(reply)) }
                            )
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (reply.isLiked) AppIcons.ThumbUpFilled else AppIcons.ThumbUpOutline,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = likeColor
                        )
                        Text(
                            text = reply.likeCount.toString(),
                            style = MaterialTheme.typography.bodySmall,
                            color = likeColor
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(onClick = { onAction(CommentReplyAction.Reply(reply)) }) {
                    Text("回复")
                }
                ReplyMenuButton(
                    busy = isBusy,
                    showCheck = isSelf,
                    canDelete = isSelf,
                    onCheck = { onAction(CommentReplyAction.Check(reply.rpid)) },
                    onTranslate = { onAction(CommentReplyAction.Translate(reply.rpid)) },
                    onDelete = { onAction(CommentReplyAction.Delete(reply)) }
                )
            }
        }
    }
}

@Composable
private fun ReplyMessage(
    reply: CommentReply,
    onAction: (CommentReplyAction) -> Unit,
    showViewDialog: Boolean = false
) {
    val hasMessage = reply.content.text.isNotBlank()
    val translated = reply.translatedMessage?.takeIf(String::isNotBlank)
    val canOpenDialog = showViewDialog && reply.canViewDialog
    if (reply.parentUser == null && !canOpenDialog && !hasMessage && translated == null) return
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (reply.parentUser != null || canOpenDialog) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                reply.parentUser?.let { user ->
                    val accentColor = MaterialTheme.colorScheme.primary
                    val currentOnAction by rememberUpdatedState(onAction)
                    val replyHeaderText = remember(user, accentColor) {
                        buildAnnotatedString {
                            append("回复 ")
                            val mention = "@${user.name}"
                            val mentionStyle = SpanStyle(color = accentColor, textDecoration = TextDecoration.None)
                            if (user.mid > 0L) {
                                withLink(
                                    LinkAnnotation.Clickable(user.name, TextLinkStyles(style = mentionStyle)) {
                                        currentOnAction(CommentReplyAction.OpenUser(user))
                                    }
                                ) {
                                    append(mention)
                                }
                            } else {
                                withStyle(mentionStyle) {
                                    append(mention)
                                }
                            }
                        }
                    }
                    Text(
                        text = replyHeaderText,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                if (canOpenDialog) {
                    Text(
                        text = "查看对话",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable(
                                role = Role.Button,
                                onClick = { onAction(CommentReplyAction.OpenDialog(reply)) }
                            )
                            .padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                }
            }
        }
        if (hasMessage) {
            ReplyRichText(reply = reply, onAction = onAction)
        }
        translated?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ReplyRichText(
    reply: CommentReply,
    onAction: (CommentReplyAction) -> Unit
) {
    val onSeek = LocalCommentVideoSeek.current
    val content = remember(reply.content, onSeek != null) {
        if (onSeek != null) resolveRichText(reply.content, recognizeTimestamps = true)
        else reply.content
    }
    BiliRichText(
        content = content,
        modifier = Modifier.copyTextOnLongPress(content.text, "评论"),
        onLink = { target ->
            when (target) {
                is RichTextTarget.Url -> onAction(CommentReplyAction.OpenWeb(target.url))
                is RichTextTarget.User -> onAction(CommentReplyAction.OpenUser(CommentUser(target.mid, target.name)))
                is RichTextTarget.Timestamp -> onSeek?.invoke(target.positionMs)
            }
        }
    )
}

@Composable
private fun ReplyMenuButton(
    busy: Boolean,
    showCheck: Boolean,
    canDelete: Boolean,
    onCheck: () -> Unit,
    onTranslate: () -> Unit,
    onDelete: () -> Unit
) {
    var show by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    Box {
        IconButton(
            onClick = { show = true },
            enabled = !busy
        ) {
            Icon(Icons.Default.MoreVert, contentDescription = null)
        }
        DropdownMenu(
            expanded = show,
            onDismissRequest = { show = false }
        ) {
            if (showCheck) {
                DropdownMenuItem(
                    text = { Text("评论检查") },
                    onClick = {
                        show = false
                        onCheck()
                    }
                )
            }
            DropdownMenuItem(
                text = { Text("评论翻译") },
                onClick = {
                    show = false
                    onTranslate()
                }
            )
            if (canDelete) {
                DropdownMenuItem(
                    text = { Text("删除评论") },
                    onClick = {
                        show = false
                        confirmDelete = true
                    }
                )
            }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除评论") },
            text = { Text("确认删除这条评论吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                    }
                ) {
                    Text("删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun MiniChip(
    text: String,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer
) {
    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.extraLarge
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
