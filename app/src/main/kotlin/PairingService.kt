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
 * The pairing dialog closes when the user leaves Settings, so the code is entered in this service's notification, and
 * the service keeps the app alive meanwhile.
 */
class PairingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var discovery: AutoCloseable? = null
    private var timeout: Job? = null
    private var watching: Job? = null

    private val control by lazy { DeviceControl.get(this) }

    private val flow by lazy {
        PairingFlow(
            started = control::pairingStarted,
            isCurrent = control::isCurrent,
            pair = control::pair,
            show = { show(render(it)) },
            finish = ::finish,
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CODE -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)
                val prompt = intent.getIntExtra(EXTRA_PROMPT, -1)
                scope.launch { flow.code(text, prompt) }
            }
            ACTION_CANCEL -> flow.cancel()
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
        flow.start()
        if (watching == null) watching = scope.launch { control.state.collect { flow.ended() } }
        if (discovery == null) {
            discovery = WirelessDebugging.discover(this, WirelessDebugging.PAIRING) { found ->
                scope.launch { flow.found(found) }
            }
        }
        timeout?.cancel()
        timeout = scope.launch {
            delay(TIMEOUT_MS)
            flow.cancel()
        }
    }

    private fun finish(attempt: Int, paired: Boolean) {
        if (paired) {
            getSystemService(NotificationManager::class.java).notify(DONE_ID, done())
        } else {
            control.pairingCancelled(attempt)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun render(screen: PairingScreen): Notification = when (screen) {
        PairingScreen.Waiting -> waiting()
        PairingScreen.Pairing -> progress()
        is PairingScreen.AskForCode -> askForCode(screen.prompt, screen.problem?.let(::describe))
    }

    private fun describe(problem: Problem): String = when (problem) {
        Problem.InvalidCode -> getString(R.string.device_pair_code_invalid)
        Problem.Expired -> getString(R.string.device_pair_expired)
        is Problem.Failed -> getString(R.string.device_pair_failed, problem.reason)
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
        .addAction(0, getString(R.string.device_pair_cancel), action(ACTION_CANCEL, 1, mutable = false, prompt = null))

    private fun waiting() = base()
        .setContentText(getString(R.string.device_pair_waiting))
        .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.device_pair_waiting)))
        .build()

    private fun askForCode(prompt: Int, problem: String?): Notification {
        val text = listOfNotNull(problem, getString(R.string.device_pair_enter)).joinToString("\n")
        val input = RemoteInput.Builder(KEY_CODE).setLabel(getString(R.string.device_pair_code)).build()
        val reply = NotificationCompat.Action.Builder(0, getString(R.string.device_pair_code), action(ACTION_CODE, CODE_REQUEST + prompt, mutable = true, prompt = prompt))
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

    /** RemoteInput fills in the reply, so that intent has to be mutable. Each prompt has its own. */
    private fun action(action: String, requestCode: Int, mutable: Boolean, prompt: Int?) = PendingIntent.getService(
        this, requestCode,
        Intent(this, PairingService::class.java).setAction(action).apply { if (prompt != null) putExtra(EXTRA_PROMPT, prompt) },
        PendingIntent.FLAG_UPDATE_CURRENT or if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val CHANNEL_ID = "device_control"
        private const val NOTIFICATION_ID = 2
        private const val DONE_ID = 3
        private const val KEY_CODE = "code"
        private const val EXTRA_PROMPT = "prompt"
        private const val CODE_REQUEST = 2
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
