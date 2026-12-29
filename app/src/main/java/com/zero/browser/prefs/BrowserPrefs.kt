package com.zero.browser.prefs

import android.content.Context
import com.zero.browser.model.BookmarkEntry
import com.zero.browser.model.DownloadMode
import com.zero.browser.model.HistoryEntry
import org.json.JSONArray
import org.json.JSONObject

class BrowserPrefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Ad Blocker: Default OFF
    var adBlockEnabled: Boolean
        get() = sp.getBoolean(KEY_AD_BLOCK, false)
        set(value) = sp.edit().putBoolean(KEY_AD_BLOCK, value).apply()

    var adFilterLastUpdated: Long
        get() = sp.getLong(KEY_AD_FILTER_UPDATED, 0L)
        set(value) = sp.edit().putLong(KEY_AD_FILTER_UPDATED, value).apply()

    // Block Website Notifications: Default ON
    var blockSiteNotifications: Boolean
        get() = sp.getBoolean(KEY_BLOCK_SITE_NOTIF, true)
        set(value) = sp.edit().putBoolean(KEY_BLOCK_SITE_NOTIF, value).apply()

    // Download Foreground Notifications: Default ON
    var downloadNotifications: Boolean
        get() = sp.getBoolean(KEY_DOWNLOAD_NOTIF, true)
        set(value) = sp.edit().putBoolean(KEY_DOWNLOAD_NOTIF, value).apply()

    // Fullscreen Video Auto-Rotate: Default ON
    var fullscreenAutoRotate: Boolean
        get() = sp.getBoolean(KEY_FULLSCREEN_ROTATE, true)
        set(value) = sp.edit().putBoolean(KEY_FULLSCREEN_ROTATE, value).apply()

    // Open Native App Links (YouTube, Telegram, etc.): Default ON
    var openLinksInApps: Boolean
        get() = sp.getBoolean(KEY_OPEN_IN_APPS, true)
        set(value) = sp.edit().putBoolean(KEY_OPEN_IN_APPS, value).apply()

    // Ask Before Downloading Popup (Choose Speed Mode & Filename): Default ON
    var askBeforeDownload: Boolean
        get() = sp.getBoolean(KEY_ASK_BEFORE_DOWNLOAD, true)
        set(value) = sp.edit().putBoolean(KEY_ASK_BEFORE_DOWNLOAD, value).apply()

    // Download Speed Mode: Default NORMAL (2 threads)
    var downloadMode: DownloadMode
        get() = DownloadMode.fromName(sp.getString(KEY_DOWNLOAD_MODE, DownloadMode.NORMAL.name))
        set(value) = sp.edit().putString(KEY_DOWNLOAD_MODE, value.name).apply()

    // Theme: Default SYSTEM
    var themeMode: Int
        get() = sp.getInt(KEY_THEME, THEME_SYSTEM)
        set(value) = sp.edit().putInt(KEY_THEME, value).apply()

    // Preferred Page Translate Language: Default English ("en"), remembered permanently across restarts
    var translateTargetLang: String
        get() = sp.getString(KEY_TRANSLATE_LANG, "en") ?: "en"
        set(value) = sp.edit().putString(KEY_TRANSLATE_LANG, value).apply()

    var homeUrl: String
        get() = sp.getString(KEY_HOME_URL, DEFAULT_HOME_URL) ?: DEFAULT_HOME_URL
        set(value) = sp.edit().putString(KEY_HOME_URL, value).apply()

    // Per-site AdBlock pause list
    fun isAdBlockPausedForHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val set = sp.getStringSet(KEY_PAUSED_ADBLOCK_HOSTS, emptySet()) ?: emptySet()
        return set.contains(host.lowercase())
    }

    fun setAdBlockPausedForHost(host: String?, paused: Boolean) {
        if (host.isNullOrBlank()) return
        val current = HashSet(sp.getStringSet(KEY_PAUSED_ADBLOCK_HOSTS, emptySet()) ?: emptySet())
        if (paused) current.add(host.lowercase()) else current.remove(host.lowercase())
        sp.edit().putStringSet(KEY_PAUSED_ADBLOCK_HOSTS, current).apply()
    }

    data class SavedTab(val url: String, val title: String, val desktopMode: Boolean)

    fun saveSessionTabs(tabs: List<SavedTab>, activeIndex: Int) {
        val arr = JSONArray()
        for (t in tabs.take(25)) {
            arr.put(JSONObject().apply {
                put("url", t.url)
                put("title", t.title)
                put("desktop", t.desktopMode)
            })
        }
        sp.edit()
            .putString(KEY_SAVED_TABS, arr.toString())
            .putInt(KEY_SAVED_TAB_INDEX, activeIndex)
            .apply()
    }

    fun loadSessionTabs(): Pair<List<SavedTab>, Int> {
        val raw = sp.getString(KEY_SAVED_TABS, "[]") ?: "[]"
        val idx = sp.getInt(KEY_SAVED_TAB_INDEX, 0)
        val list = mutableListOf<SavedTab>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val url = o.optString("url", "")
                if (url.isNotBlank()) {
                    list.add(
                        SavedTab(
                            url = url,
                            title = o.optString("title", "New Tab"),
                            desktopMode = o.optBoolean("desktop", false)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return list to idx
    }

    fun hasAskedPermission(permission: String): Boolean {
        return sp.getBoolean("asked_$permission", false)
    }

    fun markPermissionAsked(permission: String) {
        sp.edit().putBoolean("asked_$permission", true).apply()
    }

    fun getLastVisitedForHost(host: String?): Long {
        if (host.isNullOrBlank()) return 0L
        val lower = host.lowercase().removePrefix("www.")
        return getHistory().firstOrNull { h ->
            val hHost = runCatching {
                android.net.Uri.parse(h.url).host?.lowercase()?.removePrefix("www.")
            }.getOrNull()
            hHost == lower
        }?.timestamp ?: 0L
    }


    fun getHistoryForHost(host: String?): MutableList<HistoryEntry> {
        if (host.isNullOrBlank()) return mutableListOf()
        val target = host.lowercase().removePrefix("www.")
        return getHistory().filter { h ->
            val hHost = runCatching {
                android.net.Uri.parse(h.url).host?.lowercase()?.removePrefix("www.")
            }.getOrNull()
            hHost == target
        }.toMutableList()
    }

    fun isThirdPartyCookiesBlockedForHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val set = sp.getStringSet(KEY_BLOCK_3P_COOKIE_HOSTS, emptySet()) ?: emptySet()
        return set.contains(host.lowercase().removePrefix("www."))
    }

    fun setThirdPartyCookiesBlockedForHost(host: String?, blocked: Boolean) {
        if (host.isNullOrBlank()) return
        val key = host.lowercase().removePrefix("www.")
        val current = HashSet(sp.getStringSet(KEY_BLOCK_3P_COOKIE_HOSTS, emptySet()) ?: emptySet())
        if (blocked) current.add(key) else current.remove(key)
        sp.edit().putStringSet(KEY_BLOCK_3P_COOKIE_HOSTS, current).apply()
    }

    fun getHistory(): MutableList<HistoryEntry> {
        val raw = sp.getString(KEY_HISTORY, "[]") ?: "[]"
        val list = mutableListOf<HistoryEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    HistoryEntry(
                        title = o.optString("title", ""),
                        url = o.optString("url", ""),
                        timestamp = o.optLong("ts", 0L)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun addHistory(title: String, url: String) {
        if (url.isBlank() || url.startsWith("about:")) return
        val list = getHistory()
        list.removeAll { it.url == url }
        list.add(0, HistoryEntry(title.ifBlank { url }, url, System.currentTimeMillis()))
        if (list.size > 200) {
            list.subList(200, list.size).clear()
        }
        saveHistory(list)
    }

    fun removeHistory(url: String) {
        val list = getHistory()
        list.removeAll { it.url == url }
        saveHistory(list)
    }

    fun clearHistory() {
        sp.edit().putString(KEY_HISTORY, "[]").apply()
    }

    private fun saveHistory(list: List<HistoryEntry>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().apply {
                put("title", it.title)
                put("url", it.url)
                put("ts", it.timestamp)
            })
        }
        sp.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun getBookmarks(): MutableList<BookmarkEntry> {
        val raw = sp.getString(KEY_BOOKMARKS, "[]") ?: "[]"
        val list = mutableListOf<BookmarkEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    BookmarkEntry(
                        title = o.optString("title", ""),
                        url = o.optString("url", ""),
                        createdAt = o.optLong("ts", 0L)
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun isBookmarked(url: String): Boolean = getBookmarks().any { it.url == url }

    fun toggleBookmark(title: String, url: String): Boolean {
        val list = getBookmarks()
        val existed = list.removeAll { it.url == url }
        if (!existed) {
            list.add(0, BookmarkEntry(title.ifBlank { url }, url, System.currentTimeMillis()))
        }
        saveBookmarks(list)
        return !existed
    }

    fun removeBookmark(url: String) {
        val list = getBookmarks()
        list.removeAll { it.url == url }
        saveBookmarks(list)
    }

    fun clearBookmarks() {
        sp.edit().putString(KEY_BOOKMARKS, "[]").apply()
    }

    private fun saveBookmarks(list: List<BookmarkEntry>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().apply {
                put("title", it.title)
                put("url", it.url)
                put("ts", it.createdAt)
            })
        }
        sp.edit().putString(KEY_BOOKMARKS, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "zero_browser_prefs"
        private const val KEY_AD_BLOCK = "ad_block_enabled"
        private const val KEY_AD_FILTER_UPDATED = "ad_filter_updated"
        private const val KEY_PAUSED_ADBLOCK_HOSTS = "paused_adblock_hosts"
        private const val KEY_BLOCK_3P_COOKIE_HOSTS = "block_3p_cookie_hosts"
        private const val KEY_BLOCK_SITE_NOTIF = "block_site_notif"
        private const val KEY_DOWNLOAD_NOTIF = "download_notif"
        private const val KEY_FULLSCREEN_ROTATE = "fullscreen_auto_rotate"
        private const val KEY_OPEN_IN_APPS = "open_links_in_apps"
        private const val KEY_ASK_BEFORE_DOWNLOAD = "ask_before_download"
        private const val KEY_DOWNLOAD_MODE = "download_mode"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_HOME_URL = "home_url"
        private const val KEY_TRANSLATE_LANG = "translate_target_lang"
        private const val KEY_SAVED_TABS = "saved_tabs_json"
        private const val KEY_SAVED_TAB_INDEX = "saved_tab_index"
        private const val KEY_HISTORY = "history_json"
        private const val KEY_BOOKMARKS = "bookmarks_json"

        const val THEME_SYSTEM = 0
        const val THEME_LIGHT = 1
        const val THEME_DARK = 2
        const val DEFAULT_HOME_URL = "https://www.google.com"
    }
}
