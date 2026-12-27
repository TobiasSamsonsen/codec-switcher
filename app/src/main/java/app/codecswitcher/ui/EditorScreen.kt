package app.codecswitcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.codecswitcher.AudioDevice
import app.codecswitcher.BitDepth
import app.codecswitcher.Codec
import app.codecswitcher.CodecConfig
import app.codecswitcher.LdacQuality
import app.codecswitcher.Profile
import app.codecswitcher.R
import app.codecswitcher.SampleRate
import kotlinx.serialization.json.Json

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    device: AudioDevice,
    saved: Profile?,
    knownCapabilities: List<CodecConfig>,
    actions: AppActions,
    onHistory: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val real = device.selectable.ifEmpty { knownCapabilities }
    val capabilities = real.ifEmpty { Codec.typical }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable(device.address, stateSaver = profileSaver) {
        mutableStateOf(saved ?: Profile(type = device.current?.type ?: capabilities.first().type))
    }
    // Keep a saved codec visible even if the device is not offering it right now.
    val codecs = (capabilities.map { it.type } + draft.type).distinct()
    val capability = capabilities.firstOrNull { it.type == draft.type }

    if (confirmRemove) {
        ConfirmDialog(
            title = "Remove profile?",
            text = "${device.name} will use whatever Android picks.",
            confirm = "Remove",
            onConfirm = { actions.removeProfile(device.address); onClose() },
            onDismiss = { confirmRemove = false },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(device.name) },
                navigationIcon = {
                    IconButton(onClose) { Icon(painterResource(R.drawable.ic_back), contentDescription = "Back") }
                },
                actions = {
                    if (saved != null) {
                        TextButton({ confirmRemove = true }) { Text("Remove") }
                    }
                },
            )
        },
        bottomBar = {
            // Always in reach, however long the list of options is.
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Button(
                    { actions.saveProfile(device.address, draft); onClose() },
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) { Text(if (device.connected && draft.enabled) "Save and apply" else "Save") }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (!device.linked) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Android needs you to link this device before the app can change its codec.")
                    Button({ actions.link(device.address) }) { Text("Link device") }
                }
            }
            if (real.isEmpty()) {
                Text(
                    "Showing common options. Link and connect the device to see exactly what it supports.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SwitchRow("Use this profile", null, draft.enabled) { draft = draft.copy(enabled = it) }

            Choices("Codec", codecs, draft.type, { type -> Codec.name(type, capabilities.firstOrNull { it.type == type }?.systemName) }) { type ->
                val next = capabilities.firstOrNull { it.type == type }
                draft = draft.copy(
                    type = type,
                    sampleRate = draft.sampleRate.takeIf { next != null && next.sampleRates and it != 0 } ?: 0,
                    bits = draft.bits.takeIf { next != null && next.bits and it != 0 } ?: 0,
                )
            }
            Choices(
                "Sample rate",
                listOf(0) + SampleRate.split((capability?.sampleRates ?: 0) or draft.sampleRate),
                draft.sampleRate,
                { if (it == 0) "Automatic" else SampleRate.label(it) },
            ) { draft = draft.copy(sampleRate = it) }
            Choices(
                "Bits per sample",
                listOf(0) + BitDepth.split((capability?.bits ?: 0) or draft.bits),
                draft.bits,
                { if (it == 0) "Automatic" else BitDepth.label(it) },
            ) { draft = draft.copy(bits = it) }
            if (draft.type == Codec.LDAC) {
                Choices(
                    "Bitrate",
                    listOf(0L) + LdacQuality.all,
                    draft.ldacQuality,
                    { if (it == 0L) "Don't change" else LdacQuality.label(it, draft.sampleRate) },
                ) { draft = draft.copy(ldacQuality = it) }
                Text(
                    "Changing the bitrate pauses the sound for a second or two.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    "Android only allows a bitrate choice for LDAC. This codec sets its own.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onHistory != null) OutlinedButton(onHistory) { Text("Drop history") }
        }
    }
}

/** Keeps unsaved edits when the phone is rotated. */
private val profileSaver = Saver<Profile, String>(
    save = { Json.encodeToString(Profile.serializer(), it) },
    restore = { Json.decodeFromString(Profile.serializer(), it) },
)
