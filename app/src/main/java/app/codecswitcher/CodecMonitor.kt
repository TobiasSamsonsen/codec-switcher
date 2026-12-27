package app.codecswitcher

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.companion.CompanionDeviceManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class DeviceKind { HEADPHONES, SPEAKER, CAR }

data class AudioDevice(
    val address: String,
    val name: String,
    val kind: DeviceKind = DeviceKind.HEADPHONES,
    val connected: Boolean = false,
    val active: Boolean = false,
    /** Whether the companion link that Android requires for codec access exists. */
    val linked: Boolean = false,
    val current: CodecConfig? = null,
    val selectable: List<CodecConfig> = emptyList(),
)

sealed interface ApplyResult {
    data object Applying : ApplyResult
    data class Applied(val unsupported: List<String>) : ApplyResult
    data class Failed(val reason: String) : ApplyResult
}

data class MonitorState(
    val permitted: Boolean = false,
    val bluetoothOn: Boolean = false,
    val devices: List<AudioDevice> = emptyList(),
    val results: Map<String, ApplyResult> = emptyMap(),
) {
    val connected get() = devices.filter { it.connected }
}

/**
 * Tracks A2DP devices and their live codec, and applies a device's profile when it connects or
 * becomes the active output. It deliberately does not re-apply on every codec change, so it never
 * fights a change made elsewhere, such as in Developer options.
 */
