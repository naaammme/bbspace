package com.naaammme.bbspace.feature.auth.login

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.naaammme.bbspace.core.auth.AuthRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed class LoginState {
    data object Idle : LoginState()
    data object Loading : LoginState()
    data object QrCodeReady : LoginState()
    data object Scanned : LoginState()
    data object Success : LoginState()
    data class Error(val message: String) : LoginState()
}

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val loginRepository: AuthRepository
) : ViewModel() {

    private val _loginState = MutableStateFlow<LoginState>(LoginState.Idle)
    val loginState: StateFlow<LoginState> = _loginState.asStateFlow()

    private val _qrBitmap = MutableStateFlow<Bitmap?>(null)
    val qrBitmap: StateFlow<Bitmap?> = _qrBitmap.asStateFlow()

    private val loginSessionId = loginRepository.newLoginSessionId()
    private var pollJob: Job? = null

    init {
        getQrCode()
    }

    fun getQrCode() {
        viewModelScope.launch {
            _loginState.value = LoginState.Loading

            loginRepository.getQrCode(loginSessionId)
                .onSuccess { qrCodeData ->
                    _loginState.value = LoginState.QrCodeReady
                    _qrBitmap.value = null
                    launch(Dispatchers.Default) {
                        _qrBitmap.value = generateQrCode(qrCodeData.url, 800)
                    }
                    startPolling(qrCodeData.authCode)
                }
                .onFailure { error ->
                    _loginState.value = LoginState.Error(error.message ?: "获取二维码失败")
                }
        }
    }

    private fun startPolling(authCode: String) {
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            while (true) {
                delay(2000)

                loginRepository.pollQrCode(authCode, loginSessionId)
                    .onSuccess { (status, credential) ->
                        when (status) {
                            0 -> {
                            }
                            1 -> {
                                _loginState.value = LoginState.Scanned
                            }
                            2 -> {
                                credential?.let {
                                    loginRepository.guestMode = false
                                    loginRepository.saveCredential(it)
                                    loginRepository.fetchMyInfo(it)
                                    _loginState.value = LoginState.Success
                                }
                                pollJob?.cancel()
                            }
                        }
                    }
                    .onFailure { error ->
                        _loginState.value = LoginState.Error(error.message ?: "轮询失败")
                        pollJob?.cancel()
                    }
            }
        }
    }

    fun stopPolling() {
        pollJob?.cancel()
    }

    override fun onCleared() {
        super.onCleared()
        stopPolling()
    }

    private fun generateQrCode(content: String, size: Int): Bitmap? {
        val writer = QRCodeWriter()
        val bitMatrix = writer.encode(content, BarcodeFormat.QR_CODE, size, size)
        val width = bitMatrix.width
        val height = bitMatrix.height
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                pixels[y * width + x] =
                    if (bitMatrix[x, y]) android.graphics.Color.BLACK
                    else android.graphics.Color.WHITE
            }
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        return bitmap
    }
}
