package com.naaammme.bbspace.feature.space.note

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.space.SpaceNoteDao
import com.naaammme.bbspace.core.space.SpaceNoteEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Immutable
data class SpaceNoteUiState(
    val content: String = ""
)

@HiltViewModel
class SpaceNoteViewModel @Inject constructor(
    private val dao: SpaceNoteDao
) : ViewModel() {
    private val _uiState = MutableStateFlow(SpaceNoteUiState())
    val uiState: StateFlow<SpaceNoteUiState> = _uiState.asStateFlow()

    private var observedUid = 0L
    private var observeJob: Job? = null

    fun observeNote(uid: Long) {
        if (uid <= 0L || uid == observedUid) return
        observedUid = uid
        _uiState.update {
            it.copy(content = "")
        }
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            dao.observeContent(uid).collectLatest { content ->
                _uiState.update {
                    it.copy(content = content.orEmpty())
                }
            }
        }
    }

    fun saveNote(
        uid: Long,
        name: String,
        face: String?,
        content: String
    ) {
        if (uid <= 0L) return
        viewModelScope.launch {
            val trimmedContent = content.trim()
            if (trimmedContent.isEmpty()) {
                dao.deleteByUid(uid)
            } else {
                dao.upsert(
                    SpaceNoteEntity(
                        uid = uid,
                        name = name,
                        face = face,
                        content = trimmedContent
                    )
                )
            }
        }
    }
}
