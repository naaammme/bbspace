package com.naaammme.bbspace.core.model

import androidx.compose.runtime.Immutable

@Immutable
data class SleepTimerState(
    val durationMs: Long,
    val deadlineElapsedRealtimeMs: Long
)
