package com.naaammme.bbspace.infra.network

import com.naaammme.bbspace.core.common.BiliConstants

/**
 * REST 请求签名密钥对
 *
 * 默认使用 APP，仅 passport 接口显式指定 PASSPORT
 */
enum class BiliSignKey(
    val appKey: String,
    val appSec: String
) {
    APP(
        appKey = BiliConstants.APP_KEY,
        appSec = BiliConstants.APP_SEC
    ),
    PASSPORT(
        appKey = BiliConstants.APP_KEY_PASSPORT,
        appSec = BiliConstants.APP_SEC_PASSPORT
    )
}
