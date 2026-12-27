package app.codecswitcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.codecswitcher.AudioDevice
import app.codecswitcher.HistoryEntry
import app.codecswitcher.HistorySummary
import app.codecswitcher.R
import app.codecswitcher.durationLabel
import app.codecswitcher.label
import app.codecswitcher.summarize
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    device: AudioDevice,
    entries: List<HistoryEntry>,
    recording: Boolean,
    onRecordingChange: (Boolean) -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
) {
    var days by rememberSaveable { mutableIntStateOf(7) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val today = LocalDate.now().toEpochDay()
    val fromDay = today - days + 1
    val summaries = entries.summarize(device.address, fromDay)

    if (confirmClear) {
        ConfirmDialog(
            title = "Clear history?",
            text = "This deletes all recorded dropouts for ${device.name}.",
            confirm = "Clear",
            onConfirm = onClear,
            onDismiss = { confirmClear = false },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Drop history") },
                navigationIcon = {
                    IconButton(onClose) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
                },
                actions = {
                    if (entries.any { it.key.address == device.address }) {
                        TextButton({ confirmClear = true }) { Text("Clear") }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(device.name, style = MaterialTheme.typography.headlineSmall)
            SwitchRow("Record in the background", "Checks every few minutes while music plays", recording, onRecordingChange)
            Choices("Period", listOf(7, 30, 90), days, { "$it days" }) { days = it }

            if (summaries.isEmpty()) {
                Text(if (recording) "Nothing recorded yet. Play some music and check back later." else "Nothing recorded.")
            } else {
                summaries.forEach { SummaryCard(it) }
                val byDay = entries.filter { it.key.address == device.address && it.day >= fromDay }.groupBy { it.day }
                // With a single day this would only repeat the cards above.
                if (byDay.size > 1) {
                    Text("By day", style = MaterialTheme.typography.titleMedium)
                    byDay.toSortedMap(reverseOrder()).forEach { (day, entries) ->
                        DayRows(dayLabel(day, today), entries.summarize(device.address, day))
                    }
                }
            }
            Text(
                "Connection tests are left out. Losses over the air or inside the headphones are not visible to the phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SummaryCard(summary: HistorySummary) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                summary.key.label(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(Modifier.fillMaxWidth()) {
                Metric("Dropouts", "${summary.dropouts}", Modifier.weight(1f))
                Metric("Listening time", durationLabel(summary.playedMs), Modifier.weight(1f))
                Metric("Per hour", summary.perHour?.let { "%.1f".format(it) } ?: "Needs 30 min", Modifier.weight(1f))
            }
        }
    }
}

private fun dayLabel(day: Long, today: Long): String = when (day) {
    today -> "Today"
    today - 1 -> "Yesterday"
    else -> LocalDate.ofEpochDay(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
}

@Composable
private fun DayRows(day: String, summaries: List<HistorySummary>) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(day, style = MaterialTheme.typography.labelLarge)
        summaries.forEach {
            Row(Modifier.fillMaxWidth()) {
                Text(it.key.label(), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${dropouts(it.dropouts)}, ${durationLabel(it.playedMs)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
