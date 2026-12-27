package app.codecswitcher

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the process alive while headphones are connected and shows the live codec in a
 * notification. The work itself happens in [CodecMonitor]. Stops once nothing is connected.
 */
class MonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Current codec", NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(
            NOTIFICATION_ID,
            notification("Codec Switcher", "Reading codec"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        codecApp.monitor.start()
        scope.launch { codecApp.recorder.run() }
        scope.launch {
            val wanted = combine(codecApp.store.settings, codecApp.stabilityTest.state) { settings, test ->
                needsService(settings) || test is TestState.Running
            }.distinctUntilChanged()
            val shown = codecApp.monitor.state.map { state ->
                state.connected.firstOrNull()?.let { it.name to summary(it) }
            }
            // Only changes to the text matter here, not every Bluetooth event.
            combine(shown, wanted) { text, keep -> text to keep }.distinctUntilChanged()
                .collectLatest { (text, keep) ->
                    if (!keep) return@collectLatest stopSelf()
                    if (text == null) {
                        delay(IDLE_STOP_MS)
                        return@collectLatest stopSelf()
                    }
                    notifications.notify(NOTIFICATION_ID, notification(text.first, text.second))
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun summary(device: AudioDevice): String {
        val config = device.current ?: return if (device.linked) "Reading codec" else "Tap to link this device"
        return listOf(
            Codec.name(config.type, config.systemName),
            SampleRate.label(config.sampleRates),
            BitDepth.label(config.bits),
            config.bitrateLabel(),
        ).joinToString(" · ")
    }

    private fun notification(title: String, text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_headphones)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    companion object {
        private const val CHANNEL = "codec"
        private const val NOTIFICATION_ID = 1
        private const val IDLE_STOP_MS = 15_000L

        fun start(context: Context) {
            if (ContextCompat.checkSelfPermission(context, BLUETOOTH_CONNECT) != PERMISSION_GRANTED) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
            } catch (e: IllegalStateException) {
                Log.w("MonitorService", "Background start not allowed", e)
            }
        }
    }
}

/** Wakes the app when Bluetooth audio connects, even if it was not running. */
class ConnectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) return
        val connected = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED
        if (!connected) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                if (context.needsService(context.codecApp.store.current())) MonitorService.start(context)
            } finally {
                pending.finish()
            }
        }
    }
}
