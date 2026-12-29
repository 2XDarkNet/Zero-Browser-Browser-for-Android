package com.zero.browser.ui.views

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlin.math.abs

/**
 * Real-Chrome Gesture Physics wrapper around SwipeRefreshLayout:
 * - Always lets SwipeRefreshLayout capture ACTION_DOWN when root page is at top & not page-blocked
 *   (fixes the v1.8/v1.9 deadlock where pull-to-refresh never triggered!)
 * - Waits a brief vertical threshold (~16dp) on ACTION_MOVE so ZeroWebView's touchstart JS guard
 *   reports nested scrollers / iframes (Google Account popup, sidebars) before intercepting
 * - Cancels refresh cleanly on pinch-zoom (pointerCount > 1), upward drags, and horizontal/diagonal swipes.
 */
class SmartSwipeRefreshLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : SwipeRefreshLayout(context, attrs) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minPullStartPx = maxOf(
        (touchSlop * 2f).toInt(),
        (18f * context.resources.displayMetrics.density).toInt()
    )
    private var downX = 0f
    private var downY = 0f
    private var gestureBlocked = false
    var activeWebViewProvider: (() -> ZeroWebView?)? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                gestureBlocked = false
                val wv = activeWebViewProvider?.invoke()
                wv?.resetPullToRefreshTouchState()
                if (wv != null && wv.shouldBlockPullToRefresh()) {
                    gestureBlocked = true
                    return false
                }
                // Crucial: super.onInterceptTouchEvent(ACTION_DOWN) records activePointerId & initialDownY
                // (and always returns false on ACTION_DOWN so ZeroWebView still receives the tap/touchstart!)
                return super.onInterceptTouchEvent(ev)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Multi-touch (pinch-to-zoom) immediately cancels pull-to-refresh for this gesture
                gestureBlocked = true
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (gestureBlocked || ev.pointerCount > 1) {
                    gestureBlocked = true
                    return false
                }
                val dx = abs(ev.x - downX)
                val dy = ev.y - downY

                // Upward drag or horizontal/diagonal swipe -> block refresh for rest of gesture
                if (dy < -touchSlop || (dx > touchSlop && dx * 1.35f > abs(dy))) {
                    gestureBlocked = true
                    return false
                }

                val wv = activeWebViewProvider?.invoke()
                if (wv != null && wv.shouldBlockPullToRefresh()) {
                    gestureBlocked = true
                    return false
                }

                // Wait briefly for vertical pull (~18dp) so JS touchstart guard has time to flag iframes/nested scrollers
                if (dy < minPullStartPx) {
                    return false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gestureBlocked = false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }
}
