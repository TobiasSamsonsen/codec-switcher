package app.codecswitcher

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.NotificationManager
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager.PERMISSION_GRANTED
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

    private val setupNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) setUpOnPhone() else openNotificationSettings()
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
            setUpOnPhone = ::setUpOnPhone,
            openAboutPhone = {
                startActivity(Intent(SystemSettings.ACTION_DEVICE_INFO_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            cancelSetup = { SetupService.cancel(this) },
            startService = { MonitorService.start(this) },
        )
        setContent {
            CodecSwitcherApp(app.monitor.state, app.link.state, app.setup.state, app.stabilityTest.state, app.history.entries, app.store.settings, actions)
        }
    }

    override fun onStart() {
        super.onStart()
        codecApp.monitor.start()
    }

    /** The pairing code is typed into a notification, so setup cannot work without them. */
    private fun setUpOnPhone() {
        if (checkSelfPermission(POST_NOTIFICATIONS) != PERMISSION_GRANTED) {
            return setupNotifications.launch(POST_NOTIFICATIONS)
        }
        if (!getSystemService(NotificationManager::class.java).areNotificationsEnabled()) return openNotificationSettings()
        SetupService.start(this)
        try {
            // The extra scrolls to the setting; Settings ignores it if it is unknown.
            startActivity(
                Intent(SystemSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                    // In its own task, so that the notification and app icon lead back to the app.
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(SystemSettings.ACTION_SETTINGS))
        }
    }

    private fun openNotificationSettings() {
        Toast.makeText(this, "Allow notifications to enter the pairing code", Toast.LENGTH_LONG).show()
        startActivity(
            Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(SystemSettings.EXTRA_APP_PACKAGE, packageName),
        )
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
