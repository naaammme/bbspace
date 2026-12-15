package com.naaammme.bbspace.feature.dynamic.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.AvatarImage
import com.naaammme.bbspace.core.designsystem.component.BiliRichText
import com.naaammme.bbspace.core.designsystem.component.CoverImage
import com.naaammme.bbspace.core.designsystem.component.PreviewImage
import com.naaammme.bbspace.core.designsystem.component.PreviewImageGrid
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.core.model.CommentSubject
import com.naaammme.bbspace.core.model.DynamicDetail
import com.naaammme.bbspace.core.model.DynamicDetailAuthor
import com.naaammme.bbspace.core.model.DynamicDetailParagraph
import com.naaammme.bbspace.core.model.DynamicForwardItem
import com.naaammme.bbspace.core.model.DynamicImage
import com.naaammme.bbspace.core.model.DynamicStats
import com.naaammme.bbspace.core.model.SpaceRoute
import com.naaammme.bbspace.core.navigation.LocalContentNavigator
import com.naaammme.bbspace.core.navigation.openRichTextLink
import com.naaammme.bbspace.feature.comment.CommentPanel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DynamicDetailScreen(
    onBack: () -> Unit,
    isExpanded: Boolean = false,
    viewModel: DynamicDetailViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("动态详情") },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                }
            )
        }
    ) { padding ->
        val detail = state.detail
        when {
            state.errorMessage != null && detail == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    StateMessageCard(
                        text = state.errorMessage.orEmpty().ifBlank { "加载失败" },
                        isError = true,
                        actionText = "点击重试",
                        onAction = viewModel::retry
                    )
                }
            }

            detail != null -> {
                val commentSubject = if (detail.replyBizId > 0L && detail.replyBizType > 0L) {
                    CommentSubject(
                        oid = detail.replyBizId,
                        type = detail.replyBizType
                    )
                } else {
                    null
                }
                if (isExpanded && commentSubject != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        ) {
                            detailContentItems(detail)
                        }
                        CommentPanel(
                            subject = commentSubject,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            contentPadding = PaddingValues(
                                horizontal = 16.dp,
                                vertical = 12.dp
                            )
                        )
                    }
                } else if (commentSubject != null) {
                    CommentPanel(
                        subject = commentSubject,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        contentPadding = PaddingValues(
                            horizontal = 16.dp,
                            vertical = 12.dp
                        ),
                        header = {
                            DetailContent(detail)
                        }
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .verticalScroll(rememberScrollState())
                    ) {
                        DetailContent(detail)
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailContent(detail: DynamicDetail) {
    DynamicDetailHeader(
        author = detail.author,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
    )
    detail.paragraphs.forEach { paragraph ->
        DynamicDetailParagraphItem(paragraph)
    }
    detail.forwardOrigin?.let { forwardOrigin ->
        DynamicForwardOriginCard(
            origin = forwardOrigin,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
    detail.stats?.let { stats ->
        DynamicDetailStats(stats)
    }
}

@Composable
private fun DynamicDetailHeader(
    author: DynamicDetailAuthor,
    modifier: Modifier = Modifier
) {
    val navigator = LocalContentNavigator.current
    val spaceRoute = remember(author.mid, author.name) {
        author.mid.takeIf { it > 0L }?.let { mid ->
            SpaceRoute(mid = mid, name = author.name.takeIf(String::isNotBlank))
        }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AvatarImage(
                url = author.face,
                contentDescription = author.name,
                modifier = Modifier
                    .size(44.dp)
                    .then(
                        if (spaceRoute != null) {
                            Modifier
                                .clip(CircleShape)
                                .clickable { navigator.openSpace(spaceRoute) }
                        } else {
                            Modifier
                        }
                    )
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = author.name.ifBlank { "用户" },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                author.pubTime?.let { time ->
                    Text(
                        text = time,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun DynamicDetailParagraphItem(paragraph: DynamicDetailParagraph) {
    when (paragraph.type) {
        DynamicDetailParagraph.TYPE_TEXT -> {
            paragraph.text?.let { text ->
                val navigator = LocalContentNavigator.current
                SelectionContainer(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    BiliRichText(
                        content = text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        onLink = navigator::openRichTextLink
                    )
                }
            }
        }
        DynamicDetailParagraph.TYPE_PICTURES -> {
            if (paragraph.images.isNotEmpty()) {
                DynamicDetailImageGrid(
                    images = paragraph.images,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun DynamicDetailImageGrid(images: List<DynamicImage>, modifier: Modifier = Modifier) {
    val previewImages = remember(images) {
        images.map { image ->
            PreviewImage(
                url = image.url,
                width = image.width.toFloat(),
                height = image.height.toFloat()
            )
        }
    }
    PreviewImageGrid(
        images = previewImages,
        modifier = modifier
    )
}

@Composable
private fun DynamicForwardOriginCard(
    origin: DynamicForwardItem,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.medium)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        origin.authorName?.let {
            Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        origin.bodyText?.let {
            val navigator = LocalContentNavigator.current
            SelectionContainer {
                BiliRichText(
                    content = it,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    onLink = navigator::openRichTextLink
                )
            }
        }
        if (!origin.title.isNullOrBlank() || !origin.cover.isNullOrBlank()) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                origin.cover?.let {
                    CoverImage(
                        url = it,
                        modifier = Modifier.width(132.dp).aspectRatio(1.6f),
                        shape = MaterialTheme.shapes.small
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(origin.title.orEmpty(), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    origin.badge?.let { badge ->
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.extraSmall)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DynamicDetailStats(stats: DynamicStats) {
    val text = remember(stats) {
        buildString {
            if (stats.repost > 0) append("转发 ${stats.repost}")
            if (stats.reply > 0) {
                if (isNotEmpty()) append("  ")
                append("评论 ${stats.reply}")
            }
            if (stats.like > 0) {
                if (isNotEmpty()) append("  ")
                append("点赞 ${stats.like}")
            }
        }
    }
    if (text.isNotEmpty()) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }
}

private fun LazyListScope.detailContentItems(detail: DynamicDetail) {
    item(key = "detail_author", contentType = "author") {
        DynamicDetailHeader(
            author = detail.author,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }

    itemsIndexed(
        items = detail.paragraphs,
        key = { index, _ -> "detail_para_$index" },
        contentType = { _, para -> para.type }
    ) { _, paragraph ->
        DynamicDetailParagraphItem(paragraph)
    }

    detail.forwardOrigin?.let { forwardOrigin ->
        item(key = "detail_forward_origin", contentType = "forward_origin") {
            DynamicForwardOriginCard(
                origin = forwardOrigin,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }
    }

    detail.stats?.let { stats ->
        item(key = "detail_stats", contentType = "stats") {
            DynamicDetailStats(stats)
        }
    }
}

private const val DYNAMIC_DETAIL_TAG = "DynamicDetailScreen"
