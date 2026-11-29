package com.naaammme.bbspace.infra.network

import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * RESTful 公共参数构建器
 *
 * 这里构建稳定公参，业务自己的字段继续在调用点 put
 */
@Singleton
class BiliRestParamBuilder @Inject constructor(
    private val deviceIdentity: DeviceIdentity
) {
    /**
     * 构建普通 app 侧 REST 公参
     */
    fun app(
        profile: BiliRestProfile,
        ts: Long,
        accessKey: String = ""
    ): Map<String, String> {
        return buildMap {
            put("build", profile.build)
            put("c_locale", LOCALE)
            put("channel", BiliConstants.CHANNEL)
            put("disable_rcmd", ZERO)
            put("mobi_app", profile.mobiApp)
            put("platform", BiliConstants.PLATFORM)
            put("s_locale", LOCALE)
            put("statistics", profile.statistics)
            put("ts", ts.toString())
            if (accessKey.isNotBlank()) {
                put("access_key", accessKey)
            }
        }
    }

    /**
     * 构建 passport 侧公参
     *
     * 区号、发送短信和取公钥只使用基础公参，提交登录时追加设备字段
     */
    fun passport(
        profile: BiliRestProfile,
        ts: Long,
        accessKey: String = "",
        includeDeviceDetails: Boolean = true
    ): Map<String, String> {
        return buildMap {
            putAll(app(profile, ts, accessKey))
            val buvid = deviceIdentity.buvid
            put("buvid", buvid)
            put("local_id", buvid)
            val isSms = profile == BiliRestProfile.SMS
            if (isSms) {
                val current = Locale.getDefault()
                val script = current.script
                val language = if (script.isBlank()) current.language else "${current.language}-$script"
                val locale = "${language}_${current.country}".trimEnd('-', '_')
                put("c_locale", locale)
                put("s_locale", locale)
            }
            if (includeDeviceDetails) {
                put("bili_local_id", deviceIdentity.fp)
                put("device", PHONE)
                put("device_id", deviceIdentity.fp)
                val manufacturer = if (isSms) deviceIdentity.manufacturer else deviceIdentity.brand
                val deviceName = manufacturer + deviceIdentity.model
                put("device_name", deviceName)
                put("device_platform", "Android${deviceIdentity.osVer}$deviceName")
            }
        }
    }

    private companion object {
        const val LOCALE = "zh-Hans_CN"
        const val PHONE = "phone"
        const val ZERO = "0"
    }
}
