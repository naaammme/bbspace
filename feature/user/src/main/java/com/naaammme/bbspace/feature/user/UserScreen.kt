package com.naaammme.bbspace.feature.user

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.model.AnswerEntry
import com.naaammme.bbspace.core.navigation.LocalContentNavigator
import com.naaammme.bbspace.feature.user.collage.UserCollageSection
import com.naaammme.bbspace.feature.user.collage.rememberUserCollageBackgroundBrush
import com.naaammme.bbspace.feature.user.collage.rememberUserCollagePalette
import com.naaammme.bbspace.feature.user.collage.rememberUserCollageState

enum class UserDest {
    History,
    Favorite,
    WatchLater
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserScreen(
    onNavigateToAccount: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToBbSpace: () -> Unit,
    onNavigate: (UserDest) -> Unit,
    onNavigateToDownload: () -> Unit,
    vm: UserViewModel = hiltViewModel()
) {
    val navigator = LocalContentNavigator.current
    val state by vm.uiState.collectAsStateWithLifecycle()
    val palette = rememberUserCollagePalette()
    val backgroundBrush = rememberUserCollageBackgroundBrush(palette)
    val collageState = rememberUserCollageState()
    var pendingRefreshAfterAnswer by rememberSaveable { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (pendingRefreshAfterAnswer) {
            pendingRefreshAfterAnswer = false
            vm.refresh()
        }
    }

    Scaffold(
        modifier = Modifier.background(brush = backgroundBrush),
        containerColor = Color.Transparent,
        topBar = {
            TopAppBar(
                title = { Text("我的") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent
                ),
                actions = {
                    IconButton(onClick = collageState::reset) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "重置布局"
                        )
                    }
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "设置"
                        )
                    }
                    IconButton(onClick = onNavigateToAccount) {
                        Icon(
                            Icons.Default.Person,
                            contentDescription = "账号管理"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            state.user?.answer?.let { answer ->
                UserAnswerBanner(
                    answer = answer,
                    onClick = {
                        pendingRefreshAfterAnswer = true
                        navigator.openWeb(answer.url)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, top = 4.dp, end = 16.dp)
                )
            }
            UserCollageSection(
                user = state.user,
                collageOffsets = collageState.offsets,
                onCollageOffsetChange = collageState::updateOffset,
                onOpenSpace = navigator::openSpace,
                onNavigateToBbSpace = onNavigateToBbSpace,
                onNavigate = onNavigate,
                onNavigateToDownload = onNavigateToDownload,
                palette = palette,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            )
        }
    }
}

@Composable
private fun UserAnswerBanner(
    answer: AnswerEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (answer.progress.isNotEmpty()) {
                Text(
                    text = answer.progress,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Text(
                text = answer.text,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}
