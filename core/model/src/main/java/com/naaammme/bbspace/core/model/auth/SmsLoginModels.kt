package com.naaammme.bbspace.core.model

sealed class SmsLoginState {
    data object Idle : SmsLoginState()
    data object SendingSms : SmsLoginState()
    data object SmsSent : SmsLoginState()
    data class NeedCaptcha(val url: String) : SmsLoginState()
    data object Logging : SmsLoginState()
    data class Success(val credential: LoginCredential) : SmsLoginState()
    data class Error(val msg: String) : SmsLoginState()
}

class SmsCaptchaException(override val message: String) : Exception(message)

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
