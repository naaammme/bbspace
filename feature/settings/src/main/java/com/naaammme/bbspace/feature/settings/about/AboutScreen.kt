package com.naaammme.bbspace.feature.settings.about

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.AppUpdateDialog as CoreAppUpdateDialog
import com.naaammme.bbspace.core.designsystem.component.CapsuleColumn
import com.naaammme.bbspace.core.designsystem.component.SettingActionCard
import com.naaammme.bbspace.core.designsystem.component.SettingSectionHeader
import com.naaammme.bbspace.core.designsystem.component.SettingsPageScaffold
import com.naaammme.bbspace.feature.settings.SettingSwitch

@Composable
fun AboutScreen(
    onBack: () -> Unit,
    versionName: String,
    versionCode: Long,
    vm: AboutViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val updateDialog by vm.updateDialog.collectAsStateWithLifecycle()

    SettingsPageScaffold(title = "关于", onBack = onBack) {
        item(key = "banner") {
            val primary = MaterialTheme.colorScheme.primary
            val onSurface = MaterialTheme.colorScheme.onSurface
            val brandText = remember(primary, onSurface) {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = primary)) { append("bb") }
                    withStyle(SpanStyle(color = onSurface)) { append("space") }
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = brandText,
                    style = MaterialTheme.typography.displayMedium,
                    fontWeight = FontWeight.Black,
                    maxLines = 1
                )
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = "v$versionName ($versionCode)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
        }

        item(key = "updates") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SettingSectionHeader("版本与更新")
                CapsuleColumn {
                    CheckUpdateRow(vm = vm)
                    SettingSwitch(
                        title = "自动检查更新",
                        subtitle = "应用初始化时自动检查并弹出更新说明",
                        setting = vm.autoCheckUpdate
                    )
                }
            }
        }

        item(key = "community") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SettingSectionHeader("社区与源码")
                CapsuleColumn {
                    SettingActionCard(
                        title = "加入 QQ 群",
                        subtitle = "924787418",
                        trailing = { TrailingArrow() },
                        onClick = {
                            val qq = "924787418"
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("QQ群号", qq))
                            Toast.makeText(context, "已复制QQ群号", Toast.LENGTH_SHORT).show()
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$qq&card_type=group&source=qrcode".toUri()
                                    )
                                )
                            }
                        }
                    )
                    SettingActionCard(
                        title = "加入 Telegram 群组",
                        subtitle = "t.me/ourbbspace",
                        trailing = { TrailingArrow() },
                        onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, "https://t.me/ourbbspace".toUri())) }
                    )
                    SettingActionCard(
                        title = "GitHub 开源仓库",
                        subtitle = "github.com/naaammme/bbspace",
                        trailing = { TrailingArrow() },
                        onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/naaammme/bbspace".toUri())) }
                    )
                }
            }
        }
    }

    updateDialog?.let { release ->
        CoreAppUpdateDialog(
            state = release,
            onDismiss = vm::dismissUpdateDialog,
            onOpenUrl = {
                vm.dismissUpdateDialog()
                context.startActivity(Intent(Intent.ACTION_VIEW, it.toUri()))
            }
        )
    }
}

@Composable
private fun CheckUpdateRow(vm: AboutViewModel) {
    val updateState by vm.updateState.collectAsStateWithLifecycle()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val (statusText, statusColor, statusIcon) = when (val s = updateState) {
        UpdateState.Idle -> Triple("点击检查新版本", muted, Icons.AutoMirrored.Filled.KeyboardArrowRight)
        UpdateState.Checking -> Triple("正在检查...", muted, null)
        UpdateState.UpToDate -> Triple("已是最新版本", MaterialTheme.colorScheme.primary, Icons.Default.Check)
        is UpdateState.HasUpdate -> Triple(
            "发现新版本 v${s.version}",
            MaterialTheme.colorScheme.primary,
            Icons.AutoMirrored.Filled.KeyboardArrowRight
        )
        UpdateState.Error -> Triple("检查失败，点击重试", MaterialTheme.colorScheme.error, Icons.Default.Warning)
    }
    SettingActionCard(
        title = "检查更新",
        subtitle = statusText,
        subtitleColor = statusColor,
        enabled = updateState != UpdateState.Checking,
        onClick = vm::checkUpdate,
        trailing = {
            if (statusIcon != null) {
                Icon(statusIcon, contentDescription = null, tint = statusColor)
            } else {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
        }
    )
}

@Composable
private fun TrailingArrow() {
    Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
