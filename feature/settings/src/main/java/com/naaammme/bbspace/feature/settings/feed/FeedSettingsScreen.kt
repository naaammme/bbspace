package com.naaammme.bbspace.feature.settings.feed

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.CapsuleColumn
import com.naaammme.bbspace.core.designsystem.component.LocalCapsuleCardShape
import com.naaammme.bbspace.core.designsystem.component.SettingActionCard
import com.naaammme.bbspace.core.designsystem.component.SettingSwitchCard
import com.naaammme.bbspace.core.designsystem.component.SettingsPageScaffold
import com.naaammme.bbspace.core.designsystem.component.bindSetting
import com.naaammme.bbspace.core.designsystem.component.settingCardColors
import com.naaammme.bbspace.core.feed.HdFeedState
import com.naaammme.bbspace.core.settings.Setting
import com.naaammme.bbspace.feature.settings.SettingSwitch
import kotlin.math.roundToInt

@Composable
fun FeedSettingsScreen(
    onBack: () -> Unit,
    onNavigateToInterest: () -> Unit,
    viewModel: FeedSettingsViewModel = hiltViewModel()
) {
    val prefs = viewModel.prefs
    val currentMid by viewModel.currentMid.collectAsStateWithLifecycle()
    val hdState by viewModel.hdState.collectAsStateWithLifecycle()
    val bindState by viewModel.bindState.collectAsStateWithLifecycle()
    val isLoggedIn = currentMid > 0L
    val hdBound = hdState != HdFeedState.UNBOUND

    LifecycleResumeEffect(currentMid) {
        viewModel.refreshHdState()
        onPauseOrDispose {}
    }

    DisposableEffect(viewModel) {
        onDispose { viewModel.dismissBind() }
    }

    SettingsPageScaffold(title = "推荐设置", onBack = onBack) {
        item(key = "hd_group") {
            CapsuleColumn {
                SettingSwitchCard(
                    title = "HD 推荐模式",
                    subtitle = when {
                        hdBound -> "切换 HD 推荐接口，每页返回更多条目"
                        isLoggedIn -> "需先扫码绑定当前账号 HD 鉴权"
                        else -> "需先登录并扫码绑定当前账号 HD 鉴权"
                    },
                    checked = hdState == HdFeedState.ENABLED,
                    enabled = hdBound,
                    onCheckedChange = viewModel::setHdFeed
                )
                SettingActionCard(
                    title = "HD 鉴权状态",
                    subtitle = when {
                        !isLoggedIn -> "未登录，请先在账号页登录"
                        hdBound -> "UID: $currentMid · 点击解绑"
                        else -> "UID: $currentMid · 点击扫码绑定"
                    },
                    valueText = when {
                        !isLoggedIn -> null
                        hdBound -> "已绑定"
                        else -> "未绑定"
                    },
                    enabled = isLoggedIn,
                    onClick = viewModel::openBindDialog
                )
            }
        }
        item(key = "rcmd_group") {
            CapsuleColumn {
                SettingSwitch(
                    title = "个性化推荐",
                    subtitle = "基于观看历史推荐内容，关闭后随机推荐",
                    setting = prefs.personalizedRcmd
                )
                SettingSwitch(
                    title = "课堂推荐模式",
                    subtitle = "只推荐学习相关视频",
                    setting = prefs.lessonsMode
                )
                TeenagersModeCard(
                    modeSetting = prefs.teenagersMode,
                    ageSetting = prefs.teenagersAge
                )
                SettingActionCard(
                    title = "内容偏好调节",
                    subtitle = "查看和调整你的内容兴趣标签",
                    onClick = onNavigateToInterest
                )
            }
        }
    }

    if (isLoggedIn) {
        when (val state = bindState) {
            null -> Unit
            HdBindUiState.ConfirmUnbind -> AlertDialog(
                onDismissRequest = viewModel::dismissBind,
                title = { Text("解绑 HD 鉴权") },
                text = { Text("确定解绑当前账号（UID: $currentMid）的 HD 鉴权吗？") },
                confirmButton = {
                    TextButton(onClick = viewModel::unbindHd) { Text("解绑") }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::dismissBind) { Text("取消") }
                }
            )
            else -> HdBindDialog(
                currentMid = currentMid,
                uiState = state,
                onDismiss = viewModel::dismissBind
            )
        }
    }
}

@Composable
private fun HdBindDialog(
    currentMid: Long,
    uiState: HdBindUiState,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("绑定 HD 鉴权") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (uiState) {
                    HdBindUiState.ConfirmUnbind -> Unit
                    HdBindUiState.Loading -> {
                        CircularProgressIndicator()
                        Text("正在获取二维码...", style = MaterialTheme.typography.bodyMedium)
                    }
                    is HdBindUiState.QrReady -> {
                        Card(
                            modifier = Modifier
                                .sizeIn(maxWidth = 220.dp)
                                .fillMaxWidth()
                                .aspectRatio(1f)
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    bitmap = uiState.imageBitmap,
                                    contentDescription = "HD 鉴权二维码",
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                        Text(
                            text = "请使用当前账号（UID: $currentMid）的 B 站 APP 扫码确认",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                    HdBindUiState.Scanned -> {
                        Text("已扫码，请在手机上确认", style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    is HdBindUiState.Error -> {
                        Text(
                            text = uiState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun TeenagersModeCard(
    modeSetting: Setting<Boolean>,
    ageSetting: Setting<Int>
) {
    val (teenagersMode, setTeenagersMode) = modeSetting.flow.bindSetting(modeSetting.current, modeSetting::commit)
    val (teenagersAge, setTeenagersAge) = ageSetting.flow.bindSetting(ageSetting.current, ageSetting::commit)
    var teenagersAgeDraft by remember(teenagersAge) { mutableFloatStateOf(teenagersAge.toFloat()) }
    val teenagersAgeText = teenagersAgeDraft.roundToInt().coerceIn(1, 17).toString()

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = LocalCapsuleCardShape.current ?: CardDefaults.shape,
        colors = settingCardColors()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("未成年推荐", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "按指定年龄请求未成年推荐内容",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = teenagersMode,
                    onCheckedChange = setTeenagersMode
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "年龄",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (teenagersMode) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Text(
                    teenagersAgeText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (teenagersMode) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            Slider(
                value = teenagersAgeDraft,
                onValueChange = { teenagersAgeDraft = it },
                onValueChangeFinished = {
                    val nextAge = teenagersAgeDraft.roundToInt()
                    if (nextAge != teenagersAge) {
                        setTeenagersAge(nextAge)
                    }
                },
                enabled = teenagersMode,
                valueRange = 1f..17f,
                steps = 15,
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant
                )
            )
        }
    }
}
