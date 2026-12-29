package com.zero.browser.download

import android.content.Context
import com.zero.browser.model.ChunkState
import com.zero.browser.model.DownloadMode
import com.zero.browser.model.DownloadStatus
import com.zero.browser.model.DownloadTask
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class DownloadStore(context: Context) {

    private val stateFile = File(context.filesDir, "downloads_state.json")
    private val tempFile = File(context.filesDir, "downloads_state.json.tmp")
    private val ioLock = Any()

    fun saveAll(tasks: List<DownloadTask>) {
        synchronized(ioLock) {
            try {
                val arr = JSONArray()
                for (t in tasks) {
                    val obj = JSONObject().apply {
                        put("id", t.id)
                        put("url", t.url)
                        put("fileName", t.fileName)
                        put("mimeType", t.mimeType)
                        put("userAgent", t.userAgent)
                        put("cookies", t.cookies)
                        put("referer", t.referer)
                        put("partFilePath", t.partFilePath)
                        put("pendingContentUri", t.pendingContentUri)
                        put("finalContentUri", t.finalContentUri)
                        put("finalFilePath", t.finalFilePath)
                        put("totalBytes", t.totalBytes)
                        put("downloadedBytes", t.downloadedBytes)
                        put("status", t.status.name)
                        put("supportsRange", t.supportsRange)
                        put("mode", t.mode.name)
                        put("errorMessage", t.errorMessage)
                        put("completionNotified", t.completionNotified)
                        put("createdAt", t.createdAt)

                        val chunksArr = JSONArray()
                        synchronized(t.chunks) {
                            for (c in t.chunks) {
                                chunksArr.put(JSONObject().apply {
                                    put("i", c.index)
                                    put("s", c.startByte)
                                    put("e", c.endByte)
                                    put("c", c.currentByte)
                                })
                            }
                        }
                        put("chunks", chunksArr)
                    }
                    arr.put(obj)
                }

                tempFile.writeText(arr.toString())
                if (stateFile.exists()) {
                    stateFile.delete()
                }
                tempFile.renameTo(stateFile)
            } catch (_: Exception) {
            }
        }
    }

    fun loadAndRecover(): MutableList<DownloadTask> {
        synchronized(ioLock) {
            val result = mutableListOf<DownloadTask>()
            val source = when {
                stateFile.exists() -> stateFile
                tempFile.exists() -> tempFile
                else -> return result
            }

            try {
                val arr = JSONArray(source.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val rawStatus = o.optString("status", DownloadStatus.PAUSED.name)
                    var status = runCatching { DownloadStatus.valueOf(rawStatus) }
                        .getOrDefault(DownloadStatus.PAUSED)

                    if (status == DownloadStatus.DOWNLOADING ||
                        status == DownloadStatus.CONNECTING ||
                        status == DownloadStatus.WAITING_NETWORK ||
                        status == DownloadStatus.SAVING
                    ) {
                        status = DownloadStatus.PAUSED
                    }

                    val chunks = mutableListOf<ChunkState>()
                    val chunksArr = o.optJSONArray("chunks")
                    if (chunksArr != null) {
                        for (j in 0 until chunksArr.length()) {
                            val co = chunksArr.getJSONObject(j)
                            chunks.add(
                                ChunkState(
                                    index = co.optInt("i", j),
                                    startByte = co.optLong("s", 0L),
                                    endByte = co.optLong("e", 0L),
                                    currentByte = co.optLong("c", 0L)
                                )
                            )
                        }
                    }

                    val partPath = o.optString("partFilePath", "")
                    val pendingUri = o.optString("pendingContentUri", "")
                    var downloaded = o.optLong("downloadedBytes", 0L)

                    if (status != DownloadStatus.COMPLETED && pendingUri.isBlank() && partPath.isNotEmpty()) {
                        val pf = File(partPath)
                        if (!pf.exists()) {
                            downloaded = 0L
                            chunks.clear()
                        } else if (chunks.isNotEmpty()) {
                            downloaded = chunks.sumOf { it.downloadedBytes }
                        }
                    } else if (status != DownloadStatus.COMPLETED && chunks.isNotEmpty()) {
                        downloaded = chunks.sumOf { it.downloadedBytes }
                    }

                    val isDone = (status == DownloadStatus.COMPLETED)
                    result.add(
                        DownloadTask(
                            id = o.optString("id"),
                            url = o.optString("url"),
                            fileName = o.optString("fileName", "download.bin"),
                            mimeType = o.optString("mimeType", "application/octet-stream"),
                            userAgent = o.optString("userAgent", ""),
                            cookies = o.optString("cookies", ""),
                            referer = o.optString("referer", ""),
                            partFilePath = partPath,
                            pendingContentUri = pendingUri,
                            finalContentUri = o.optString("finalContentUri", ""),
                            finalFilePath = o.optString("finalFilePath", ""),
                            totalBytes = o.optLong("totalBytes", -1L),
                            initialDownloadedBytes = downloaded,
                            status = status,
                            supportsRange = o.optBoolean("supportsRange", false),
                            mode = DownloadMode.fromName(o.optString("mode")),
                            chunks = chunks,
                            errorMessage = o.optString("errorMessage", ""),
                            completionNotified = o.optBoolean("completionNotified", isDone),
                            createdAt = o.optLong("createdAt", System.currentTimeMillis())
                        )
                    )
                }
            } catch (_: Exception) {
            }
            return result
        }
    }
}
