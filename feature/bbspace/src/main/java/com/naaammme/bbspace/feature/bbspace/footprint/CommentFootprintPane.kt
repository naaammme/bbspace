package com.naaammme.bbspace.feature.bbspace.footprint

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.FilledTabRow
import com.naaammme.bbspace.core.model.MsgFeedTab
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_COMMENT
import com.naaammme.bbspace.core.model.PublishedRecord
import com.naaammme.bbspace.core.model.PublishedRecordKeyTool

private const val PAGE_SIZE = 50
private val footprintTabs = listOf("我的评论", "谁回复了我", "我的弹幕")

@Composable
internal fun CommentFootprintPane(
    onOpenComment: (PublishedRecord) -> Unit,
    modifier: Modifier = Modifier,
    vm: CommentFootprintViewModel = hiltViewModel(),
) {
    val mid by vm.currentMid.collectAsStateWithLifecycle()
    val savedCheckpoint by vm.checkpoint.collectAsStateWithLifecycle()
    val syncState by vm.syncState.collectAsStateWithLifecycle()
    var selectedTab by rememberSaveable(mid) { mutableIntStateOf(0) }
    val tab = selectedTab.takeIf { it in footprintTabs.indices } ?: 0
    var selectedSender by rememberSaveable(mid) { mutableStateOf<Long?>(null) }
    val saveableState = rememberSaveableStateHolder()
    val isSyncing = syncState.mid == mid && syncState.isSyncing
    val isImporting = syncState.isImporting
    val checkpoint = savedCheckpoint?.takeIf { it.ownerMid == mid && it.tab.isNotEmpty() }
    val status = when {
        isSyncing && syncState.tab == MsgFeedTab.COMMENTS -> "正在同步回复通知"
        isSyncing -> "正在同步点赞通知"
        syncState.mid == mid && syncState.message != null -> syncState.message.orEmpty()
        checkpoint != null -> "有未完成的同步"
        else -> "仅统计当前账号已同步的通知"
    }
    val replyPages = if (syncState.mid == mid) syncState.replyPages else checkpoint?.replyPages ?: 0
    val likePages = if (syncState.mid == mid) syncState.likePages else checkpoint?.likePages ?: 0

    BackHandler(enabled = tab == 1 && selectedSender != null) { selectedSender = null }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (mid <= 0L) {
            FootprintMeta("登录后查看自己的评论足迹")
            return@Column
        }
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (isSyncing || replyPages + likePages > 0) {
                    "$status\n已同步：回复 $replyPages 页 · 点赞 $likePages 页"
                } else status,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall
            )
            if (!isSyncing && !isImporting) {
                TextButton(onClick = { vm.importToPublished() }) { Text("导入至我发布的页面") }
            }
            TextButton(
                onClick = { if (isSyncing) vm.stopSync() else vm.sync() },
                enabled = !isImporting
            ) {
                Text(if (isSyncing) "暂停" else if (checkpoint != null) "继续同步" else "同步通知")
            }
        }
        if (isSyncing || isImporting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

        FilledTabRow(tabs = footprintTabs, selectedIndex = tab, onSelect = { selectedTab = it })
        val sender = selectedSender.takeIf { tab == 1 }
        val section = when (tab) {
            1 -> sender?.let { FootprintSection.Replies(it) } ?: FootprintSection.Responders
            2 -> FootprintSection.Danmaku
            else -> FootprintSection.Comments
        }
        saveableState.SaveableStateProvider("$mid:$tab:${sender ?: 0L}") {
            val scroll = rememberLazyListState()
            var limit by rememberSaveable { mutableIntStateOf(PAGE_SIZE) }
            val rowsFlow = remember(mid, section, limit) { vm.observeRows(mid, section, limit + 1) }
            val rows by rowsFlow.collectAsStateWithLifecycle(initialValue = null)
            val page = rows ?: return@SaveableStateProvider
            LazyColumn(state = scroll, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (page.isEmpty()) item { FootprintMeta("暂无记录") }
                items(count = minOf(page.size, limit), key = { page[it].key }) { index ->
                    when (val row = page[index]) {
                        is FootprintCommentRow -> FootprintCard(
                            onClick = row.comment.openAction(
                                onOpenComment
                            )
                        ) {
                            Text(row.comment.content.ifBlank { "通知没有提供评论正文" })
                            val time = if (row.comment.notificationTime > 0L) {
                                "最近通知 ${formatFootprintTime(row.comment.notificationTime)}"
                            } else "时间未知"
                            FootprintMeta("$time · 收到 ${row.replyCount} 条回复")
                        }

                        is FootprintResponder -> FootprintCard(onClick = {
                            selectedSender = row.mid
                        }) {
                            Text(row.name.ifBlank { "UID ${row.mid}" })
                            FootprintMeta("UID ${row.mid} · ${row.replyCount} 条回复")
                        }

                        is FootprintDanmaku -> FootprintCard(onClick = null) {
                            Text(row.content)
                            FootprintMeta(formatFootprintTime(row.notificationTime))
                        }

                        is FootprintReplyRow -> FootprintCard(
                            onClick = row.comment.openAction(
                                onOpenComment,
                                row.reply
                            )
                        ) {
                            Text(row.reply.content.ifBlank { "通知没有提供回复正文" })
                            row.comment.content.takeIf(String::isNotBlank)?.let { content ->
                                Text(
                                    text = "我的评论：$content",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            FootprintMeta(formatFootprintTime(row.reply.notificationTime))
                        }
                    }
                }
                if (!isSyncing && page.size > limit) item {
                    LaunchedEffect(limit) { limit += PAGE_SIZE }
                }
            }
        }
    }
}

private val FootprintRow.key: Any
    get() = when (this) {
        is FootprintCommentRow -> comment.commentId
        is FootprintResponder -> mid
        is FootprintReplyRow -> reply.replyId
        is FootprintDanmaku -> danmakuId
    }

@Composable
private fun FootprintCard(
    onClick: (() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    val body: @Composable ColumnScope.() -> Unit = {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content
        )
    }
    if (onClick == null) {
        Card(modifier = Modifier.fillMaxWidth(), content = body)
    } else {
        Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), content = body)
    }
}

@Composable
private fun FootprintMeta(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun formatFootprintTime(seconds: Long): String =
    if (seconds > 0L) DateFormat.format("yyyy-MM-dd HH:mm", seconds * 1000L)
        .toString() else "时间未知"

private fun FootprintComment.openAction(
    open: (PublishedRecord) -> Unit,
    reply: FootprintReply? = null,
): (() -> Unit)? {
    if (subjectId <= 0L || subjectType <= 0L) return null
    return {
        open(
            PublishedRecord(
                key = if (reply == null) PublishedRecordKeyTool.comment(commentId) else "footprint-reply:${reply.replyId}",
                kind = PUBLISHED_RECORD_KIND_COMMENT,
                itemId = reply?.replyId ?: commentId,
                targetId = subjectId,
                targetType = subjectType,
                senderMid = reply?.senderMid ?: ownerMid,
                senderName = reply?.senderName ?: "我",
                senderAvatar = "",
                content = reply?.content ?: content,
                ctime = 0L,
                rootId = if (reply == null || rootId > 0L) rootId else commentId,
                parentId = if (reply == null) 0L else commentId
            )
        )
    }
}
