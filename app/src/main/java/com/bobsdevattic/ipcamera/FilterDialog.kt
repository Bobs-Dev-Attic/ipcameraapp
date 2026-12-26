package com.bobsdevattic.ipcamera

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.TimeUnit

private val SHORT_DAY = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)

/**
 * A button that opens the filters. A memory card only knows when it recorded, so [saved] is null
 * there, and the day is picked outside; otherwise it says what there is to choose from.
 */
@Composable
fun FilterButton(
    filter: ClipFilter,
    saved: List<SavedFile>?,
    cameras: List<Camera> = emptyList(),
    onChange: (ClipFilter) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) {
        IconLabel(R.drawable.ic_filter_list, if (filter.count == 0) "Filter" else "Filter (${filter.count} on)")
    }
    if (open) FilterDialog(filter, saved, cameras, onChange) { open = false }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choices(title: String, options: List<Pair<String, T>>, chosen: Set<T>, onToggle: (T) -> Unit) {
    if (options.isEmpty()) return
    Text(title, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (label, value) ->
            FilterChip(selected = value in chosen, onClick = { onToggle(value) }, label = { Text(label) })
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterDialog(
    filter: ClipFilter,
    saved: List<SavedFile>?,
    cameras: List<Camera>,
    onChange: (ClipFilter) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Filter and sort") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (saved != null) {
                    // What was chosen stays listed, even once nothing of it is left.
                    val objects = (saved.flatMap { it.objects } + filter.objects).distinct().sorted()
                    Choices("Objects, motion and sounds", objects.map { name -> name.replaceFirstChar { it.uppercase() } to name }, filter.objects) {
                        onChange(filter.copy(objects = filter.objects.toggled(it)))
                    }
                    Choices("Type", SavedKind.entries.map { it.label to it }, filter.kinds) {
                        onChange(filter.copy(kinds = filter.kinds.toggled(it)))
                    }
                    if (cameras.size > 1) {
                        Choices("Camera", cameras.map { it.name to it.id }, filter.cameras) {
                            onChange(filter.copy(cameras = filter.cameras.toggled(it)))
                        }
                    }
                    DateChoices(filter, onChange)
                }
                Choices("Time of day", DayPart.entries.map { it.label to it }, filter.times) {
                    onChange(filter.copy(times = filter.times.toggled(it)))
                }
                if (saved == null) {
                    Text(
                        "A memory card does not say what was seen. Choose the day above the list.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("Order", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Newest first" to false, "Oldest first" to true).forEach { (label, oldest) ->
                        FilterChip(
                            selected = filter.oldestFirst == oldest,
                            onClick = { onChange(filter.copy(oldestFirst = oldest)) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { IconLabel(R.drawable.ic_check, "Done") } },
        dismissButton = {
            TextButton(onClick = { onChange(ClipFilter()) }) { IconLabel(R.drawable.ic_close, "Clear") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DateChoices(filter: ClipFilter, onChange: (ClipFilter) -> Unit) {
    var choosingFrom by remember { mutableStateOf<Boolean?>(null) }
    val today = LocalDate.now()
    Text("Date", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            "Any" to (null to null),
            "Today" to (today to today),
            "Yesterday" to (today.minusDays(1) to today.minusDays(1)),
            "Last 7 days" to (today.minusDays(6) to today),
        ).forEach { (label, range) ->
            FilterChip(
                selected = filter.from == range.first && filter.to == range.second,
                onClick = { onChange(filter.copy(from = range.first, to = range.second)) },
                label = { Text(label) },
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { choosingFrom = true }) {
            IconLabel(R.drawable.ic_calendar_month, "From ${filter.from?.format(SHORT_DAY) ?: "any day"}")
        }
        TextButton(onClick = { choosingFrom = false }) {
            IconLabel(R.drawable.ic_calendar_month, "To ${filter.to?.format(SHORT_DAY) ?: "any day"}")
        }
    }
    val from = choosingFrom ?: return
    PickDay(
        (if (from) filter.from else filter.to) ?: today,
        onDismiss = { choosingFrom = null },
    ) { day ->
        // The other end moves along, so that the range is never back to front.
        onChange(
            if (from) {
                filter.copy(from = day, to = filter.to?.let { maxOf(it, day) })
            } else {
                filter.copy(from = filter.from?.let { minOf(it, day) }, to = day)
            },
        )
        choosingFrom = null
    }
}

/** A calendar in a dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickDay(day: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    // The picker counts in UTC milliseconds.
    val state = rememberDatePickerState(TimeUnit.DAYS.toMillis(day.toEpochDay()))
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            IconAction(R.drawable.ic_check, "Choose day") {
                val picked = state.selectedDateMillis
                if (picked == null) onDismiss() else onPick(LocalDate.ofEpochDay(TimeUnit.MILLISECONDS.toDays(picked)))
            }
        },
        dismissButton = { IconAction(R.drawable.ic_close, "Cancel", onClick = onDismiss) },
    ) { DatePicker(state) }
}
