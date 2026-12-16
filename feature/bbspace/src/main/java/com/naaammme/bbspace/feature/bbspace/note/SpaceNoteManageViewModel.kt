package com.naaammme.bbspace.feature.bbspace.note

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.space.SpaceNoteDao
import com.naaammme.bbspace.core.space.SpaceNoteEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

@Immutable
data class SpaceNoteManageUiState(
    val keyword: String = "",
    val items: List<SpaceNoteEntity> = emptyList(),
    val totalCount: Int = 0
)

@HiltViewModel
class SpaceNoteManageViewModel @Inject constructor(
    private val dao: SpaceNoteDao
) : ViewModel() {
    private val keyword = MutableStateFlow("")

    val uiState: StateFlow<SpaceNoteManageUiState> = combine(
        dao.observeAllNonBlank(),
        keyword
    ) { allItems, rawKeyword ->
        val trimmed = rawKeyword.trim()
        val filtered = if (trimmed.isEmpty()) {
            allItems
        } else {
            allItems.filter { note ->
                note.name.contains(trimmed, ignoreCase = true) ||
                    note.content.contains(trimmed, ignoreCase = true) ||
                    note.uid.toString().contains(trimmed)
            }
        }
        SpaceNoteManageUiState(
            keyword = rawKeyword,
            items = filtered,
            totalCount = allItems.size
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SpaceNoteManageUiState()
    )

    fun updateKeyword(value: String) {
        keyword.value = value
    }

    fun deleteNote(uid: Long) {
        if (uid <= 0L) return
        viewModelScope.launch {
            dao.deleteByUid(uid)
        }
    }

    suspend fun exportJson(): String {
        val notes = dao.getAllNonBlank()
        return withContext(Dispatchers.Default) {
            val arr = JSONArray()
            notes.forEach { note ->
                arr.put(
                    JSONObject()
                        .put("uid", note.uid)
                        .put("name", note.name)
                        .put("face", note.face)
                        .put("content", note.content)
                )
            }
            arr.toString(2).replace("\\/", "/")
        }
    }

    suspend fun importJson(json: String): Int {
        val items = withContext(Dispatchers.Default) {
            val arr = JSONArray(json)
            buildList(arr.length()) {
                repeat(arr.length()) { index ->
                    val obj = arr.getJSONObject(index)
                    val uid = obj.getLong("uid")
                    val content = obj.getString("content").trim()
                    if (uid > 0L) {
                        add(
                            SpaceNoteEntity(
                                uid = uid,
                                name = obj.optString("name"),
                                face = obj.optString("face").takeIf(String::isNotBlank),
                                content = content
                            )
                        )
                    }
                }
            }
        }
        if (items.isNotEmpty()) {
            dao.upsertAll(items)
        }
        return items.size
    }
}
