package com.naaammme.bbspace.feature.settings.feed

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.feed.HdFeedClient
import com.naaammme.bbspace.core.feed.HdFeedState
import com.naaammme.bbspace.core.feed.HdQrPollState
import com.naaammme.bbspace.core.settings.FeedPrefs
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface HdBindUiState {
    data object ConfirmUnbind : HdBindUiState
    data object Loading : HdBindUiState
    data class QrReady(val imageBitmap: ImageBitmap) : HdBindUiState
    data object Scanned : HdBindUiState
    data class Error(val message: String) : HdBindUiState
}

@HiltViewModel
class FeedSettingsViewModel @Inject constructor(
    val prefs: FeedPrefs,
    authRepo: AuthRepository,
    private val hdFeedClient: HdFeedClient
) : ViewModel() {

    val currentMid = authRepo.currentMidFlow

    private val _hdState = MutableStateFlow(HdFeedState.UNBOUND)
    val hdState = _hdState.asStateFlow()

    private val _bindState = MutableStateFlow<HdBindUiState?>(null)
    val bindState = _bindState.asStateFlow()

    private var bindJob: Job? = null

    fun refreshHdState() {
        _hdState.value = hdFeedClient.stateForCurrent()
        if (currentMid.value <= 0L) dismissBind()
    }

    fun setHdFeed(enabled: Boolean) {
        _hdState.value = hdFeedClient.setEnabledForCurrent(enabled)
    }

    fun openBindDialog() {
        refreshHdState()
        if (currentMid.value <= 0L) return
        if (_hdState.value != HdFeedState.UNBOUND) {
            _bindState.value = HdBindUiState.ConfirmUnbind
            return
        }

        bindJob?.cancel()
        _bindState.value = HdBindUiState.Loading
        bindJob = viewModelScope.launch {
            try {
                val qr = hdFeedClient.requestQrCode()
                val qrImage = withContext(Dispatchers.Default) { generateQrImage(qr.url) }
                _bindState.value = HdBindUiState.QrReady(qrImage)
                while (true) {
                    delay(2000)
                    val result = hdFeedClient.pollQrCode(qr)
                    ensureActive()
                    when (result) {
                        HdQrPollState.Waiting -> Unit
                        HdQrPollState.Scanned -> _bindState.value = HdBindUiState.Scanned
                        HdQrPollState.Bound -> {
                            refreshHdState()
                            _bindState.value = null
                            return@launch
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                _bindState.value = HdBindUiState.Error(e.message ?: "绑定失败")
            }
        }
    }

    fun dismissBind() {
        bindJob?.cancel()
        bindJob = null
        _bindState.value = null
    }

    fun unbindHd() {
        hdFeedClient.clearKeyForCurrent()
        refreshHdState()
        dismissBind()
    }

    private fun generateQrImage(content: String): ImageBitmap {
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 600, 600)
        val w = matrix.width
        val h = matrix.height
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            val offset = y * w
            for (x in 0 until w) {
                pixels[offset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }.asImageBitmap()
    }
}
