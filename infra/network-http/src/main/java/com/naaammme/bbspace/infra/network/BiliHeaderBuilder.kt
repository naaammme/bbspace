package com.naaammme.bbspace.infra.network

import com.naaammme.bbspace.core.common.AuthProvider
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.UserAgentBuilder
import com.naaammme.bbspace.infra.crypto.RegionCodeCache
import com.naaammme.bbspace.infra.crypto.AuroraEidGenerator
import com.naaammme.bbspace.infra.crypto.BiliSessionId
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import com.naaammme.bbspace.infra.crypto.GuestIdGenerator
import com.naaammme.bbspace.infra.crypto.LegalRegionCache
import com.naaammme.bbspace.infra.crypto.TicketGenerator
import com.naaammme.bbspace.infra.crypto.TraceIdGenerator
import javax.inject.Inject
import javax.inject.Singleton
/**
 * RESTful 请求公共 Header 构建器
 * 按照官方顺序构建
 * 登录态从 AuthProvider 自动读取
 */
@Singleton
class BiliHeaderBuilder @Inject constructor(
    private val authProvider: AuthProvider,
    private val deviceIdentity: DeviceIdentity,
    private val metadataBuilder: BiliMetadataBuilder,
    private val regionCodeCache: RegionCodeCache,
    private val legalRegionCache: LegalRegionCache,
    private val ticketGenerator: TicketGenerator,
    private val guestIdGenerator: GuestIdGenerator
) {
    private val userAgents by lazy {
        BiliRestProfile.entries.associateWith { profile ->
            UserAgentBuilder.buildRestfulUserAgent(
                model = deviceIdentity.model,
                osVer = deviceIdentity.osVer,
                version = profile.version,
                mobiApp = profile.mobiApp,
                build = profile.build
            )
        }
    }

    fun build(profile: BiliRestProfile = BiliRestProfile.APP): Map<String, String> {
        val mid = authProvider.mid
        return buildMap {
            put("accept", "*/*")
            put("app-key", profile.appKeyName)
            put("bili-http-engine", "ignet")
            put("buvid", deviceIdentity.buvid)
            put("content-type", "application/x-www-form-urlencoded; charset=utf-8")
            put("env", BiliConstants.ENV)
            put("fp_local", deviceIdentity.fp)
            put("fp_remote", deviceIdentity.fp)
            val guestId = guestIdGenerator.getCachedGuestId()
            if (guestId.isNotEmpty()) {
                put("guestid", guestId)
            }
            put("session_id", BiliSessionId.current)
            put("user-agent", userAgents.getValue(profile))
            if (mid > 0) {
                put("x-bili-aurora-eid", AuroraEidGenerator.generate(mid))
            }
            put("x-bili-locale-bin", metadataBuilder.localeBase64)
            put("x-bili-metadata-ip-region", regionCodeCache.get())
            val legalRegion = legalRegionCache.get()
            if (mid > 0 && legalRegion.isNotEmpty()) {
                put("x-bili-metadata-legal-region", legalRegion)
            }
            if (mid > 0) {
                put("x-bili-mid", mid.toString())
            }
            put("x-bili-network-bin", metadataBuilder.networkBase64)
            val ticket = ticketGenerator.getTicketForHeader(mid, authProvider.accessToken)
            if (ticket.isNotEmpty()) {
                put("x-bili-ticket", ticket)
            }
            put("x-bili-trace-id", TraceIdGenerator.generate())
        }
    }
}
