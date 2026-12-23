package com.naaammme.bbspace.infra.grpc

import android.util.Base64
import com.naaammme.bbspace.core.common.AuthProvider
import com.naaammme.bbspace.core.common.BiliConstants
import com.naaammme.bbspace.core.common.UserAgentBuilder
import com.naaammme.bbspace.infra.crypto.AuroraEidGenerator
import com.naaammme.bbspace.infra.crypto.BiliSessionId
import com.naaammme.bbspace.infra.crypto.DeviceIdentity
import com.naaammme.bbspace.infra.crypto.GuestIdGenerator
import com.naaammme.bbspace.infra.crypto.LegalRegionCache
import com.naaammme.bbspace.infra.crypto.RegionCodeCache
import com.naaammme.bbspace.infra.crypto.TicketGenerator
import com.naaammme.bbspace.infra.crypto.TraceIdGenerator
import com.naaammme.bbspace.infra.network.BiliMetadataBuilder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * gRPC 请求 Header 构建器
 * 按照官方顺序构建,自动 Base64 编码所有 -bin 后缀的 header
 * 登录态从 AuthProvider 自动读取
 */
@Singleton
class GrpcHeaderBuilder @Inject constructor(
    private val authProvider: AuthProvider,
    private val deviceIdentity: DeviceIdentity,
    private val metadataBuilder: BiliMetadataBuilder,
    private val regionCodeCache: RegionCodeCache,
    private val legalRegionCache: LegalRegionCache,
    private val ticketGenerator: TicketGenerator,
    private val guestIdGenerator: GuestIdGenerator,
) {
    private val userAgent by lazy {
        UserAgentBuilder.buildGrpcUserAgent(deviceIdentity.model, deviceIdentity.osVer)
    }

    fun build(
        deviceBin: ByteArray? = null,
        compressed: Boolean = false,
    ): Map<String, String> {
        val mid = authProvider.mid
        val accessKey = authProvider.accessToken
        val guestId = guestIdGenerator.getCachedGuestId()
        val deviceBytes = deviceBin ?: metadataBuilder.buildDevice(guestId)
        return buildMap {
            put("accept", "*/*")
            put("accept-encoding", "gzip, deflate, br")
            put("app-key", BiliConstants.APP_KEY_NAME)
            if (accessKey.isNotEmpty()) {
                put("authorization", "identify_v1 $accessKey")
            }
            put("bili-http-engine", "ignet")
            put("buvid", deviceIdentity.buvid)
            put("content-type", "application/grpc")
            put("env", BiliConstants.ENV)
            put("fp_local", deviceIdentity.fp)
            put("fp_remote", deviceIdentity.fp)
            if (compressed) {
                put("grpc-accept-encoding", "identity, gzip")
                put("grpc-encoding", "gzip")
            }
            if (guestId.isNotEmpty()) {
                put("guestid", guestId)
            }
            put("session_id", BiliSessionId.current)
            put("user-agent", userAgent)
            if (mid > 0) {
                val auroraEid = AuroraEidGenerator.generate(mid)
                if (auroraEid.isNotEmpty()) {
                    put("x-bili-aurora-eid", auroraEid)
                }
            }
            put(
                "x-bili-device-bin",
                Base64.encodeToString(deviceBytes, Base64.NO_WRAP or Base64.NO_PADDING)
            )
            put("x-bili-fawkes-req-bin", metadataBuilder.fawkesBase64)
            put("x-bili-locale-bin", metadataBuilder.localeBase64)
            put(
                "x-bili-metadata-bin",
                Base64.encodeToString(
                    metadataBuilder.buildMetadata(accessKey),
                    Base64.NO_WRAP or Base64.NO_PADDING
                )
            )
            put("x-bili-metadata-ip-region", regionCodeCache.get())
            val legalRegion = legalRegionCache.get()
            if (mid > 0 && legalRegion.isNotEmpty()) {
                put("x-bili-metadata-legal-region", legalRegion)
            }
            if (mid > 0) {
                put("x-bili-mid", mid.toString())
            }
            put("x-bili-network-bin", metadataBuilder.networkBase64)
            put("x-bili-restriction-bin", metadataBuilder.restrictionBase64)
            val ticket = ticketGenerator.getTicketForHeader(mid, accessKey)
            if (ticket.isNotEmpty()) {
                put("x-bili-ticket", ticket)
            }
            put("x-bili-trace-id", TraceIdGenerator.generate())
        }
    }
}
