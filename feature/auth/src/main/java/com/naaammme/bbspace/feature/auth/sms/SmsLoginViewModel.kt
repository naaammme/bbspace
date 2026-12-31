package com.naaammme.bbspace.feature.auth.sms

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.auth.CountryCode
import com.naaammme.bbspace.core.auth.SmsCaptchaException
import com.naaammme.bbspace.core.auth.SmsCodeResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed class SmsLoginState {
    data object Idle : SmsLoginState()
    data object SendingSms : SmsLoginState()
    data object SmsSent : SmsLoginState()
    data class NeedCaptcha(val url: String) : SmsLoginState()
    data object Logging : SmsLoginState()
    data object Success : SmsLoginState()
    data class Error(val msg: String) : SmsLoginState()
}

@HiltViewModel
class SmsLoginViewModel @Inject constructor(
    private val authRepo: AuthRepository
) : ViewModel() {

    private val _state = MutableStateFlow<SmsLoginState>(SmsLoginState.Idle)
    val state: StateFlow<SmsLoginState> = _state.asStateFlow()

    private val _imageCaptchaCallback = MutableSharedFlow<Pair<Int, String>>(extraBufferCapacity = 1)
    val imageCaptchaCallback = _imageCaptchaCallback.asSharedFlow()

    private val _countdown = MutableStateFlow(0)
    val countdown: StateFlow<Int> = _countdown.asStateFlow()

    private var countdownJob: Job? = null
    private var sendingImageCaptcha = false
    private val loginSessionId = authRepo.newLoginSessionId()
    private val _sentCode = MutableStateFlow<SmsCodeResult?>(null)
    val sentCode: StateFlow<SmsCodeResult?> = _sentCode.asStateFlow()

    // 暂存人机验证重试时需要的参数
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

    private fun doSendSms(captcha: Map<String, String>, keepCaptchaOpen: Boolean = false) {
        if (keepCaptchaOpen) {
            sendingImageCaptcha = true
        } else {
            _state.value = SmsLoginState.SendingSms
        }
        viewModelScope.launch {
            try {
                authRepo.sendSmsCode(pendingTel, pendingCid, loginSessionId, captcha)
                    .onSuccess { result ->
                        if (result.recaptchaUrl.isNotBlank()) {
                            _state.value = SmsLoginState.NeedCaptcha(result.recaptchaUrl)
                        } else if (result.captchaKey.isBlank()) {
                            _state.value = SmsLoginState.Error("短信接口未返回验证码凭据")
                        } else {
                            if (keepCaptchaOpen) _imageCaptchaCallback.tryEmit(0 to "")
                            _sentCode.value = result
                            _state.value = SmsLoginState.SmsSent
                            startCountdown()
                        }
                    }
                    .onFailure { e ->
                        if (e is SmsCaptchaException && keepCaptchaOpen && _state.value is SmsLoginState.NeedCaptcha) {
                            _imageCaptchaCallback.tryEmit(-105 to e.message)
                        } else {
                            _state.value = SmsLoginState.Error(e.message ?: "发送验证码失败")
                        }
                    }
            } finally {
                sendingImageCaptcha = false
            }
        }
    }

    fun onCaptchaResult(
        challenge: SmsLoginState.NeedCaptcha,
        params: Map<String, String>,
        keepOpen: Boolean
    ) {
        if (_state.value === challenge && (!keepOpen || !sendingImageCaptcha)) {
            doSendSms(params, keepCaptchaOpen = keepOpen)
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
                    _state.value = SmsLoginState.Success
                }
                .onFailure { e ->
                    _state.value = SmsLoginState.Error(e.message ?: "登录失败")
                }
        }
    }

    fun dismissCaptcha(challenge: SmsLoginState.NeedCaptcha) {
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
