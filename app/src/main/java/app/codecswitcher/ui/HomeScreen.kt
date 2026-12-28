package app.codecswitcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.codecswitcher.ApplyResult
import app.codecswitcher.AudioDevice
import app.codecswitcher.BitDepth
import app.codecswitcher.Codec
import app.codecswitcher.CodecConfig
import app.codecswitcher.DeviceKind
import app.codecswitcher.LdacQuality
import app.codecswitcher.LinkState
import app.codecswitcher.MonitorState
import app.codecswitcher.Profile
import app.codecswitcher.R
import app.codecswitcher.SampleRate
import app.codecswitcher.Settings
import app.codecswitcher.SetupState
import app.codecswitcher.bitrateLabel
import app.codecswitcher.channelLabel
import app.codecswitcher.planFor
import app.codecswitcher.satisfies
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: MonitorState,
    listState: LazyListState,
    link: Flow<LinkState>,
    setup: StateFlow<SetupState>,
    settings: Settings,
    actions: AppActions,
    onEdit: (String) -> Unit,
    onTest: (String) -> Unit,
    onHistory: (String) -> Unit,
) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = { TopAppBar(title = { Text("Codec Switcher") }, scrollBehavior = scroll) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!state.permitted) {
                item {
                    Prompt(
                        "Allow Bluetooth access",
                        "This lets the app see your headphones and the codec they use. Notifications show the current codec.",
                        "Continue",
                        actions.requestPermissions,
                    )
                }
                return@LazyColumn
            }
            if (!state.bluetoothOn) {
                item {
                    Prompt("Bluetooth is off", "Turn it on to see your devices.", "Bluetooth settings", actions.openBluetoothSettings)
                }
                return@LazyColumn
            }

            if (state.connected.isEmpty()) {
                item {
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Text("No headphones or speakers connected", Modifier.padding(20.dp))
                    }
                }
            }
            items(state.connected, key = { "live-${it.address}" }) { device ->
                LiveCard(device, settings.profiles[device.address], state.results[device.address], actions, onEdit)
            }

            state.connected.firstOrNull { it.active }?.let { active ->
                val canTest = active.linked && active.selectable.any { it.type == Codec.LDAC }
                item(key = "link") { 
                    LinkCard(
                        link,
                        setup,
                        actions,
                        onTest = if (canTest) ({ onTest(active.address) }) else null,
                        onHistory = { onHistory(active.address) },
                    )
                }
            }

            item {
                SwitchRow(
                    "Switch automatically",
                    "Apply each device's profile when it connects",
                    settings.autoSwitch,
                    actions.setAutoSwitch,
                )
            }

            item {
                Text(
                    "Devices",
                    Modifier.padding(top = 8.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (state.devices.isEmpty()) {
                item {
                    Prompt("No audio devices", "Pair headphones or a speaker first.", "Bluetooth settings", actions.openBluetoothSettings)
                }
            }
            items(state.devices, key = { it.address }) { device ->
                DeviceRow(device, settings.profiles[device.address]) { onEdit(device.address) }
            }
        }
    }
}

@Composable
private fun Prompt(title: String, body: String, button: String, onClick: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick) { Text(button) }
        }
    }
}

@Composable
private fun LiveCard(
    device: AudioDevice,
    profile: Profile?,
    result: ApplyResult?,
    actions: AppActions,
    onEdit: (String) -> Unit,
) {
    val colors = if (device.active) {
        CardDefaults.cardColors(MaterialTheme.colorScheme.primaryContainer)
    } else {
        CardDefaults.cardColors()
    }
    Card(Modifier.fillMaxWidth(), colors = colors) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                if (device.active) "${device.name}, current output" else device.name,
                style = MaterialTheme.typography.titleMedium,
            )
            val current = device.current
            when {
                !device.linked -> {
                    Text("Android only lets linked apps read or change a device's codec.")
                    Button({ actions.link(device.address) }) { Text("Link device") }
                }
                current == null -> Text("Reading codec")
                else -> CodecReadout(current)
            }
            if (device.linked) ProfileStatus(device, profile, result, actions, onEdit)
        }
    }
}

@Composable
private fun CodecReadout(config: CodecConfig) {
    Text(Codec.name(config.type, config.systemName), style = MaterialTheme.typography.displaySmall)
    Row(Modifier.fillMaxWidth()) {
        CardMetric("Sample rate", SampleRate.label(config.sampleRates), Modifier.weight(1f))
        CardMetric("Bits per sample", BitDepth.label(config.bits), Modifier.weight(1f))
    }
    Row(Modifier.fillMaxWidth()) {
        CardMetric("Bitrate", config.bitrateLabel(), Modifier.weight(1f))
        CardMetric("Channels", channelLabel(config.channels), Modifier.weight(1f))
    }
}

/** Inherits the card's own text colour, which differs for the current output. */
@Composable
private fun CardMetric(label: String, value: String, modifier: Modifier) =
    Metric(label, value, modifier, LocalContentColor.current.copy(alpha = 0.8f), LocalContentColor.current)

@Composable
private fun ProfileStatus(
    device: AudioDevice,
    profile: Profile?,
    result: ApplyResult?,
    actions: AppActions,
    onEdit: (String) -> Unit,
) {
    val active = profile?.takeIf { it.enabled }
    val target = active?.planFor(device.selectable)?.target
    val matches = target != null && device.current?.satisfies(target) == true
    val message = when {
        profile == null -> "No profile yet"
        active == null -> "Profile is off"
        result is ApplyResult.Applying -> "Applying your profile"
        result is ApplyResult.Failed && !matches -> result.reason
        matches && result is ApplyResult.Applied && result.unsupported.isNotEmpty() ->
            "Profile applied, except ${result.unsupported.joinToString(" and ")}, which this device does not support"
        matches -> "Matches your profile"
        else -> "Different from your profile"
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (active != null && !matches && result !is ApplyResult.Applying) {
            FilledTonalButton({ actions.applyNow(device.address) }) { Text("Apply") }
        }
        TextButton(
            { onEdit(device.address) },
            colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
        ) { Text(if (profile == null) "Create" else "Edit") }
    }
}

@Composable
private fun DeviceRow(device: AudioDevice, profile: Profile?, onClick: () -> Unit) {
    Card(onClick, Modifier.fillMaxWidth()) {
        ListItem(
            supportingContent = { Text(profile?.summary() ?: "No profile") },
            leadingContent = { Icon(painterResource(device.kind.icon()), contentDescription = null) },
            trailingContent = { if (device.connected) Text("Connected") },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        ) { Text(device.name) }
    }
}

private fun DeviceKind.icon() = when (this) {
    DeviceKind.HEADPHONES -> R.drawable.ic_headphones
    DeviceKind.SPEAKER -> R.drawable.ic_speaker
    DeviceKind.CAR -> R.drawable.ic_car
}

private fun Profile.summary(): String {
    val parts = listOfNotNull(
        Codec.name(type),
        sampleRate.takeIf { it != 0 }?.let(SampleRate::label),
        bits.takeIf { it != 0 }?.let(BitDepth::label),
        ldacQuality.takeIf { type == Codec.LDAC && it != 0L }?.let { LdacQuality.label(it, sampleRate) },
    )
    return parts.joinToString(" · ") + if (enabled) "" else " (off)"
}
