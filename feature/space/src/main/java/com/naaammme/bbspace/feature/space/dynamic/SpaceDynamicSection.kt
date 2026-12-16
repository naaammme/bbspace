package com.naaammme.bbspace.feature.space.dynamic

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.designsystem.component.BadgeTag
import com.naaammme.bbspace.core.designsystem.component.BiliRichText
import com.naaammme.bbspace.core.designsystem.component.CoverImage
import com.naaammme.bbspace.core.designsystem.component.StateMessageCard
import com.naaammme.bbspace.core.model.DynamicBody
import com.naaammme.bbspace.core.model.DynamicItem
import com.naaammme.bbspace.core.model.RichText
import com.naaammme.bbspace.core.model.RichTextTarget
import com.naaammme.bbspace.core.navigation.LocalContentNavigator
import com.naaammme.bbspace.core.navigation.open
import com.naaammme.bbspace.core.navigation.openRichTextLink
import com.naaammme.bbspace.feature.space.SpaceDynamicUiState

internal fun LazyListScope.spaceDynamicSection(
    state: SpaceDynamicUiState,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit
) {
    state.message?.let { message ->
        item(key = "dynamic_error", contentType = "state") {
            StateMessageCard(
                text = message,
                isError = true,
                actionText = "重试",
                onAction = onRetry
            )
        }
    }

    when {
        state.showEmpty && !state.isRefreshing -> {
            item(key = "dynamic_empty", contentType = "state") {
                StateMessageCard(text = "这个空间还没有动态")
            }
        }
        else -> {
            items(
                items = state.items,
                key = { it.id },
                contentType = { "dynamic" }
            ) { item ->
                SpaceDynamicCard(
                    item = item
                )
            }
        }
    }

    when {
        state.loadMoreError != null -> {
            item(key = "dynamic_load_more_error", contentType = "state") {
                StateMessageCard(
                    text = state.loadMoreError,
                    isError = true,
                    actionText = "重试",
                    onAction = onLoadMore
                )
            }
        }
        !state.hasMore && state.items.isNotEmpty() -> {
            item(key = "dynamic_end", contentType = "state") {
                StateMessageCard(text = "没有更多动态了")
            }
        }
    }
}

@Composable
private fun SpaceDynamicCard(
    item: DynamicItem
) {
    val navigator = LocalContentNavigator.current
    val preview = remember(item) { item.toPreview() }
    val hasCover = !preview.cover.isNullOrBlank()
    Card(
        onClick = { navigator.open(item) },
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        if (hasCover) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CoverImage(
                    url = preview.cover,
                    contentDescription = preview.title.text,
                    modifier = Modifier
                        .weight(0.38f)
                        .aspectRatio(16f / 10f),
                    badge = item.badge
                )
                SpaceDynamicCardText(
                    preview = preview,
                    badge = null,
                    titleMaxLines = 2,
                    onLink = navigator::openRichTextLink,
                    modifier = Modifier.weight(0.62f)
                )
            }
        } else {
            SpaceDynamicCardText(
                preview = preview,
                badge = item.badge,
                titleMaxLines = 4,
                onLink = navigator::openRichTextLink,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp)
            )
        }
    }
}

@Composable
private fun SpaceDynamicCardText(
    preview: SpaceDynamicPreview,
    badge: String?,
    titleMaxLines: Int,
    onLink: (RichTextTarget) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        BiliRichText(
            content = preview.title,
            onLink = onLink,
            style = MaterialTheme.typography.titleMedium,
            maxLines = titleMaxLines,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = preview.type,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            badge?.takeIf(String::isNotBlank)?.let {
                BadgeTag(text = it)
            }
            if (preview.meta.isNotBlank()) {
                Text(
                    text = preview.meta,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private fun DynamicItem.toPreview(): SpaceDynamicPreview {
    val body = body
    val previewTitle = when (body) {
        DynamicBody.Text,
        is DynamicBody.Draw,
        DynamicBody.Unknown -> text
        is DynamicBody.Archive -> RichText(body.title)
        is DynamicBody.Article -> RichText(body.title)
        is DynamicBody.Live -> RichText(body.title)
        is DynamicBody.Forward -> RichText(body.origin?.title ?: title ?: "转发动态")
    }?.takeIf { it.text.isNotBlank() } ?: RichText(title?.takeIf(String::isNotBlank) ?: "动态")
    val meta = when (body) {
        is DynamicBody.Archive -> listOfNotNull(body.subTitle).joinToString(" · ")
        is DynamicBody.Article -> listOfNotNull(body.subTitle).joinToString(" · ")
        is DynamicBody.Live -> listOfNotNull(body.subTitle).joinToString(" · ")
        is DynamicBody.Forward -> listOfNotNull(body.origin?.authorName).joinToString(" · ")
        else -> listOfNotNull(publishedText).joinToString(" · ")
    }
    val previewCover = cover ?: when (body) {
        is DynamicBody.Draw -> body.images.firstOrNull()?.url
        is DynamicBody.Forward -> body.origin?.cover
        else -> null
    }
    val type = when {
        videoTarget != null -> "视频"
        body is DynamicBody.Live -> "直播"
        else -> "动态"
    }
    return SpaceDynamicPreview(
        type = type,
        title = previewTitle,
        meta = meta,
        cover = previewCover
    )
}

private data class SpaceDynamicPreview(
    val type: String,
    val title: RichText,
    val meta: String,
    val cover: String?
)
