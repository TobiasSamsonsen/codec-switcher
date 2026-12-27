package app.codecswitcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.codecswitcher.Advice
import app.codecswitcher.LdacQuality
import app.codecswitcher.R
import app.codecswitcher.TestState
import app.codecswitcher.Verdict

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TestScreen(
    deviceName: String,
    state: TestState,
    onStart: (minutes: Int) -> Unit,
    onChoose: (quality: Long) -> Unit,
    onClose: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Connection test") },
                navigationIcon = {
                    IconButton(onClose) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            when (state) {
                TestState.Idle -> Intro(deviceName, onStart)
                is TestState.Running -> Running(state, onClose)
                is TestState.Done -> Result(state.advice, state.sampleRate, onChoose, onClose)
                is TestState.Failed -> {
                    Text("Test stopped", style = MaterialTheme.typography.headlineSmall)
                    Text(state.reason)
                    Intro(deviceName, onStart)
                }
            }
        }
    }
}

@Composable
private fun Intro(deviceName: String, onStart: (Int) -> Unit) {
    var minutes by rememberSaveable { mutableIntStateOf(2) }
    Text("Find the best LDAC bitrate for $deviceName", style = MaterialTheme.typography.headlineSmall)
    Text("Start some music, then use your headphones the way you normally do. If you usually walk around, include the farthest places you go.")
    Text(
        "The test uses the highest bitrate, so you may hear stutters. Your current settings come back afterwards.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Choices("Length", listOf(1, 2, 5), minutes, { if (it == 1) "1 minute" else "$it minutes" }) { minutes = it }
    Button({ onStart(minutes) }, Modifier.fillMaxWidth()) { Text("Start test") }
}

@Composable
private fun Running(state: TestState.Running, onCancel: () -> Unit) {
    val secondsLeft = ((state.totalMs - state.measuredMs).coerceAtLeast(0) + 999) / 1000
    Text(
        if (state.playing) "Testing" else "Play some music to continue",
        style = MaterialTheme.typography.headlineSmall,
    )
    LinearProgressIndicator(
        progress = { (state.measuredMs.toFloat() / state.totalMs).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(),
    )
    Row(Modifier.fillMaxWidth()) {
        Metric("Time left", "%d:%02d".format(secondsLeft / 60, secondsLeft % 60), Modifier.weight(1f))
        Metric("Dropouts", "${state.dropouts}", Modifier.weight(1f))
    }
    Text("Move around as you normally would. You can turn the screen off.")
    OutlinedButton(onCancel) { Text("Cancel") }
}

@Composable
private fun Result(advice: Advice, sampleRate: Int, onChoose: (Long) -> Unit, onKeep: () -> Unit) {
    fun label(quality: Long) = LdacQuality.label(quality, sampleRate)
    val stable = advice.stable

    Text(
        if (stable == null) "Best choice: ${label(advice.quality)}" else "${label(advice.quality)} is right on the edge",
        style = MaterialTheme.typography.headlineSmall,
    )
    when {
        stable != null -> Text("It should work most of the time but may stutter where the connection is weakest. Which matters more to you?")
        advice.linkTooWeak -> Text("Even this may stutter where the connection was weakest. Keeping the phone closer will help.")
        else -> Text("This is the highest bitrate that should hold everywhere you went.")
    }

    if (stable == null) {
        Button({ onChoose(advice.quality) }, Modifier.fillMaxWidth()) { Text("Use ${label(advice.quality)}") }
    } else {
        Option("Sound quality", "${label(advice.quality)}. More detail, with occasional stutters.") { onChoose(advice.quality) }
        Option("Connection stability", "${label(stable)}. Fewer stutters, with less detail.") { onChoose(stable) }
    }

    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Results", style = MaterialTheme.typography.titleMedium)
            advice.levels.forEachIndexed { index, level ->
                Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                    Text(label(level.quality), Modifier.weight(1f))
                    Text(
                        when (level.verdict) {
                            Verdict.STABLE -> if (index == 0) "No dropouts" else "Should be stable"
                            Verdict.EDGE -> if (index == 0) dropouts(advice.dropouts) else "On the edge"
                            Verdict.DROPS -> if (index == 0) dropouts(advice.dropouts) else "Would drop"
                        },
                    )
                }
            }
            Text(
                "${label(advice.levels.first().quality)} was measured. The lower bitrates are estimated from how much got through.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    TextButton(onKeep) { Text("Keep current settings") }
}

fun dropouts(count: Long) = if (count == 1L) "1 dropout" else "$count dropouts"

@Composable
private fun Option(title: String, body: String, onClick: () -> Unit) {
    Card(onClick, Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(MaterialTheme.colorScheme.primaryContainer)) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body)
        }
    }
}
