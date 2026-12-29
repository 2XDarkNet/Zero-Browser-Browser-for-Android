package com.zero.browser.download

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class DownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val taskId = intent.getStringExtra(TurboDownloadService.EXTRA_TASK_ID)

        when (action) {
            TurboDownloadService.ACTION_PAUSE -> {
                if (!taskId.isNullOrBlank()) {
                    DownloadEngine.pause(taskId, fromNotification = true)
                }
            }
            TurboDownloadService.ACTION_RESUME -> {
                if (!taskId.isNullOrBlank()) {
                    DownloadEngine.resume(taskId)
                }
            }
            TurboDownloadService.ACTION_CANCEL -> {
                if (!taskId.isNullOrBlank()) {
                    DownloadEngine.cancelAndDelete(taskId)
                }
            }
            TurboDownloadService.ACTION_ACTIVE_DISMISSED -> {
                DownloadEngine.scheduleActiveNotificationReappear()
            }
        }
    }
}
