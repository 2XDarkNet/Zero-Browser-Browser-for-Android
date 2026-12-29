package com.zero.browser.ui

import android.app.Activity
import android.content.res.Configuration
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.max

object EdgeToEdgeHelper {

    fun setup(
        activity: Activity,
        rootView: View,
        topBarView: View,
        extraTopViews: List<View> = emptyList()
    ) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)

        val isNight = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = !isNight
        controller.isAppearanceLightNavigationBars = !isNight

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, windowInsets ->
            val sysBars = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime())
            val bottomInset = max(sysBars.bottom, ime.bottom)

            topBarView.setPadding(
                topBarView.paddingLeft,
                sysBars.top,
                topBarView.paddingRight,
                topBarView.paddingBottom
            )

            for (v in extraTopViews) {
                v.setPadding(
                    v.paddingLeft,
                    sysBars.top,
                    v.paddingRight,
                    v.paddingBottom
                )
            }

            view.setPadding(
                sysBars.left,
                0,
                sysBars.right,
                bottomInset
            )

            windowInsets
        }
        ViewCompat.requestApplyInsets(rootView)
    }
}
