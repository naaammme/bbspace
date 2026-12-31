package com.naaammme.bbspace.feature.settings.other

import androidx.compose.runtime.Composable
import com.naaammme.bbspace.core.designsystem.component.CapsuleColumn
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
        item(key = "other_group") {
            CapsuleColumn {
                SettingSwitch(
                    title = "搜索建议",
                    subtitle = "输入搜索关键词时显示联想建议",
                    setting = searchSuggestion
                )
                // TODO: 仅跳过 roomEntryAction 和 getInfoByUser 时主播仍能知道进房；
                // 需对 getDanmuInfo 去登录凭据（access_key 及 x-bili-mid/x-bili-aurora-eid/
                // x-bili-metadata-legal-region/x-bili-ticket 等登录头）将 OP_AUTH(op=7) 的 uid 置 0
                // 才能避免暴露 ??? 由于游客弹幕连接存在副作用（约 5 分钟后可能触发 LOG_IN_NOTICE，
                // 导致弹幕昵称打码为 ***、UID 归 0）且尚需后续测试
                SettingSwitch(
                    title = "直播进房上报",
                    subtitle = "进入直播间时上报进房提示和直播观看历史",
                    setting = reportLiveEntry
                )
            }
        }
    }
}
