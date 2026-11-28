package com.naaammme.bbspace.core.common

import android.os.Build

/**
 * B站请求使用的 User-Agent 构建器
 */
object UserAgentBuilder {

    fun buildGrpcUserAgent(model: String, osVer: String): String {
        return "Dalvik/2.1.0 (Linux; U; Android $osVer; $model Build/PQ3A.190605.07021633) " +
                "${BiliConstants.VERSION} ${buildBiliAppTail(model, osVer)}"
    }

    fun buildRestfulUserAgent(model: String, osVer: String): String {
        return "Mozilla/5.0 BiliDroid/${BiliConstants.VERSION} (bbcallen@gmail.com) " +
                buildBiliAppTail(model, osVer)
    }

    fun buildPlayerUserAgent(): String {
        return "Bilibili Freedoooooom/MarkII"
    }

    fun buildWebUserAgent(): String {
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }

    fun buildEmbeddedWebUserAgent(baseUserAgent: String): String {
        val build = BiliConstants.BUILD_STR
        return buildString {
            append(baseUserAgent.replace("QQ", ""))
            if ("Mobile" !in baseUserAgent) append(" Mobile")
            append(" os/android wbType/common model/${Build.MODEL}")
            append(" build/$build osVer/${Build.VERSION.RELEASE} sdkInt/${Build.VERSION.SDK_INT}")
            append(" network/2 BiliApp/$build mobi_app/${BiliConstants.MOBI_APP}")
            append(" channel/${BiliConstants.CHANNEL} innerVer/$build")
            append(" c_locale/zh-Hans_CN s_locale/zh-Hans_CN")
            append(" disable_rcmd/0 themeId/1 sh/24")
            append(" timezone/Asia/Shanghai utcOffset/+08:00 isDaylightTime/0")
            append(" alwaysTranslate/0 ipRegion/CN legalRegion/CN")
        }
    }

    private fun buildBiliAppTail(model: String, osVer: String): String {
        return "os/android model/$model mobi_app/${BiliConstants.MOBI_APP} " +
                "build/${BiliConstants.BUILD_STR} channel/${BiliConstants.CHANNEL} " +
                "innerVer/${BiliConstants.BUILD_STR} osVer/$osVer network/2"
    }
}
