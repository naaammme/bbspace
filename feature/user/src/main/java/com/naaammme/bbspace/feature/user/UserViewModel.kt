package com.naaammme.bbspace.feature.user

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.auth.AuthRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class UserViewModel @Inject constructor(
    private val authRepo: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(UserUiState())
    val uiState: StateFlow<UserUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            authRepo.currentMidFlow.collectLatest { mid ->
                _uiState.value = UserUiState(user = authRepo.getUserInfo()?.takeIf { it.mid == mid })
                val credential = authRepo.getSavedCredential()?.takeIf { it.mid == mid } ?: return@collectLatest
                authRepo.fetchMineInfo(credential).onSuccess { user ->
                    if (user.mid == mid && authRepo.currentMidFlow.value == mid) {
                        _uiState.value = UserUiState(user = user)
                    }
                }
            }
        }
    }
}
