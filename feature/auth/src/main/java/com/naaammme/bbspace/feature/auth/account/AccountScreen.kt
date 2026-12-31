package com.naaammme.bbspace.feature.auth.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.AvatarImage
import com.naaammme.bbspace.core.designsystem.component.CollapsingTopBarScaffold
import com.naaammme.bbspace.core.model.LoginCredential

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountScreen(
    viewModel: AccountViewModel = hiltViewModel(),
    onBack: () -> Unit = {},
    onAddAccount: () -> Unit = {},
    onSwitched: () -> Unit = {}
) {
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val currentMid by viewModel.currentMid.collectAsStateWithLifecycle()
    val userInfoMap by viewModel.userInfoMap.collectAsStateWithLifecycle()
    var pendingRemoveAccount by remember { mutableStateOf<LoginCredential?>(null) }

    CollapsingTopBarScaffold(
        topBar = { scrollBehavior ->
            TopAppBar(
                title = { Text("账号管理") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                scrollBehavior = scrollBehavior
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            accounts.forEach { account ->
                val userInfo = userInfoMap[account.mid]
                val isCurrent = account.mid == currentMid
                AccountCard(
                    title = userInfo?.name ?: "UID: ${account.mid}",
                    avatarUrl = userInfo?.avatar?.takeIf(String::isNotBlank),
                    isCurrent = isCurrent,
                    subtitle = if (userInfo != null) {
                        "Lv${userInfo.level}  硬币 ${userInfo.coins.toInt()}"
                    } else {
                        "UID: ${account.mid}"
                    },
                    extraText = userInfo?.sign?.takeIf(String::isNotEmpty),
                    onSwitch = { viewModel.switchAccount(account.mid); onSwitched() },
                    onEditProfile = if (isCurrent) viewModel::openProfileEdit else null,
                    onDelete = { pendingRemoveAccount = account },
                    deleteDescription = if (isCurrent) "退出登录" else "移除"
                )
            }

            AccountCard(
                title = "游客",
                avatarUrl = null,
                isCurrent = currentMid == 0L,
                onSwitch = { viewModel.switchToGuest(); onSwitched() }
            )

            Button(
                onClick = onAddAccount,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("添加账号")
            }
        }
    }

    ProfileEditSheet(
        profileEdit = viewModel.profileEdit,
        onDismiss = viewModel::dismissProfileEdit,
        onConsumeMessage = viewModel::consumeProfileMessage,
        onLoadNickFree = viewModel::loadNickFree,
        onSubmit = viewModel::submitProfileEdit
    )

    pendingRemoveAccount?.let { account ->
        val isCurrent = account.mid == currentMid
        AlertDialog(
            onDismissRequest = { pendingRemoveAccount = null },
            title = { Text(if (isCurrent) "退出当前账号" else "删除账号") },
            text = { Text(if (isCurrent) "确认退出并删除当前账号吗？" else "确认删除这个账号吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoveAccount = null
                        if (isCurrent) viewModel.logout(account) else viewModel.removeAccount(account.mid)
                    }
                ) {
                    Text("确认")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveAccount = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun AccountCard(
    title: String,
    avatarUrl: String?,
    isCurrent: Boolean,
    onSwitch: () -> Unit,
    subtitle: String? = null,
    extraText: String? = null,
    onEditProfile: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    deleteDescription: String = ""
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = if (isCurrent) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        } else {
            CardDefaults.cardColors()
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AvatarImage(
                url = avatarUrl,
                contentDescription = title,
                modifier = Modifier.size(56.dp),
                fallbackContent = {
                    Icon(
                        Icons.Default.Person,
                        contentDescription = null,
                        modifier = Modifier.size(32.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            )

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isCurrent) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                subtitle?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                extraText?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (isCurrent) {
                onEditProfile?.let {
                    IconButton(onClick = it) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "编辑资料",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                OutlinedButton(
                    onClick = onSwitch,
                    modifier = Modifier.padding(end = 4.dp)
                ) {
                    Text("切换", style = MaterialTheme.typography.labelSmall)
                }
            }

            onDelete?.let {
                IconButton(onClick = it) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = deleteDescription,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
