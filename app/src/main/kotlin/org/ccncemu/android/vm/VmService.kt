package org.ccncemu.android.vm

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.ccncemu.android.CcncApplication
import org.ccncemu.android.R
import org.ccncemu.android.ui.MainActivity
import org.ccncemu.android.ui.label
import org.ccncemu.core.VmPhase
import org.ccncemu.core.VmStatus

/** Tells Android and the user that a virtual machine is running, for as long as it does. */
class VmService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val controller get() = CcncApplication.of(this).controller
    private var watcher: Job? = null
    private var lastStart = 0
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ccnc:machine")
        wakeLock.setReferenceCounted(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_POWER_OFF -> controller.powerOff()
            ACTION_PAUSE -> controller.setPaused(true)
            ACTION_CONTINUE -> controller.setPaused(false)
        }
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION, notification(controller.session.value?.status?.value), type)
        controller.onServiceReady()
        lastStart = startId
        if (watcher == null) watcher = scope.launch { controller.runningMachine.collect(::follow) }
        return START_NOT_STICKY
    }

    private fun follow(machine: RunningMachine?) {
        if (machine == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            // Has no effect when another start is already on its way.
            stopSelf(lastStart)
            return
        }
        if (machine.status?.paused == true) wakeLock.release() else wakeLock.acquire(WAKE_LOCK_LIMIT_MILLIS)
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(machine.status))
    }

    /** The user swiped the app away. */
    override fun onTaskRemoved(rootIntent: Intent?) = controller.powerOff()

    override fun onDestroy() {
        scope.cancel()
        wakeLock.release()
        super.onDestroy()
    }

    private fun notification(status: VmStatus?): Notification {
        val text = when {
            status == null -> getString(R.string.notification_starting)
            status.phase == VmPhase.STOPPING -> getString(R.string.notification_stopping)
            status.guestFailure != null -> getString(R.string.notification_failed)
            status.phase == VmPhase.BOOTING -> getString(R.string.notification_booting, getString(status.step.label))
            status.paused -> getString(R.string.notification_paused)
            else -> getString(R.string.notification_running)
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_dashboard)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (status == null || status.phase == VmPhase.STOPPING) return@apply
                if (status.phase == VmPhase.READY) {
                    if (status.paused) addAction(0, getString(R.string.action_continue), request(ACTION_CONTINUE))
                    else addAction(0, getString(R.string.action_pause), request(ACTION_PAUSE))
                }
                addAction(0, getString(R.string.action_power_off), request(ACTION_POWER_OFF))
            }
            .build()
    }

    private fun request(action: String): PendingIntent =
        PendingIntent.getService(this, action.hashCode(), Intent(this, VmService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    private companion object {
        const val CHANNEL = "machine"
        const val NOTIFICATION = 1
        const val ACTION_POWER_OFF = "org.ccncemu.android.POWER_OFF"
        const val ACTION_PAUSE = "org.ccncemu.android.PAUSE"
        const val ACTION_CONTINUE = "org.ccncemu.android.CONTINUE"

        /** Renewed with every change of the status; a safety net should the machine hang. */
        const val WAKE_LOCK_LIMIT_MILLIS = 60 * 60 * 1000L
    }
}
