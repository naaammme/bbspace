package com.naaammme.bbspace.core.common.log

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class ErrorLog(
    val time: Long,
    val tag: String,
    val message: String,
    val stackTrace: String?
)

object ErrorCollector {
    private const val MAX = 100
    private const val PREFERENCES_NAME = "error_logs"
    private const val PERSISTENT_LOGS_KEY = "persistent_logs"

    private val buffer = ArrayDeque<ErrorLog>(MAX)
    private val _flow = MutableStateFlow<List<ErrorLog>>(emptyList())
    val flow: StateFlow<List<ErrorLog>> = _flow.asStateFlow()
    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        synchronized(buffer) {
            if (preferences != null) return

            val prefs = context.applicationContext
                .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            preferences = prefs

            val stored = prefs.getString(PERSISTENT_LOGS_KEY, null) ?: return
            val entries = runCatching { JSONArray(stored) }.getOrElse {
                prefs.edit().remove(PERSISTENT_LOGS_KEY).apply()
                return
            }
            for (index in 0 until entries.length()) {
                val item = entries.optJSONObject(index) ?: continue
                val entry = ErrorLog(
                    time = item.optLong("time"),
                    tag = item.optString("tag"),
                    message = item.optString("message"),
                    stackTrace = if (item.isNull("stackTrace")) null else item.optString("stackTrace")
                )
                if (buffer.size >= MAX) buffer.removeFirst()
                buffer.addLast(entry)
            }
            _flow.value = buffer.toList().asReversed()
        }
    }

    fun record(tag: String, message: String, tr: Throwable? = null) {
        val entry = ErrorLog(
            time = System.currentTimeMillis(),
            tag = tag,
            message = message,
            stackTrace = tr?.stackTraceToString()
        )
        synchronized(buffer) {
            if (buffer.size >= MAX) buffer.removeFirst()
            buffer.addLast(entry)
            _flow.value = buffer.toList().asReversed()
            val entries = JSONArray().apply {
                buffer.forEach { log ->
                    put(JSONObject().apply {
                        put("time", log.time)
                        put("tag", log.tag)
                        put("message", log.message)
                        put("stackTrace", log.stackTrace)
                    })
                }
            }
            preferences?.edit()?.putString(PERSISTENT_LOGS_KEY, entries.toString())?.apply()
        }
    }

    fun clear() {
        synchronized(buffer) {
            buffer.clear()
            preferences?.edit()?.remove(PERSISTENT_LOGS_KEY)?.apply()
            _flow.value = emptyList()
        }
    }
}
