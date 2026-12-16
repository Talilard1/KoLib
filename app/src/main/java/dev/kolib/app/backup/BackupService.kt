package dev.kolib.app.backup

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.kolib.app.KoLibActivity
import dev.kolib.app.R
import dev.kolib.app.log.AppLog
import dev.kolib.app.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch

/**
 * Keeps KoLib running while a backup is made or brought back (with a big library it takes a while), with a
 * notification of how far it's got. It stops itself when that's done.
 */
class BackupService : Service() {

    companion object {
        private const val CHANNEL = "backup"
        private const val NOTIFICATION = 4207

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, BackupService::class.java))
            } catch (e: Exception) {
                AppLog.w("Backup", "Couldn't keep the app running in the background for the backup", e)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private val backups get() = FullBackups.of(this)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channel()
        try {
            startForeground(NOTIFICATION, notification(backups.work.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: Exception) {
            AppLog.w("Backup", "Couldn't show the backup's notification", e)
        }
        if (watching == null) {
            watching = scope.launch {
                @OptIn(kotlinx.coroutines.FlowPreview::class)
                backups.work.sample(1000).collect { w ->
                    if (w?.running != true) finish()
                    else getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(w))
                }
            }
        }
        if (backups.work.value?.running != true) finish()
        return START_NOT_STICKY
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) = finish()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, tr("Backups"), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
            )
        }
    }

    private fun notification(w: BackupWork?): android.app.Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, KoLibActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify_kolib)
            .setContentTitle(if (w?.restoring == true) tr("Restoring a backup") else tr("Backing up KoLib"))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val d = w?.progress
        if (d != null && d.total > 0 && !d.checking) {
            b.setContentText(dev.kolib.app.ui.ai.downloadLine(this, d))
                .setProgress(1000, (d.bytes * 1000 / d.total).toInt().coerceIn(0, 1000), false)
        } else b.setProgress(0, 0, true)
        return b.build()
    }
}
