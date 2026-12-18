package com.naaammme.bbspace.feature.search.result

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.naaammme.bbspace.core.designsystem.component.BiliAsyncImage
import com.naaammme.bbspace.core.designsystem.component.BiliImageVariant
import com.naaammme.bbspace.core.designsystem.component.rememberHighlightedTitle
import com.naaammme.bbspace.core.model.SearchContent

@Composable
internal fun SearchContentCard(
    card: SearchContent,
    onOpenUrl: (String) -> Unit
) {
    val colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    )
    if (card.jumpUrl.isNotBlank()) {
        Card(
            onClick = { onOpenUrl(card.jumpUrl) },
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = colors
        ) {
            SearchContentBody(card)
        }
    } else {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = colors
        ) {
            SearchContentBody(card)
        }
    }
}

@Composable
private fun SearchContentBody(card: SearchContent) {
    val context = LocalContext.current
    if (card.cover.isNotBlank()) {
        BiliAsyncImage(
            url = card.cover,
            contentDescription = card.title.ifBlank { "活动入口" },
            modifier = Modifier.fillMaxWidth().height(card.heightDp.dp),
            variant = BiliImageVariant.Banner
        )
    }
    if (card.title.isNotBlank() || card.description.isNotBlank() || card.phone.isNotBlank()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (card.title.isNotBlank()) {
                Text(
                    text = rememberHighlightedTitle(card.title, MaterialTheme.colorScheme.primary),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (card.description.isNotBlank()) {
                Text(
                    text = card.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (card.phone.isNotBlank()) {
                TextButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("电话号码", card.phone))
                    Toast.makeText(context, "已复制电话号码", Toast.LENGTH_SHORT).show()
                }) {
                    Text("${card.phone}  复制")
                }
            }
        }
    }
}
