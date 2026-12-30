package com.naaammme.bbspace.feature.bbspace.historyname

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.naaammme.bbspace.core.common.log.Logger
import com.naaammme.bbspace.feature.bbspace.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class HistoryNameTab(val label: String) {
    UID_TO_NAME("UID 查昵称"),
    NAME_TO_UID("昵称查 UID"),
    EXACT_NAME_TO_UID("精确昵称查询")
}

internal data class HistoryUidItem(
    val uid: Long,
    val userName: String
)

internal sealed interface HistoryNameResult {
    data class Names(val uid: Long, val names: List<String>) : HistoryNameResult
    data class Uids(val items: List<HistoryUidItem>) : HistoryNameResult
}

internal data class HistoryNameUiState(
    val tab: HistoryNameTab = HistoryNameTab.UID_TO_NAME,
    val input: String = "",
    val prefixMode: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null,
    val result: HistoryNameResult? = null
)

internal class HistoryNameViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(HistoryNameUiState())
    val uiState = _uiState.asStateFlow()
    private var queryJob: Job? = null

    fun selectTab(tab: HistoryNameTab) {
        if (_uiState.value.tab == tab) return
        queryJob?.cancel()
        _uiState.update {
            it.copy(tab = tab, input = "", isLoading = false, error = null, result = null)
        }
    }

    fun updateInput(value: String) {
        _uiState.update { it.copy(input = value, error = null) }
    }

    fun setPrefixMode(prefix: Boolean) {
        _uiState.update { it.copy(prefixMode = prefix, error = null) }
    }

    fun search() {
        val state = _uiState.value
        val trimmed = state.input.trim()
        val uid = if (state.tab == HistoryNameTab.UID_TO_NAME) {
            trimmed.filter { it in '0'..'9' }
                .takeIf { it.length in 1..16 }
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?: run {
                    _uiState.update { it.copy(error = "请输入包含 1~16 位数字的 UID") }
                    return
                }
        } else {
            val validationError = when {
                trimmed.isEmpty() -> "请输入要查询的昵称"
                trimmed.length > 64 -> "昵称最多 64 个字符"
                trimmed.any(Char::isISOControl) -> "昵称不能包含控制字符"
                state.tab == HistoryNameTab.NAME_TO_UID && state.prefixMode && trimmed.length < 2 ->
                    "前缀匹配至少需要 2 个字符"
                else -> null
            }
            if (validationError != null) {
                _uiState.update { it.copy(error = validationError) }
                return
            }
            0L
        }

        queryJob?.cancel()
        _uiState.update { it.copy(isLoading = true, error = null) }
        queryJob = viewModelScope.launch {
            try {
                val result = when (state.tab) {
                    HistoryNameTab.UID_TO_NAME -> {
                        val names = requestData("$BASE_URL/history-names?uid=$uid")
                            .optJSONArray("names")
                        HistoryNameResult.Names(
                            uid = uid,
                            names = if (names == null) emptyList() else List(names.length()) { names.getString(it) }
                        )
                    }

                    HistoryNameTab.NAME_TO_UID -> {
                        val mode = if (state.prefixMode) "prefix" else "exact"
                        val items = requestData("$BASE_URL/history-uids?name=${Uri.encode(trimmed)}&mode=$mode")
                            .optJSONArray("items")
                        HistoryNameResult.Uids(
                            items = if (items == null) emptyList() else List(items.length()) { i ->
                                val obj = items.getJSONObject(i)
                                HistoryUidItem(
                                    uid = obj.getString("uid").toLong(),
                                    userName = obj.getString("user_name")
                                )
                            }
                        )
                    }

                    HistoryNameTab.EXACT_NAME_TO_UID -> {
                        val data = requestData("$BASE_URL/name-to-uid?name=${Uri.encode(trimmed)}")
                        val matchedUid = data.optString("uid").toLongOrNull()?.takeIf { it > 0L }
                        val matchedName = data.optString("name").ifBlank { trimmed }
                        HistoryNameResult.Uids(
                            items = matchedUid?.let {
                                listOf(HistoryUidItem(uid = it, userName = matchedName))
                            }.orEmpty()
                        )
                    }
                }
                _uiState.update { it.copy(isLoading = false, result = result) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG) { "历史昵称查询失败: ${e.message}" }
                _uiState.update { it.copy(isLoading = false, error = e.message ?: "查询失败") }
            }
        }
    }

    private suspend fun requestData(url: String): JSONObject = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("X-Client", "bbspace")
        }
        try {
            val code = conn.responseCode
            if (code == 429) error("查询过于频繁，请稍后再试")
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(body) }.getOrNull()
                ?: error("查询失败($code)")
            if (json.optInt("code", -1) != 0) {
                error(json.optString("message").ifBlank { "查询失败($code)" })
            }
            json.getJSONObject("data")
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val TAG = "HistoryName"
        const val BASE_URL = "https://bbspace.top/api"
        const val TIMEOUT_MS = 10_000
        val USER_AGENT = "BBSpace/${BuildConfig.APP_VERSION_NAME} (Android)"
    }
}
