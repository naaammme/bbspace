package com.naaammme.bbspace.feature.auth.sms

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.model.CountryCode
import com.naaammme.bbspace.core.model.GeetestResult
import com.naaammme.bbspace.core.model.SmsCodeResult
import com.naaammme.bbspace.core.model.SmsLoginState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SmsLoginViewModel @Inject constructor(
    private val authRepo: AuthRepository
) : ViewModel() {

    private val _state = MutableStateFlow<SmsLoginState>(SmsLoginState.Idle)
    val state: StateFlow<SmsLoginState> = _state.asStateFlow()

    private val _countdown = MutableStateFlow(0)
    val countdown: StateFlow<Int> = _countdown.asStateFlow()

    private var countdownJob: Job? = null
    private val loginSessionId = authRepo.newSmsLoginSessionId()
    private val _sentCode = MutableStateFlow<SmsCodeResult?>(null)
    val sentCode: StateFlow<SmsCodeResult?> = _sentCode.asStateFlow()

    // 暂存极验重试时需要的参数
    private var pendingTel = ""
    private var pendingCid = 86

    private val _countryList = MutableStateFlow<List<CountryCode>>(emptyList())
    val countryList: StateFlow<List<CountryCode>> = _countryList.asStateFlow()

    private val _selectedCountry = MutableStateFlow(CountryCode(countryCode = 86, cname = "中国大陆"))
    val selectedCountry: StateFlow<CountryCode> = _selectedCountry.asStateFlow()

    private val _loadingCountries = MutableStateFlow(false)
    val loadingCountries: StateFlow<Boolean> = _loadingCountries.asStateFlow()

    fun fetchCountryCodes() {
        if (_countryList.value.isNotEmpty()) return
        viewModelScope.launch {
            _loadingCountries.value = true
            authRepo.getCountryCodes()
                .onSuccess { response ->
                    _countryList.value = response.list
                    _selectedCountry.value = response.default
                }
                .onFailure { /* 失败保持默认 +86 */ }
            _loadingCountries.value = false
        }
    }

    fun selectCountry(country: CountryCode) {
        _selectedCountry.value = country
    }

    fun sendSms(tel: String) {
        if (_state.value is SmsLoginState.SendingSms || _state.value is SmsLoginState.Logging) return
        val cid = _selectedCountry.value.countryCode
        pendingTel = tel
        pendingCid = cid
        _sentCode.value = null
        doSendSms(emptyMap())
    }

    private fun doSendSms(captcha: Map<String, String>) {
        _state.value = SmsLoginState.SendingSms
        viewModelScope.launch {
            authRepo.sendSmsCode(pendingTel, pendingCid, loginSessionId, captcha)
                .onSuccess { result ->
                    if (result.recaptchaUrl.isNotBlank()) {
                        // TODO 用 WebView 加载完整验证 URL，通过 JSBridge 接收重发参数
                        val uri = Uri.parse(result.recaptchaUrl)
                        val gt = uri.getQueryParameter("gee_gt").orEmpty()
                        val challenge = uri.getQueryParameter("gee_challenge").orEmpty()
                        val token = uri.getQueryParameter("recaptcha_token").orEmpty()
                        _state.value = SmsLoginState.NeedGeetest(gt, challenge, token)
                    } else if (result.captchaKey.isBlank()) {
                        _state.value = SmsLoginState.Error("短信接口未返回验证码凭据")
                    } else {
                        _sentCode.value = result
                        _state.value = SmsLoginState.SmsSent
                        startCountdown()
                    }
                }
                .onFailure { e ->
                    _state.value = SmsLoginState.Error(e.message ?: "发送验证码失败")
                }
        }
    }

    fun onGeetestResult(challenge: SmsLoginState.NeedGeetest, result: GeetestResult) {
        if (_state.value === challenge) {
            doSendSms(
                mapOf(
                    "gee_validate" to result.validate,
                    "gee_seccode" to result.seccode,
                    "gee_challenge" to result.challenge,
                    "recaptcha_token" to challenge.token
                ).filterValues(String::isNotEmpty)
            )
        }
    }

    fun login(tel: String, code: String) {
        if (_state.value is SmsLoginState.Logging) return
        val cid = _selectedCountry.value.countryCode
        val sms = _sentCode.value
        if (sms == null || tel != pendingTel || cid != pendingCid) {
            _state.value = SmsLoginState.Error("请为当前手机号获取验证码")
            return
        }
        _state.value = SmsLoginState.Logging
        viewModelScope.launch {
            authRepo.loginBySms(tel, cid, code, loginSessionId, sms)
                .onSuccess { credential ->
                    authRepo.guestMode = false
                    authRepo.saveCredential(credential)
                    authRepo.fetchMyInfo(credential)
                    _state.value = SmsLoginState.Success(credential)
                }
                .onFailure { e ->
                    _state.value = SmsLoginState.Error(e.message ?: "登录失败")
                }
        }
    }

    fun dismissGeetest(challenge: SmsLoginState.NeedGeetest) {
        if (_state.value === challenge) {
            _state.value = SmsLoginState.Idle
        }
    }

    private fun startCountdown() {
        countdownJob?.cancel()
        countdownJob = viewModelScope.launch {
            for (i in 60 downTo 1) {
                _countdown.value = i
                delay(1000)
            }
            _countdown.value = 0
        }
    }
}
