package com.naaammme.bbspace.core.auth

import android.content.Context
import android.webkit.WebView
import com.naaammme.bbspace.infra.crypto.RegionCodeCache
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.infra.coldstart.ColdStartClient
import com.naaammme.bbspace.infra.crypto.BiliSessionId
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import com.naaammme.bbspace.infra.crypto.GuestIdGenerator
import com.naaammme.bbspace.infra.crypto.TicketGenerator
import com.naaammme.bbspace.infra.network.dns.BiliDns
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CacheManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val ticketGenerator: TicketGenerator,
    private val guestIdGenerator: GuestIdGenerator,
    private val regionCodeCache: RegionCodeCache,
    private val biliDns: BiliDns,
    private val coldStartClient: ColdStartClient,
    private val deviceIdentity: DeviceIdentity
) {
    companion object {
        private const val TAG = "CacheManager"
    }

    // ── 会话信息 ──

    val guestId: String get() = guestIdGenerator.getCachedGuestId()
    val sessionId: String get() = BiliSessionId.current

    // ── 设备信息 ──

    fun getDeviceInfo(): Map<String, String> = mapOf(
        "brand" to deviceIdentity.brand,
        "model" to deviceIdentity.model,
        "osVer" to deviceIdentity.osVer,
        "device" to deviceIdentity.device,
        "manufacturer" to deviceIdentity.manufacturer,
        "buildId" to deviceIdentity.buildId,
        "buildFingerprint" to deviceIdentity.buildFingerprint,
        "buvid" to deviceIdentity.buvid,
        "fp" to deviceIdentity.fp,
        "mac" to deviceIdentity.mac,
        "androidId" to deviceIdentity.androidId,
        "drmId" to deviceIdentity.drmId
    )

    // 缓存清理

    fun getTicketInfo(): Map<String, String> = ticketGenerator.getTicketInfo()

    fun clearTicketCache() {
        ticketGenerator.clearCachedTicket()
        Logger.d(TAG) { "Ticket 缓存已清除" }
    }

    fun clearRegionCache() {
        regionCodeCache.clear()
        Logger.d(TAG) { "地区码缓存已清除" }
    }

    fun clearDnsCache() {
        biliDns.clearCache()
        Logger.d(TAG) { "DNS 缓存已清除" }
    }

    fun clearColdStartCache() {
        coldStartClient.clearCache()
        Logger.d(TAG) { "冷启动缓存已清除" }
    }

    fun clearImageCache() {
        val imageLoader = coil3.SingletonImageLoader.get(context)
        imageLoader.memoryCache?.clear()
        imageLoader.diskCache?.clear()
        Logger.d(TAG) { "图片缓存已清除" }
    }

    suspend fun clearWebViewCache() {
        withContext(Dispatchers.Main.immediate) {
            try {
                WebView(context).apply {
                    clearCache(true)
                    destroy()
                }
                Logger.d(TAG) { "WebView 缓存已清除" }
            } catch (e: Exception) {
                Logger.w(TAG) { "WebView 缓存清除失败: ${e.message}" }
            }
        }
    }

    suspend fun clearAllCache() {
        clearWebViewCache()
        withContext(Dispatchers.IO) {
            clearTicketCache()
            clearRegionCache()
            clearDnsCache()
            clearColdStartCache()
            clearImageCache()
            context.cacheDir.listFiles()?.forEach { child ->
                if (child.name != "image_cache" && child.name != "WebView") {
                    child.deleteRecursively()
                }
            }
        }
        Logger.d(TAG) { "所有缓存已清除" }
    }

    fun getRegionCode(): String = regionCodeCache.get()
}
