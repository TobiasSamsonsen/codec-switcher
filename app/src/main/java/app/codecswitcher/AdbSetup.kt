package app.codecswitcher

import android.Manifest.permission.DUMP
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface SetupState {
    data object Idle : SetupState

    /** Waiting for the user to open the pairing dialog. [problem] says why the last try failed. */
    data class Searching(val problem: String? = null) : SetupState
    data class NeedsCode(val problem: String? = null) : SetupState
    data object Working : SetupState
    data object Done : SetupState
    data class Failed(val message: String) : SetupState
}

/**
 * Grants this app DUMP without a computer, by pairing with the phone's own Wireless debugging and
 * running a single `pm grant`. [SetupService] drives it and shows the notification.
 */
class AdbSetup(private val context: Context) {
    private val _state = MutableStateFlow<SetupState>(SetupState.Idle)
    val state: StateFlow<SetupState> = _state.asStateFlow()

    /** Where the open pairing dialog listens, or null while there is none. */
    private var dialog: InetSocketAddress? = null

    /** Follows the pairing dialog as it opens and closes, until cancelled. */
    suspend fun findPairingDialog() {
        dialog = null
        _state.value = SetupState.Searching()
        context.adbServices("_adb-tls-pairing._tcp").collect { address ->
            dialog = address
            when (val current = _state.value) {
                is SetupState.Searching -> waitForCode(current.problem)
                is SetupState.NeedsCode -> waitForCode(current.problem)
                else -> Unit
            }
        }
    }

    /** After a wrong code the dialog may stay open with the same code, or close. */
    private fun waitForCode(problem: String?) {
        _state.value = if (dialog != null) SetupState.NeedsCode(problem) else SetupState.Searching(problem)
    }

    suspend fun submit(input: String) {
        val address = dialog
        if (_state.value !is SetupState.NeedsCode || address == null) return
        val code = input.filter(Char::isDigit)
        if (code.length != CODE_LENGTH) {
            _state.value = SetupState.NeedsCode("The code has $CODE_LENGTH digits.")
            return
        }
        _state.value = SetupState.Working
        val key = withContext(Dispatchers.Default) { AdbKey() }
        try {
            withContext(Dispatchers.IO) { pairWithAdb(address, code, key) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Pairing failed", e)
            waitForCode(if (e is WrongCodeException) "That code did not work." else "Could not reach Wireless debugging.")
            return
        }
        _state.value = grant(key)
    }

    fun stop() {
        if (_state.value !is SetupState.Done && _state.value !is SetupState.Failed) _state.value = SetupState.Idle
    }

    fun timeOut() {
        _state.value = SetupState.Failed("Setup timed out. You can start it again.")
    }

    private suspend fun grant(key: AdbKey): SetupState {
        var problem = "Paired, but could not connect to Wireless debugging. Turn it off and on, then try again."
        repeat(CONNECT_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(1_000)
            val address = withTimeoutOrNull(10_000) {
                context.adbServices("_adb-tls-connect._tcp").filterNotNull().first()
            } ?: return@repeat
            try {
                val output = withContext(Dispatchers.IO) {
                    runAdbShell(address, key, "pm grant ${context.packageName} $DUMP")
                }
                if (context.canReadLink()) return SetupState.Done
                Log.w(TAG, "Grant refused: $output")
                problem = "This phone did not allow the permission to be granted."
            } catch (e: IOException) {
                Log.w(TAG, "Connecting failed", e)
            }
        }
        return SetupState.Failed(problem)
    }

    private companion object {
        const val TAG = "AdbSetup"
        const val CODE_LENGTH = 6
        const val CONNECT_ATTEMPTS = 3
    }
}

/**
 * This phone's own adb services of the given type: an address when one appears, null when it goes
 * away. Other phones on the network advertise the same types, so only local addresses count.
 */
private fun Context.adbServices(type: String): Flow<InetSocketAddress?> = callbackFlow {
    val nsd = getSystemService(NsdManager::class.java)
    var current: String? = null

    fun resolve(service: NsdServiceInfo) {
        @Suppress("DEPRECATION") // The replacement needs Android 14.
        nsd.resolveService(service, mainExecutor, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w("AdbSetup", "Resolving $type failed: $errorCode")
                // Before Android 14 only one lookup can run at a time, and other phones cause them too.
                if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE) {
                    launch {
                        delay(500)
                        resolve(service)
                    }
                }
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                val address = info.localAddress() ?: return
                current = info.serviceName
                trySend(address)
            }
        })
    }

    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(service: NsdServiceInfo) = resolve(service)

        override fun onServiceLost(service: NsdServiceInfo) {
            mainExecutor.execute {
                if (service.serviceName == current) {
                    current = null
                    trySend(null)
                }
            }
        }

        override fun onDiscoveryStarted(serviceType: String) = Unit
        override fun onDiscoveryStopped(serviceType: String) = Unit
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            close(IOException("Discovery failed: $errorCode"))
        }
    }
    nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
    awaitClose {
        try {
            nsd.stopServiceDiscovery(listener)
        } catch (_: IllegalArgumentException) {
            // Discovery never started.
        }
    }
}

/** Android 17's adb listens only on the Wi-Fi address, so 127.0.0.1 is not enough. */
private fun NsdServiceInfo.localAddress(): InetSocketAddress? {
    @Suppress("DEPRECATION")
    val advertised = if (Build.VERSION.SDK_INT >= 34) hostAddresses else listOfNotNull(host)
    // Uses the interface's copy of the address because it carries the scope IPv6 needs.
    val local = NetworkInterface.getNetworkInterfaces().asSequence()
        .flatMap { it.inetAddresses.asSequence() }
        .filter { it in advertised }
    return local.sortedByDescending { it is Inet4Address }.firstOrNull()?.let { InetSocketAddress(it, port) }
}
