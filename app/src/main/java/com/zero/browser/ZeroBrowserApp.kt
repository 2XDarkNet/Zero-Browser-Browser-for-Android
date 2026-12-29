package com.zero.browser

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.zero.browser.adblock.AdBlockManager
import com.zero.browser.adblock.NativeAdBlocker
import com.zero.browser.download.DownloadEngine
import com.zero.browser.prefs.BrowserPrefs

class ZeroBrowserApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val prefs = BrowserPrefs(this)
        applyAppTheme(prefs.themeMode)
        NativeAdBlocker.init()
        AdBlockManager.loadCachedRulesAsync(this)
        DownloadEngine.init(this)
        DownloadEngine.reconcileCompletedFilesAsync()
    }

    companion object {
        fun applyAppTheme(mode: Int) {
            val delegateMode = when (mode) {
                BrowserPrefs.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                BrowserPrefs.THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            AppCompatDelegate.setDefaultNightMode(delegateMode)
        }
    }
}
