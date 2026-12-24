package com.naaammme.bbspace.infra.network.dns

import com.naaammme.bbspace.core.common.log.Logger

/**
 * Google DoH JSON
 * 直连 IP，支持 ECS，只查询 A 记录
 */
object GoogleDoh {
    private const val TAG = "GoogleDoh"
    private const val SERVER = "8.8.8.8"

    fun resolve(hostname: String): DnsResult? {
        return try {
            val url = "https://$SERVER/resolve?name=$hostname&type=A"
            parseDohDnsResultJson(httpDnsGet(url)).also { result ->
                if (result == null) {
                    Logger.w(TAG) { "Google DoH resolve failed for $hostname" }
                }
            }
        } catch (e: Exception) {
            Logger.w(TAG) { "Google DoH resolve failed for $hostname: ${e.message}" }
            null
        }
    }
}
