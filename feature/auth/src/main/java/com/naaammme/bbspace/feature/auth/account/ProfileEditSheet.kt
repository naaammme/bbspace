package com.naaammme.bbspace.feature.auth.account

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.naaammme.bbspace.core.designsystem.component.AvatarImage
import com.naaammme.bbspace.core.designsystem.component.CapsuleColumn
import com.naaammme.bbspace.core.designsystem.component.SettingActionCard
import com.naaammme.bbspace.core.designsystem.component.SettingOptionDialog
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.flow.StateFlow

private const val MAX_SIGN_LENGTH = 70
private val SEX_OPTIONS = listOf(1, 2, 0)
private val UTC_ZONE: TimeZone = TimeZone.getTimeZone("UTC")

private enum class ProfileEditDialog {
    NAME,
    SIGNATURE,
    SEX,
    BIRTHDAY
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileEditSheet(
    profileEdit: StateFlow<ProfileEditUiState>,
    onDismiss: () -> Unit,
    onConsumeMessage: () -> Unit,
    onLoadNickFree: () -> Unit,
    onSubmit: (ProfileEditAction) -> Unit
) {
    val state by profileEdit.collectAsStateWithLifecycle()
    if (!state.isOpen) return

    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var activeDialog by remember { mutableStateOf<ProfileEditDialog?>(null) }
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onSubmit(ProfileEditAction.Avatar(uri))
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        onConsumeMessage()
    }

    val profile = state.profile
    val editable = !state.isSaving

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "编辑资料",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 4.dp)
            )

            // 固定槽位高度，避免进度条出现/消失时底部弹窗高度跳变
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
            ) {
                if (state.isLoading || state.isSaving) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            if (profile != null) {
                val isOfficial = profile.officialRole != 0
                CapsuleColumn {
                    SettingActionCard(
                        title = "头像",
                        enabled = editable,
                        onClick = {
                            avatarPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        trailing = {
                            AvatarImage(
                                url = profile.avatar.takeIf(String::isNotBlank),
                                contentDescription = profile.name,
                                fallbackText = profile.name.take(1),
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    )
                    SettingActionCard(
                        title = "昵称",
                        subtitle = if (isOfficial) "认证账号请前往官方页面修改" else null,
                        valueText = profile.name,
                        enabled = editable && !isOfficial,
                        onClick = { activeDialog = ProfileEditDialog.NAME }
                    )
                    SettingActionCard(
                        title = "个性签名",
                        subtitle = profile.sign.ifBlank { "未填写" },
                        enabled = editable,
                        onClick = { activeDialog = ProfileEditDialog.SIGNATURE }
                    )
                    SettingActionCard(
                        title = "性别",
                        valueText = sexLabel(profile.sex),
                        enabled = editable,
                        onClick = { activeDialog = ProfileEditDialog.SEX }
                    )
                    SettingActionCard(
                        title = "生日",
                        valueText = profile.birthday.ifBlank { "未设置" },
                        enabled = editable,
                        onClick = { activeDialog = ProfileEditDialog.BIRTHDAY }
                    )
                }
            }
        }
    }

    if (profile != null) {
        when (activeDialog) {
            ProfileEditDialog.NAME -> NameEditDialog(
                initialName = profile.name,
                nickFree = state.nickFree,
                onLoadNickFree = onLoadNickFree,
                onDismiss = { activeDialog = null },
                onConfirm = { newName ->
                    activeDialog = null
                    onSubmit(ProfileEditAction.Name(newName))
                }
            )
            ProfileEditDialog.SIGNATURE -> SignatureEditDialog(
                initialSign = profile.sign,
                onDismiss = { activeDialog = null },
                onConfirm = { newSign ->
                    activeDialog = null
                    if (newSign != profile.sign) onSubmit(ProfileEditAction.Signature(newSign))
                }
            )
            ProfileEditDialog.SEX -> SettingOptionDialog(
                title = "修改性别",
                options = SEX_OPTIONS,
                currentValue = profile.sex,
                label = ::sexLabel,
                onSelect = { selected ->
                    if (selected != profile.sex) onSubmit(ProfileEditAction.Sex(selected))
                },
                onDismiss = { activeDialog = null }
            )
            ProfileEditDialog.BIRTHDAY -> BirthdayEditDialog(
                initialBirthday = profile.birthday,
                onDismiss = { activeDialog = null },
                onConfirm = { newBirthday ->
                    activeDialog = null
                    if (newBirthday != profile.birthday) {
                        onSubmit(ProfileEditAction.Birthday(newBirthday))
                    }
                }
            )
            null -> Unit
        }
    }
}

@Composable
private fun NameEditDialog(
    initialName: String,
    nickFree: Boolean?,
    onLoadNickFree: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var draft by remember { mutableStateOf(initialName) }
    var confirming by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { onLoadNickFree() }

    val hint = when (nickFree) {
        true -> "当前可免费修改一次昵称"
        false -> "修改昵称需要 6 枚硬币"
        null -> "修改昵称可能消耗硬币"
    }

    AlertDialog(
        onDismissRequest = { if (confirming) confirming = false else onDismiss() },
        title = { Text(if (confirming) "确认修改昵称" else "修改昵称") },
        text = {
            if (confirming) {
                Text("确定将昵称修改为「$draft」吗？\n$hint")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { input -> draft = input.filterNot { it == ' ' } },
                        singleLine = true,
                        placeholder = { Text("输入新昵称") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = confirming || draft.isNotBlank(),
                onClick = {
                    when {
                        confirming -> onConfirm(draft)
                        draft == initialName -> onDismiss()
                        else -> confirming = true
                    }
                }
            ) {
                Text(if (confirming) "确认" else "保存")
            }
        },
        dismissButton = {
            TextButton(onClick = { if (confirming) confirming = false else onDismiss() }) {
                Text(if (confirming) "返回" else "取消")
            }
        }
    )
}

@Composable
private fun SignatureEditDialog(
    initialSign: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var draft by remember { mutableStateOf(initialSign) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("修改个性签名") },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { if (it.length <= MAX_SIGN_LENGTH) draft = it },
                minLines = 3,
                maxLines = 5,
                placeholder = { Text("介绍一下自己") },
                supportingText = { Text("剩余 ${MAX_SIGN_LENGTH - draft.length} 字") },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(draft) }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BirthdayEditDialog(
    initialBirthday: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val formatter = remember {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = UTC_ZONE
            isLenient = false
        }
    }
    val (currentYear, todayUtcMillis) = remember {
        val local = Calendar.getInstance()
        val year = local.get(Calendar.YEAR)
        val utcMillis = Calendar.getInstance(UTC_ZONE).apply {
            clear()
            set(year, local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH))
        }.timeInMillis
        year to utcMillis
    }
    val selectableDates = remember(todayUtcMillis) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                utcTimeMillis <= todayUtcMillis
        }
    }
    val initialMillis = remember(initialBirthday, formatter) {
        initialBirthday?.takeIf(String::isNotBlank)?.let {
            runCatching { formatter.parse(it)?.time }.getOrNull()
        }
    }
    val pickerState = rememberDatePickerState(
        initialSelectedDateMillis = initialMillis,
        yearRange = 1900..currentYear,
        selectableDates = selectableDates
    )

    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = pickerState.selectedDateMillis != null,
                onClick = {
                    val millis = pickerState.selectedDateMillis ?: return@TextButton
                    onConfirm(formatter.format(Date(millis)))
                }
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    ) {
        DatePicker(state = pickerState)
    }
}

private fun sexLabel(sex: Int): String = when (sex) {
    1 -> "男"
    2 -> "女"
    else -> "保密"
}
