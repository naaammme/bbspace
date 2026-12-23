package com.naaammme.bbspace.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun CoverImage(
    url: String?,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    shape: Shape? = MaterialTheme.shapes.medium,
    variant: BiliImageVariant = BiliImageVariant.CardCover,
    badge: String? = null,
    fallbackContent: (@Composable BoxScope.() -> Unit)? = null,
    content: (@Composable BoxScope.() -> Unit)? = null
) {
    val bgColor = MaterialTheme.colorScheme.surfaceVariant
    val coverModifier = if (shape == null) {
        modifier.background(bgColor)
    } else {
        modifier
            .clip(shape)
            .background(bgColor)
    }

    Box(
        modifier = coverModifier,
        contentAlignment = Alignment.Center
    ) {
        if (!url.isNullOrBlank()) {
            BiliAsyncImage(
                url = url,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                variant = variant
            )
        } else {
            fallbackContent?.invoke(this)
        }
        badge?.takeIf(String::isNotBlank)?.let {
            BadgeTag(
                text = it,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
            )
        }
        content?.invoke(this)
    }
}

@Composable
fun BadgeTag(
    text: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Text(
        text = text,
        modifier = modifier
            .background(colors.tertiary, MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 5.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall,
        color = colors.onTertiary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}
