package com.naaammme.bbspace.feature.auth.account

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.auth.AccountProfileRepository
import com.naaammme.bbspace.core.auth.AuthRepository
import com.naaammme.bbspace.core.model.LoginCredential
import com.naaammme.bbspace.core.model.User
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface ProfileEditAction {
    data class Name(val value: String) : ProfileEditAction
    data class Signature(val value: String) : ProfileEditAction
    data class Sex(val value: Int) : ProfileEditAction
    data class Birthday(val value: String) : ProfileEditAction
    data class Avatar(val uri: Uri) : ProfileEditAction
}

data class ProfileEditUiState(
    val isOpen: Boolean = false,
    val profile: User? = null,
    val nickFree: Boolean? = null,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val message: String? = null
)

@HiltViewModel
class AccountViewModel @Inject constructor(
    private val authRepo: AuthRepository,
    private val profileRepo: AccountProfileRepository
) : ViewModel() {

    private val _accounts = MutableStateFlow<List<LoginCredential>>(emptyList())
    val accounts: StateFlow<List<LoginCredential>> = _accounts.asStateFlow()

    private val _currentMid = MutableStateFlow(0L)
    val currentMid: StateFlow<Long> = _currentMid.asStateFlow()

    private val _userInfoMap = MutableStateFlow<Map<Long, User>>(emptyMap())
    val userInfoMap: StateFlow<Map<Long, User>> = _userInfoMap.asStateFlow()

    private val _profileEdit = MutableStateFlow(ProfileEditUiState())
    val profileEdit: StateFlow<ProfileEditUiState> = _profileEdit.asStateFlow()

    private var profileLoadJob: Job? = null
    private var profileSaveJob: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        _accounts.value = authRepo.getAllAccounts()
        _currentMid.value = authRepo.getSavedCredential()?.mid ?: 0L
        _userInfoMap.value = authRepo.getAllUserInfos()
    }

    fun switchToGuest() {
        authRepo.guestMode = true
        refresh()
    }

    fun switchAccount(mid: Long) {
        authRepo.guestMode = false
        authRepo.switchAccount(mid)
        refresh()
    }

    fun removeAccount(mid: Long) {
        viewModelScope.launch {
            authRepo.removeAccount(mid)
            refresh()
        }
    }

    fun logout(credential: LoginCredential) {
        viewModelScope.launch {
            authRepo.logout(credential)
            authRepo.removeAccount(credential.mid)
            refresh()
        }
    }

    fun openProfileEdit() {
        val credential = authRepo.getSavedCredential() ?: return
        val cached = authRepo.getUserInfo()?.takeIf { it.mid == credential.mid }
        _profileEdit.value = ProfileEditUiState(
            isOpen = true,
            profile = cached,
            isLoading = true
        )
        profileLoadJob?.cancel()
        profileLoadJob = viewModelScope.launch {
            val userResult = authRepo.fetchMyInfo(credential)
            ensureActive()
            val fetchedUser = userResult.getOrNull()
            _profileEdit.value = _profileEdit.value.copy(
                profile = fetchedUser ?: cached,
                isLoading = false,
                message = userResult.exceptionOrNull()?.takeIf { cached == null }?.let {
                    it.message?.takeIf(String::isNotBlank) ?: "获取资料失败"
                }
            )
            if (fetchedUser != null) {
                _userInfoMap.value = _userInfoMap.value + (fetchedUser.mid to fetchedUser)
            }
        }
    }

    fun dismissProfileEdit() {
        profileLoadJob?.cancel()
        profileSaveJob?.cancel()
        _profileEdit.value = ProfileEditUiState()
    }

    fun consumeProfileMessage() {
        if (_profileEdit.value.message != null) {
            _profileEdit.value = _profileEdit.value.copy(message = null)
        }
    }

    fun loadNickFree() {
        viewModelScope.launch {
            profileRepo.isNickFree().onSuccess { free ->
                if (_profileEdit.value.isOpen) {
                    _profileEdit.value = _profileEdit.value.copy(nickFree = free)
                }
            }
        }
    }

    fun submitProfileEdit(action: ProfileEditAction) {
        val current = _profileEdit.value.profile ?: return
        if (_profileEdit.value.isSaving) return
        val successMessage = when (action) {
            is ProfileEditAction.Name -> "昵称已修改"
            is ProfileEditAction.Signature -> "签名已修改"
            is ProfileEditAction.Sex -> "性别已修改"
            is ProfileEditAction.Birthday -> "生日已修改"
            is ProfileEditAction.Avatar -> "头像已修改"
        }
        profileLoadJob?.cancel()
        _profileEdit.value = _profileEdit.value.copy(
            isLoading = false,
            isSaving = true,
            message = null
        )
        profileSaveJob = viewModelScope.launch {
            val result: Result<User> = when (action) {
                is ProfileEditAction.Name -> profileRepo.updateName(current, action.value)
                is ProfileEditAction.Signature -> profileRepo.updateSignature(current, action.value)
                is ProfileEditAction.Sex -> profileRepo.updateSex(current, action.value)
                is ProfileEditAction.Birthday -> profileRepo.updateBirthday(current, action.value)
                is ProfileEditAction.Avatar -> profileRepo.updateAvatar(current, action.uri)
            }
            ensureActive()
            result
                .onSuccess { updated ->
                    _profileEdit.value = _profileEdit.value.copy(
                        profile = updated,
                        nickFree = if (action is ProfileEditAction.Name) null else _profileEdit.value.nickFree,
                        isSaving = false,
                        message = successMessage
                    )
                    _userInfoMap.value = _userInfoMap.value + (updated.mid to updated)
                }
                .onFailure { error ->
                    _profileEdit.value = _profileEdit.value.copy(
                        isSaving = false,
                        message = error.message?.takeIf(String::isNotBlank) ?: "修改失败"
                    )
                }
        }
    }
}
