package io.github.xlulx.pagurus

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.xlulx.pagurus.adb.Endpoint
import io.github.xlulx.pagurus.adb.PairingCode
import io.github.xlulx.pagurus.adb.WirelessDebugging
import io.github.xlulx.pagurus.ui.DeviceControl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pairs with wireless debugging. The pairing dialog closes when the user leaves Settings, so the code is entered
 * in this service's notification, and the service keeps the app alive meanwhile.
 */
class PairingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var discovery: AutoCloseable? = null
    private var timeout: Job? = null
    private var endpoint: Endpoint? = null
    private var pairing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CODE -> onCode(RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE))
            ACTION_CANCEL -> finish()
            else -> start()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        discovery?.close()
        scope.cancel()
        super.onDestroy()
    }

    private fun start() {
        createChannel(this)
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, waiting(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        DeviceControl.get(this).pairingStarted()
        if (discovery == null) {
            discovery = WirelessDebugging.discover(this, WirelessDebugging.PAIRING) { found ->
                scope.launch {
                    if (endpoint != found && !pairing) {
                        endpoint = found
                        show(askForCode(null))
                    }
                }
            }
        }
        timeout?.cancel()
        timeout = scope.launch {
            delay(TIMEOUT_MS)
            finish()
        }
    }

    private fun onCode(text: CharSequence?) {
        val target = endpoint ?: return show(waiting())
        val code = PairingCode.parse(text) ?: return show(askForCode(getString(R.string.device_pair_code_invalid)))
        if (pairing) return
        pairing = true
        show(progress())
        scope.launch {
            val result = DeviceControl.get(this@PairingService).pair(target, code)
            pairing = false
            result.onSuccess {
                getSystemService(NotificationManager::class.java).notify(DONE_ID, done())
                finish(cancelled = false)
            }.onFailure { e ->
                show(askForCode(getString(R.string.device_pair_failed, e.message ?: e.javaClass.simpleName)))
            }
        }
    }

    private fun finish(cancelled: Boolean = true) {
        if (cancelled) DeviceControl.get(this).pairingCancelled()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun show(notification: Notification) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
    }

    private fun base() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(R.string.device_pair_title))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .addAction(0, getString(R.string.device_pair_cancel), action(ACTION_CANCEL, 1, mutable = false))

    private fun waiting() = base()
        .setContentText(getString(R.string.device_pair_waiting))
        .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.device_pair_waiting)))
        .build()

    private fun askForCode(problem: String?): Notification {
        val text = listOfNotNull(problem, getString(R.string.device_pair_enter)).joinToString("\n")
        val input = RemoteInput.Builder(KEY_CODE).setLabel(getString(R.string.device_pair_code)).build()
        val reply = NotificationCompat.Action.Builder(0, getString(R.string.device_pair_code), action(ACTION_CODE, 2, mutable = true))
            .addRemoteInput(input)
            .build()
        return base()
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(reply)
            .build()
    }

    private fun progress() = base().setContentText(getString(R.string.device_pair_pairing)).setProgress(0, 0, true).build()

    private fun done() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(R.string.device_pair_done))
        .setContentText(getString(R.string.device_pair_done_hint))
        .setAutoCancel(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    /** RemoteInput fills in the reply, so that intent has to be mutable. */
    private fun action(action: String, requestCode: Int, mutable: Boolean) = PendingIntent.getService(
        this, requestCode, Intent(this, PairingService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val CHANNEL_ID = "device_control"
        private const val NOTIFICATION_ID = 2
        private const val DONE_ID = 3
        private const val KEY_CODE = "code"
        private const val ACTION_CODE = "io.github.xlulx.pagurus.PAIRING_CODE"
        private const val ACTION_CANCEL = "io.github.xlulx.pagurus.PAIRING_CANCEL"
        private const val TIMEOUT_MS = 5 * 60_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, PairingService::class.java))
        }

        private fun createChannel(context: Context) {
            val channel = NotificationChannel(
                CHANNEL_ID, context.getString(R.string.device_channel), NotificationManager.IMPORTANCE_HIGH,
            )
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
