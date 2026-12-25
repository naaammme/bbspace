package com.naaammme.bbspace.feature.settings.other

import androidx.compose.runtime.Composable
import com.naaammme.bbspace.core.designsystem.component.SettingsPageScaffold
import com.naaammme.bbspace.core.settings.Setting
import com.naaammme.bbspace.feature.settings.SettingSwitch

@Composable
fun OtherSettingsScreen(
    onBack: () -> Unit,
    searchSuggestion: Setting<Boolean>
) {
    SettingsPageScaffold(title = "其他设置", onBack = onBack) {
        item(key = "search_suggestion") {
            SettingSwitch(
                title = "搜索建议",
                subtitle = "输入搜索关键词时显示联想建议",
                setting = searchSuggestion
            )
        }
    }
}
