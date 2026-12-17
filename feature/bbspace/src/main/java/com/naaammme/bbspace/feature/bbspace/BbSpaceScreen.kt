package com.naaammme.bbspace.feature.bbspace

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.CapsuleGroup
import com.naaammme.bbspace.core.designsystem.component.CapsuleListItem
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
import com.naaammme.bbspace.feature.bbspace.note.SpaceNoteManagePane
import com.naaammme.bbspace.feature.bbspace.note.SpaceNoteManageViewModel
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
                                cid = record.targetType,
                                src = VideoTargetTool.default()
                            ),
                            seekToMs = record.progressMs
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

    BackHandler(enabled = page != BbSpacePage.HOME) {
        handleBack()
    }

    CollapsingTopBarScaffold(
        topBar = { scrollBehavior ->
            if (page != BbSpacePage.COMMENT_DETAIL) {
                TopAppBar(
                    title = {
                        val title = when (page) {
                            BbSpacePage.HOME -> "bb空间"
                            BbSpacePage.SPACE_NOTE -> {
                                val state by hiltViewModel<SpaceNoteManageViewModel>()
                                    .uiState.collectAsStateWithLifecycle()
                                "UP主备注(${state.totalCount})"
                            }
                            BbSpacePage.PUBLISHED_RECORD -> {
                                val state by hiltViewModel<PublishedRecordViewModel>()
                                    .uiState.collectAsStateWithLifecycle()
                                "我发布的(${state.totalCount})"
                            }
                            BbSpacePage.COMMENT_FOOTPRINT -> "评论足迹"
                            BbSpacePage.HISTORY_NAME -> "历史昵称查询"
                            else -> ""
                        }
                        Text(text = title)
                    },
                    navigationIcon = {
                        IconButton(onClick = handleBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    },
                    actions = {
                        when (page) {
                            BbSpacePage.SPACE_NOTE -> {
                                val vm: SpaceNoteManageViewModel = hiltViewModel()
                                val state by vm.uiState.collectAsStateWithLifecycle()
                                JsonImportExportActions(
                                    exportFileName = "bbspace_space_notes.json",
                                    emptyExportMessage = "暂无 UP 主备注",
                                    hasData = state.totalCount > 0,
                                    onExportJson = vm::exportJson,
                                    onImportJson = vm::importJson,
                                    importSuccessMessage = { count -> "已导入 $count 条备注" },
                                    importErrorMessage = "导入失败: 格式错误或读取异常"
                                )
                            }
                            BbSpacePage.PUBLISHED_RECORD -> {
                                val vm: PublishedRecordViewModel = hiltViewModel()
                                val state by vm.uiState.collectAsStateWithLifecycle()
                                JsonImportExportActions(
                                    exportFileName = "bbspace_published_records.json",
                                    emptyExportMessage = "暂无发布记录",
                                    hasData = state.totalCount > 0,
                                    exportEnabled = !state.isLoading,
                                    onExportJson = vm::exportJson,
                                    onImportJson = vm::importJson,
                                    importSuccessMessage = { count -> "已导入 $count 条记录" },
                                    importErrorMessage = "导入失败"
                                )
                            }
                            else -> Unit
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
                        onOpenSpaceNote = { pushPage(BbSpacePage.SPACE_NOTE) },
                        onOpenPublishedRecord = { pushPage(BbSpacePage.PUBLISHED_RECORD) },
                        onOpenCommentFootprint = {
                            showFootprintWarning = true
                            pushPage(BbSpacePage.COMMENT_FOOTPRINT)
                        },
                        onOpenHistoryName = { pushPage(BbSpacePage.HISTORY_NAME) },
                        onOpenToy = { navigator.openWeb(TOY_URL) }
                    )
                }
                BbSpacePage.SPACE_NOTE -> {
                    SpaceNoteManagePane(
                        onOpenSpace = { uid, name ->
                            navigator.openSpace(SpaceRoute(mid = uid, name = name))
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp)
                    )
                }
                BbSpacePage.PUBLISHED_RECORD -> {
                    PublishedRecordPane(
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

private data class BbSpaceHomeItem(
    val icon: ImageVector,
    val title: String,
    val subtitle: String,
    val onClick: () -> Unit
)

@Composable
private fun BbSpaceHomePane(
    modifier: Modifier = Modifier,
    onOpenSpaceNote: () -> Unit,
    onOpenPublishedRecord: () -> Unit,
    onOpenCommentFootprint: () -> Unit,
    onOpenHistoryName: () -> Unit,
    onOpenToy: () -> Unit
) {
    val items = remember(
        onOpenSpaceNote,
        onOpenPublishedRecord,
        onOpenCommentFootprint,
        onOpenHistoryName,
        onOpenToy
    ) {
        listOf(
            BbSpaceHomeItem(
                icon = Icons.Default.Person,
                title = "UP主备注",
                subtitle = "管理已备注的 UP 主",
                onClick = onOpenSpaceNote
            ),
            BbSpaceHomeItem(
                icon = Icons.Default.Edit,
                title = "我发布的",
                subtitle = "查看本地发布记录",
                onClick = onOpenPublishedRecord
            ),
            BbSpaceHomeItem(
                icon = Icons.Default.Notifications,
                title = "评论足迹",
                subtitle = "查看我的评论、收到的回复和弹幕",
                onClick = onOpenCommentFootprint
            ),
            BbSpaceHomeItem(
                icon = Icons.Default.Search,
                title = "历史昵称查询",
                subtitle = "通过 UID 查历史昵称或昵称反查 UID",
                onClick = onOpenHistoryName
            ),
            BbSpaceHomeItem(
                icon = Icons.Default.Star,
                title = "Toy",
                subtitle = "打开哔哩哔哩 Toy",
                onClick = onOpenToy
            )
        )
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        CapsuleGroup(
            items = items,
            modifier = Modifier.fillMaxWidth()
        ) { item, _, shape ->
            CapsuleListItem(
                modifier = Modifier.semantics { onClick(label = "进入", action = null) },
                title = item.title,
                subtitle = item.subtitle,
                shape = shape,
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                leadingContent = {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                },
                onClick = item.onClick
            )
        }
    }
}

private const val TOY_URL = "https://www.bilibili.com/toy/MToy/index.html"

@Composable
private fun JsonImportExportActions(
    exportFileName: String,
    emptyExportMessage: String,
    hasData: Boolean,
    exportEnabled: Boolean = true,
    onExportJson: suspend () -> String,
    onImportJson: suspend (String) -> Int,
    importSuccessMessage: (Int) -> String,
    importErrorMessage: String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exportJson = rememberExportJson()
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
                        onImportJson(json)
                    }
                }
                result.onSuccess { count ->
                    Toast.makeText(context, importSuccessMessage(count), Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, importErrorMessage, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    TextButton(
        onClick = {
            importLauncher.launch(arrayOf("application/json", "text/*"))
        }
    ) {
        Text("导入")
    }
    TextButton(
        onClick = {
            if (!hasData) {
                Toast.makeText(context, emptyExportMessage, Toast.LENGTH_SHORT).show()
            } else {
                scope.launch {
                    exportJson(exportFileName, onExportJson())
                }
            }
        },
        enabled = exportEnabled
    ) {
        Text("导出")
    }
}

private enum class BbSpacePage {
    HOME,
    SPACE_NOTE,
    PUBLISHED_RECORD,
    COMMENT_DETAIL,
    COMMENT_FOOTPRINT,
    HISTORY_NAME
}
