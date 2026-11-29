package pe.boniface.medu.player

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
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import pe.boniface.medu.MeduApp
import pe.boniface.medu.ui.MainActivity

/**
 * Keeps downloads going while the app is in the background, with a progress notification.
 * The work itself happens in [pe.boniface.medu.data.Downloads]; this stops once its queue is empty.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(
            this, ID, notification(),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        scope.launch {
            val downloads = (application as MeduApp).container.downloads
            // Linger briefly so a queue that is still being filled doesn't stop the service.
            var idle = 0
            while (true) {
                if (downloads.jobs.value.isEmpty()) {
                    if (++idle >= 3) break
                } else {
                    idle = 0
                    nm.notify(ID, notification())
                }
                delay(1000)
            }
            ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val jobs = (application as MeduApp).container.downloads.jobs.value
        val current = jobs.firstOrNull { it.running } ?: jobs.firstOrNull()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (jobs.size == 1) "Downloading 1 track" else "Downloading ${jobs.size} tracks")
            .setContentText(current?.let { "${it.track.title} — ${it.track.artist}" } ?: "Preparing…")
            .setProgress(100, ((current?.progress ?: 0f) * 100).toInt(), current == null || current.total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val ID = 7

        fun start(context: Context) {
            // Not allowed from the background on newer Android; downloads then simply continue in-process.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
        }
    }
}
