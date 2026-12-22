package com.naaammme.bbspace.feature.user

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.auth.AuthRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class UserViewModel @Inject constructor(
    private val authRepo: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(UserUiState())
    val uiState: StateFlow<UserUiState> = _uiState.asStateFlow()
    private var fetchJob: Job? = null

    init {
        viewModelScope.launch {
            authRepo.currentMidFlow.collect { mid ->
                _uiState.value = UserUiState(user = authRepo.getUserInfo()?.takeIf { it.mid == mid })
                refresh()
            }
        }
    }

    fun refresh() {
        fetchJob?.cancel()
        val mid = authRepo.currentMidFlow.value
        val credential = authRepo.getSavedCredential()?.takeIf { mid > 0L && it.mid == mid } ?: return
        fetchJob = viewModelScope.launch {
            authRepo.fetchMineInfo(credential).onSuccess { user ->
                if (user.mid == mid && authRepo.currentMidFlow.value == mid) {
                    _uiState.value = UserUiState(user = user)
                }
            }
        }
    }
}