@SuppressLint("MissingPermission")
class CodecMonitor(private val context: Context, private val store: ProfileStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val companion: CompanionDeviceManager? = context.getSystemService(CompanionDeviceManager::class.java)

    private val _state = MutableStateFlow(MonitorState())
    val state: StateFlow<MonitorState> = _state.asStateFlow()

    private val refreshes = Channel<Unit>(Channel.CONFLATED)
    private val applyJobs = mutableMapOf<String, Job>()
    private var api: A2dpApi? = null
    private var started = false
    private var proxyRequested = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!proxyRequested) requestProxy()
            refresh()
        }
    }

    private val proxyListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            api = A2dpApi(proxy as BluetoothA2dp)
            refresh()
        }

        override fun onServiceDisconnected(profile: Int) {
            api = null
            refresh()
        }
    }

    /** Safe to call repeatedly; does nothing until the Bluetooth permission is granted. */
    fun start() {
        if (started) return refresh()
        if (ContextCompat.checkSelfPermission(context, BLUETOOTH_CONNECT) != PERMISSION_GRANTED) return
        started = true
        val filter = IntentFilter().apply {
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction("android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED")
            addAction("android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED")
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }
        // Exported: these come from the Bluetooth process, and all are protected broadcasts.
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        requestProxy()
        scope.launch { for (tick in refreshes) guarded("refresh") { reload() } }
        refresh()
    }

    fun refresh() {
        refreshes.trySend(Unit)
    }

    /** Applies the saved profile now, even if automatic switching is off. */
    fun applyNow(address: String) = launchApply(address, manual = true)

    /** Sets a configuration without touching the profile. Returns whether the device took it. */
    suspend fun setTemporarily(address: String, target: CodecConfig): Boolean {
        applyJobs.remove(address)?.cancel()
        val taken = try {
            withContext(Dispatchers.IO) {
                val api = api ?: return@withContext false
                val device = api.connectedDevices.firstOrNull { it.address == address } ?: return@withContext false
                if (api.status(device)?.current?.satisfies(target) != true) change(api, device, target)
                poll(CONFIRM_TIMEOUT_MS) { api.status(device)?.current?.takeIf { it.satisfies(target) } } != null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Temporary codec change failed", e)
            false
        }
        reload()
        return taken
    }

    /** Applies the profile after linking, following the same rules as a new connection. */
    fun onLinked(address: String) {
        refresh()
        launchApply(address, manual = false)
    }

    private fun requestProxy() {
        proxyRequested = adapter?.getProfileProxy(context, proxyListener, BluetoothProfile.A2DP) == true
    }

    private suspend fun reload() {
        val previous = _state.value
        val api = api
        val (on, devices) = withContext(Dispatchers.IO) {
            val on = adapter?.isEnabled == true
            on to if (on) readDevices(api) else emptyList()
        }
        val connectedNow = devices.filter { it.connected }.map { it.address }.toSet()
        (applyJobs.keys - connectedNow).forEach { applyJobs.remove(it)?.cancel() }
        _state.update { MonitorState(true, on, devices, it.results.filterKeys(connectedNow::contains)) }

        saveCapabilities(devices)

        devices.filter { it.connected }.forEach { device ->
            val before = previous.devices.firstOrNull { it.address == device.address }
            val justConnected = before?.connected != true
            val justActivated = device.active && before?.active != true
            if (justConnected || (justActivated && applyJobs[device.address]?.isActive != true)) {
                launchApply(device.address, manual = false)
            }
        }
    }

    private fun readDevices(api: A2dpApi?): List<AudioDevice> {
        val connected = api?.connectedDevices.orEmpty()
        val active = api?.activeDevice()
        val links = linkedAddresses()
        val bonded = adapter?.bondedDevices.orEmpty().filter {
            // Earbuds can also have a separate LE-only pairing, which has no A2DP codec to manage.
            it.type != BluetoothDevice.DEVICE_TYPE_LE &&
                it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO
        }
        return (connected + bonded).distinctBy { it.address }.map { device ->
            val isConnected = device in connected
            val linked = device.address.uppercase() in links
            val status = if (isConnected && linked) statusOrNull(api, device) else null
            AudioDevice(
                address = device.address,
                name = device.alias ?: device.name ?: device.address,
                kind = when (device.bluetoothClass?.deviceClass) {
                    BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO, BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE -> DeviceKind.CAR
                    BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                    BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
                    BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
                    -> DeviceKind.SPEAKER
                    else -> DeviceKind.HEADPHONES
                },
                connected = isConnected,
                active = device == active,
                linked = linked,
                current = status?.current,
                selectable = status?.selectable.orEmpty(),
            )
        }.sortedWith(compareByDescending<AudioDevice> { it.active }.thenByDescending { it.connected }.thenBy { it.name.lowercase() })
    }

    private fun linkedAddresses(): Set<String> =
        companion?.myAssociations.orEmpty().mapNotNull { it.deviceMacAddress?.toString()?.uppercase() }.toSet()

    private fun statusOrNull(api: A2dpApi?, device: BluetoothDevice): CodecStatus? =
        runCatching { api?.status(device) }
            .onFailure { Log.w(TAG, "Reading codec status failed", it) }
            .getOrNull()

    private suspend fun saveCapabilities(devices: List<AudioDevice>) {
        val fresh = devices.filter { it.selectable.isNotEmpty() }.associate { it.address to it.selectable }
        val known = store.current().capabilities
        if (fresh.any { (address, caps) -> known[address] != caps }) {
            store.update { it.copy(capabilities = it.capabilities + fresh) }
        }
    }

    private fun launchApply(address: String, manual: Boolean) {
        applyJobs.remove(address)?.cancel()
        applyJobs[address] = scope.launch {
            guarded("apply") {
                val settings = store.current()
                val profile = settings.profiles[address]
                if (profile == null || !(manual || (settings.autoSwitch && profile.enabled))) return@guarded
                setResult(address, ApplyResult.Applying)
                // Let the stack finish its own codec negotiation, or it overrides the request.
                if (!manual) delay(SETTLE_MS)
                val result = try {
                    withContext(Dispatchers.IO) { apply(address, profile) }
                } catch (e: SecurityException) {
                    Log.w(TAG, "Codec change refused", e)
                    ApplyResult.Failed("Android refused access. Link this device to the app again.")
                } catch (e: ReflectiveOperationException) {
                    Log.e(TAG, "Codec API missing", e)
                    ApplyResult.Failed("This phone's software does not expose codec control.")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Codec change failed", e)
                    ApplyResult.Failed("The phone's Bluetooth software reported an error.")
                }
                setResult(address, result)
                refresh()
            }
        }
    }

    private suspend fun apply(address: String, profile: Profile): ApplyResult {
        if (address.uppercase() !in linkedAddresses()) {
            return ApplyResult.Failed("Link this device to allow codec changes.")
        }
        val api = api ?: return ApplyResult.Failed("Bluetooth audio is not ready.")
        val device = api.connectedDevices.firstOrNull { it.address == address }
            ?: return ApplyResult.Failed("The device is not connected.")

        // Capabilities can take a few seconds to appear after connecting.
        val status = poll(CAPABILITY_TIMEOUT_MS) { api.status(device)?.takeIf { it.selectable.isNotEmpty() } }
            ?: return ApplyResult.Failed("The device did not report its codecs.")
        val plan = profile.planFor(status.selectable)
            ?: return ApplyResult.Failed(
                "${Codec.name(profile.type)} is not available. Check that HD audio is on in Bluetooth settings.",
            )

        repeat(ATTEMPTS) {
            if (api.status(device)?.current?.satisfies(plan.target) == true) return ApplyResult.Applied(plan.unsupported)
            change(api, device, plan.target)
            poll(CONFIRM_TIMEOUT_MS) { api.status(device)?.current?.takeIf { it.satisfies(plan.target) } }
                ?.let { return ApplyResult.Applied(plan.unsupported) }
        }
        return ApplyResult.Failed("The device kept a different configuration.")
    }

    private suspend fun change(api: A2dpApi, device: BluetoothDevice, target: CodecConfig) {
        val status = api.status(device)
        val current = status?.current
        val step = status?.let { restartStep(it.current, target, it.selectable) }
        if (current == null || step == null) return api.request(device, target)
        api.request(device, step)
        poll(CONFIRM_TIMEOUT_MS) { api.status(device)?.current?.takeIf { it.satisfies(step) } }
        // "Automatic" must mean the rate it had before the detour, not the one it passed through.
        val rate = target.sampleRates.takeIf { it != 0 } ?: current.sampleRates
        api.request(device, target.copy(sampleRates = rate))
    }

    private suspend fun <T : Any> poll(timeoutMs: Long, block: () -> T?): T? {
        repeat((timeoutMs / POLL_MS).toInt()) {
            block()?.let { return it }
            delay(POLL_MS)
        }
        return block()
    }

    private fun setResult(address: String, result: ApplyResult) =
        _state.update { it.copy(results = it.results + (address to result)) }

    /** Vendor Bluetooth stacks throw unexpected exceptions; log them instead of crashing. */
    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "$what failed", e)
        }
    }

    private companion object {
        const val TAG = "CodecMonitor"
        const val SETTLE_MS = 1_500L
        const val POLL_MS = 300L
        const val CAPABILITY_TIMEOUT_MS = 6_000L
        const val CONFIRM_TIMEOUT_MS = 3_000L
        const val ATTEMPTS = 2
    }
}
