package com.naaammme.bbspace.infra.network.dns

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val HTTP_DNS_TIMEOUT_MS = 1000L
private const val MAX_ATTEMPTS_PER_POOL = 2

// 独立短超时 HTTP 客户端，固定走系统 DNS 防止与 BiliDns 递归，并复用 TCP/TLS 连接
// 保留默认 retryOnConnectionFailure=true，以便复用连接失效时透明重连，总耗时仍受 callTimeout 限制
private val httpDnsClient: OkHttpClient = OkHttpClient.Builder()
    .dns(Dns.SYSTEM)
    .connectTimeout(HTTP_DNS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .readTimeout(HTTP_DNS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .callTimeout(HTTP_DNS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .followRedirects(false)
    .followSslRedirects(false)
    .build()

internal fun evictHttpDnsConnections() {
    httpDnsClient.connectionPool.evictAll()
}

// 1s 超时的 HTTPDNS/DoH GET，失败抛异常由调用方记录
internal fun httpDnsGet(url: String): String {
    val request = Request.Builder().url(url).build()
    httpDnsClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) {
            throw IOException("HTTP ${response.code}")
        }
        return response.body?.string().orEmpty()
    }
}

internal sealed interface HttpDnsOutcome {
    data class Hit(val result: DnsResult) : HttpDnsOutcome
    data object Empty : HttpDnsOutcome
    data object Failed : HttpDnsOutcome
}

// 随机起点 + 最少失败优先轮询
internal class HttpDnsServerPool {
    private val failureCounts = ConcurrentHashMap<String, AtomicInteger>()

    fun resolve(servers: List<String>, attempt: (String) -> HttpDnsOutcome): DnsResult? {
        val start = ThreadLocalRandom.current().nextInt(servers.size)
        val candidates = List(servers.size) { offset ->
            val server = servers[(start + offset) % servers.size]
            server to (failureCounts[server]?.get() ?: 0)
        }
            .sortedBy { it.second }
            .take(MAX_ATTEMPTS_PER_POOL)
        for ((server) in candidates) {
            when (val outcome = attempt(server)) {
                is HttpDnsOutcome.Hit -> {
                    failureCounts.remove(server)
                    return outcome.result
                }
                HttpDnsOutcome.Empty -> {
                    failureCounts.remove(server)
                    return null
                }
                HttpDnsOutcome.Failed -> {
                    failureCounts.computeIfAbsent(server) { AtomicInteger(0) }.incrementAndGet()
                }
            }
        }
        return null
    }

    fun reset() {
        failureCounts.clear()
    }
}

// 解析 {dns:[{ttl,ips:[...]}]} 明文响应, 阿里和 B 站自建 HTTPDNS 共用
internal fun parseDnsResultJson(response: String): DnsResult? {
    val dnsArray = JSONObject(response).optJSONArray("dns") ?: return null
    val addresses = mutableListOf<InetAddress>()
    var minTtl = Long.MAX_VALUE
    for (i in 0 until dnsArray.length()) {
        val entry = dnsArray.getJSONObject(i)
        val ttl = entry.optLong("ttl", 60L)
        if (ttl < minTtl) minTtl = ttl
        val ips = entry.optJSONArray("ips") ?: continue
        for (j in 0 until ips.length()) {
            try {
                addresses.add(InetAddress.getByName(ips.getString(j)))
            } catch (_: Exception) {
            }
        }
    }
    val distinct = addresses.distinct()
    if (distinct.isEmpty()) return null
    val ttl = if (minTtl == Long.MAX_VALUE) 60L else minTtl
    return DnsResult(distinct, ttl)
}

// 解析 DoH JSON 响应，只收 A/AAAA 记录并取最小 TTL
internal fun parseDohDnsResultJson(response: String): DnsResult? {
    val json = JSONObject(response)
    if (json.optInt("Status", -1) != 0) return null
    val answers = json.optJSONArray("Answer") ?: return null
    val addresses = mutableListOf<InetAddress>()
    var minTtl = Long.MAX_VALUE
    for (i in 0 until answers.length()) {
        val entry = answers.getJSONObject(i)
        when (entry.optInt("type")) {
            1, 28 -> {
                val ttl = entry.optLong("TTL", 60L)
                if (ttl < minTtl) minTtl = ttl
                val ip = entry.optString("data")
                if (ip.isBlank()) continue
                try {
                    addresses.add(InetAddress.getByName(ip))
                } catch (_: Exception) {
                }
            }
        }
    }
    val distinct = addresses.distinct()
    if (distinct.isEmpty()) return null
    val ttl = if (minTtl == Long.MAX_VALUE) 60L else minTtl
    return DnsResult(distinct, ttl)
}
