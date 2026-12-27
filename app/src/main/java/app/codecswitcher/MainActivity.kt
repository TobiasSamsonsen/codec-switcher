package app.codecswitcher

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.POST_NOTIFICATIONS
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as SystemSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import app.codecswitcher.ui.AppActions
import app.codecswitcher.ui.CodecSwitcherApp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted[BLUETOOTH_CONNECT] == true) {
            codecApp.monitor.start()
        } else if (!shouldShowRequestPermissionRationale(BLUETOOTH_CONNECT)) {
            // Android no longer shows the prompt, so settings is the only way to grant it.
            startActivity(
                Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
            )
        }
    }

    private val linkDialog = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        codecApp.monitor.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = codecApp
        val actions = AppActions(
            requestPermissions = { permissions.launch(arrayOf(BLUETOOTH_CONNECT, POST_NOTIFICATIONS)) },
            openBluetoothSettings = { startActivity(Intent(SystemSettings.ACTION_BLUETOOTH_SETTINGS)) },
            link = ::link,
            applyNow = { app.monitor.applyNow(it) },
            setAutoSwitch = { on -> lifecycleScope.launch { app.store.update { it.copy(autoSwitch = on) } } },
            saveProfile = { address, profile ->
                lifecycleScope.launch {
                    app.store.update { it.copy(profiles = it.profiles + (address to profile)) }
                    val connected = app.monitor.state.value.connected.any { it.address == address }
                    if (profile.enabled && connected) app.monitor.applyNow(address)
                }
            },
            removeProfile = { address ->
                lifecycleScope.launch { app.store.update { it.copy(profiles = it.profiles - address) } }
            },
            startTest = { address, minutes -> app.stabilityTest.start(address, minutes * 60_000L) },
            setRecordHistory = { on -> lifecycleScope.launch { app.store.update { it.copy(recordHistory = on) } } },
            clearHistory = { address -> lifecycleScope.launch { app.history.clear(address) } },
            updateHistory = { lifecycleScope.launch { app.recorder.settle() } },
            resetTest = { app.stabilityTest.reset() },
            startService = { MonitorService.start(this) },
        )
        setContent {
            CodecSwitcherApp(app.monitor.state, app.link.state, app.stabilityTest.state, app.history.entries, app.store.settings, actions)
        }
    }

    override fun onStart() {
        super.onStart()
        codecApp.monitor.start()
    }

    private fun link(address: String) {
        val request = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().setAddress(address).build())
            .setSingleDevice(true)
            .build()
        val callback = object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) {
                linkDialog.launch(IntentSenderRequest.Builder(intentSender).build())
            }

            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                codecApp.monitor.onLinked(address)
            }

            override fun onFailure(error: CharSequence?) {
                Toast.makeText(this@MainActivity, "Could not link the device", Toast.LENGTH_LONG).show()
            }
        }
        getSystemService(CompanionDeviceManager::class.java).associate(request, mainExecutor, callback)
    }
}
