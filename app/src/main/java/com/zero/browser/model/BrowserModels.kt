package com.zero.browser.model

import android.graphics.Bitmap
import android.webkit.WebView
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class DownloadMode(val threads: Int, val label: String) {
    NORMAL(2, "Normal (2 threads)"),
    FAST(8, "Fast (8 threads)"),
    MAX(16, "Max (16 threads)");

    companion object {
        fun fromName(name: String?): DownloadMode {
            return entries.firstOrNull { it.name == name } ?: NORMAL
        }
    }
}

enum class DownloadStatus {
    CONNECTING,
    DOWNLOADING,
    SAVING,
    PAUSED,
    WAITING_NETWORK,
    COMPLETED,
    FAILED,
    LINK_EXPIRED
}

data class ChunkState(
    val index: Int,
    val startByte: Long,
    val endByte: Long,
    @Volatile var currentByte: Long
) {
    val totalBytes: Long get() = if (endByte >= startByte) (endByte - startByte + 1L) else 0L
    val downloadedBytes: Long get() = (currentByte - startByte).coerceAtLeast(0L)
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

class DownloadTask(
    val id: String,
    @Volatile var url: String,
    @Volatile var fileName: String,
    @Volatile var mimeType: String,
    val userAgent: String,
    val cookies: String,
    val referer: String,
    val partFilePath: String,
    @Volatile var pendingContentUri: String = "",
    @Volatile var finalContentUri: String = "",
    @Volatile var finalFilePath: String = "",
    @Volatile var totalBytes: Long = -1L,
    initialDownloadedBytes: Long = 0L,
    @Volatile var speedBytesPerSec: Long = 0L,
    @Volatile var etaSeconds: Long = -1L,
    @Volatile var status: DownloadStatus = DownloadStatus.CONNECTING,
    @Volatile var supportsRange: Boolean = false,
    @Volatile var mode: DownloadMode = DownloadMode.NORMAL,
    val chunks: MutableList<ChunkState> = mutableListOf(),
    val speedHistory: ArrayDeque<Long> = ArrayDeque(32),
    @Volatile var errorMessage: String = "",
    @Volatile var completionNotified: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
) {
    val downloadedBytesAtomic = AtomicLong(initialDownloadedBytes)

    var downloadedBytes: Long
        get() = downloadedBytesAtomic.get()
        set(value) = downloadedBytesAtomic.set(value)

    fun toSnapshot(): DownloadTaskSnapshot {
        val dl = downloadedBytesAtomic.get()
        val tot = totalBytes
        val permille = if (tot > 0L) ((dl * 1000L) / tot).toInt().coerceIn(0, 1000) else 0
        val chunkFractions = synchronized(chunks) {
            if (chunks.isNotEmpty()) chunks.map { it.fraction } else listOf(permille / 1000f)
        }
        val threadCount = synchronized(chunks) {
            if (chunks.isNotEmpty()) chunks.size else 1
        }
        val historyCopy = synchronized(speedHistory) {
            speedHistory.toList()
        }
        return DownloadTaskSnapshot(
            id = id,
            url = url,
            fileName = fileName,
            mimeType = mimeType,
            finalContentUri = finalContentUri,
            finalFilePath = finalFilePath,
            totalBytes = tot,
            downloadedBytes = dl,
            speedBytesPerSec = speedBytesPerSec,
            etaSeconds = etaSeconds,
            status = status,
            supportsRange = supportsRange,
            mode = mode,
            activeThreadCount = threadCount,
            progressPermille = permille,
            chunkFractions = chunkFractions,
            speedHistory = historyCopy,
            errorMessage = errorMessage,
            completionNotified = completionNotified,
            createdAt = createdAt
        )
    }
}

data class DownloadTaskSnapshot(
    val id: String,
    val url: String,
    val fileName: String,
    val mimeType: String,
    val finalContentUri: String,
    val finalFilePath: String,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val etaSeconds: Long,
    val status: DownloadStatus,
    val supportsRange: Boolean,
    val mode: DownloadMode,
    val activeThreadCount: Int,
    val progressPermille: Int,
    val chunkFractions: List<Float>,
    val speedHistory: List<Long>,
    val errorMessage: String,
    val completionNotified: Boolean,
    val createdAt: Long
) {
    val isRunning: Boolean
        get() = status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.CONNECTING ||
            status == DownloadStatus.WAITING_NETWORK ||
            status == DownloadStatus.SAVING
}

data class DownloadUiState(
    val version: Long,
    val tasks: List<DownloadTaskSnapshot>
)

data class BrowserTab(
    val id: String,
    var url: String,
    var title: String = "New Tab",
    val isIncognito: Boolean = false,
    var desktopMode: Boolean = false,
    var pageZoomPercent: Int = 100,
    var isTranslated: Boolean = false,
    var isTranslating: Boolean = false,
    var detectedSourceLangCode: String? = null,
    var activeTranslatedLangCode: String? = null,
    var parentTabId: String? = null,
    var webView: WebView? = null,
    var thumbnail: Bitmap? = null,
    var isHibernated: Boolean = false,
    var lastActiveTime: Long = System.currentTimeMillis(),
    val blockedAdsCount: AtomicInteger = AtomicInteger(0),
    val urlBackStack: ArrayDeque<String> = ArrayDeque(),
    // Session-Only in-memory per-tab permissions (zero lag; resets automatically when tab closes or app clears)
    val allowedSitePermissions: MutableSet<String> = mutableSetOf(),
    val allowedGeoOrigins: MutableSet<String> = mutableSetOf()
)

data class HistoryEntry(
    val title: String,
    val url: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class BookmarkEntry(
    val title: String,
    val url: String,
    val createdAt: Long = System.currentTimeMillis()
)
