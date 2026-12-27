package app.codecswitcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.codecswitcher.LinkHealth
import app.codecswitcher.LinkMonitor
import app.codecswitcher.LinkSample
import app.codecswitcher.LinkState
import app.codecswitcher.healthOf
import app.codecswitcher.recentSentKbps
import kotlinx.coroutines.flow.Flow

private const val GRANT_COMMAND = "adb shell pm grant app.codecswitcher android.permission.DUMP"

@Composable
fun LinkCard(stateFlow: Flow<LinkState>, onTest: (() -> Unit)?, onHistory: () -> Unit) {
    val state by stateFlow.collectAsStateWithLifecycle(initialValue = LinkState.Loading)
    when (val current = state) {
        LinkState.NotPermitted -> SetupCard()
        LinkState.Loading -> HealthCard { Text("Reading connection") }
        LinkState.Unsupported -> HealthCard { Text("This phone's Bluetooth report does not include connection data.") }
        is LinkState.Ready -> HealthCard {
            Readout(current.samples)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onTest != null) FilledTonalButton(onTest) { Text("Test connection") }
                TextButton(onHistory) { Text("Drop history") }
            }
        }
    }
}

@Composable
private fun SetupCard() {
    val context = LocalContext.current
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Title()
            Text("To see the bitrate being sent and any dropped audio, run this once from a computer with adb:")
            SelectionContainer {
                Text(
                    GRANT_COMMAND,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                )
            }
            FilledTonalButton({
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("adb command", GRANT_COMMAND))
            }) { Text("Copy command") }
            Text(
                "This lets the app read system diagnostic reports. It only reads the Bluetooth one.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun HealthCard(content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Title()
            content()
        }
    }
}

@Composable
private fun Title() {
    Text(
        "Connection health",
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun Readout(samples: List<LinkSample>) {
    val last = samples.last()
    val health = healthOf(samples)
    Text(
        when (health) {
            LinkHealth.IDLE -> "Nothing playing"
            LinkHealth.STABLE -> "Stable"
            LinkHealth.STRUGGLING -> "Struggling to keep up"
            LinkHealth.DROPPING -> "Dropping audio"
        },
        style = MaterialTheme.typography.headlineSmall,
        color = if (health == LinkHealth.DROPPING) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
    val dropouts = samples.sumOf { it.newDropouts }
    if (last.streaming || dropouts > 0) {
        Row(Modifier.fillMaxWidth()) {
            if (last.targetKbps != null) {
                val sent = if (last.streaming) recentSentKbps(samples) else null
                Metric("Sent, estimated", sent?.let { "$it of ${last.targetKbps} kbps" } ?: "–", Modifier.weight(1f))
            }
            Metric("Dropouts, last 2 min", "$dropouts", Modifier.weight(1f))
        }
    } else {
        Text("Play something to check the connection.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (samples.any { it.sentKbps != null }) SentChart(samples)
    if (last.streaming && last.targetKbps == null) {
        Text(
            "Sent bitrate is only available for LDAC, and dropouts may stay at 0 with this codec.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SentChart(samples: List<LinkSample>) {
    val line = MaterialTheme.colorScheme.primary
    val target = MaterialTheme.colorScheme.outline
    val drop = MaterialTheme.colorScheme.error
    val grid = MaterialTheme.colorScheme.outlineVariant
    val now = samples.last().timeMs
    val top = maxOf(1100, samples.maxOf { it.sentKbps ?: 0 }, samples.maxOf { it.targetKbps ?: 0 }).toFloat()
    val caption = MaterialTheme.colorScheme.onSurfaceVariant
    val dropMoments = samples.count { it.newDrops > 0 }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "Sent bitrate (dashed line is the target)",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Canvas(
            Modifier.fillMaxWidth().height(72.dp).semantics {
                contentDescription = "Sent bitrate over the last two minutes, with $dropMoments dropouts marked"
            },
        ) {
            fun x(timeMs: Long) = size.width * (1f - (now - timeMs).toFloat() / LinkMonitor.HISTORY_MS)
            fun y(kbps: Int) = size.height * (1f - kbps / top)

            drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
            val dashes = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
            samples.zipWithNext().forEach { (a, b) ->
                val kbps = b.targetKbps
                if (kbps != null && b.streaming) {
                    drawLine(target, Offset(x(a.timeMs), y(kbps)), Offset(x(b.timeMs), y(kbps)), 1.dp.toPx(), pathEffect = dashes)
                }
            }
            val path = Path()
            var drawing = false
            samples.forEach { sample ->
                val kbps = sample.sentKbps
                if (kbps == null) {
                    drawing = false
                } else {
                    if (drawing) path.lineTo(x(sample.timeMs), y(kbps)) else path.moveTo(x(sample.timeMs), y(kbps))
                    drawing = true
                }
            }
            drawPath(path, line, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            samples.filter { it.newDrops > 0 }.forEach {
                drawCircle(drop, 2.dp.toPx(), Offset(x(it.timeMs), size.height - 6.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("2 min ago", style = MaterialTheme.typography.labelSmall, color = caption)
            if (dropMoments > 0) Text("Dots mark dropouts", style = MaterialTheme.typography.labelSmall, color = caption)
            Text("Now", style = MaterialTheme.typography.labelSmall, color = caption)
        }
    }
}
