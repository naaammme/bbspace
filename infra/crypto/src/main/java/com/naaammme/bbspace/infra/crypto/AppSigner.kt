package com.naaammme.bbspace.infra.crypto

import com.naaammme.bbspace.core.common.BiliConstants
import java.security.MessageDigest

/**
 * Bilibili 标准参数签名算法
 *
 * 签名流程：
 * 1. 按 key 字母排序
 * 2. URL encode 拼接 key=value&key=value...
 * 3. 末尾追加 appsec
 * 4. 对整个字符串做 MD5
 */
object AppSigner {

    private val HEX_UPPER = "0123456789ABCDEF".toCharArray()
    private val HEX_LOWER = "0123456789abcdef".toCharArray()

    private fun isSafeChar(c: Char): Boolean =
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
            c == '-' || c == '_' || c == '.' || c == '~'

    /**
     * bilibili 自定义 URL encode
     * 保留: A-Z a-z 0-9 -_.~
     * 其他字符用 %XX（大写）编码
     */
    private fun biliUrlEncode(s: String): String {
        var sb: StringBuilder? = null
        val length = s.length
        var i = 0
        while (i < length) {
            val safeStart = i
            while (i < length && isSafeChar(s[i])) {
                i++
            }
            if (i == length) {
                return sb?.append(s, safeStart, length)?.toString() ?: s
            }
            val out = sb ?: StringBuilder(length).also { sb = it }
            if (i > safeStart) {
                out.append(s, safeStart, i)
            }
            val unsafeStart = i
            i++
            while (i < length && !isSafeChar(s[i])) {
                i++
            }
            for (byte in s.substring(unsafeStart, i).toByteArray(Charsets.UTF_8)) {
                val v = byte.toInt() and 0xFF
                out.append('%')
                out.append(HEX_UPPER[v ushr 4])
                out.append(HEX_UPPER[v and 0x0F])
            }
        }
        return sb?.toString() ?: s
    }

    /**
     * 对参数进行签名
     * @param params 参数 Map（原始值，未 URL 编码）
     * @param appKey APP Key（默认使用粉版 android）
     * @param appSec APP Secret（默认使用粉版 android）
     * @return 签名后的查询字符串（值已 URL 编码，包含 sign 参数）
     */
    fun sign(
        params: Map<String, String?>,
        appKey: String = BiliConstants.APP_KEY,
        appSec: String = BiliConstants.APP_SEC
    ): String {
        val mutableParams = params.toMutableMap()
        mutableParams["appkey"] = appKey

        // 按 key 排序（自然序），与官方 TreeMap 行为一致
        val sortedParams = mutableParams.toSortedMap()

        // URL encode 拼接：跳过空 key；value 为 null 视为空串（对齐官方 SignedQuery.m245465r）
        val encodedQueryString = sortedParams.entries
            .filter { it.key.isNotEmpty() }
            .joinToString("&") { (key, value) ->
                "${biliUrlEncode(key)}=${biliUrlEncode(value ?: "")}"
            }

        // 追加 appsec 并 MD5
        val sign = md5(encodedQueryString + appSec)

        return "$encodedQueryString&sign=$sign"
    }

    private fun md5(input: String): String {
        val md = MessageDigest.getInstance("MD5")
        val digest = md.digest(input.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_LOWER[v ushr 4]
            chars[i * 2 + 1] = HEX_LOWER[v and 0x0F]
        }
        return String(chars)
    }
}
