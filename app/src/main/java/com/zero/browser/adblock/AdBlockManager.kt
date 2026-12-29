package com.zero.browser.adblock

import android.content.Context
import com.zero.browser.prefs.BrowserPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object AdBlockManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var isUpdating = false

    private val FILTER_SOURCES = listOf(
        "https://small.oisd.nl/domainswild2",
        "https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt",
        "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext"
    )

    private fun cacheFile(context: Context): File {
        return File(context.applicationContext.filesDir, "adblock_domains_v1.txt")
    }

    fun loadCachedRulesAsync(context: Context) {
        scope.launch {
            val file = cacheFile(context)
            if (!file.exists()) return@launch
            try {
                val batch = ArrayList<String>(4096)
                file.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val d = line.trim()
                        if (d.isNotEmpty()) {
                            batch.add(d)
                            if (batch.size >= 4096) {
                                NativeAdBlocker.addDomains(batch.toTypedArray())
                                batch.clear()
                            }
                        }
                    }
                }
                if (batch.isNotEmpty()) {
                    NativeAdBlocker.addDomains(batch.toTypedArray())
                }
            } catch (_: Exception) {
            }
        }
    }

    fun ensureFiltersIfNeeded(context: Context) {
        val file = cacheFile(context)
        if (file.exists() && file.length() > 10_000L) return
        updateFiltersAsync(context, onDone = null)
    }

    fun updateFiltersAsync(
        context: Context,
        onDone: ((success: Boolean, totalRules: Int) -> Unit)?
    ) {
        if (isUpdating) return
        isUpdating = true
        val appCtx = context.applicationContext

        scope.launch {
            val collected = HashSet<String>(60_000)
            var downloadedAny = false

            for (sourceUrl in FILTER_SOURCES) {
                try {
                    val conn = (URL(sourceUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 12_000
                        readTimeout = 20_000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "ZeroBrowser/1.2")
                    }
                    if (conn.responseCode in 200..299) {
                        BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                            var line: String?
                            while (reader.readLine().also { line = it } != null) {
                                val domain = extractDomain(line!!)
                                if (domain != null) {
                                    collected.add(domain)
                                }
                                if (collected.size >= 85_000) break
                            }
                        }
                        if (collected.size > 2_000) {
                            downloadedAny = true
                        }
                    }
                    conn.disconnect()
                    if (collected.size >= 45_000) break
                } catch (_: Exception) {
                }
            }

            if (downloadedAny && collected.isNotEmpty()) {
                try {
                    val out = cacheFile(appCtx)
                    val tmp = File(appCtx.filesDir, "adblock_domains_v1.tmp")
                    tmp.bufferedWriter().use { bw ->
                        for (d in collected) {
                            bw.write(d)
                            bw.newLine()
                        }
                    }
                    if (out.exists()) out.delete()
                    tmp.renameTo(out)

                    val arr = collected.toList()
                    var idx = 0
                    while (idx < arr.size) {
                        val end = (idx + 4096).coerceAtMost(arr.size)
                        NativeAdBlocker.addDomains(arr.subList(idx, end).toTypedArray())
                        idx = end
                    }
                    BrowserPrefs(appCtx).adFilterLastUpdated = System.currentTimeMillis()
                } catch (_: Exception) {
                    downloadedAny = false
                }
            }

            isUpdating = false
            val total = NativeAdBlocker.ruleCount()
            if (onDone != null) {
                withContext(Dispatchers.Main) {
                    onDone(downloadedAny, total)
                }
            }
        }
    }

    private fun extractDomain(rawLine: String): String? {
        var s = rawLine.trim()
        if (s.isEmpty() || s.startsWith("#") || s.startsWith("!") || s.startsWith("@@")) return null

        if (s.startsWith("||")) {
            s = s.substring(2)
            val cut = s.indexOfAny(charArrayOf('^', '/', '$', '*'))
            if (cut > 0) s = s.substring(0, cut)
        } else if (s.startsWith("0.0.0.0 ") || s.startsWith("127.0.0.1 ")) {
            s = s.substringAfter(' ').trim().substringBefore('#').trim()
        } else if (s.startsWith("*.")) {
            s = s.substring(2)
        }

        s = s.lowercase()
        if (s.length < 4 || s.length > 120 || !s.contains('.') || s.contains(' ') || s.contains('/')) {
            return null
        }
        if (s == "localhost" || s == "localdomain") return null
        return s
    }

    const val COSMETIC_AD_HIDE_JS =
        "(function(){try{if(document.getElementById('zb-ad-css'))return;var st=document.createElement('style');st.id='zb-ad-css';st.textContent='ins.adsbygoogle,[id^=\"google_ads_iframe\"],[id^=\"div-gpt-ad\"],.adsbygoogle,.ad-banner,.ad-container,.sponsored-ad,iframe[src*=\"doubleclick\"],iframe[src*=\"googlesyndication\"],iframe[src*=\"exoclick\"],iframe[src*=\"adsterra\"]{display:none!important;visibility:hidden!important;height:0!important;max-height:0!important;overflow:hidden!important;}';(document.head||document.documentElement).appendChild(st);}catch(e){}})();"
}
