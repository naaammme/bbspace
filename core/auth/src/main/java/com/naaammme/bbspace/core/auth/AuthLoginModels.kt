package com.naaammme.bbspace.core.auth

/**
 * 二维码登录数据
 */
data class QrCodeData(
    val url: String,          // 二维码 URL
    val authCode: String      // 授权码
)

data class SmsCodeResult(
    val captchaKey: String,
    val recaptchaUrl: String,
    val isNew: Boolean
)

data class CountryCode(
    val countryCode: Int,
    val cname: String
)

data class CountryListResponse(
    val default: CountryCode,
    val list: List<CountryCode>
)
