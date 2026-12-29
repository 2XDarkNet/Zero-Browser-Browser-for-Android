package com.zero.browser.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.FileProvider
import com.zero.browser.R
import com.zero.browser.model.DownloadStatus
import com.zero.browser.model.DownloadTaskSnapshot
import com.zero.browser.prefs.BrowserPrefs
import com.zero.browser.ui.DownloadsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File

class TurboDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var nm: NotificationManager
    private lateinit var prefs: BrowserPrefs
    private var collectorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        prefs = BrowserPrefs(this)
        createChannels(this, nm)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // ALWAYS enter foreground immediately to prevent ForegroundServiceDidNotStartInTimeException on Android 14-16
        val initialNotif = buildActiveNotification(this, DownloadEngine.getSnapshots())
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID, initialNotif, fgType)

        if (collectorJob == null) {
            collectorJob = serviceScope.launch {
                DownloadEngine.uiStateFlow.collectLatest { state ->
                    val active = state.tasks.filter { it.isRunning }
                    if (active.isEmpty()) {
                        val pausedFromNotif = DownloadEngine.getPinnedPausedNotificationTask()
                        if (pausedFromNotif != null && prefs.downloadNotifications) {
                            stopForeground(STOP_FOREGROUND_DETACH)
                            nm.notify(NOTIF_ID, buildPausedNotification(this@TurboDownloadService, pausedFromNotif))
                        } else {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            nm.cancel(NOTIF_ID)
                        }
                        stopSelf()
                    } else if (prefs.downloadNotifications) {
                        nm.notify(NOTIF_ID, buildActiveNotification(this@TurboDownloadService, state.tasks))
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        DownloadEngine.pauseAllForAppExit()
        stopForeground(STOP_FOREGROUND_REMOVE)
        nm.cancel(NOTIF_ID)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ACTIVE_ID = "zero_downloads_live_v4"
        private const val CHANNEL_DONE_ID = "zero_downloads_complete_v4"
        const val NOTIF_ID = 4041
        const val ACTION_PAUSE = "com.zero.browser.action.PAUSE"
        const val ACTION_RESUME = "com.zero.browser.action.RESUME"
        const val ACTION_CANCEL = "com.zero.browser.action.CANCEL"
        const val ACTION_ACTIVE_DISMISSED = "com.zero.browser.action.ACTIVE_DISMISSED"
        const val EXTRA_TASK_ID = "task_id"

        fun createChannels(context: Context, nm: NotificationManager) {
            val activeChannel = NotificationChannel(
                CHANNEL_ACTIVE_ID,
                "Active downloads",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Shows live download progress in the status bar"
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
            }
            val doneChannel = NotificationChannel(
                CHANNEL_DONE_ID,
                "Completed downloads",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifies when a file finishes downloading"
                setShowBadge(true)
            }
            nm.createNotificationChannel(activeChannel)
            nm.createNotificationChannel(doneChannel)
        }

        private fun buildOpenDownloadsPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, DownloadsActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            return PendingIntent.getActivity(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        fun repostActiveNotificationNow(context: Context) {
            val prefs = BrowserPrefs(context)
            if (!prefs.downloadNotifications) return
            val snapshots = DownloadEngine.getSnapshots()
            if (snapshots.none { it.isRunning }) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            createChannels(context, nm)
            try {
                nm.notify(NOTIF_ID, buildActiveNotification(context, snapshots))
            } catch (_: Exception) {
            }
        }

        fun postPausedNotification(context: Context, task: DownloadTaskSnapshot) {
            val prefs = BrowserPrefs(context)
            if (!prefs.downloadNotifications) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            createChannels(context, nm)
            try {
                nm.notify(NOTIF_ID, buildPausedNotification(context, task))
            } catch (_: Exception) {
            }
        }

        fun cancelActiveNotification(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
        }

        fun buildActiveNotification(context: Context, allTasks: List<DownloadTaskSnapshot>): Notification {
            val active = allTasks.filter { it.isRunning }
            val openIntent = buildOpenDownloadsPendingIntent(context)

            val dismissIntent = PendingIntent.getBroadcast(
                context,
                199,
                Intent(context, DownloadActionReceiver::class.java).apply {
                    action = ACTION_ACTIVE_DISMISSED
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val primary = active.firstOrNull()
            val title = when {
                primary == null -> "Zero Browser Downloads"
                active.size == 1 -> primary.fileName
                else -> "Downloading ${active.size} files"
            }

            val subtitle = when {
                primary == null -> "Preparing download..."
                primary.status == DownloadStatus.SAVING -> "Finalizing file..."
                primary.status == DownloadStatus.WAITING_NETWORK -> "Waiting for network..."
                primary.status == DownloadStatus.CONNECTING -> "Connecting..."
                else -> {
                    val speed = DownloadEngine.formatBytes(primary.speedBytesPerSec) + "/s"
                    val eta = DownloadEngine.formatEta(primary.etaSeconds)
                    val sizeStr = if (primary.totalBytes > 0L) {
                        "${DownloadEngine.formatBytes(primary.downloadedBytes)} / ${DownloadEngine.formatBytes(primary.totalBytes)}"
                    } else {
                        DownloadEngine.formatBytes(primary.downloadedBytes)
                    }
                    listOf(sizeStr, speed, eta).filter { it.isNotBlank() }.joinToString(" • ")
                }
            }

            val builder = NotificationCompat.Builder(context, CHANNEL_ACTIVE_ID)
                .setSmallIcon(R.drawable.ic_notif_logo)
                .setContentTitle(title)
                .setContentText(subtitle)
                .setContentIntent(openIntent)
                .setDeleteIntent(dismissIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)

            if (primary != null && primary.totalBytes > 0L && primary.status == DownloadStatus.DOWNLOADING) {
                builder.setProgress(1000, primary.progressPermille, false)
            } else {
                builder.setProgress(0, 0, true)
            }

            // SAFE: Only Pause button in notification (NO accidental Cancel button!)
            if (primary != null && primary.status != DownloadStatus.SAVING) {
                val pauseIntent = PendingIntent.getBroadcast(
                    context,
                    101,
                    Intent(context, DownloadActionReceiver::class.java).apply {
                        action = ACTION_PAUSE
                        putExtra(EXTRA_TASK_ID, primary.id)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(R.drawable.ic_pause, context.getString(R.string.pause), pauseIntent)
            }

            return builder.build()
        }

        private fun buildPausedNotification(context: Context, task: DownloadTaskSnapshot): Notification {
            val openIntent = buildOpenDownloadsPendingIntent(context)

            val sizeStr = if (task.totalBytes > 0L) {
                "${DownloadEngine.formatBytes(task.downloadedBytes)} / ${DownloadEngine.formatBytes(task.totalBytes)}"
            } else {
                DownloadEngine.formatBytes(task.downloadedBytes)
            }

            val resumeIntent = PendingIntent.getBroadcast(
                context,
                103,
                Intent(context, DownloadActionReceiver::class.java).apply {
                    action = ACTION_RESUME
                    putExtra(EXTRA_TASK_ID, task.id)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            // SAFE: Only Resume button in paused notification (Cancel safely lives inside Downloads 3-dot menu)
            val builder = NotificationCompat.Builder(context, CHANNEL_ACTIVE_ID)
                .setSmallIcon(R.drawable.ic_notif_logo)
                .setContentTitle(task.fileName)
                .setContentText("Paused • $sizeStr")
                .setContentIntent(openIntent)
                .setOngoing(false)
                .setAutoCancel(false)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .addAction(R.drawable.ic_play, context.getString(R.string.resume), resumeIntent)

            if (task.totalBytes > 0L) {
                builder.setProgress(1000, task.progressPermille, false)
            }

            return builder.build()
        }

        private fun completedNotifId(taskId: String): Int = (taskId.hashCode() and 0x7FFFFFFF) + 5000

        fun postCompletedNotification(context: Context, task: DownloadTaskSnapshot) {
            val prefs = BrowserPrefs(context)
            if (!prefs.downloadNotifications) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            createChannels(context, nm)

            val viewIntent = buildOpenFileIntent(context, task)
            val pending = if (viewIntent != null) {
                PendingIntent.getActivity(
                    context,
                    task.id.hashCode(),
                    viewIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                buildOpenDownloadsPendingIntent(context)
            }

            val sizeText = DownloadEngine.formatBytes(
                if (task.totalBytes > 0L) task.totalBytes else task.downloadedBytes
            )

            val notif = NotificationCompat.Builder(context, CHANNEL_DONE_ID)
                .setSmallIcon(R.drawable.ic_notif_logo)
                .setContentTitle(task.fileName)
                .setContentText("Download complete • $sizeText")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setOngoing(false)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()

            try {
                nm.notify(completedNotifId(task.id), notif)
            } catch (_: Exception) {
            }
        }

        fun cancelCompletedNotification(context: Context, taskId: String) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(completedNotifId(taskId))
        }

        private fun buildOpenFileIntent(context: Context, task: DownloadTaskSnapshot): Intent? {
            return try {
                val uri = when {
                    task.finalContentUri.isNotBlank() -> Uri.parse(task.finalContentUri)
                    task.finalFilePath.isNotBlank() -> {
                        val f = File(task.finalFilePath)
                        if (f.exists()) FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                        else null
                    }
                    else -> null
                } ?: return null

                Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, task.mimeType)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}
