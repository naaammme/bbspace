package com.naaammme.bbspace.core.auth

import android.webkit.CookieManager
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WebViewCookies @Inject constructor(
    private val authStore: AuthStore,
    private val deviceIdentity: DeviceIdentity
) {
    private companion object {
        const val ACCOUNT_DOMAIN = "bilibili.com"
        val accountCookieNames = listOf(
            "SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5", "sid", "default_sites"
        )
        val buvidDomains = listOf(ACCOUNT_DOMAIN, "biligame.com")
    }

    private val mutex = Mutex()

    suspend fun sync() = mutex.withLock {
        val entries = withContext(Dispatchers.IO) { buildCookieEntries() }
        withContext(Dispatchers.Main.immediate) {
            val manager = CookieManager.getInstance()
            for ((url, value) in entries) {
                setCookie(manager, url, value)
            }
        }
    }

    /** 官方 JSBridge 按顺序拼接 CookieInfo 中的全部 Cookie，再追加 Buvid。 */
    fun accountCookieHeader(): String = buildList {
        authStore.getSavedCredential()?.cookies.orEmpty().forEach { cookie ->
            if (cookie.name.isNotEmpty() &&
                cookie.name.none { it == ';' || it.isISOControl() } &&
                cookie.value.none { it == ';' || it.isISOControl() }
            ) {
                add("${cookie.name}=${cookie.value}")
            }
        }
        val buvid = deviceIdentity.buvid
        if (buvid.isNotEmpty()) {
            add("Buvid=$buvid")
        }
    }.joinToString("; ")

    private fun buildCookieEntries(): List<Pair<String, String>> {
        val cookies = authStore.getSavedCredential()?.cookies.orEmpty().associateBy { it.name }
        val now = System.currentTimeMillis() / 1000
        return buildList {
            for (name in accountCookieNames) {
                val cookie = cookies[name]?.takeIf {
                    (it.expires == 0L || it.expires > now) &&
                        it.value.none { char -> char == ';' || char.isISOControl() }
                }
                val value = buildString {
                    append("$name=${cookie?.value.orEmpty()}; Domain=$ACCOUNT_DOMAIN; Path=/")
                    if (cookie == null) {
                        append("; Max-Age=0; Secure")
                    } else {
                        if (cookie.expires > 0) append("; Max-Age=${cookie.expires - now}")
                        if (cookie.secure) append("; Secure")
                        if (cookie.httpOnly) append("; HttpOnly")
                    }
                }
                add("https://$ACCOUNT_DOMAIN" to value)
            }

            val buvid = deviceIdentity.buvid
            if (buvid.isNotEmpty()) {
                for (domain in buvidDomains) {
                    add("https://$domain" to "Buvid=$buvid; Domain=$domain; Path=/; Secure")
                }
            }
        }
    }

    private suspend fun setCookie(manager: CookieManager, url: String, value: String) {
        suspendCancellableCoroutine { continuation ->
            manager.setCookie(url, value) { continuation.resume(Unit) }
        }
    }
}
