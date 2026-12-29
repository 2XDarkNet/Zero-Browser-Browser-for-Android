package com.zero.browser.ui

import android.content.Context
import android.view.LayoutInflater
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.zero.browser.R
import com.zero.browser.databinding.BottomSheetDownloadDetailsBinding
import com.zero.browser.download.DownloadEngine
import com.zero.browser.model.DownloadMode
import com.zero.browser.model.DownloadStatus
import com.zero.browser.model.DownloadTaskSnapshot
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DownloadDetailsBottomSheet(
    private val context: Context,
    private val scope: LifecycleCoroutineScope,
    private val taskId: String
) {
    private val dialog = BottomSheetDialog(context)
    private val binding = BottomSheetDownloadDetailsBinding.inflate(LayoutInflater.from(context))
    private var collectorJob: Job? = null
    private var updatingToggle = false

    fun show() {
        dialog.setContentView(binding.root)

        binding.toggleSpeedMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || updatingToggle) return@addOnButtonCheckedListener
            val mode = when (checkedId) {
                R.id.btnModeFast -> DownloadMode.FAST
                R.id.btnModeMax -> DownloadMode.MAX
                else -> DownloadMode.NORMAL
            }
            DownloadEngine.setTaskMode(taskId, mode)
        }

        binding.btnDetailPauseResume.setOnClickListener {
            val current = DownloadEngine.getSnapshotById(taskId) ?: return@setOnClickListener
            if (current.status == DownloadStatus.SAVING) return@setOnClickListener
            it.animate().scaleX(0.88f).scaleY(0.88f).setDuration(80).withEndAction {
                it.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
            }.start()

            if (current.isRunning) {
                DownloadEngine.pause(taskId)
            } else {
                DownloadEngine.resume(taskId)
            }
        }

        dialog.setOnDismissListener {
            collectorJob?.cancel()
            collectorJob = null
        }

        collectorJob = scope.launch {
            DownloadEngine.uiStateFlow.collectLatest { state ->
                val task = state.tasks.firstOrNull { it.id == taskId }
                if (task == null || task.status == DownloadStatus.COMPLETED) {
                    if (dialog.isShowing) dialog.dismiss()
                    return@collectLatest
                }
                bindTask(task)
            }
        }

        dialog.show()
    }

    private fun bindTask(task: DownloadTaskSnapshot) {
        binding.tvDetailFileName.text = task.fileName
        binding.ivDetailIcon.setImageResource(iconForMime(task.mimeType, task.fileName))

        val statusLine = when (task.status) {
            DownloadStatus.DOWNLOADING -> {
                val speed = "${DownloadEngine.formatBytes(task.speedBytesPerSec)}/s"
                val eta = DownloadEngine.formatEta(task.etaSeconds)
                if (eta.isNotBlank()) "Downloading • $speed • $eta" else "Downloading • $speed"
            }
            DownloadStatus.SAVING -> "Saving to Downloads/ZeroBrowser..."
            DownloadStatus.CONNECTING -> "Connecting to server..."
            DownloadStatus.WAITING_NETWORK -> "Waiting for network..."
            DownloadStatus.PAUSED -> "Paused"
            DownloadStatus.LINK_EXPIRED -> "Download link expired"
            DownloadStatus.FAILED -> task.errorMessage.ifBlank { "Paused" }
            DownloadStatus.COMPLETED -> "Completed"
        }
        binding.tvDetailLiveStat.text = statusLine

        val bytesText = if (task.totalBytes > 0L) {
            "${DownloadEngine.formatBytes(task.downloadedBytes)} / ${DownloadEngine.formatBytes(task.totalBytes)}"
        } else {
            DownloadEngine.formatBytes(task.downloadedBytes)
        }
        binding.tvProgressBytes.text = bytesText

        binding.tvThreadsLabel.text = if (task.supportsRange) {
            "${task.activeThreadCount} active threads"
        } else {
            "1 stream (server limit)"
        }

        binding.speedGraphView.setSamples(task.speedHistory)
        binding.chunkProgressView.setChunkFractions(task.chunkFractions)

        val targetBtnId = when (task.mode) {
            DownloadMode.FAST -> R.id.btnModeFast
            DownloadMode.MAX -> R.id.btnModeMax
            DownloadMode.NORMAL -> R.id.btnModeNormal
        }
        if (binding.toggleSpeedMode.checkedButtonId != targetBtnId) {
            updatingToggle = true
            binding.toggleSpeedMode.check(targetBtnId)
            updatingToggle = false
        }

        binding.btnDetailPauseResume.setImageResource(
            if (task.isRunning) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    private fun iconForMime(mime: String, name: String): Int {
        val lower = name.lowercase()
        return when {
            mime.startsWith("video/") || lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm") -> R.drawable.ic_video
            mime.startsWith("image/") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp") -> R.drawable.ic_image
            mime.startsWith("audio/") || lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".wav") -> R.drawable.ic_audio
            else -> R.drawable.ic_file
        }
    }
}
