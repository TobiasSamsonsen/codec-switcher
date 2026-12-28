package app.codecswitcher.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.codecswitcher.Codec
import app.codecswitcher.HistoryEntry
import app.codecswitcher.LinkState
import app.codecswitcher.MonitorState
import app.codecswitcher.Profile
import app.codecswitcher.Settings
import app.codecswitcher.SetupState
import app.codecswitcher.TestState
import app.codecswitcher.canReadLink
import app.codecswitcher.needsService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

class AppActions(
    val requestPermissions: () -> Unit,
    val openBluetoothSettings: () -> Unit,
    val link: (String) -> Unit,
    val applyNow: (String) -> Unit,
    val setAutoSwitch: (Boolean) -> Unit,
    val saveProfile: (String, Profile) -> Unit,
    val removeProfile: (String) -> Unit,
    val startTest: (address: String, minutes: Int) -> Unit,
    val setRecordHistory: (Boolean) -> Unit,
    val clearHistory: (String) -> Unit,
    val updateHistory: () -> Unit,
    val resetTest: () -> Unit,
    val setUpOnPhone: () -> Unit,
    val openAboutPhone: () -> Unit,
    val cancelSetup: () -> Unit,
    val startService: () -> Unit,
)

@Composable
fun CodecSwitcherApp(
    stateFlow: StateFlow<MonitorState>,
    linkFlow: Flow<LinkState>,
    setupFlow: StateFlow<SetupState>,
    testFlow: StateFlow<TestState>,
    historyFlow: Flow<List<HistoryEntry>>,
    settingsFlow: Flow<Settings>,
    actions: AppActions,
) {
    val context = LocalContext.current
    val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = colors) {
        val state by stateFlow.collectAsStateWithLifecycle()
        val loaded by settingsFlow.collectAsStateWithLifecycle(initialValue = null)
        val settings = loaded ?: return@MaterialTheme
        val test by testFlow.collectAsStateWithLifecycle()
        var testing by rememberSaveable { mutableStateOf<String?>(null) }
        var editing by rememberSaveable { mutableStateOf<String?>(null) }

        var viewingHistory by rememberSaveable { mutableStateOf<String?>(null) }

        val homeScroll = rememberLazyListState()
        val editors = rememberSaveableStateHolder()

        val shouldRun = context.needsService(settings) && state.connected.isNotEmpty()
        LaunchedEffect(shouldRun) { if (shouldRun) actions.startService() }

        val tested = state.devices.firstOrNull { it.address == testing }
        val history = state.devices.firstOrNull { it.address == viewingHistory }
        val device = state.devices.firstOrNull { it.address == editing }
        if (tested != null) {
            val close = {
                actions.resetTest()
                testing = null
            }
            BackHandler(onBack = close)
            TestScreen(
                deviceName = tested.name,
                state = test,
                onStart = { minutes -> actions.startTest(tested.address, minutes) },
                onChoose = { quality ->
                    val ldac = settings.profiles[tested.address]?.takeIf { it.type == Codec.LDAC } ?: Profile(type = Codec.LDAC)
                    actions.saveProfile(tested.address, ldac.copy(enabled = true, ldacQuality = quality))
                    close()
                },
                onClose = close,
            )
        } else if (history != null) {
            val entries by historyFlow.collectAsStateWithLifecycle(initialValue = emptyList())
            BackHandler { viewingHistory = null }
            LaunchedEffect(Unit) { actions.updateHistory() }
            HistoryScreen(
                device = history,
                entries = entries,
                recording = settings.recordHistory,
                onRecordingChange = actions.setRecordHistory,
                onClear = { actions.clearHistory(history.address) },
                onClose = { viewingHistory = null },
            )
        } else if (device == null) {
            HomeScreen(
                state = state,
                listState = homeScroll,
                link = linkFlow,
                setup = setupFlow,
                settings = settings,
                actions = actions,
                onEdit = { editing = it },
                onTest = { testing = it },
                onHistory = { viewingHistory = it },
            )
        } else {
            val close = {
                editing = null
                editors.removeState(device.address)
            }
            BackHandler(onBack = close)
            // Keeps unsaved edits while the drop history is open on top.
            editors.SaveableStateProvider(device.address) {
                EditorScreen(
                    device = device,
                    saved = settings.profiles[device.address],
                    knownCapabilities = settings.capabilities[device.address].orEmpty(),
                    actions = actions,
                    onHistory = if (context.canReadLink()) ({ viewingHistory = device.address }) else null,
                    onClose = close,
                )
            }
        }
    }
}
