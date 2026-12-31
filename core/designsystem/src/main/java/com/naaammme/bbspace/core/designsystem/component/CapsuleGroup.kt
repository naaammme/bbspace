package com.naaammme.bbspace.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
class CapsuleShapes(
    val single: Shape,
    val first: Shape,
    val middle: Shape,
    val last: Shape
) {
    fun forIndex(index: Int, count: Int): Shape = when {
        count <= 1 -> single
        index == 0 -> first
        index == count - 1 -> last
        else -> middle
    }
}

// TODO: 升级 Compose BOM 至 2026.11.01+ (Material 3 1.5.0，需 compileSdk 37.1) 后，可评估迁移至官方 SegmentedListItem
object CapsuleGroupDefaults {
    val Gap: Dp = 2.dp

    @Composable
    fun shapes(): CapsuleShapes {
        val shapes = MaterialTheme.shapes
        return remember(shapes) {
            val outer = shapes.large
            val inner = shapes.extraSmall
            CapsuleShapes(
                single = outer,
                first = outer.copy(
                    bottomStart = inner.bottomStart,
                    bottomEnd = inner.bottomEnd
                ),
                middle = inner,
                last = outer.copy(
                    topStart = inner.topStart,
                    topEnd = inner.topEnd
                )
            )
        }
    }
}

val LocalCapsuleCardShape = compositionLocalOf<Shape?> { null }

@Composable
fun CapsuleColumn(
    modifier: Modifier = Modifier,
    gap: Dp = CapsuleGroupDefaults.Gap,
    content: @Composable ColumnScope.() -> Unit
) {
    val shapes = MaterialTheme.shapes
    CompositionLocalProvider(LocalCapsuleCardShape provides shapes.extraSmall) {
        Column(
            modifier = modifier.clip(shapes.large),
            verticalArrangement = Arrangement.spacedBy(gap),
            content = content
        )
    }
}

@Composable
fun <T> CapsuleGroup(
    items: List<T>,
    modifier: Modifier = Modifier,
    gap: Dp = CapsuleGroupDefaults.Gap,
    itemContent: @Composable (item: T, index: Int, shape: Shape) -> Unit
) {
    val capsuleShapes = CapsuleGroupDefaults.shapes()

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(gap)
    ) {
        items.forEachIndexed { index, item ->
            itemContent(item, index, capsuleShapes.forIndex(index, items.size))
        }
    }
}

@Composable
fun CapsuleListItem(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = containerColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 84.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leadingContent != null) {
                Box(
                    modifier = Modifier.padding(end = 16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    leadingContent()
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (trailingContent != null) {
                Box(
                    modifier = Modifier.padding(start = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    trailingContent()
                }
            }
        }
    }
}