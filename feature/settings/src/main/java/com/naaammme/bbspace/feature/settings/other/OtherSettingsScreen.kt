package com.naaammme.bbspace.feature.settings.other

import androidx.compose.runtime.Composable
import com.naaammme.bbspace.core.designsystem.component.SettingsPageScaffold
import com.naaammme.bbspace.core.settings.Setting
import com.naaammme.bbspace.feature.settings.SettingSwitch

@Composable
fun OtherSettingsScreen(
    onBack: () -> Unit,
    searchSuggestion: Setting<Boolean>,
    reportLiveEntry: Setting<Boolean>
) {
    SettingsPageScaffold(title = "其他设置", onBack = onBack) {
        item(key = "search_suggestion") {
            SettingSwitch(
                title = "搜索建议",
                subtitle = "输入搜索关键词时显示联想建议",
                setting = searchSuggestion
            )
        }
        item(key = "report_live_entry") {
            SettingSwitch(
                title = "直播进房上报",
                subtitle = "进入直播间时上报进房提示和直播观看历史",
                setting = reportLiveEntry
            )
        }
    }
}
