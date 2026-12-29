package com.zero.browser.download

import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.system.Os
import android.util.Base64
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import androidx.core.content.ContextCompat
import com.zero.browser.model.ChunkState
import com.zero.browser.model.DownloadMode
import com.zero.browser.model.DownloadStatus
import com.zero.browser.model.DownloadTask
import com.zero.browser.model.DownloadTaskSnapshot
import com.zero.browser.model.DownloadUiState
import com.zero.browser.prefs.BrowserPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

object DownloadEngine {

    private lateinit var appContext: Context
    private lateinit var store: DownloadStore
    private lateinit var prefs: BrowserPrefs

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tasks = CopyOnWriteArrayList<DownloadTask>()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeConnections = ConcurrentHashMap<String, CopyOnWriteArrayList<HttpURLConnection>>()
    private val taskRunTokens = ConcurrentHashMap<String, AtomicLong>()
    private val manualPauseIds = ConcurrentHashMap.newKeySet<String>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val stateVersion = AtomicLong(0L)

    @Volatile
    private var pinnedPausedNotifTaskId: String? = null
    private var reappearJob: Job? = null

    private val _uiStateFlow = MutableStateFlow(DownloadUiState(0L, emptyList()))
    val uiStateFlow: StateFlow<DownloadUiState> = _uiStateFlow.asStateFlow()

    @Volatile
    private var isNetworkAvailable = true
    private var initialized = false
    private var monitorJob: Job? = null

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        store = DownloadStore(appContext)
        prefs = BrowserPrefs(appContext)

