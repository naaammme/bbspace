package com.naaammme.bbspace.feature.bbspace

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.CollapsingTopBarScaffold
import com.naaammme.bbspace.core.model.LiveRoute
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_LIVE_DANMAKU
import com.naaammme.bbspace.core.model.PUBLISHED_RECORD_KIND_VIDEO_DANMAKU
import com.naaammme.bbspace.core.model.PublishedRecord
import com.naaammme.bbspace.core.model.SpaceRoute
import com.naaammme.bbspace.core.model.VideoTarget
import com.naaammme.bbspace.core.model.VideoTargetTool
import com.naaammme.bbspace.core.navigation.LocalContentNavigator
import com.naaammme.bbspace.feature.bbspace.footprint.CommentFootprintPane
import com.naaammme.bbspace.feature.bbspace.historyname.HistoryNamePane
import com.naaammme.bbspace.feature.bbspace.playback.PlaybackHistoryPane
import com.naaammme.bbspace.feature.bbspace.playback.PlaybackHistoryViewModel
import com.naaammme.bbspace.feature.bbspace.publishedrecord.PublishedRecordPane
import com.naaammme.bbspace.feature.bbspace.publishedrecord.PublishedRecordViewModel
import com.naaammme.bbspace.feature.comment.CommentPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BbSpaceScreen(
    onBack: () -> Unit
) {
    val navigator = LocalContentNavigator.current
    val playbackHistoryVm: PlaybackHistoryViewModel = hiltViewModel()
    val playbackHistoryState by playbackHistoryVm.uiState.collectAsStateWithLifecycle()
    val publishedRecordVm: PublishedRecordViewModel = hiltViewModel()
    val publishedRecordState by publishedRecordVm.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exportJson = rememberExportJson()
    val saveableStateHolder = rememberSaveableStateHolder()
    var backStack by rememberSaveable { mutableStateOf(listOf(BbSpacePage.HOME)) }
    var showFootprintWarning by rememberSaveable { mutableStateOf(false) }
    val page = backStack.last()
    var selectedCommentRecord by remember { mutableStateOf<PublishedRecord?>(null) }
    val pushPage: (BbSpacePage) -> Unit = remember {
        { newPage ->
            if (backStack.last() != newPage) {
                backStack = backStack + newPage
            }
        }
    }
    val openCommentDetail: (PublishedRecord) -> Unit = remember {
        { record ->
            selectedCommentRecord = record
            pushPage(BbSpacePage.COMMENT_DETAIL)
        }
    }
    val openPublishedRecordTarget: (PublishedRecord) -> Unit = remember(navigator) {
        { record ->
            record.targetId.takeIf { it > 0L }?.let { targetId ->
                when (record.kind) {
                    PUBLISHED_RECORD_KIND_VIDEO_DANMAKU -> {
                        navigator.openVideo(
                            VideoTarget.Ugc(
                                aid = targetId,
                                cid = 0L,
                                src = VideoTargetTool.default()
                            )
                        )
                    }
                    PUBLISHED_RECORD_KIND_LIVE_DANMAKU -> {
                        navigator.openLive(LiveRoute(roomId = targetId))
                    }
                }
            }
        }
    }
    val handleBack: () -> Unit = remember(onBack) {
        {
            if (backStack.last() == BbSpacePage.COMMENT_DETAIL) {
                selectedCommentRecord = null
            }
            if (backStack.size > 1) {
                backStack = backStack.dropLast(1)
            } else {
                onBack()
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        val json = context.contentResolver.openInputStream(uri)?.use { input ->
                            String(input.readBytes(), Charsets.UTF_8)
                        } ?: error("导入文件读取失败")
                        publishedRecordVm.importJson(json)
                    }
                }
                result.onSuccess { count ->
                    Toast.makeText(context, "已导入 $count 条记录", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, "导入失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    BackHandler(enabled = page != BbSpacePage.HOME) {
        handleBack()
    }

    CollapsingTopBarScaffold(
        topBar = { scrollBehavior ->
            if (page != BbSpacePage.COMMENT_DETAIL) {
                TopAppBar(
                    title = {
                        Text(
                            text = when (page) {
                                BbSpacePage.HOME -> "bb空间"
                                BbSpacePage.PLAYBACK_HISTORY -> "播放历史(${playbackHistoryState.items.size})"
                                BbSpacePage.PUBLISHED_RECORD -> "我发布的(${publishedRecordState.totalCount})"
                                BbSpacePage.COMMENT_FOOTPRINT -> "评论足迹"
                                BbSpacePage.HISTORY_NAME -> "历史昵称查询"
                                else -> ""
                            }
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = handleBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    },
                    actions = {
                        if (page == BbSpacePage.PUBLISHED_RECORD) {
                            TextButton(
                                onClick = {
                                    importLauncher.launch(arrayOf("application/json", "text/*"))
                                }
                            ) {
                                Text("导入")
                            }
                            TextButton(
                                onClick = {
                                    if (publishedRecordState.totalCount == 0) {
                                        Toast.makeText(context, "暂无发布记录", Toast.LENGTH_SHORT).show()
                                    } else {
                                        scope.launch {
                                            exportJson(
                                                "bbspace_published_records.json",
                                                publishedRecordVm.exportJson()
                                            )
                                        }
                                    }
                                },
                                enabled = !publishedRecordState.isLoading
                            ) {
                                Text("导出")
                            }
                        }
                    },
                    scrollBehavior = scrollBehavior
                )
            }
        }
    ) { padding ->
        saveableStateHolder.SaveableStateProvider(page.name) {
            when (page) {
                BbSpacePage.HOME -> {
                    BbSpaceHomePane(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        onOpenPlaybackHistory = { pushPage(BbSpacePage.PLAYBACK_HISTORY) },
                        onOpenPublishedRecord = { pushPage(BbSpacePage.PUBLISHED_RECORD) },
                        onOpenCommentFootprint = {
                            showFootprintWarning = true
                            pushPage(BbSpacePage.COMMENT_FOOTPRINT)
                        },
                        onOpenHistoryName = { pushPage(BbSpacePage.HISTORY_NAME) },
                        onOpenToy = { navigator.openWeb(TOY_URL) }
                    )
                }
                BbSpacePage.PLAYBACK_HISTORY -> {
                    PlaybackHistoryPane(
                        vm = playbackHistoryVm,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp)
                    )
                }
                BbSpacePage.PUBLISHED_RECORD -> {
                    PublishedRecordPane(
                        vm = publishedRecordVm,
                        onOpenCommentDetail = openCommentDetail,
                        onOpenTarget = openPublishedRecordTarget,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp)
                    )
                }
                BbSpacePage.COMMENT_DETAIL -> {
                    CommentPanel(
                        subject = null,
                        detailRecord = selectedCommentRecord,
                        onDismissDetail = handleBack,
                    )
                }
                BbSpacePage.COMMENT_FOOTPRINT -> {
                    CommentFootprintPane(
                        onOpenComment = openCommentDetail,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp)
                    )
                    if (showFootprintWarning) {
                        AlertDialog(
                            onDismissRequest = handleBack,
                            title = { Text("评论足迹使用提示") },
                            text = {
                                Text(
                                    "本功能通过读取回复和点赞通知还原部分评论历史，存在未知的账号风控风险。" +
                                        "通知过多时请谨慎使用，避免频繁同步。账号可能受到包括封禁在内的限制，后果由使用者自行承担。"
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = { showFootprintWarning = false }) { Text("我已了解") }
                            },
                            dismissButton = {
                                TextButton(onClick = handleBack) { Text("返回") }
                            }
                        )
                    }
                }
                BbSpacePage.HISTORY_NAME -> {
                    HistoryNamePane(
                        onOpenSpace = { uid, name ->
                            navigator.openSpace(SpaceRoute(mid = uid, name = name))
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun BbSpaceHomePane(
    modifier: Modifier = Modifier,
    onOpenPlaybackHistory: () -> Unit,
    onOpenPublishedRecord: () -> Unit,
    onOpenCommentFootprint: () -> Unit,
    onOpenHistoryName: () -> Unit,
    onOpenToy: () -> Unit
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BbSpaceEntryCard(
            title = "播放历史",
            subtitle = "查看本地播放记录",
            icon = Icons.Default.DateRange,
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenPlaybackHistory
        )
        BbSpaceEntryCard(
            title = "我发布的",
            subtitle = "查看本地发布记录",
            icon = Icons.Default.DateRange,
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenPublishedRecord
        )
        BbSpaceEntryCard(
            title = "评论足迹",
            subtitle = "查看我的评论、收到的回复和弹幕",
            icon = Icons.Default.DateRange,
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenCommentFootprint
        )
        BbSpaceEntryCard(
            title = "历史昵称查询",
            subtitle = "通过 UID 查历史昵称或昵称反查 UID",
            icon = Icons.Default.Search,
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenHistoryName
        )
        BbSpaceEntryCard(
            title = "Toy",
            subtitle = "打开哔哩哔哩 Toy",
            icon = Icons.Default.Star,
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenToy
        )
    }
}

@Composable
private fun BbSpaceEntryCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "进入",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private const val TOY_URL = "https://www.bilibili.com/toy/MToy/index.html"

private enum class BbSpacePage {
    HOME,
    PLAYBACK_HISTORY,
    PUBLISHED_RECORD,
    COMMENT_DETAIL,
    COMMENT_FOOTPRINT,
    HISTORY_NAME
}
