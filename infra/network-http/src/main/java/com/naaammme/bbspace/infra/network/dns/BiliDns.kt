package com.naaammme.bbspace.infra.network.dns

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.infra.crypto.RegionCodeCache
import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Inet6Address
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * B站 HTTPDNS 加速
 *
 * B站业务域名
 *   国内/未知地区：B站运营商 HTTPDNS → 阿里 HTTPDNS → 系统 DNS
 *   海外地区：Google DoH → B站运营商 HTTPDNS → 阿里 HTTPDNS → 系统 DNS
 *
 * 视频 CDN 域名
 *   国内/未知地区：阿里 HTTPDNS → 系统 DNS
 *   海外地区：Google DoH → 阿里 HTTPDNS → 系统 DNS
 *
 * 其他域名
 *   系统 DNS
 */
class BiliDns(
    context: Context,
    private val regionCodeCache: RegionCodeCache
) : Dns {
    companion object {
        private const val TAG = "BiliDns"
        private const val FALLBACK_TTL_MS = 60_000L // 兜底 60 秒
        private const val MIN_HTTPDNS_TTL_MS = 120_000L // 业务域名本地最小 TTL，降低热域名刷新频率
        private const val NO_NETWORK_HANDLE = -1L

        // 启动时主动预热的高频业务域名
        private val PREFETCH_DOMAINS = setOf(
            "app.bilibili.com",
            "api.bilibili.com",
            "api.live.bilibili.com",
        )

        // 视频 CDN 域名后缀
        private val VIDEO_CDN_SUFFIXES = listOf(
            ".bilivideo.com",
            ".bilivideo.cn",
            ".akamaized.net",
        )

        // 业务接口 / 图片静态资源域名后缀
        private val HTTPDNS_SUFFIXES = listOf(
            ".bilibili.com",
            ".bilibili.cn",
            ".hdslb.com",
            ".hdslb.net",
        )
    }

    private enum class DomainType { HTTPDNS, VIDEO_CDN, OTHER }

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val expireAt: Long
    )

    // 当前网络句柄、运营商码和 IPv6 能力,懒解析避免构造时在主线程做 IPC
    private data class NetworkState(
        val networkHandle: Long,
        val operatorCode: String?,
        val hasIpv6: Boolean,
    )

    private data class InFlightKey(
        val hostname: String,
        val networkHandle: Long
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val refreshing = ConcurrentHashMap.newKeySet<String>()
    private val inFlight = ConcurrentHashMap<InFlightKey, CompletableFuture<DnsResult?>>()
    private val refreshExecutor: ExecutorService = Executors.newFixedThreadPool(3) { r ->
        Thread(r, "bili-dns-refresh").apply { isDaemon = true }
    }
    // 独立单线程处理切网回调，避免预热或刷新阻塞时延迟清缓存和状态切换
    private val networkExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bili-dns-network").apply { isDaemon = true }
    }
    private val appContext = context.applicationContext
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networkExecutor.execute {
                handleNetworkChanged(network)
            }
        }
    }

    @Volatile
    private var started = false

    @Volatile
    private var networkChanged: (() -> Unit)? = null

    @Volatile
    private var systemDnsEnabled = true

    private val networkState = AtomicReference<NetworkState?>(null)

    /**
     * 启动 DNS 预热和网络监听
     */
    @SuppressLint("MissingPermission")
    fun start(systemDnsEnabled: Boolean, onNetworkChanged: (() -> Unit)? = null) {
        this.systemDnsEnabled = systemDnsEnabled
        networkChanged = onNetworkChanged
        if (started) return
        started = true
        prefetch()
        connectivityManager?.registerDefaultNetworkCallback(networkCallback)
    }

    // 懒解析,首次访问时在调用线程完成 IPC
    @SuppressLint("MissingPermission")
    private fun currentNetworkState(): NetworkState {
        networkState.get()?.let { return it }
        val resolved = buildNetworkState(connectivityManager?.activeNetwork, connectivityManager)
        return if (networkState.compareAndSet(null, resolved)) resolved else networkState.get()!!
    }

    /**
     * 手动清空缓存
     */
    fun clearCache() {
        resetCaches()
        Logger.d(TAG) { "DNS cache cleared" }
    }

    private fun resetCaches() {
        cache.clear()
        refreshing.clear()
        BiliHttpDns.resetFailures()
        AlibabaHttpDns.resetFailures()
        evictHttpDnsConnections()
    }

    private fun handleNetworkChanged(network: Network) {
        val newNetworkHandle = network.networkHandle
        val previous = networkState.get()
        if (newNetworkHandle == previous?.networkHandle) return

        val resolved = if (previous == null) {
            // 首次回调无旧缓存可清，直接构建完整状态，避免冷启动预热读到半成品
            val initial = buildNetworkState(network)
            if (networkState.compareAndSet(null, initial)) {
                Logger.d(TAG) { "Initial network ready, handle=$newNetworkHandle, operator=${initial.operatorCode}, ipv6=${initial.hasIpv6}" }
                return
            }
            if (networkState.get()?.networkHandle == newNetworkHandle) return
            networkState.set(initial)
            resetCaches()
            initial
        } else {
            // 先切换 handle 并清缓存，确保切网后首批请求不命中旧缓存，再补齐运营商和 IPv6 状态
            networkState.set(NetworkState(newNetworkHandle, operatorCode = null, hasIpv6 = false))
            resetCaches()
            buildNetworkState(network).also { networkState.set(it) }
        }
        Logger.d(TAG) { "Network changed, handle=$newNetworkHandle, cache cleared" }
        prefetch(resolved)
        networkChanged?.invoke()
    }

    /**
     * 预取 API 域名 DNS，启动时后台调用
     *
     * 整体在 refreshExecutor 上执行,确保 currentNetworkState() 的
     * ConnectivityManager/TelephonyManager IPC 不落到主线程
     * (start 在主线程调用本方法)
     */
    private fun prefetch() {
        refreshExecutor.execute {
            prefetch(currentNetworkState())
        }
    }

    private fun prefetch(state: NetworkState) {
        if (systemDnsEnabled) return
        Logger.d(TAG) { "DNS prefetch start operator=${state.operatorCode}, ipv6=${state.hasIpv6}" }
        for (host in PREFETCH_DOMAINS) {
            refreshExecutor.execute {
                try {
                    if (cache.containsKey(host)) return@execute
                    resolveCoalesced(host, DomainType.HTTPDNS, state)?.let { result ->
                        Logger.d(TAG) { "Prefetched $host: ${orderAddresses(result.addresses, state.hasIpv6)}" }
                    }
                } catch (e: Exception) {
                    Logger.w(TAG) { "Prefetch failed for $host: ${e.message}" }
                }
            }
        }
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val domainType = classifyDomain(hostname)
        if (domainType == DomainType.OTHER) return Dns.SYSTEM.lookup(hostname)
        if (systemDnsEnabled) return Dns.SYSTEM.lookup(hostname).distinct()

        val state = currentNetworkState()
        cachedOrNull(hostname, state.hasIpv6)?.let { return it }

        resolveCoalesced(hostname, domainType, state)?.let { result ->
            val ordered = orderAddresses(result.addresses, state.hasIpv6)
            Logger.d(TAG) { "HTTPDNS resolved $hostname ($domainType): $ordered (ttl=${result.ttlSeconds}s)" }
            return ordered
        }

        Logger.d(TAG) { "Falling back to system DNS for $hostname" }
        return Dns.SYSTEM.lookup(hostname).distinct()
    }

    // 按 (host, networkHandle) 合并并发解析，避免冷启动重复请求且隔离切网前后的结果
    private fun resolveCoalesced(
        hostname: String,
        domainType: DomainType,
        state: NetworkState
    ): DnsResult? {
        val key = InFlightKey(hostname, state.networkHandle)
        val created = CompletableFuture<DnsResult?>()
        val existing = inFlight.putIfAbsent(key, created)
        if (existing != null) {
            return try {
                existing.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                null
            }
        }
        var result: DnsResult? = null
        return try {
            result = when (domainType) {
                DomainType.HTTPDNS -> queryHttpDns(hostname, state.operatorCode)
                DomainType.VIDEO_CDN -> queryVideoHttpDns(hostname)
                DomainType.OTHER -> null
            }
            if (result != null) {
                cacheResult(hostname, domainType, result.addresses, result.ttlSeconds, state.networkHandle)
            }
            result
        } finally {
            created.complete(result)
            inFlight.remove(key, created)
        }
    }

    private fun classifyDomain(hostname: String): DomainType {
        if (HTTPDNS_SUFFIXES.any { hostname.endsWith(it) }) return DomainType.HTTPDNS
        if (VIDEO_CDN_SUFFIXES.any { hostname.endsWith(it) }) return DomainType.VIDEO_CDN
        return DomainType.OTHER
    }

    private fun cachedOrNull(hostname: String, hasIpv6: Boolean): List<InetAddress>? {
        val entry = cache[hostname] ?: return null
        val now = System.currentTimeMillis()
        val ordered = orderAddresses(entry.addresses, hasIpv6)
        if (now < entry.expireAt) {
            Logger.d(TAG) { "Cache hit for $hostname: $ordered" }
            return ordered
        }
        // 过期了，返回旧值，后台异步刷新
        scheduleRefresh(hostname)
        Logger.d(TAG) { "Cache stale for $hostname, returning old and refreshing async" }
        return ordered
    }

    private fun scheduleRefresh(hostname: String) {
        if (!refreshing.add(hostname)) return // 已在刷新中
        val state = currentNetworkState()
        val domainType = classifyDomain(hostname)
        refreshExecutor.execute {
            try {
                val result = resolveCoalesced(hostname, domainType, state)
                if (result != null) {
                    Logger.d(TAG) { "Async refresh done for $hostname: ${orderAddresses(result.addresses, state.hasIpv6)}" }
                } else if (state.networkHandle == currentNetworkState().networkHandle) {
                    // 刷新失败且网络未变,顺延 TTL 保留旧值,避免反复同步阻塞
                    val old = cache[hostname]
                    if (old != null) {
                        cache[hostname] = old.copy(expireAt = System.currentTimeMillis() + FALLBACK_TTL_MS)
                    }
                }
            } catch (e: Exception) {
                Logger.w(TAG) { "Async refresh failed for $hostname: ${e.message}" }
            } finally {
                refreshing.remove(hostname)
            }
        }
    }

    private fun cacheResult(
        hostname: String,
        domainType: DomainType,
        addresses: List<InetAddress>,
        ttlSeconds: Long,
        networkHandle: Long
    ) {
        if (networkHandle != currentNetworkState().networkHandle) return
        val remoteTtlMs = if (ttlSeconds > 0) ttlSeconds * 1000 else FALLBACK_TTL_MS
        val ttlMs = when (domainType) {
            DomainType.HTTPDNS -> maxOf(remoteTtlMs, MIN_HTTPDNS_TTL_MS)
            DomainType.VIDEO_CDN,
            DomainType.OTHER -> remoteTtlMs
        }
        cache[hostname] = CacheEntry(
            addresses = addresses,
            expireAt = System.currentTimeMillis() + ttlMs
        )
    }

    private fun orderAddresses(addresses: List<InetAddress>, hasIpv6: Boolean): List<InetAddress> {
        if (hasIpv6) return addresses
        val ipv4 = addresses.filterIsInstance<Inet4Address>()
        if (ipv4.isEmpty() || ipv4.size == addresses.size) return addresses
        return ipv4 + addresses.filterNot { it is Inet4Address }
    }

    private fun queryHttpDns(hostname: String, operatorCode: String?): DnsResult? {
        return if (preferGoogleDoh()) {
            GoogleDoh.resolve(hostname)
                ?: BiliHttpDns.resolve(hostname, operatorCode)
                ?: AlibabaHttpDns.resolve(hostname)
        } else {
            BiliHttpDns.resolve(hostname, operatorCode)
                ?: AlibabaHttpDns.resolve(hostname)
        }
    }

    private fun queryVideoHttpDns(hostname: String): DnsResult? {
        return if (preferGoogleDoh()) {
            GoogleDoh.resolve(hostname)
                ?: AlibabaHttpDns.resolve(hostname)
        } else {
            AlibabaHttpDns.resolve(hostname)
        }
    }

    private fun preferGoogleDoh(): Boolean {
        val region = regionCodeCache.get()
        return region.isNotBlank() && region != "CN"
    }

    @SuppressLint("MissingPermission")
    private fun buildNetworkState(
        network: Network?,
        cm: ConnectivityManager? = connectivityManager
    ): NetworkState {
        if (network == null || cm == null) {
            return NetworkState(NO_NETWORK_HANDLE, operatorCode = null, hasIpv6 = false)
        }
        return NetworkState(
            networkHandle = network.networkHandle,
            operatorCode = readOperatorCode(cm, network),
            hasIpv6 = detectIpv6Capability(cm, network)
        )
    }

    // 只在蜂窝网络下取运营商码(mcc+mnc), WiFi 和无 SIM 返回 null, ISP 识别交给 BiliHttpDns
    @SuppressLint("MissingPermission")
    private fun readOperatorCode(cm: ConnectivityManager, network: Network): String? {
        val capabilities = cm.getNetworkCapabilities(network)
        if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) != true) return null

        val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        return tm?.networkOperator?.takeIf { it.isNotBlank() }
            ?: tm?.simOperator?.takeIf { it.isNotBlank() }
    }

    @SuppressLint("MissingPermission")
    // 当前网络存在非链路本地 IPv6 地址时认为可优先保留 AAAA 顺序
    private fun detectIpv6Capability(cm: ConnectivityManager, network: Network): Boolean {
        val linkProperties = cm.getLinkProperties(network) ?: return false
        return linkProperties.linkAddresses.any { linkAddress ->
            val address = linkAddress.address
            address is Inet6Address &&
                !address.isAnyLocalAddress &&
                !address.isLoopbackAddress &&
                !address.isLinkLocalAddress
        }
    }
}