        tasks.clear()
        tasks.addAll(store.loadAndRecover())
        emitSnapshot()
        registerNetworkMonitor()
    }

    fun getSnapshots(): List<DownloadTaskSnapshot> = tasks.map { it.toSnapshot() }

    fun getSnapshotById(id: String): DownloadTaskSnapshot? = tasks.firstOrNull { it.id == id }?.toSnapshot()

    fun getTaskById(id: String): DownloadTask? = tasks.firstOrNull { it.id == id }

    fun getPinnedPausedNotificationTask(): DownloadTaskSnapshot? {
        val pid = pinnedPausedNotifTaskId ?: return null
        val t = getTaskById(pid) ?: return null
        return if (t.status == DownloadStatus.PAUSED) t.toSnapshot() else null
    }

    fun hasRunningOrWaitingDownloads(): Boolean {
        return tasks.any {
            it.status == DownloadStatus.CONNECTING ||
                it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.WAITING_NETWORK ||
                it.status == DownloadStatus.SAVING
        }
    }

    fun scheduleActiveNotificationReappear() {
        reappearJob?.cancel()
        reappearJob = scope.launch {
            delay(2000L)
            if (hasRunningOrWaitingDownloads()) {
                TurboDownloadService.repostActiveNotificationNow(appContext)
            }
        }
    }

    fun reconcileCompletedFilesAsync() {
        if (!initialized) return
        scope.launch {
            var changed = false
            val snapshot = tasks.toList()
            for (t in snapshot) {
                if (t.status == DownloadStatus.COMPLETED) {
                    if (!isCompletedFileStillPresent(t)) {
                        tasks.remove(t)
                        TurboDownloadService.cancelCompletedNotification(appContext, t.id)
                        changed = true
                    }
                }
            }
            if (changed) {
                persistAndEmit()
            }
        }
    }

    private fun isCompletedFileStillPresent(task: DownloadTask): Boolean {
        if (task.finalContentUri.isNotBlank()) {
            return try {
                val uri = Uri.parse(task.finalContentUri)
                val cols = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED)
                } else {
                    arrayOf(MediaStore.MediaColumns._ID)
                }
                appContext.contentResolver.query(uri, cols, null, null, null)?.use { c ->
                    if (!c.moveToFirst()) return false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val trashIdx = c.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED)
                        if (trashIdx >= 0 && c.getInt(trashIdx) == 1) {
                            return false
                        }
                    }
                    true
                } ?: false
            } catch (_: Exception) {
                false
            }
        }
        if (task.finalFilePath.isNotBlank()) {
            return File(task.finalFilePath).exists()
        }
        return false
    }

    fun resolveCandidateFileName(
        url: String,
        contentDisposition: String?,
        mimeType: String?
    ): String {
        val fromHeader = parseContentDispositionFileName(contentDisposition)
        if (!fromHeader.isNullOrBlank()) {
            return sanitizeFileName(fromHeader)
        }

        val fromUrlPath = parseUrlPathFileName(url)
        if (!fromUrlPath.isNullOrBlank()) {
            return sanitizeFileName(ensureExtensionIfMissing(fromUrlPath, mimeType))
        }

        val fallback = URLUtil.guessFileName(url, contentDisposition, mimeType)
        return sanitizeFileName(fallback)
    }

    fun fileAlreadyExists(fileName: String): Boolean {
        if (tasks.any { it.fileName.equals(fileName, ignoreCase = true) }) {
            return true
        }
        return existsInPublicDownloads(fileName)
    }

    fun enqueue(
        url: String,
        userAgent: String,
        contentDisposition: String?,
        mimeType: String?,
        cookies: String,
        referer: String,
        preferredFileName: String? = null,
        modeOverride: DownloadMode? = null
    ): DownloadTask? {
        // Safety guard: never enqueue blob:/data: into HTTP engine
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return null
        }

        val rawName = preferredFileName?.takeIf { it.isNotBlank() }
            ?: resolveCandidateFileName(url, contentDisposition, mimeType)
        val uniqueName = ensureUniqueFileName(sanitizeFileName(rawName))
        val id = UUID.randomUUID().toString()

        val partDir = File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "parts")
        if (!partDir.exists()) partDir.mkdirs()
        val partFile = File(partDir, "${id}.part")

        val resolvedMime = resolveAccurateMime(uniqueName, mimeType)

        val task = DownloadTask(
            id = id,
            url = url,
            fileName = uniqueName,
            mimeType = resolvedMime,
            userAgent = userAgent,
            cookies = cookies,
            referer = referer,
            partFilePath = partFile.absolutePath,
            status = DownloadStatus.CONNECTING,
            mode = modeOverride ?: prefs.downloadMode
        )

        cancelledIds.remove(id)
        pinnedPausedNotifTaskId = null
        tasks.add(0, task)
        persistAndEmit()
        startTaskInternal(task)
        return task
    }

    /**
     * Saves ANY blob: or data: URI file (photos from online-camera.com, AI images, PDFs, videos) directly into Download/ZeroBrowser & Gallery!
     */
    fun saveDataUriFileAsync(
        dataUri: String,
        suggestedName: String = "download",
        mimeHint: String? = null,
        onResult: ((String?) -> Unit)? = null
    ) {
        scope.launch {
            try {
                val comma = dataUri.indexOf(',')
                if (comma <= 0) {
                    onResult?.invoke(null)
                    return@launch
                }
                val header = dataUri.substring(0, comma)
                val headerMime = header.substringAfter("data:", "").substringBefore(';').trim()
                val mime = headerMime.ifBlank { mimeHint?.substringBefore(';')?.trim().orEmpty() }
                    .ifBlank { "application/octet-stream" }
                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                    ?: when {
                        mime.startsWith("image/") -> "jpg"
                        mime.startsWith("video/") -> "mp4"
                        mime.startsWith("audio/") -> "mp3"
                        else -> "bin"
                    }

                val isBase64 = header.contains(";base64", ignoreCase = true)
                val payload = dataUri.substring(comma + 1)
                val bytes = if (isBase64) {
                    Base64.decode(payload.replace(Regex("\\s+"), ""), Base64.DEFAULT)
                } else {
                    URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                }

                val cleanStem = sanitizeFileName(suggestedName).ifBlank { "file_${System.currentTimeMillis() % 100000}" }
                val withExt = if (cleanStem.contains('.') && cleanStem.substringAfterLast('.').length in 1..6) {
                    cleanStem
                } else {
                    "$cleanStem.$ext"
                }
                val uniqueName = ensureUniqueFileName(withExt)
                val accurateMime = resolveAccurateMime(uniqueName, mime)
                val id = UUID.randomUUID().toString()

                val task = DownloadTask(
                    id = id,
                    url = "blob:local",
                    fileName = uniqueName,
                    mimeType = accurateMime,
                    userAgent = "",
                    cookies = "",
                    referer = "",
                    partFilePath = "",
                    totalBytes = bytes.size.toLong(),
                    initialDownloadedBytes = bytes.size.toLong(),
                    status = DownloadStatus.SAVING,
                    completionNotified = false
                )

                val saved = writeBytesDirectlyToDownloads(task, bytes)
                if (!saved) {
                    onResult?.invoke(null)
                    return@launch
                }

                task.status = DownloadStatus.COMPLETED
                task.completionNotified = true
                tasks.add(0, task)
                persistAndEmit()
                TurboDownloadService.postCompletedNotification(appContext, task.toSnapshot())
                onResult?.invoke(task.fileName)
            } catch (_: Exception) {
                onResult?.invoke(null)
            }
        }
    }


    private class ChunkedLocalSession(
        val tempFile: File,
        val output: FileOutputStream,
        val suggestedName: String,
        val mimeHint: String,
        val remainder: StringBuilder = StringBuilder()
    )

    private val chunkedSessions = ConcurrentHashMap<String, ChunkedLocalSession>()

    fun beginChunkedLocalSave(transferId: String, suggestedName: String, mimeHint: String) {
        try {
            cancelChunkedLocalSave(transferId)
            val tmpDir = File(appContext.cacheDir, "blob_chunks")
            if (!tmpDir.exists()) tmpDir.mkdirs()
            val tmpFile = File(tmpDir, "blob_${transferId}.tmp")
            chunkedSessions[transferId] = ChunkedLocalSession(
                tempFile = tmpFile,
                output = FileOutputStream(tmpFile),
                suggestedName = suggestedName,
                mimeHint = mimeHint
            )
        } catch (_: Exception) {
        }
    }

    fun appendChunkedLocalSave(transferId: String, base64Part: String) {
        val session = chunkedSessions[transferId] ?: return
        synchronized(session) {
            try {
                // Strip any whitespace/newlines and keep exact multiples of 4 chars for mathematically safe Base64 decoding
                for (ch in base64Part) {
                    if (!ch.isWhitespace()) {
                        session.remainder.append(ch)
                    }
                }
                val usableLen = (session.remainder.length / 4) * 4
                if (usableLen > 0) {
                    val toDecode = session.remainder.substring(0, usableLen)
                    session.remainder.delete(0, usableLen)
                    val decoded = Base64.decode(toDecode, Base64.DEFAULT)
                    if (decoded.isNotEmpty()) {
                        session.output.write(decoded)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun finishChunkedLocalSave(transferId: String, onResult: ((String?) -> Unit)? = null) {
        val session = chunkedSessions.remove(transferId)
        if (session == null) {
            onResult?.invoke(null)
            return
        }
        scope.launch {
            try {
                synchronized(session) {
                    if (session.remainder.isNotEmpty()) {
                        val tail = session.remainder.toString()
                        session.remainder.clear()
                        runCatching {
                            val decoded = Base64.decode(tail, Base64.DEFAULT)
                            if (decoded.isNotEmpty()) session.output.write(decoded)
                        }
                    }
                    session.output.flush()
                    session.output.close()
                }

                val fileLen = session.tempFile.length()
                if (!session.tempFile.exists() || fileLen <= 0L) {
                    runCatching { session.tempFile.delete() }
                    onResult?.invoke(null)
                    return@launch
                }

                val cleanMime = session.mimeHint.substringBefore(';').trim().ifBlank { "application/octet-stream" }
                val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(cleanMime)
                    ?: when {
                        cleanMime.startsWith("image/jpeg") -> "jpg"
                        cleanMime.startsWith("image/png") -> "png"
                        cleanMime.startsWith("image/webp") -> "webp"
                        cleanMime.startsWith("image/gif") -> "gif"
                        cleanMime.startsWith("image/") -> "jpg"
                        cleanMime.startsWith("video/webm") -> "webm"
                        cleanMime.startsWith("video/") -> "mp4"
                        cleanMime.startsWith("audio/webm") -> "webm"
                        cleanMime.startsWith("audio/ogg") -> "ogg"
                        cleanMime.startsWith("audio/wav") -> "wav"
                        cleanMime.startsWith("audio/") -> "mp3"
                        cleanMime == "application/pdf" -> "pdf"
                        cleanMime == "application/zip" -> "zip"
                        else -> "bin"
                    }

                val rawClean = sanitizeFileName(session.suggestedName)
                val usableName = if (rawClean.isBlank() ||
                    rawClean.equals("download.bin", ignoreCase = true) ||
                    rawClean.matches(Regex("^[0-9a-fA-F-]{24,}(\\.\\w+)?$"))
                ) {
                    val prefix = when {
                        cleanMime.startsWith("image/") -> "IMG"
                        cleanMime.startsWith("video/") -> "VID"
                        cleanMime.startsWith("audio/") -> "AUD"
                        else -> "FILE"
                    }
                    "${prefix}_${System.currentTimeMillis() % 1000000}.$ext"
                } else if (rawClean.contains('.') && rawClean.substringAfterLast('.').length in 1..6) {
                    rawClean
                } else {
                    "$rawClean.$ext"
                }

                val uniqueName = ensureUniqueFileName(usableName)
                val accurateMime = resolveAccurateMime(uniqueName, cleanMime)
                val id = UUID.randomUUID().toString()

                val task = DownloadTask(
                    id = id,
                    url = "blob:local",
                    fileName = uniqueName,
                    mimeType = accurateMime,
                    userAgent = "",
                    cookies = "",
                    referer = "",
                    partFilePath = session.tempFile.absolutePath,
                    totalBytes = fileLen,
                    initialDownloadedBytes = fileLen,
                    status = DownloadStatus.SAVING,
                    completionNotified = false
                )

                exportCompletedFileFallback(task, session.tempFile)
                task.status = DownloadStatus.COMPLETED
                task.completionNotified = true
                tasks.add(0, task)
                persistAndEmit()
                TurboDownloadService.postCompletedNotification(appContext, task.toSnapshot())
                onResult?.invoke(task.fileName)
            } catch (_: Exception) {
                runCatching { session.output.close() }
                runCatching { session.tempFile.delete() }
                onResult?.invoke(null)
            }
        }
    }

    fun cancelChunkedLocalSave(transferId: String) {
        val session = chunkedSessions.remove(transferId) ?: return
        runCatching { session.output.close() }
        runCatching { session.tempFile.delete() }
    }

    private fun writeBytesDirectlyToDownloads(task: DownloadTask, bytes: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val nowSec = System.currentTimeMillis() / 1000L
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, task.fileName)
                put(MediaStore.Downloads.MIME_TYPE, task.mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ZeroBrowser")
                put(MediaStore.Downloads.DATE_ADDED, nowSec)
                put(MediaStore.Downloads.DATE_MODIFIED, nowSec)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                values.put(MediaStore.Downloads.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                resolver.update(uri, values, null, null)
                task.finalContentUri = uri.toString()
                val realPath = queryRealPathFromUri(uri)
                if (!realPath.isNullOrBlank()) {
                    task.finalFilePath = realPath
                    MediaScannerConnection.scanFile(appContext, arrayOf(realPath), arrayOf(task.mimeType), null)
                }
                return true
            } catch (_: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                return false
            }
        }

        return try {
            val legacyDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "ZeroBrowser"
            )
            val targetDir = if (legacyDir.exists() || legacyDir.mkdirs()) legacyDir
            else File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "ZeroBrowser").apply { mkdirs() }
            val dest = File(targetDir, task.fileName)
            dest.writeBytes(bytes)
            task.finalFilePath = dest.absolutePath
            MediaScannerConnection.scanFile(appContext, arrayOf(dest.absolutePath), arrayOf(task.mimeType), null)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun pause(taskId: String, fromNotification: Boolean = false) {
        val task = getTaskById(taskId) ?: return
        if (task.status == DownloadStatus.COMPLETED || task.status == DownloadStatus.SAVING) return

        reappearJob?.cancel()
        manualPauseIds.add(taskId)
        bumpRunToken(taskId)
        abortConnectionsAsync(taskId)
        activeJobs.remove(taskId)?.cancel()

        syncDownloadedBytesFromChunks(task)
        task.status = DownloadStatus.PAUSED
        task.speedBytesPerSec = 0L
        task.etaSeconds = -1L
        task.errorMessage = ""

        if (fromNotification) {
            pinnedPausedNotifTaskId = taskId
        } else if (pinnedPausedNotifTaskId == taskId) {
            pinnedPausedNotifTaskId = null
        }

        persistAndEmit()

        if (fromNotification && !hasRunningOrWaitingDownloads()) {
            TurboDownloadService.postPausedNotification(appContext, task.toSnapshot())
        }
    }

    fun resume(taskId: String) {
        val task = getTaskById(taskId) ?: return
        if (task.status == DownloadStatus.COMPLETED) return
        if (!task.url.startsWith("http://", ignoreCase = true) && !task.url.startsWith("https://", ignoreCase = true)) {
            return
        }

        if (pinnedPausedNotifTaskId == taskId) {
            pinnedPausedNotifTaskId = null
        }
        cancelledIds.remove(taskId)
        manualPauseIds.remove(taskId)
        task.errorMessage = ""
        task.status = DownloadStatus.CONNECTING
        task.speedBytesPerSec = 0L
        persistAndEmit()
        startTaskInternal(task)
    }

    fun setTaskMode(taskId: String, mode: DownloadMode) {
        prefs.downloadMode = mode
        val task = getTaskById(taskId) ?: return
        if (task.mode == mode) return
        task.mode = mode
        persistAndEmit()

        if (task.status == DownloadStatus.DOWNLOADING && task.supportsRange && task.totalBytes > 512 * 1024L) {
            bumpRunToken(taskId)
            abortConnectionsAsync(taskId)
            activeJobs.remove(taskId)?.cancel()
            rebalanceChunksForMode(task, mode)
            startTaskInternal(task)
        }
    }

    fun cancelAndDelete(taskId: String) {
        cancelledIds.add(taskId)
        manualPauseIds.add(taskId)
        if (pinnedPausedNotifTaskId == taskId) {
            pinnedPausedNotifTaskId = null
            TurboDownloadService.cancelActiveNotification(appContext)
        }
        reappearJob?.cancel()
        bumpRunToken(taskId)
        abortConnectionsAsync(taskId)
        activeJobs.remove(taskId)?.cancel()

        val task = getTaskById(taskId)
        if (task != null) {
            val wasAlreadyCompleted = (task.status == DownloadStatus.COMPLETED)
            val pendingToDelete: String
            val finalUriToDelete: String
            val finalPathToDelete: String
            val partPathToDelete: String
            synchronized(task) {
                pendingToDelete = task.pendingContentUri
                finalUriToDelete = if (!wasAlreadyCompleted) task.finalContentUri else ""
                finalPathToDelete = if (!wasAlreadyCompleted) task.finalFilePath else ""
                partPathToDelete = task.partFilePath
                task.pendingContentUri = ""
            }
            tasks.remove(task)
            TurboDownloadService.cancelCompletedNotification(appContext, task.id)
            deletePendingMediaStoreUriSafely(pendingToDelete)
            if (finalUriToDelete.isNotBlank()) deletePendingMediaStoreUriSafely(finalUriToDelete)
            if (finalPathToDelete.isNotBlank()) deletePartFileSafely(finalPathToDelete)
            deletePartFileSafely(partPathToDelete)
            scope.launch {
                delay(450L)
                deletePendingMediaStoreUriSafely(pendingToDelete)
                if (finalUriToDelete.isNotBlank()) deletePendingMediaStoreUriSafely(finalUriToDelete)
                if (finalPathToDelete.isNotBlank()) deletePartFileSafely(finalPathToDelete)
                deletePartFileSafely(partPathToDelete)
            }
        }
        persistAndEmit()
    }

    fun removeRecordOnly(taskId: String): DownloadTask? {
        val task = getTaskById(taskId) ?: return null
        if (task.status == DownloadStatus.COMPLETED) {
            tasks.remove(task)
            TurboDownloadService.cancelCompletedNotification(appContext, task.id)
            persistAndEmit()
            return task
        } else {
            cancelAndDelete(taskId)
            return null
        }
    }

    fun restoreRemovedRecord(task: DownloadTask) {
        if (tasks.none { it.id == task.id }) {
            tasks.add(0, task)
            tasks.sortByDescending { it.createdAt }
            persistAndEmit()
        }
    }

    sealed class DeleteResult {
        object Deleted : DeleteResult()
        data class NeedsPermission(val intentSender: IntentSender, val taskId: String) : DeleteResult()
        object Failed : DeleteResult()
    }

    fun deleteWithStorageFile(taskId: String): DeleteResult {
        val task = getTaskById(taskId) ?: return DeleteResult.Deleted
        if (task.status != DownloadStatus.COMPLETED) {
            cancelAndDelete(taskId)
            return DeleteResult.Deleted
        }

        if (task.finalContentUri.isNotBlank()) {
            try {
                val uri = Uri.parse(task.finalContentUri)
                appContext.contentResolver.delete(uri, null, null)
            } catch (sec: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException) {
                    return DeleteResult.NeedsPermission(sec.userAction.actionIntent.intentSender, taskId)
                }
                return DeleteResult.Failed
            } catch (_: Exception) {
            }
        }

        if (task.finalFilePath.isNotBlank()) {
            runCatching { File(task.finalFilePath).delete() }
        }

        tasks.remove(task)
        TurboDownloadService.cancelCompletedNotification(appContext, task.id)
        persistAndEmit()
        return DeleteResult.Deleted
    }

    fun pauseAllForAppExit() {
        pinnedPausedNotifTaskId = null
        reappearJob?.cancel()
        for (task in tasks) {
            if (task.status == DownloadStatus.DOWNLOADING ||
                task.status == DownloadStatus.CONNECTING ||
                task.status == DownloadStatus.WAITING_NETWORK
            ) {
                manualPauseIds.add(task.id)
                bumpRunToken(task.id)
                abortConnectionsAsync(task.id)
                activeJobs.remove(task.id)?.cancel()
                syncDownloadedBytesFromChunks(task)
                task.status = DownloadStatus.PAUSED
                task.speedBytesPerSec = 0L
                task.etaSeconds = -1L
            }
        }
        monitorJob?.cancel()
        monitorJob = null
        store.saveAll(tasks)
        emitSnapshot()
    }

    private fun deletePendingMediaStoreUriSafely(uriStr: String) {
        if (uriStr.isBlank()) return
        runCatching {
            appContext.contentResolver.delete(Uri.parse(uriStr), null, null)
        }
    }

    private fun deletePartFileSafely(path: String) {
        if (path.isBlank()) return
        try {
            val f = File(path)
            if (f.exists()) f.delete()
        } catch (_: Exception) {
        }
    }

    private fun bumpRunToken(taskId: String): Long {
        return taskRunTokens.computeIfAbsent(taskId) { AtomicLong(0L) }.incrementAndGet()
    }

    private fun isCurrentRun(taskId: String, token: Long): Boolean {
        return !cancelledIds.contains(taskId) && taskRunTokens[taskId]?.get() == token
    }

    private fun registerConnection(taskId: String, conn: HttpURLConnection) {
        activeConnections.computeIfAbsent(taskId) { CopyOnWriteArrayList() }.add(conn)
    }

    private fun unregisterConnection(taskId: String, conn: HttpURLConnection) {
        activeConnections[taskId]?.remove(conn)
    }

    private fun abortConnectionsAsync(taskId: String) {
        val list = activeConnections.remove(taskId) ?: return
        val snapshot = list.toList()
        list.clear()
        scope.launch {
            for (c in snapshot) {
                runCatching { c.disconnect() }
            }
        }
    }

    private fun syncDownloadedBytesFromChunks(task: DownloadTask) {
        synchronized(task.chunks) {
            if (task.chunks.isNotEmpty()) {
                task.downloadedBytes = task.chunks.sumOf { it.downloadedBytes }
            }
        }
    }

    private fun hasEnoughStorage(requiredBytes: Long): Boolean {
        if (requiredBytes <= 0L) return true
        return try {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                ?: appContext.filesDir
            val stat = StatFs(dir.absolutePath)
            stat.availableBytes > (requiredBytes + 50L * 1024L * 1024L)
        } catch (_: Exception) {
            true
        }
    }

    /**
     * Zero-Copy Direct MediaStore Allocation (Android 10+):
     * Creates Download/ZeroBrowser/<fileName> upfront with IS_PENDING=1 so all 16 threads write directly
     * into the final file! When 100% done, simply flips IS_PENDING=0 in < 100ms — ZERO 3GB copy lag!
     */
    private fun ensureDirectPendingMediaStoreUri(task: DownloadTask): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null

        // Reuse existing pending URI on pause/resume
        if (task.pendingContentUri.isNotBlank()) {
            val existingUri = Uri.parse(task.pendingContentUri)
            val valid = try {
                appContext.contentResolver.openFileDescriptor(existingUri, "rw")?.use { true } ?: false
            } catch (_: Exception) {
                false
            }
            if (valid) return existingUri
            // Pending URI disappeared -> reset progress cleanly
            task.pendingContentUri = ""
            task.downloadedBytes = 0L
            synchronized(task.chunks) { task.chunks.clear() }
        }

        return try {
            val resolver = appContext.contentResolver
            val nowSec = System.currentTimeMillis() / 1000L
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, task.fileName)
                put(MediaStore.Downloads.MIME_TYPE, task.mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ZeroBrowser")
                put(MediaStore.Downloads.DATE_ADDED, nowSec)
                put(MediaStore.Downloads.DATE_MODIFIED, nowSec)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            // Verify rw FileDescriptor works on this device
            resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                if (task.totalBytes > 0L) {
                    runCatching { Os.ftruncate(pfd.fileDescriptor, task.totalBytes) }
                }
            } ?: run {
                runCatching { resolver.delete(uri, null, null) }
                return null
            }
            task.pendingContentUri = uri.toString()
            uri
        } catch (_: Exception) {
            null
        }
    }

    private fun startTaskInternal(task: DownloadTask) {
        val runToken = bumpRunToken(task.id)
        abortConnectionsAsync(task.id)
        activeJobs.remove(task.id)?.cancel()
        ensureForegroundServiceRunning()
        ensureSpeedMonitorRunning()

        val job = scope.launch {
            try {
                if (!isNetworkAvailable) {
                    if (isCurrentRun(task.id, runToken)) {
                        task.status = DownloadStatus.WAITING_NETWORK
                        task.speedBytesPerSec = 0L
                        persistAndEmit()
                    }
                    return@launch
                }

                if (task.totalBytes <= 0L || task.chunks.isEmpty()) {
                    val probe = probeServer(task)
                    if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) return@launch

                    if (probe.expired) {
                        task.status = DownloadStatus.LINK_EXPIRED
                        task.errorMessage = "Download link expired"
                        persistAndEmit()
                        return@launch
                    }

                    if (probe.finalUrl.isNotBlank()) {
                        task.url = probe.finalUrl
                    }

                    if (!probe.resolvedFileName.isNullOrBlank()) {
                        val cleaned = sanitizeFileName(probe.resolvedFileName)
                        if (shouldReplaceFileName(task.fileName, cleaned)) {
                            task.fileName = ensureUniqueFileName(cleaned, ignoreTaskId = task.id)
                        }
                    }

                    task.mimeType = resolveAccurateMime(task.fileName, probe.contentType ?: task.mimeType)
                    task.totalBytes = probe.contentLength

                    if (!hasEnoughStorage(task.totalBytes)) {
                        task.status = DownloadStatus.FAILED
                        task.errorMessage = "Not enough free storage space"
                        persistAndEmit()
                        return@launch
                    }

                    task.supportsRange = probe.acceptsRanges && probe.contentLength > 512 * 1024L

                    if (task.supportsRange && task.chunks.isEmpty()) {
                        buildInitialChunks(task, task.mode.threads)
                    }
                }

                if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) return@launch

                // Prefer Zero-Copy Direct MediaStore Target on Android 10+!
                val directUri = ensureDirectPendingMediaStoreUri(task)
                if (directUri != null && task.supportsRange && task.chunks.isEmpty() && task.totalBytes > 0L) {
                    buildInitialChunks(task, task.mode.threads)
                }

                task.status = DownloadStatus.DOWNLOADING
                persistAndEmit()

                val partFile = File(task.partFilePath)
                if (directUri == null) {
                    partFile.parentFile?.mkdirs()
                }

                if (task.supportsRange && task.chunks.isNotEmpty()) {
                    if (directUri == null && (!partFile.exists() || partFile.length() < task.totalBytes)) {
                        RandomAccessFile(partFile, "rw").use { raf ->
                            raf.setLength(task.totalBytes)
                        }
                    }

                    val activeChunks = synchronized(task.chunks) { task.chunks.toList() }
                    val chunkJobs = activeChunks.map { chunk ->
                        async(Dispatchers.IO) {
                            downloadChunkWithRetry(task, chunk, directUri, partFile, runToken)
                        }
                    }
                    chunkJobs.awaitAll()
                } else {
                    downloadSingleStream(task, directUri, partFile, runToken)
                }

                if (!isActive || !isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) {
                    return@launch
                }

                task.status = DownloadStatus.SAVING
                task.speedBytesPerSec = 0L
                task.etaSeconds = 0L
                persistAndEmit()

                // Atomic 99% -> 100% cancel lock: prevents race if user taps Cancel during final publish millisecond
                val publishedCleanly = synchronized(task) {
                    if (cancelledIds.contains(task.id) || !isCurrentRun(task.id, runToken)) {
                        deletePendingMediaStoreUriSafely(task.pendingContentUri)
                        deletePartFileSafely(task.partFilePath)
                        false
                    } else {
                        if (directUri != null) {
                            // INSTANT ZERO-COPY PUBLISH (< 100ms even for 4GB movies!)
                            publishPendingMediaStoreUri(task, directUri)
                        } else {
                            exportCompletedFileFallback(task, partFile)
                        }
                        if (cancelledIds.contains(task.id)) {
                            deletePendingMediaStoreUriSafely(task.finalContentUri)
                            deletePartFileSafely(task.finalFilePath)
                            false
                        } else {
                            task.status = DownloadStatus.COMPLETED
                            task.speedBytesPerSec = 0L
                            task.etaSeconds = 0L
                            if (task.totalBytes > 0L) {
                                task.downloadedBytes = task.totalBytes
                            }
                            true
                        }
                    }
                }

                if (!publishedCleanly) return@launch

                val shouldNotify = !task.completionNotified
                task.completionNotified = true
                persistAndEmit()
                if (shouldNotify) {
                    TurboDownloadService.postCompletedNotification(appContext, task.toSnapshot())
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: LinkExpiredException) {
                if (isCurrentRun(task.id, runToken)) {
                    task.status = DownloadStatus.LINK_EXPIRED
                    task.speedBytesPerSec = 0L
                    task.errorMessage = "Link expired (re-download from site)"
                    persistAndEmit()
                }
            } catch (e: IOException) {
                if (isCurrentRun(task.id, runToken) && !manualPauseIds.contains(task.id)) {
                    syncDownloadedBytesFromChunks(task)
                    task.speedBytesPerSec = 0L
                    task.etaSeconds = -1L
                    if (!isNetworkAvailable) {
                        task.status = DownloadStatus.WAITING_NETWORK
                        task.errorMessage = "Waiting for network..."
                    } else {
                        task.status = DownloadStatus.PAUSED
                        task.errorMessage = "Paused • Tap play to resume"
                    }
                    persistAndEmit()
                }
            } catch (e: Exception) {
                if (isCurrentRun(task.id, runToken) && !manualPauseIds.contains(task.id)) {
                    syncDownloadedBytesFromChunks(task)
                    task.speedBytesPerSec = 0L
                    task.etaSeconds = -1L
                    task.status = DownloadStatus.FAILED
                    task.errorMessage = e.message ?: "Download failed"
                    persistAndEmit()
                }
            } finally {
                if (cancelledIds.contains(task.id)) {
                    deletePendingMediaStoreUriSafely(task.pendingContentUri)
                    deletePartFileSafely(task.partFilePath)
                }
                if (taskRunTokens[task.id]?.get() == runToken) {
                    activeJobs.remove(task.id)
                }
            }
        }
        activeJobs[task.id] = job
    }

    private fun publishPendingMediaStoreUri(task: DownloadTask, uri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
                put(MediaStore.Downloads.MIME_TYPE, task.mimeType)
                put(MediaStore.Downloads.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
            }
            resolver.update(uri, values, null, null)
            task.finalContentUri = uri.toString()
            task.pendingContentUri = ""

            val realPath = queryRealPathFromUri(uri)
            if (!realPath.isNullOrBlank()) {
                task.finalFilePath = realPath
                MediaScannerConnection.scanFile(
                    appContext,
                    arrayOf(realPath),
                    arrayOf(task.mimeType),
                    null
                )
            }
        }
        deletePartFileSafely(task.partFilePath)
    }

    private data class ProbeResult(
        val contentLength: Long,
        val acceptsRanges: Boolean,
        val finalUrl: String = "",
        val resolvedFileName: String? = null,
        val contentType: String? = null,
        val expired: Boolean = false
    )

    private class LinkExpiredException : IOException("Link expired")

    private fun probeServer(task: DownloadTask): ProbeResult {
        var conn: HttpURLConnection? = null
        try {
            conn = openConnectionFollowRedirects(task, rangeHeader = "bytes=0-0")
            val code = conn.responseCode
            val finalUrl = conn.url?.toString().orEmpty()
            val cd = conn.getHeaderField("Content-Disposition")
            val ct = conn.contentType?.substringBefore(';')?.trim()
            val headerName = parseContentDispositionFileName(cd)
                ?: parseUrlPathFileName(finalUrl)

            if (code == 403 || code == 410) {
                return ProbeResult(-1L, false, finalUrl, headerName, ct, expired = true)
            }
            if (code == 206) {
                val contentRange = conn.getHeaderField("Content-Range")
                val total = contentRange?.substringAfterLast("/")?.trim()?.toLongOrNull() ?: -1L
                val finalName = headerName?.let { ensureExtensionIfMissing(it, ct) }
                return ProbeResult(total, total > 0L, finalUrl, finalName, ct)
            }
            val length = conn.contentLengthLong
            val acceptRanges = conn.getHeaderField("Accept-Ranges")?.equals("bytes", ignoreCase = true) == true
            val finalName = headerName?.let { ensureExtensionIfMissing(it, ct) }
            return ProbeResult(length, acceptRanges && length > 0L, finalUrl, finalName, ct)
        } finally {
            conn?.let {
                unregisterConnection(task.id, it)
                runCatching { it.disconnect() }
            }
        }
    }

    private fun buildInitialChunks(task: DownloadTask, requestedThreads: Int) {
        val total = task.totalBytes
        val count = requestedThreads.coerceIn(1, 16)
        val chunkSize = total / count
        val list = mutableListOf<ChunkState>()
        var start = 0L
        for (i in 0 until count) {
            val end = if (i == count - 1) total - 1L else (start + chunkSize - 1L)
            list.add(ChunkState(index = i, startByte = start, endByte = end, currentByte = start))
            start = end + 1L
        }
        synchronized(task.chunks) {
            task.chunks.clear()
            task.chunks.addAll(list)
        }
    }

    private fun rebalanceChunksForMode(task: DownloadTask, mode: DownloadMode) {
        synchronized(task.chunks) {
            val targetCount = mode.threads.coerceIn(1, 16)
            if (task.chunks.size >= targetCount) return
            while (task.chunks.size < targetCount) {
                val largest = task.chunks.maxByOrNull { it.endByte - it.currentByte } ?: break
                val remaining = largest.endByte - largest.currentByte
                if (remaining < 256 * 1024L) break
                val mid = largest.currentByte + (remaining / 2L)
                val oldEnd = largest.endByte
                val idx = task.chunks.indexOf(largest)
                task.chunks[idx] = ChunkState(largest.index, largest.startByte, mid, largest.currentByte)
                task.chunks.add(
                    ChunkState(
                        index = task.chunks.size,
                        startByte = mid + 1L,
                        endByte = oldEnd,
                        currentByte = mid + 1L
                    )
                )
            }
        }
    }

    private suspend fun downloadChunkWithRetry(
        task: DownloadTask,
        chunk: ChunkState,
        directUri: Uri?,
        partFile: File,
        runToken: Long
    ) {
        var attempts = 0
        while (chunk.currentByte <= chunk.endByte) {
            if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) {
                throw CancellationException("Paused by user")
            }
            try {
                downloadChunkOnce(task, chunk, directUri, partFile, runToken)
                return
            } catch (e: LinkExpiredException) {
                throw e
            } catch (ce: CancellationException) {
                throw ce
            } catch (io: IOException) {
                if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) {
                    throw CancellationException("Aborted")
                }
                attempts++
                if (!isNetworkAvailable || attempts >= 3) {
                    throw io
                }
                delay(650L * attempts)
            }
        }
    }

    private fun downloadChunkOnce(
        task: DownloadTask,
        chunk: ChunkState,
        directUri: Uri?,
        partFile: File,
        runToken: Long
    ) {
        if (chunk.currentByte > chunk.endByte) return
        var conn: HttpURLConnection? = null
        try {
            val range = "bytes=${chunk.currentByte}-${chunk.endByte}"
            conn = openConnectionFollowRedirects(task, rangeHeader = range)
            val code = conn.responseCode
            if (code == 403 || code == 410) throw LinkExpiredException()
            if (code != 206 && code != 200) {
                throw IOException("HTTP $code")
            }

            conn.inputStream.use { input ->
                if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) {
                    throw CancellationException("Paused")
                }
                val buffer = ByteArray(64 * 1024)

                if (directUri != null) {
                    // Direct Zero-Copy positional write (pwrite) into MediaStore Download/ZeroBrowser file!
                    appContext.contentResolver.openFileDescriptor(directUri, "rw")?.use { pfd ->
                        FileOutputStream(pfd.fileDescriptor).channel.use { channel ->
                            while (chunk.currentByte <= chunk.endByte) {
                                if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) {
                                    throw CancellationException("Paused")
                                }
                                val read = input.read(buffer)
                                if (read == -1) break
                                val maxAllowed = (chunk.endByte - chunk.currentByte + 1L).coerceAtMost(read.toLong()).toInt()
                                if (maxAllowed <= 0) break
                                val bb = ByteBuffer.wrap(buffer, 0, maxAllowed)
                                var pos = chunk.currentByte
                                while (bb.hasRemaining()) {
                                    val written = channel.write(bb, pos)
                                    if (written <= 0) throw IOException("Short write")
                                    pos += written
                                }
                                chunk.currentByte += maxAllowed
                                task.downloadedBytesAtomic.addAndGet(maxAllowed.toLong())
                            }
                        }
                    } ?: throw IOException("Could not open pending file")
                } else {
                    RandomAccessFile(partFile, "rw").use { raf ->
                        raf.seek(chunk.currentByte)
                        while (chunk.currentByte <= chunk.endByte) {
                            if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) {
                                throw CancellationException("Paused")
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            val maxAllowed = (chunk.endByte - chunk.currentByte + 1L).coerceAtMost(read.toLong()).toInt()
                            if (maxAllowed <= 0) break
                            raf.write(buffer, 0, maxAllowed)
                            chunk.currentByte += maxAllowed
                            task.downloadedBytesAtomic.addAndGet(maxAllowed.toLong())
                        }
                    }
                }
            }
        } finally {
            conn?.let {
                unregisterConnection(task.id, it)
                runCatching { it.disconnect() }
            }
        }
    }

    private fun downloadSingleStream(task: DownloadTask, directUri: Uri?, partFile: File, runToken: Long) {
        var conn: HttpURLConnection? = null
        try {
            val existing = if (directUri != null) {
                task.downloadedBytes.coerceAtLeast(0L)
            } else {
                if (partFile.exists()) partFile.length() else 0L
            }
            val rangeHeader = if (existing > 0L && task.supportsRange) "bytes=$existing-" else null
            conn = openConnectionFollowRedirects(task, rangeHeader = rangeHeader)
            val code = conn.responseCode
            if (code == 403 || code == 410) throw LinkExpiredException()
            if (code !in 200..299) throw IOException("HTTP $code")

            val append = (code == 206 && existing > 0L)
            var writePos = if (append) existing else 0L
            if (!append) {
                task.downloadedBytes = 0L
                val len = conn.contentLengthLong
                if (len > 0L) task.totalBytes = len
            } else {
                task.downloadedBytes = existing
            }

            conn.inputStream.use { input ->
                if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) {
                    throw CancellationException("Paused")
                }
                val buffer = ByteArray(64 * 1024)
                if (directUri != null) {
                    appContext.contentResolver.openFileDescriptor(directUri, "rw")?.use { pfd ->
                        if (!append) {
                            runCatching { Os.ftruncate(pfd.fileDescriptor, 0L) }
                        }
                        FileOutputStream(pfd.fileDescriptor).channel.use { channel ->
                            while (true) {
                                if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) {
                                    throw CancellationException("Paused")
                                }
                                val read = input.read(buffer)
                                if (read == -1) break
                                val bb = ByteBuffer.wrap(buffer, 0, read)
                                while (bb.hasRemaining()) {
                                    val written = channel.write(bb, writePos)
                                    if (written <= 0) throw IOException("Short write")
                                    writePos += written
                                }
                                task.downloadedBytesAtomic.addAndGet(read.toLong())
                            }
                        }
                    } ?: throw IOException("Could not open pending file")
                } else {
                    FileOutputStream(partFile, append).use { output ->
                        while (true) {
                            if (!isCurrentRun(task.id, runToken) || manualPauseIds.contains(task.id)) {
                                throw CancellationException("Paused")
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            task.downloadedBytesAtomic.addAndGet(read.toLong())
                        }
                    }
                }
            }
        } finally {
            conn?.let {
                unregisterConnection(task.id, it)
                runCatching { it.disconnect() }
            }
        }
    }

    private fun openConnectionFollowRedirects(task: DownloadTask, rangeHeader: String?): HttpURLConnection {
        var currentUrl = task.url
        for (redirectCount in 0 until 8) {
            val urlObj = URL(currentUrl)
            val conn = (urlObj.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 20000
                instanceFollowRedirects = false
                requestMethod = "GET"
                if (task.userAgent.isNotBlank()) {
                    setRequestProperty("User-Agent", task.userAgent)
                }
                if (task.cookies.isNotBlank()) {
                    setRequestProperty("Cookie", task.cookies)
                }
                if (task.referer.isNotBlank()) {
                    setRequestProperty("Referer", task.referer)
                }
                if (rangeHeader != null) {
                    setRequestProperty("Range", rangeHeader)
                }
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("Connection", "keep-alive")
            }

            registerConnection(task.id, conn)
            conn.connect()
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                unregisterConnection(task.id, conn)
                runCatching { conn.disconnect() }
                if (loc.isNullOrBlank()) throw IOException("Empty redirect location")
                currentUrl = URL(urlObj, loc).toString()
                continue
            }
            return conn
        }
        throw IOException("Too many redirects")
    }

    private fun exportCompletedFileFallback(task: DownloadTask, partFile: File) {
        val accurateMime = resolveAccurateMime(task.fileName, task.mimeType)
        task.mimeType = accurateMime

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val nowSec = System.currentTimeMillis() / 1000L
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, task.fileName)
                put(MediaStore.Downloads.MIME_TYPE, accurateMime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ZeroBrowser")
                put(MediaStore.Downloads.DATE_ADDED, nowSec)
                put(MediaStore.Downloads.DATE_MODIFIED, nowSec)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(partFile).use { input ->
                        input.copyTo(out, 64 * 1024)
                    }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                values.put(MediaStore.Downloads.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
                resolver.update(uri, values, null, null)
                task.finalContentUri = uri.toString()

                val realPath = queryRealPathFromUri(uri)
                if (!realPath.isNullOrBlank()) {
                    task.finalFilePath = realPath
                    MediaScannerConnection.scanFile(
                        appContext,
                        arrayOf(realPath),
                        arrayOf(accurateMime),
                        null
                    )
                }
                deletePartFileSafely(partFile.absolutePath)
                return
            }
        }

        val legacyDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "ZeroBrowser"
        )
        val targetDir = if (legacyDir.exists() || legacyDir.mkdirs()) {
            legacyDir
        } else {
            File(appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "ZeroBrowser").apply { mkdirs() }
        }
        val dest = File(targetDir, task.fileName)
        FileInputStream(partFile).use { input ->
            FileOutputStream(dest).use { out ->
                input.copyTo(out, 64 * 1024)
            }
        }
        task.finalFilePath = dest.absolutePath
        MediaScannerConnection.scanFile(
            appContext,
            arrayOf(dest.absolutePath),
            arrayOf(accurateMime),
            null
        )
        deletePartFileSafely(partFile.absolutePath)
    }

    private fun queryRealPathFromUri(uri: Uri): String? {
        return try {
            appContext.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATA),
                null,
                null,
                null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                    if (idx >= 0) c.getString(idx) else null
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureSpeedMonitorRunning() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            val prevBytes = HashMap<String, Long>()
            var tickCount = 0
            while (isActive) {
                delay(1000L)
                var anyActive = false
                for (task in tasks) {
                    if (task.status == DownloadStatus.DOWNLOADING) {
                        anyActive = true
                        val currentBytes = task.downloadedBytes
                        val last = prevBytes[task.id] ?: currentBytes
                        val delta = (currentBytes - last).coerceAtLeast(0L)
                        prevBytes[task.id] = currentBytes

                        task.speedBytesPerSec = delta
                        synchronized(task.speedHistory) {
                            if (task.speedHistory.size >= 30) {
                                task.speedHistory.removeFirst()
                            }
                            task.speedHistory.addLast(delta)
                        }
                        task.etaSeconds = if (delta > 0L && task.totalBytes > currentBytes) {
                            (task.totalBytes - currentBytes) / delta
                        } else {
                            -1L
                        }
                    } else if (task.status == DownloadStatus.CONNECTING ||
                        task.status == DownloadStatus.WAITING_NETWORK ||
                        task.status == DownloadStatus.SAVING
                    ) {
                        anyActive = true
                        prevBytes[task.id] = task.downloadedBytes
                    } else {
                        prevBytes.remove(task.id)
                    }
                }

                tickCount++
                if (anyActive && tickCount % 2 == 0) {
                    store.saveAll(tasks)
                }

                emitSnapshot()

                if (!anyActive) {
                    store.saveAll(tasks)
                    break
                }
            }
        }
    }

    private fun registerNetworkMonitor() {
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = cm.activeNetwork
            val caps = if (active != null) cm.getNetworkCapabilities(active) else null
            isNetworkAvailable = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    isNetworkAvailable = true
                    scope.launch {
                        delay(800L)
                        for (task in tasks) {
                            if (task.status == DownloadStatus.WAITING_NETWORK && !manualPauseIds.contains(task.id)) {
                                task.status = DownloadStatus.CONNECTING
                                task.errorMessage = ""
                                startTaskInternal(task)
                            }
                        }
                        emitSnapshot()
                    }
                }

                override fun onLost(network: Network) {
                    isNetworkAvailable = false
                    for (task in tasks) {
                        if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.CONNECTING) {
                            bumpRunToken(task.id)
                            abortConnectionsAsync(task.id)
                            activeJobs.remove(task.id)?.cancel()
                            syncDownloadedBytesFromChunks(task)
                            task.status = DownloadStatus.WAITING_NETWORK
                            task.speedBytesPerSec = 0L
                            task.etaSeconds = -1L
                            task.errorMessage = "Waiting for network..."
                        }
                    }
                    persistAndEmit()
                }
            })
        } catch (_: Exception) {
        }
    }

    private fun ensureForegroundServiceRunning() {
        try {
            val intent = Intent(appContext, TurboDownloadService::class.java)
            ContextCompat.startForegroundService(appContext, intent)
        } catch (_: Exception) {
        }
    }

    private fun persistAndEmit() {
        store.saveAll(tasks)
        emitSnapshot()
    }

    private fun emitSnapshot() {
        val snap = tasks.map { it.toSnapshot() }
        _uiStateFlow.value = DownloadUiState(stateVersion.incrementAndGet(), snap)
    }

    private fun parseContentDispositionFileName(cd: String?): String? {
        if (cd.isNullOrBlank()) return null

        val starMatch = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)?''([^;\r\n]+)""", RegexOption.IGNORE_CASE)
            .find(cd)
        if (starMatch != null) {
            val encoded = starMatch.groupValues[1].trim().trim('"')
            val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
            if (decoded.isNotBlank()) return decoded
        }

        val quotedMatch = Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(cd)
        if (quotedMatch != null) {
            val raw = quotedMatch.groupValues[1].trim()
            val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            if (decoded.isNotBlank()) return decoded
        }

        val plainMatch = Regex("""filename\s*=\s*([^;\r\n]+)""", RegexOption.IGNORE_CASE).find(cd)
        if (plainMatch != null) {
            val raw = plainMatch.groupValues[1].trim().trim('"')
            val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            if (decoded.isNotBlank()) return decoded
        }

        return null
    }

    private fun parseUrlPathFileName(url: String): String? {
        if (url.isBlank()) return null
        return try {
            val uri = Uri.parse(url)
            val lastSeg = uri.lastPathSegment ?: return null
            val decoded = runCatching { URLDecoder.decode(lastSeg, "UTF-8") }.getOrDefault(lastSeg).trim()
            if (decoded.isBlank() || decoded.equals("download", ignoreCase = true) || !decoded.contains('.')) {
                null
            } else {
                decoded
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun ensureExtensionIfMissing(name: String, mimeType: String?): String {
        if (name.contains('.') && name.substringAfterLast('.').length in 1..6) return name
        val cleanMime = mimeType?.substringBefore(';')?.trim()
        val ext = if (!cleanMime.isNullOrBlank()) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(cleanMime)
        } else null
        return if (!ext.isNullOrBlank()) "$name.$ext" else name
    }

    private fun shouldReplaceFileName(oldName: String, newName: String): Boolean {
        if (newName.isBlank() || newName == oldName) return false
        val oldStem = oldName.substringBeforeLast('.')
        val newStem = newName.substringBeforeLast('.')
        if (oldName == "download.bin" || oldName.startsWith("downloadfile")) return true
        return newStem.length > oldStem.length && newName.contains('.')
    }

    private fun existsInPublicDownloads(fileName: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return try {
                val projection = arrayOf(MediaStore.Downloads._ID)
                val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.IS_PENDING} = 0"
                appContext.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    arrayOf(fileName),
                    null
                )?.use { cursor ->
                    cursor.count > 0
                } ?: false
            } catch (_: Exception) {
                false
            }
        }
        val legacyFile = File(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ZeroBrowser"),
            fileName
        )
        return legacyFile.exists()
    }

    private fun sanitizeFileName(raw: String): String {
        val illegal = charArrayOf('\\', '/', ':', '*', '?', '"', '<', '>', '|')
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                append(if (ch in illegal) '_' else ch)
            }
        }.trim().take(120)
        return cleaned.ifBlank { "download.bin" }
    }

    private fun ensureUniqueFileName(baseName: String, ignoreTaskId: String? = null): String {
        val existingNames = tasks.filter { it.id != ignoreTaskId }.map { it.fileName.lowercase() }.toSet()
        if (baseName.lowercase() !in existingNames && !existsInPublicDownloads(baseName)) {
            return baseName
        }
        val dot = baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""
        var i = 1
        while (true) {
            val candidate = "$stem ($i)$ext"
            if (candidate.lowercase() !in existingNames && !existsInPublicDownloads(candidate)) {
                return candidate
            }
            i++
        }
    }

    fun resolveAccurateMime(fileName: String, rawMime: String?): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val extMime = when (ext) {
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "3gp" -> "video/3gpp"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "ts" -> "video/mp2t"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            "apk" -> "application/vnd.android.package-archive"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        }
        if (!extMime.isNullOrBlank()) return extMime
        val cleaned = rawMime?.substringBefore(';')?.trim()
        return if (!cleaned.isNullOrBlank()) cleaned else "application/octet-stream"
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format("%.2f GB", bytes / gb)
            bytes >= mb -> String.format("%.1f MB", bytes / mb)
            bytes >= kb -> String.format("%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatEta(seconds: Long): String {
        if (seconds < 0L) return ""
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return when {
            h > 0 -> "${h}h ${m}m left"
            m > 0 -> "${m}m ${s}s left"
            else -> "${s}s left"
        }
    }
}
