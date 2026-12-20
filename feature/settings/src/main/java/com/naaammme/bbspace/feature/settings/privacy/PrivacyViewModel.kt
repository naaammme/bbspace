package com.naaammme.bbspace.feature.settings.privacy

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.auth.AuthStore
import com.naaammme.bbspace.core.auth.CacheManager
import com.naaammme.bbspace.core.settings.SystemPrefs
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PrivacyUiState(
    val deviceInfo: Map<String, String> = emptyMap(),
    val sessionInfo: Map<String, String> = emptyMap(),
    val ticketInfo: Map<String, String> = emptyMap(),
    val guestInfo: Map<String, String> = emptyMap(),
    val regionCode: String = "",
    val hdInfo: Map<String, String> = emptyMap()
)

@HiltViewModel
class PrivacyViewModel @Inject constructor(
    private val authStore: AuthStore,
    private val cacheManager: CacheManager,
    systemPrefs: SystemPrefs
) : ViewModel() {

    private val _uiState = MutableStateFlow(PrivacyUiState())
    val uiState: StateFlow<PrivacyUiState> = _uiState.asStateFlow()

    internal val blockGaia = systemPrefs.blockGaia

    init {
        refresh()
    }

    fun refresh() {
        _uiState.value = PrivacyUiState(
            deviceInfo = cacheManager.getDeviceInfo(),
            sessionInfo = mapOf(
                "guestId" to cacheManager.guestId,
                "sessionId" to cacheManager.sessionId,
                "loginSessionId" to cacheManager.loginSessionId
            ),
            ticketInfo = cacheManager.getTicketInfo(),
            guestInfo = mapOf("guestId" to cacheManager.guestId),
            regionCode = cacheManager.getRegionCode(),
            hdInfo = mapOf(
                "currentMid" to authStore.mid.toString(),
                "hasHdAccessKey" to authStore.hasHdAccessKeyForCurrent().toString(),
                "hdAccessKey" to authStore.getHdAccessKeyForCurrent()
            )
        )
    }

    fun clearImageCache(onCleared: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                cacheManager.clearImageCache()
            }
            onCleared()
        }
    }

    fun clearAllCache(onCleared: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                cacheManager.clearAllCache()
            }
            refresh()
            onCleared()
        }
    }
}
