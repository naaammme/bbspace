package com.naaammme.bbspace.feature.settings.about

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.AppUpdateDialog as CoreAppUpdateDialog
import com.naaammme.bbspace.core.designsystem.component.SettingsPageScaffold
import com.naaammme.bbspace.feature.settings.R
import com.naaammme.bbspace.feature.settings.SettingSwitch

@Composable
fun AboutScreen(
    onBack: () -> Unit,
    versionName: String,
    versionCode: Long,
    vm: AboutViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val updateState by vm.updateState.collectAsStateWithLifecycle()
    val updateDialog by vm.updateDialog.collectAsStateWithLifecycle()

    SettingsPageScaffold(title = "关于", onBack = onBack) {
        item(key = "banner") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.about_banner),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth(0.56f)
                            .aspectRatio(1f),
                        contentScale = ContentScale.Fit
                    )
                    Text(
                        "v$versionName - $versionCode",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item(key = "check_update") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                onClick = vm::checkUpdate,
                enabled = updateState != UpdateState.Checking
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("检查更新", style = MaterialTheme.typography.titleMedium)
                    when (val s = updateState) {
                        is UpdateState.Idle -> Text(
                            "点击这里检查新版本",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        is UpdateState.Checking -> Text(
                            "正在检查...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        is UpdateState.UpToDate -> Text(
                            "已是最新版本",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        is UpdateState.HasUpdate -> Text(
                            "发现新版本 v${s.version}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        is UpdateState.Error -> Text(
                            "检查失败 点击重试",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }

        item(key = "auto_check_update") {
            SettingSwitch(
                title = "自动检查更新",
                subtitle = "应用初始化时自动检查并弹出更新说明",
                setting = vm.autoCheckUpdate
            )
        }

        item(key = "qq_group") {
            LinkCard(
                title = "加入 QQ 群",
                subtitle = "924787418",
                onClick = {
                    val qqGroupNumber = "924787418"
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("QQ群号", qqGroupNumber))
                    Toast.makeText(context, "已复制QQ群号", Toast.LENGTH_SHORT).show()
                    runCatching {
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$qqGroupNumber&card_type=group&source=qrcode".toUri()
                            )
                        )
                    }
                }
            )
        }

        item(key = "telegram") {
            LinkCard(
                title = "加入 Telegram 群组",
                subtitle = "t.me/ourbbspace",
                url = "https://t.me/ourbbspace"
            )
        }

        item(key = "github") {
            LinkCard(
                title = "GitHub 开源仓库",
                subtitle = "github.com/naaammme/bbspace",
                url = "https://github.com/naaammme/bbspace"
            )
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
private fun LinkCard(
    title: String,
    subtitle: String,
    onClick: (() -> Unit)? = null,
    url: String? = null
) {
    val context = LocalContext.current
    val enabled = onClick != null || url != null
    val resolvedOnClick: () -> Unit = onClick ?: {
        if (url != null) {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        }
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        onClick = resolvedOnClick,
        enabled = enabled
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
