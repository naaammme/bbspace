package com.naaammme.bbspace.feature.search.filter

import android.app.DatePickerDialog
import android.text.format.DateFormat
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.naaammme.bbspace.core.model.SearchFilter
import com.naaammme.bbspace.core.model.SearchOp
import com.naaammme.bbspace.core.model.SearchTime
import com.naaammme.bbspace.feature.search.SearchViewModel
import java.util.Calendar

@Composable
internal fun SearchFilterPopup(
    filters: List<SearchFilter>,
    selectedMap: Map<String, Set<String>>,
    time: SearchTime,
    onToggle: (SearchFilter, SearchOp) -> Unit,
    onTimeChange: (SearchTime) -> Unit,
    onDismiss: () -> Unit
) {
    val orderedFilters = remember(filters) {
        filters.sortedBy { it.key != SearchViewModel.SORT_KEY }
    }

    Popup(
        alignment = Alignment.TopCenter,
        onDismissRequest = onDismiss,
        properties = PopupProperties(
            focusable = true,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .heightIn(max = 360.dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                orderedFilters.forEachIndexed { index, filter ->
                    val picked = selectedMap[filter.key].orEmpty()
                    SearchFilterSection(
                        filter = filter,
                        picked = picked,
                        time = time,
                        onToggle = { op -> onToggle(filter, op) },
                        onTimeChange = onTimeChange
                    )
                    if (index != orderedFilters.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchFilterSection(
    filter: SearchFilter,
    picked: Set<String>,
    time: SearchTime,
    onToggle: (SearchOp) -> Unit,
    onTimeChange: (SearchTime) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = filter.title,
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = if (filter.single) "单选" else "多选",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (filter.key == SearchViewModel.SORT_KEY) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filter.ops.forEach { op ->
                    FilterOptionChip(
                        label = op.label,
                        selected = isPicked(op, picked),
                        onClick = { onToggle(op) }
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                filter.ops.forEach { op ->
                    FilterOptionChip(
                        label = op.label,
                        selected = isPicked(op, picked),
                        onClick = { onToggle(op) }
                    )
                }
            }
        }

        if (filter.key == SearchViewModel.SINCE_KEY && picked.singleOrNull() == SearchViewModel.CUSTOM_TIME) {
            CustomTimePanel(
                time = time,
                onChange = onTimeChange
            )
        }
    }
}

@Composable
private fun FilterOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        }
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.onSecondaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun CustomTimePanel(
    time: SearchTime,
    onChange: (SearchTime) -> Unit
) {
    var draftTime by remember(time) { mutableStateOf(time) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DateBtn(
                label = "开始日期",
                timeS = draftTime.beginS,
                end = false,
                modifier = Modifier.weight(1f)
            ) { picked ->
                val end = when {
                    draftTime.endS == 0L -> 0L
                    draftTime.endS < picked -> endOfDay(picked)
                    else -> draftTime.endS
                }
                val next = SearchTime(beginS = picked, endS = end)
                draftTime = next
                if (next.isActive) {
                    onChange(next)
                }
            }
            DateBtn(
                label = "结束日期",
                timeS = draftTime.endS,
                end = true,
                modifier = Modifier.weight(1f)
            ) { picked ->
                val begin = when {
                    draftTime.beginS == 0L -> 0L
                    draftTime.beginS > picked -> startOfDay(picked)
                    else -> draftTime.beginS
                }
                val next = SearchTime(beginS = begin, endS = picked)
                draftTime = next
                if (next.isActive) {
                    onChange(next)
                }
            }
        }

        Text(
            text = if (draftTime.isActive) timeText(draftTime) else "请选择开始和结束日期",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DateBtn(
    label: String,
    timeS: Long,
    end: Boolean,
    modifier: Modifier = Modifier,
    onPicked: (Long) -> Unit
) {
    val context = LocalContext.current
    OutlinedButton(
        onClick = {
            val cal = Calendar.getInstance().apply {
                if (timeS > 0L) {
                    timeInMillis = timeS * 1000
                }
            }
            DatePickerDialog(
                context,
                { _, year, month, day ->
                    val picked = Calendar.getInstance().apply {
                        set(Calendar.YEAR, year)
                        set(Calendar.MONTH, month)
                        set(Calendar.DAY_OF_MONTH, day)
                        set(Calendar.HOUR_OF_DAY, if (end) 23 else 0)
                        set(Calendar.MINUTE, if (end) 59 else 0)
                        set(Calendar.SECOND, if (end) 59 else 0)
                        set(Calendar.MILLISECOND, if (end) 999 else 0)
                    }
                    onPicked(picked.timeInMillis / 1000)
                },
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH),
                cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        },
        modifier = modifier
    ) {
        Text(
            text = if (timeS > 0L) formatDay(timeS) else label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun isPicked(op: SearchOp, picked: Set<String>): Boolean {
    return if (op.isDefault) picked.isEmpty() else op.param in picked
}

private fun timeText(time: SearchTime): String {
    return "${formatDay(time.beginS)} 至 ${formatDay(time.endS)}"
}

private fun formatDay(timeS: Long): String {
    return DateFormat.format("yyyy-MM-dd", timeS * 1000).toString()
}

private fun startOfDay(timeS: Long): Long {
    return Calendar.getInstance().apply {
        timeInMillis = timeS * 1000
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis / 1000
}

private fun endOfDay(timeS: Long): Long {
    return Calendar.getInstance().apply {
        timeInMillis = timeS * 1000
        set(Calendar.HOUR_OF_DAY, 23)
        set(Calendar.MINUTE, 59)
        set(Calendar.SECOND, 59)
        set(Calendar.MILLISECOND, 999)
    }.timeInMillis / 1000
}
