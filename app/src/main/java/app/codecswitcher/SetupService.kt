package app.codecswitcher

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Asks for the pairing code in a notification, because the code is only valid while its dialog in
 * Settings stays open. The work itself happens in [AdbSetup].
 */
class SetupService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_CODE -> {
                val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString().orEmpty()
                if (running) {
                    // Android shows a spinner on the reply until the notification is posted again.
                    notifications.notify(NOTIFICATION_ID, notification(codecApp.setup.state.value))
                    scope.launch { codecApp.setup.submit(code) }
                }
            }
            ACTION_CANCEL -> stopSelf()
        }
        if (!running) stopSelf()
        return START_NOT_STICKY
    }

    private fun start() {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Set up on this phone", NotificationManager.IMPORTANCE_HIGH),
        )
        startForeground(
            NOTIFICATION_ID,
            notification(SetupState.Searching()),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (running) return
        running = true
        val setup = codecApp.setup
        scope.launch {
            try {
                setup.findPairingDialog()
            } catch (e: IOException) {
                Log.w("SetupService", "Discovery failed", e)
                setup.timeOut()
            }
        }
        scope.launch {
            delay(TIMEOUT_MS)
            setup.timeOut()
        }
        scope.launch {
            setup.state.collect { state ->
                if (state is SetupState.Idle) return@collect
                notifications.notify(NOTIFICATION_ID, notification(state))
                if (state is SetupState.Done || state is SetupState.Failed) {
                    stopForeground(STOP_FOREGROUND_DETACH)
                    stopSelf()
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        codecApp.setup.stop()
        super.onDestroy()
    }

    private fun notification(state: SetupState): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_headphones)
        fun show(title: String, text: String) {
            builder.setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        }
        fun problem(text: String?) = text?.let { "$it " }.orEmpty()
        when (state) {
            SetupState.Idle, is SetupState.Searching -> show(
                "Waiting for a pairing code",
                problem((state as? SetupState.Searching)?.problem) +
                    "In Wireless debugging, tap Pair device with pairing code.",
            )
            is SetupState.NeedsCode -> {
                show("Enter the pairing code", problem(state.problem) + "Type the code here and leave its dialog open.")
                builder.addAction(codeAction())
            }
            SetupState.Working -> show("Setting up", "This takes a few seconds.")
            SetupState.Done -> show("Connection health is ready", "You can turn Wireless debugging off again.")
            is SetupState.Failed -> show("Setup did not finish", state.message)
        }
        val ended = state is SetupState.Done || state is SetupState.Failed
        if (!ended && state != SetupState.Working) builder.addAction(0, "Cancel", servicePendingIntent(ACTION_CANCEL))
        // Until then a tap must not leave Settings, because that would close the pairing dialog.
        if (ended) {
            builder.setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
        }
        return builder
            .setOngoing(!ended)
            .setAutoCancel(ended)
            // Only the request for a code and the result need to pop up.
            .setSilent(state is SetupState.Searching || state is SetupState.Working)
            .setProgress(0, 0, state is SetupState.Searching || state is SetupState.Working)
            .build()
    }

    private fun codeAction() = NotificationCompat.Action.Builder(
        0,
        "Enter code",
        servicePendingIntent(ACTION_CODE, PendingIntent.FLAG_MUTABLE), // Android adds the typed text.
    ).addRemoteInput(RemoteInput.Builder(KEY_CODE).setLabel("6-digit code").build()).build()

    private fun servicePendingIntent(action: String, mutability: Int = PendingIntent.FLAG_IMMUTABLE) =
        PendingIntent.getService(
            this, 0, Intent(this, SetupService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or mutability,
        )

    companion object {
        private const val CHANNEL = "setup"
        private const val NOTIFICATION_ID = 2
        private const val KEY_CODE = "code"
        private const val ACTION_START = "start"
        private const val ACTION_CODE = "code"
        private const val ACTION_CANCEL = "cancel"
        private const val TIMEOUT_MS = 10 * 60_000L

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, SetupService::class.java).setAction(ACTION_START))

        fun cancel(context: Context) {
            context.stopService(Intent(context, SetupService::class.java))
        }
    }
}
