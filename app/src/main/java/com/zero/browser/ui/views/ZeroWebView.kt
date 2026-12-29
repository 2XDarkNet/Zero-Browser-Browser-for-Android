package com.zero.browser.ui.views

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.webkit.WebView

/**
 * Chromium-aware WebView that pairs cleanly with SmartSwipeRefreshLayout:
 * - Allows pull-to-refresh immediately on normal pages at scrollY == 0 (no ACTION_DOWN deadlock!)
 * - Blocks pull-to-refresh cleanly on pages with CSS overscroll-behavior: none/contain or fixed app-shells (Gemini),
 *   inside nested scrollable containers (sidebars/drawers/chat lists), cross-origin iframes (Google Account popup),
 *   and JS touchmove preventDefault() surfaces (Maps/Games/Sliders).
 */
class ZeroWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle
) : WebView(context, attrs, defStyleAttr) {

    // Page-level policy reported by SCROLL_GUARD_JS (true on Gemini / fixed app-shell / overscroll-behavior:none pages)
    @Volatile
    var pagePullBlocked: Boolean = false

    // Per-gesture touch guards reported by SCROLL_GUARD_JS on touchstart / touchmove
    @Volatile
    var domPullBlocked: Boolean = false

    @Volatile
    var jsPreventedTouchMove: Boolean = false

    @Volatile
    var touchInSubframe: Boolean = false

    init {
        overScrollMode = View.OVER_SCROLL_ALWAYS
    }

    fun resetPullToRefreshPageState() {
        pagePullBlocked = false
        resetPullToRefreshTouchState()
    }

    fun resetPullToRefreshTouchState() {
        domPullBlocked = false
        jsPreventedTouchMove = false
        touchInSubframe = false
    }

    fun shouldBlockPullToRefresh(): Boolean {
        if (scrollY > 0) return true
        if (pagePullBlocked || domPullBlocked || jsPreventedTouchMove || touchInSubframe) return true
        return false
    }
}
