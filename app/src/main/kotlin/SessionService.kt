package io.github.xlulx.pagurus

import android.annotation.SuppressLint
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
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.xlulx.pagurus.terminal.TerminalTabs
import io.github.xlulx.pagurus.ui.ChatController
import io.github.xlulx.pagurus.ui.DesktopRun
import io.github.xlulx.pagurus.ui.DesktopSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Runs only while a terminal is open, the desktop runs or the agent works. While its notification can be shown it holds a wake lock:
 * without it, Android suspends the CPU once the screen is off. Without the notification, nothing keeps running unseen.
 */
class SessionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate() {
        super.onCreate()
        running = true
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            ?.apply { setReferenceCounted(false) }
        createChannel()
        updateWakeLock()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(currentSessions()),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            },
        )
        scope.launch {
            val working = ChatController.created.flatMapLatest { it?.working ?: flowOf(false) }
            val waiting = ChatController.created.flatMapLatest { it?.waiting ?: flowOf(false) }
            val desktop = DesktopSession.shared
            combine(TerminalTabs.tabs, desktop.run, desktop.installing, working, waiting) { tabs, run, installing, isWorking, isWaiting ->
                Sessions(tabs.size, run != DesktopRun.STOPPED, isWorking, isWaiting, installing)
            }.collect { sessions ->
                if (sessions.idle) {
                    stopSelf()
                } else {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(sessions))
                    updateWakeLock()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_EXIT) {
            ChatController.existing()?.close()
            TerminalTabs.closeAll()
            DesktopSession.shared.stop()
        }
        updateWakeLock()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        wakeLock?.takeIf { it.isHeld }?.release()
        awake.held(false)
        wakeLock = null
        scope.cancel()
        super.onDestroy()
    }

    // Held across calls on purpose, with no timeout: onDestroy releases it once nothing runs.
    @SuppressLint("WakelockTimeout", "Wakelock")
    private fun updateWakeLock() {
        val lock = wakeLock ?: return
        if (notificationsShown(this)) {
            if (!lock.isHeld) {
                lock.acquire()
                awake.held(true)
            }
        } else if (lock.isHeld) {
            lock.release()
            awake.held(false)
        }
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.sessions_channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun currentSessions() = Sessions(
        TerminalTabs.tabs.value.size,
        DesktopSession.shared.run.value != DesktopRun.STOPPED,
        agentWorking(),
        agentWaiting(),
        DesktopSession.shared.installing.value,
    )

    private fun agentWorking() = ChatController.existing()?.working?.value == true

    private fun agentWaiting() = ChatController.existing()?.waiting?.value == true

    private fun notification(sessions: Sessions): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val exit = PendingIntent.getService(
            this, 1, Intent(this, SessionService::class.java).setAction(ACTION_EXIT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(
                listOfNotNull(
                    when {
                        sessions.agentWaiting -> getString(R.string.sessions_agent_waiting)
                        sessions.agentWorking -> getString(R.string.sessions_agent_working)
                        else -> null
                    },
                    getString(R.string.sessions_desktop).takeIf { sessions.desktop },
                    getString(R.string.sessions_desktop_installing).takeIf { sessions.desktopInstalling },
                    resources.getQuantityString(R.plurals.sessions_running, sessions.tabs, sessions.tabs).takeIf { sessions.tabs > 0 },
                ).joinToString(" · "),
            )
            .setContentIntent(open)
            .addAction(0, getString(R.string.sessions_exit), exit)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "sessions"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_EXIT = "io.github.xlulx.pagurus.EXIT"
        private const val WAKE_LOCK_TAG = "pagurus:sessions"

        @Volatile private var running = false

        /** Since the app started. */
        val awake = AwakeTime()

        fun notificationsShown(context: Context): Boolean {
            val manager = NotificationManagerCompat.from(context)
            val channel = manager.getNotificationChannel(CHANNEL_ID)
            return manager.areNotificationsEnabled() && channel?.importance != NotificationManager.IMPORTANCE_NONE
        }

        fun refresh(context: Context) {
            if (running) context.startService(Intent(context, SessionService::class.java))
        }

        fun ensureRunning(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java))
            } catch (e: IllegalStateException) {
                // Refused in the background: the sessions run on, only without the service.
            }
        }
    }
}

/** What keeps the service running. */
internal data class Sessions(
    val tabs: Int,
    val desktop: Boolean,
    val agentWorking: Boolean,
    val agentWaiting: Boolean,
    val desktopInstalling: Boolean = false,
) {
    val idle get() = tabs == 0 && !desktop && !agentWorking && !desktopInstalling
}

/** How long a wake lock has been held. */
class AwakeTime {
    private var since = -1L
    private var total = 0L

    @Synchronized
    fun held(on: Boolean, nowMs: Long = SystemClock.elapsedRealtime()) {
        if (on && since < 0) {
            since = nowMs
        } else if (!on && since >= 0) {
            total += nowMs - since
            since = -1L
        }
    }

    @Synchronized
    fun ms(nowMs: Long = SystemClock.elapsedRealtime()): Long = total + if (since >= 0) nowMs - since else 0L
}
