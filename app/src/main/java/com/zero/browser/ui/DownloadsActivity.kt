package com.zero.browser.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.text.Editable
import android.text.TextWatcher
import android.util.LruCache
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.zero.browser.R
import com.zero.browser.databinding.ActivityDownloadsBinding
import com.zero.browser.databinding.ItemDownloadBinding
import com.zero.browser.download.DownloadEngine
import com.zero.browser.model.DownloadStatus
import com.zero.browser.model.DownloadTaskSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DownloadsActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDownloadsBinding
    private lateinit var adapter: DownloadsAdapter
    private var searchQuery: String = ""
    private var activeFilter: FilterType = FilterType.ALL
    private var latestList: List<DownloadTaskSnapshot> = emptyList()
    private var filteredList: List<DownloadTaskSnapshot> = emptyList()

    private val selectedIds = LinkedHashSet<String>()
    private var pendingDeleteTaskId: String? = null

    private val thumbCache = object : LruCache<String, Bitmap>(24) {}

    private enum class FilterType { ALL, VIDEOS, IMAGES, AUDIO, OTHER }

    private val deletePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val tid = pendingDeleteTaskId
        pendingDeleteTaskId = null
        if (result.resultCode == Activity.RESULT_OK && !tid.isNullOrBlank()) {
            DownloadEngine.deleteWithStorageFile(tid)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDownloadsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        EdgeToEdgeHelper.setup(this, binding.downloadsRoot, binding.toolbarWrapper)

        adapter = DownloadsAdapter()
        binding.rvDownloads.layoutManager = LinearLayoutManager(this)
        binding.rvDownloads.itemAnimator = null
        binding.rvDownloads.adapter = adapter

        binding.btnBack.setOnClickListener { finish() }

        binding.btnDownloadSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnSearch.setOnClickListener {
            val showing = binding.etSearchDownloads.visibility == View.VISIBLE
            if (showing) {
                binding.etSearchDownloads.setText("")
                binding.etSearchDownloads.visibility = View.GONE
                binding.tvTitle.visibility = View.VISIBLE
            } else {
                binding.tvTitle.visibility = View.GONE
                binding.etSearchDownloads.visibility = View.VISIBLE
                binding.etSearchDownloads.requestFocus()
            }
        }

        binding.etSearchDownloads.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Multi-Select bar actions
        binding.btnCancelSelection.setOnClickListener { clearSelection() }
        binding.btnSelectAll.setOnClickListener {
            if (selectedIds.size == filteredList.size) {
                clearSelection()
            } else {
                selectedIds.clear()
                filteredList.forEach { selectedIds.add(it.id) }
                updateSelectionBar()
                adapter.notifyDataSetChanged()
            }
        }
        binding.btnDeleteSelected.setOnClickListener {
            confirmDeleteSelected()
        }

        // Filter Chips
        binding.chipAll.setOnClickListener { selectFilter(FilterType.ALL) }
        binding.chipVideos.setOnClickListener { selectFilter(FilterType.VIDEOS) }
        binding.chipImages.setOnClickListener { selectFilter(FilterType.IMAGES) }
        binding.chipAudio.setOnClickListener { selectFilter(FilterType.AUDIO) }
        binding.chipOther.setOnClickListener { selectFilter(FilterType.OTHER) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (selectedIds.isNotEmpty()) {
                    clearSelection()
                } else {
                    finish()
                }
            }
        })

        lifecycleScope.launch {
            DownloadEngine.uiStateFlow.collectLatest { state ->
                latestList = state.tasks
                selectedIds.retainAll(latestList.map { it.id }.toSet())
                updateSelectionBar()
                applyFilter()
                updateStorageUsageBar()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Auto-Remove files deleted from Gallery / File Manager immediately upon returning!
        DownloadEngine.reconcileCompletedFilesAsync()
        updateStorageUsageBar()
    }

    private fun updateStorageUsageBar() {
        val usedBytes = latestList.sumOf { task ->
            if (task.status == DownloadStatus.COMPLETED && task.totalBytes > 0L) {
                task.totalBytes
            } else {
                task.downloadedBytes.coerceAtLeast(0L)
            }
        }
        val availableBytes = try {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                ?: filesDir
            StatFs(dir.absolutePath).availableBytes
        } catch (_: Exception) {
            0L
        }
        binding.tvStorageUsage.text = if (availableBytes > 0L) {
            "Using ${DownloadEngine.formatBytes(usedBytes)} of free ${DownloadEngine.formatBytes(availableBytes)}"
        } else {
            "Using ${DownloadEngine.formatBytes(usedBytes)}"
        }
    }

    private fun selectFilter(type: FilterType) {
        activeFilter = type
        binding.chipAll.setBackgroundResource(if (type == FilterType.ALL) R.drawable.bg_chip_pill_selected else R.drawable.bg_chip_pill)
        binding.chipVideos.setBackgroundResource(if (type == FilterType.VIDEOS) R.drawable.bg_chip_pill_selected else R.drawable.bg_chip_pill)
        binding.chipImages.setBackgroundResource(if (type == FilterType.IMAGES) R.drawable.bg_chip_pill_selected else R.drawable.bg_chip_pill)
        binding.chipAudio.setBackgroundResource(if (type == FilterType.AUDIO) R.drawable.bg_chip_pill_selected else R.drawable.bg_chip_pill)
        binding.chipOther.setBackgroundResource(if (type == FilterType.OTHER) R.drawable.bg_chip_pill_selected else R.drawable.bg_chip_pill)
        applyFilter()
    }

    private fun applyFilter() {
        filteredList = latestList.filter { task ->
            val matchesQuery = searchQuery.isEmpty() || task.fileName.contains(searchQuery, ignoreCase = true)
            val matchesCat = when (activeFilter) {
                FilterType.ALL -> true
                FilterType.VIDEOS -> isVideo(task)
                FilterType.IMAGES -> isImage(task)
                FilterType.AUDIO -> isAudio(task)
                FilterType.OTHER -> !isVideo(task) && !isImage(task) && !isAudio(task)
            }
            matchesQuery && matchesCat
        }
        adapter.submit(filteredList)
        binding.tvEmptyDownloads.visibility = if (filteredList.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun toggleSelect(taskId: String) {
        if (!selectedIds.add(taskId)) {
            selectedIds.remove(taskId)
        }
        updateSelectionBar()
        adapter.notifyDataSetChanged()
    }

    private fun clearSelection() {
        selectedIds.clear()
        updateSelectionBar()
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionBar() {
        val active = selectedIds.isNotEmpty()
        binding.normalDownloadsBar.visibility = if (active) View.GONE else View.VISIBLE
        binding.selectionDownloadsBar.visibility = if (active) View.VISIBLE else View.GONE
        if (active) {
            binding.tvSelectionCount.text = "${selectedIds.size} selected"
        }
    }

    private fun confirmDeleteSelected() {
        val ids = selectedIds.toList()
        if (ids.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete ${ids.size} item(s)?")
            .setMessage("This will permanently delete the selected file(s) from your device storage.")
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.delete)) { _, _ ->
                for (id in ids) {
                    performSingleDelete(id)
                }
                clearSelection()
            }
            .show()
    }

    private fun confirmDeleteSingle(task: DownloadTaskSnapshot) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete file?")
            .setMessage("Delete \"${task.fileName}\" permanently from your device?")
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.delete)) { _, _ ->
                performSingleDelete(task.id)
            }
            .show()
    }

    private fun performSingleDelete(taskId: String) {
        when (val res = DownloadEngine.deleteWithStorageFile(taskId)) {
            is DownloadEngine.DeleteResult.Deleted -> { /* Updated via StateFlow */ }
            is DownloadEngine.DeleteResult.NeedsPermission -> {
                pendingDeleteTaskId = res.taskId
                deletePermissionLauncher.launch(IntentSenderRequest.Builder(res.intentSender).build())
            }
            is DownloadEngine.DeleteResult.Failed -> {
                Toast.makeText(this, "Could not delete file from storage", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openCompletedFile(task: DownloadTaskSnapshot) {
        try {
            val uri = resolveFileUri(task) ?: run {
                DownloadEngine.reconcileCompletedFilesAsync()
                Toast.makeText(this, "File no longer exists", Toast.LENGTH_SHORT).show()
                return
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, task.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Open with"))
        } catch (_: Exception) {
            Toast.makeText(this, "No app found to open this file", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareCompletedFile(task: DownloadTaskSnapshot) {
        try {
            val uri = resolveFileUri(task) ?: return
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = task.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Share file"))
        } catch (_: Exception) {
        }
    }

    private fun resolveFileUri(task: DownloadTaskSnapshot): Uri? {
        if (task.finalContentUri.isNotBlank()) {
            return Uri.parse(task.finalContentUri)
        }
        if (task.finalFilePath.isNotBlank()) {
            val file = File(task.finalFilePath)
            if (file.exists()) {
                return FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            }
        }
        return null
    }

    private fun loadThumbnailAsync(task: DownloadTaskSnapshot, onLoaded: (Bitmap?) -> Unit) {
        val cached = thumbCache.get(task.id)
        if (cached != null) {
            onLoaded(cached)
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val bmp = try {
                val uri = if (task.finalContentUri.isNotBlank()) Uri.parse(task.finalContentUri) else null
                when {
                    uri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                        contentResolver.loadThumbnail(uri, Size(128, 128), null)
                    }
                    isImage(task) && uri != null -> {
                        contentResolver.openInputStream(uri)?.use { stream ->
                            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                            BitmapFactory.decodeStream(stream, null, opts)
                        }
                    }
                    isImage(task) && task.finalFilePath.isNotBlank() -> {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                        BitmapFactory.decodeFile(task.finalFilePath, opts)
                    }
                    isVideo(task) && (uri != null || task.finalFilePath.isNotBlank()) -> {
                        val mmr = MediaMetadataRetriever()
                        try {
                            if (uri != null) mmr.setDataSource(this@DownloadsActivity, uri)
                            else mmr.setDataSource(task.finalFilePath)
                            mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        } finally {
                            runCatching { mmr.release() }
                        }
                    }
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
            if (bmp != null) {
                thumbCache.put(task.id, bmp)
            }
            withContext(Dispatchers.Main) {
                onLoaded(bmp)
            }
        }
    }

    private fun isVideo(task: DownloadTaskSnapshot): Boolean {
        val n = task.fileName.lowercase()
        return task.mimeType.startsWith("video/") || n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".webm") || n.endsWith(".mov") || n.endsWith(".3gp")
    }

    private fun isImage(task: DownloadTaskSnapshot): Boolean {
        val n = task.fileName.lowercase()
        return task.mimeType.startsWith("image/") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".gif")
    }

    private fun isAudio(task: DownloadTaskSnapshot): Boolean {
        val n = task.fileName.lowercase()
        return task.mimeType.startsWith("audio/") || n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".wav") || n.endsWith(".ogg") || n.endsWith(".flac")
    }

    inner class DownloadsAdapter : RecyclerView.Adapter<DownloadsAdapter.VH>() {
        private var items: List<DownloadTaskSnapshot> = emptyList()

        init {
            setHasStableIds(true)
        }

        fun submit(newItems: List<DownloadTaskSnapshot>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getItemId(position: Int): Long = items[position].id.hashCode().toLong()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemDownloadBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position])
        }

        override fun getItemCount(): Int = items.size

        inner class VH(private val b: ItemDownloadBinding) : RecyclerView.ViewHolder(b.root) {
            private var boundTaskId: String = ""

            fun bind(task: DownloadTaskSnapshot) {
                boundTaskId = task.id
                b.tvFileName.text = task.fileName
                b.ivFileType.setImageResource(iconForTask(task))

                val isSelected = selectedIds.contains(task.id)
                b.selectedOverlay.visibility = if (isSelected) View.VISIBLE else View.GONE

                val isCompleted = task.status == DownloadStatus.COMPLETED
                val isRunning = task.isRunning

                // Real Thumbnail for completed images & videos
                if (isCompleted && (isImage(task) || isVideo(task))) {
                    val cached = thumbCache.get(task.id)
                    if (cached != null) {
                        b.ivFileThumb.setImageBitmap(cached)
                        b.thumbCard.visibility = View.VISIBLE
                    } else {
                        b.thumbCard.visibility = View.GONE
                        loadThumbnailAsync(task) { bmp ->
                            if (bmp != null && boundTaskId == task.id) {
                                b.ivFileThumb.setImageBitmap(bmp)
                                b.thumbCard.visibility = View.VISIBLE
                            }
                        }
                    }
                } else {
                    b.thumbCard.visibility = View.GONE
                }

                if (isCompleted) {
                    val size = if (task.totalBytes > 0L) task.totalBytes else task.downloadedBytes
                    b.tvStatusMeta.text = "${DownloadEngine.formatBytes(size)} • Completed"
                    b.downloadProgress.visibility = View.GONE
                    b.btnPauseResume.visibility = View.GONE
                } else {
                    b.downloadProgress.visibility = View.VISIBLE
                    b.btnPauseResume.visibility = if (task.status == DownloadStatus.SAVING) View.GONE else View.VISIBLE
                    b.btnPauseResume.setImageResource(if (isRunning) R.drawable.ic_pause else R.drawable.ic_play)

                    if (task.status == DownloadStatus.CONNECTING || task.status == DownloadStatus.SAVING) {
                        b.downloadProgress.isIndeterminate = true
                    } else if (task.totalBytes <= 0L) {
                        b.downloadProgress.isIndeterminate = (task.status == DownloadStatus.DOWNLOADING)
                        if (task.status != DownloadStatus.DOWNLOADING) b.downloadProgress.progress = 0
                    } else {
                        b.downloadProgress.isIndeterminate = false
                        b.downloadProgress.setProgressCompat(task.progressPermille, true)
                    }

                    val sizeText = if (task.totalBytes > 0L) {
                        "${DownloadEngine.formatBytes(task.downloadedBytes)} of ${DownloadEngine.formatBytes(task.totalBytes)}"
                    } else {
                        DownloadEngine.formatBytes(task.downloadedBytes)
                    }

                    b.tvStatusMeta.text = when (task.status) {
                        DownloadStatus.DOWNLOADING -> {
                            val spd = "${DownloadEngine.formatBytes(task.speedBytesPerSec)}/s"
                            val eta = DownloadEngine.formatEta(task.etaSeconds)
                            listOf(sizeText, spd, eta).filter { it.isNotBlank() }.joinToString(" • ")
                        }
                        DownloadStatus.SAVING -> "Saving to Downloads/ZeroBrowser..."
                        DownloadStatus.CONNECTING -> "Connecting..."
                        DownloadStatus.WAITING_NETWORK -> "$sizeText • Waiting for network"
                        DownloadStatus.PAUSED -> "$sizeText • Paused"
                        DownloadStatus.LINK_EXPIRED -> "Link expired"
                        DownloadStatus.FAILED -> task.errorMessage.ifBlank { "Paused" }
                        DownloadStatus.COMPLETED -> "Completed"
                    }
                }

                b.btnPauseResume.setOnClickListener { v ->
                    v.animate().scaleX(0.86f).scaleY(0.86f).setDuration(70).withEndAction {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(85).start()
                    }.start()
                    if (isRunning) {
                        DownloadEngine.pause(task.id)
                    } else {
                        DownloadEngine.resume(task.id)
                    }
                }

                // Long-press enters multi-select mode!
                b.root.setOnLongClickListener {
                    toggleSelect(task.id)
                    true
                }

                b.root.setOnClickListener {
                    if (selectedIds.isNotEmpty()) {
                        toggleSelect(task.id)
                    } else if (isCompleted) {
                        openCompletedFile(task)
                    }
                }

                b.btnRowMore.visibility = if (selectedIds.isNotEmpty()) View.INVISIBLE else View.VISIBLE
                b.btnRowMore.setOnClickListener { anchor ->
                    val popup = PopupMenu(this@DownloadsActivity, anchor)
                    if (!isCompleted) {
                        popup.menu.add(0, 1, 0, getString(R.string.view_details))
                        if (task.url.startsWith("http://", ignoreCase = true) || task.url.startsWith("https://", ignoreCase = true)) {
                            popup.menu.add(0, 7, 1, "Copy link")
                        }
                        popup.menu.add(0, 2, 2, getString(R.string.cancel))
                    } else {
                        popup.menu.add(0, 3, 0, "Open")
                        popup.menu.add(0, 4, 1, "Share")
                        popup.menu.add(0, 5, 2, "Remove from list")
                        popup.menu.add(0, 6, 3, getString(R.string.delete))
                    }
                    popup.setOnMenuItemClickListener { item ->
                        when (item.itemId) {
                            1 -> {
                                DownloadDetailsBottomSheet(
                                    this@DownloadsActivity,
                                    lifecycleScope,
                                    task.id
                                ).show()
                                true
                            }
                            2 -> {
                                DownloadEngine.cancelAndDelete(task.id)
                                true
                            }
                            3 -> {
                                openCompletedFile(task)
                                true
                            }
                            4 -> {
                                shareCompletedFile(task)
                                true
                            }
                            5 -> {
                                val removed = DownloadEngine.removeRecordOnly(task.id)
                                if (removed != null) {
                                    Snackbar.make(binding.downloadsRoot, "Removed from list", Snackbar.LENGTH_LONG)
                                        .setAction("Undo") {
                                            DownloadEngine.restoreRemovedRecord(removed)
                                        }
                                        .show()
                                }
                                true
                            }
                            6 -> {
                                confirmDeleteSingle(task)
                                true
                            }
                            7 -> {
                                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cb.setPrimaryClip(ClipData.newPlainText("Download URL", task.url))
                                Toast.makeText(this@DownloadsActivity, "Download link copied", Toast.LENGTH_SHORT).show()
                                true
                            }
                            else -> false
                        }
                    }
                    popup.show()
                }
            }
        }
    }

    private fun iconForTask(task: DownloadTaskSnapshot): Int {
        return when {
            isVideo(task) -> R.drawable.ic_video
            isImage(task) -> R.drawable.ic_image
            isAudio(task) -> R.drawable.ic_audio
            else -> R.drawable.ic_file
        }
    }
}
