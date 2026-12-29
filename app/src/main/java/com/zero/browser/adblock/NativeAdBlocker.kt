package com.zero.browser.adblock

import android.util.Log

object NativeAdBlocker {

    private var loaded = false

    init {
        try {
            System.loadLibrary("zeroadblock")
            loaded = true
        } catch (t: Throwable) {
            Log.e("NativeAdBlocker", "Failed to load native library", t)
            loaded = false
        }
    }

    fun init() {
        if (loaded) {
            nativeInit()
        }
    }

    fun addDomains(domains: Array<String>) {
        if (loaded && domains.isNotEmpty()) {
            nativeAddDomains(domains)
        }
    }

    fun shouldBlock(url: String, pageHost: String?): Boolean {
        if (!loaded) return false
        return nativeShouldBlock(url, pageHost)
    }

    fun ruleCount(): Int {
        return if (loaded) nativeRuleCount() else 0
    }

    private external fun nativeInit()
    private external fun nativeAddDomains(domains: Array<String>)
    private external fun nativeShouldBlock(url: String, pageHost: String?): Boolean
    private external fun nativeRuleCount(): Int
}
