package com.zero.browser.ui

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.zero.browser.ZeroBrowserApp
import com.zero.browser.adblock.AdBlockManager
import com.zero.browser.adblock.NativeAdBlocker
import com.zero.browser.databinding.ActivitySettingsBinding
import com.zero.browser.model.DownloadMode
import com.zero.browser.prefs.BrowserPrefs

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var prefs: BrowserPrefs
    private var syncingSwitches = false

    private val defaultBrowserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        updateDefaultBrowserStatus()
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            prefs.downloadNotifications = true
        }
        syncRealTimePermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeHelper.setup(this, binding.settingsRoot, binding.toolbarWrapper)
        prefs = BrowserPrefs(this)

        binding.btnBack.setOnClickListener { finish() }

        // 1. Native C++ Ad Blocker (Default OFF)
        binding.switchAdBlocker.isChecked = prefs.adBlockEnabled
        updateAdBlockSubtitle()
        binding.switchAdBlocker.setOnCheckedChangeListener { _, isChecked ->
            prefs.adBlockEnabled = isChecked
            if (isChecked) {
                AdBlockManager.ensureFiltersIfNeeded(this)
            }
            updateAdBlockSubtitle()
        }
        binding.rowAdBlocker.setOnClickListener {
            binding.switchAdBlocker.toggle()
        }

        // 1b. Update 50k+ Ad Filter List on demand
        binding.rowUpdateFilters.setOnClickListener {
            binding.tvUpdateFiltersSub.text = "Updating filter list..."
            AdBlockManager.updateFiltersAsync(this) { success, totalRules ->
                updateAdBlockSubtitle()
                binding.tvUpdateFiltersSub.text = if (success) {
                    "Updated • $totalRules rules loaded in C++"
                } else {
                    "Update failed (check internet) • $totalRules rules active"
                }
                Toast.makeText(
                    this,
                    if (success) "Ad filters updated ($totalRules rules)" else "Filter update failed",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        // 2. Block Website Notifications (Default ON)
        binding.switchBlockSiteNotif.isChecked = prefs.blockSiteNotifications
        binding.switchBlockSiteNotif.setOnCheckedChangeListener { _, isChecked ->
            prefs.blockSiteNotifications = isChecked
        }
        binding.rowBlockSiteNotif.setOnClickListener {
            binding.switchBlockSiteNotif.toggle()
        }

        // 3. Download Notifications (Real-time synced with OS notification permission!)
        binding.switchDownloadNotif.setOnCheckedChangeListener { _, isChecked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            if (isChecked) {
                if (!hasOsNotificationPermission()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) &&
                        !NotificationManagerCompat.from(this).areNotificationsEnabled()
                    ) {
                        // Try system prompt first; if permanently blocked, open App Notification Settings
                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        openAppNotificationSettings()
                    }
                } else {
                    prefs.downloadNotifications = true
                    syncRealTimePermissions()
                }
            } else {
                prefs.downloadNotifications = false
                syncRealTimePermissions()
            }
        }
        binding.rowDownloadNotif.setOnClickListener {
            if (!hasOsNotificationPermission()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    openAppNotificationSettings()
                } else {
                    openAppNotificationSettings()
                }
            } else {
                binding.switchDownloadNotif.toggle()
            }
        }

        // 4. Background Downloads / Battery Unrestricted (Real-time OS Switch!)
        binding.switchBatteryOpt.setOnCheckedChangeListener { _, isChecked ->
            if (syncingSwitches) return@setOnCheckedChangeListener
            if (isChecked) {
                requestIgnoreBatteryOptimization()
            } else {
                // OS requires user to change back in Battery settings
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
        binding.rowBatteryOpt.setOnClickListener {
            if (!isBatteryUnrestricted()) {
                requestIgnoreBatteryOptimization()
            } else {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        // 5. Fullscreen Video Auto-Rotate (Default ON)
        binding.switchFullscreenRotate.isChecked = prefs.fullscreenAutoRotate
        binding.switchFullscreenRotate.setOnCheckedChangeListener { _, isChecked ->
            prefs.fullscreenAutoRotate = isChecked
        }
        binding.rowFullscreenRotate.setOnClickListener {
            binding.switchFullscreenRotate.toggle()
        }

        // 6. Open Links in Native Apps (Default ON)
        binding.switchOpenInApps.isChecked = prefs.openLinksInApps
        binding.switchOpenInApps.setOnCheckedChangeListener { _, isChecked ->
            prefs.openLinksInApps = isChecked
        }
        binding.rowOpenInApps.setOnClickListener {
            binding.switchOpenInApps.toggle()
        }

        // 6b. Ask Before Downloading (Filename & Speed Mode Popup)
        binding.switchAskBeforeDownload.isChecked = prefs.askBeforeDownload
        binding.switchAskBeforeDownload.setOnCheckedChangeListener { _, isChecked ->
            prefs.askBeforeDownload = isChecked
        }
        binding.rowAskBeforeDownload.setOnClickListener {
            binding.switchAskBeforeDownload.toggle()
        }

        // 7. Download Mode
        updateDownloadModeLabel()
        binding.rowDownloadMode.setOnClickListener {
            val modes = DownloadMode.entries.toTypedArray()
            val labels = modes.map { it.label }.toTypedArray()
            val currentIdx = modes.indexOf(prefs.downloadMode).coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle("Download mode")
                .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                    prefs.downloadMode = modes[which]
                    updateDownloadModeLabel()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        // 8. Default Browser
        updateDefaultBrowserStatus()
        binding.rowDefaultBrowser.setOnClickListener {
            requestDefaultBrowser()
        }

        // 9. Theme
        updateThemeLabel()
        binding.rowTheme.setOnClickListener {
            val options = arrayOf("System default", "Light", "Dark")
            val current = prefs.themeMode.coerceIn(0, 2)
            MaterialAlertDialogBuilder(this)
                .setTitle("Theme")
                .setSingleChoiceItems(options, current) { dialog, which ->
                    prefs.themeMode = which
                    updateThemeLabel()
                    ZeroBrowserApp.applyAppTheme(which)
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        // 10. App Permissions (Camera, Mic, Location - Real-time OS Status)
        binding.rowAppPermissions.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            })
        }

        // 11. Privacy & Data
        binding.rowPrivacy.setOnClickListener {
            showClearDataDialog()
        }

        // 12. Developer Info (Opens @subeesh.zero Instagram profile)
        binding.rowDeveloperInfo.setOnClickListener {
            openDeveloperInstagram()
        }

        syncRealTimePermissions()
    }

    override fun onResume() {
        super.onResume()
        updateAdBlockSubtitle()
        updateDefaultBrowserStatus()
        syncRealTimePermissions()
    }

    private fun updateAdBlockSubtitle() {
        val count = NativeAdBlocker.ruleCount()
        val status = if (prefs.adBlockEnabled) "ON" else "OFF"
        binding.tvAdBlockerSub.text = "$status • Native C++ engine ($count rules)"
    }

    private fun hasOsNotificationPermission(): Boolean {
        val osEnabled = NotificationManagerCompat.from(this).areNotificationsEnabled()
        if (!osEnabled) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private fun isBatteryUnrestricted(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun syncRealTimePermissions() {
        syncingSwitches = true
        val notifAllowed = hasOsNotificationPermission()
        val effectiveNotifOn = notifAllowed && prefs.downloadNotifications
        binding.switchDownloadNotif.isChecked = effectiveNotifOn
        binding.tvDownloadNotifSub.text = when {
            !notifAllowed -> "Blocked in Android settings • Tap to allow"
            effectiveNotifOn -> "Active • Live progress in status bar"
            else -> "Turned off"
        }

        val batteryFree = isBatteryUnrestricted()
        binding.switchBatteryOpt.isChecked = batteryFree
        binding.tvBatteryOptValue.text = if (batteryFree) {
            "Unrestricted • Downloads stay alive when screen locks"
        } else {
            "Restricted • Turn ON for uninterrupted large downloads"
        }
        val allowedPerms = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            allowedPerms.add("Camera")
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            allowedPerms.add("Microphone")
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        ) {
            allowedPerms.add("Location")
        }
        binding.tvAppPermissionsValue.text = if (allowedPerms.isEmpty()) {
            "None granted yet • Asked only when a site needs them"
        } else {
            "Allowed: ${allowedPerms.joinToString(", ")}"
        }
        syncingSwitches = false
    }

    private fun openAppNotificationSettings() {
        try {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            })
        }
    }

    private fun updateDownloadModeLabel() {
        binding.tvDownloadModeValue.text = prefs.downloadMode.label
    }

    private fun updateThemeLabel() {
        binding.tvThemeValue.text = when (prefs.themeMode) {
            BrowserPrefs.THEME_LIGHT -> "Light"
            BrowserPrefs.THEME_DARK -> "Dark"
            else -> "System default"
        }
    }

    private fun updateDefaultBrowserStatus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java)
            val isDefault = rm?.isRoleHeld(RoleManager.ROLE_BROWSER) == true
            binding.tvDefaultBrowserValue.text = if (isDefault) "Zero Browser (Active)" else "Set as default"
        } else {
            binding.tvDefaultBrowserValue.text = "Open default apps"
        }
    }

    private fun requestDefaultBrowser() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_BROWSER)) {
                if (rm.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                    Toast.makeText(this, "Zero Browser is already your default browser", Toast.LENGTH_SHORT).show()
                    return
                }
                defaultBrowserLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_BROWSER))
                return
            }
        }
        startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }

    private fun requestIgnoreBatteryOptimization() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun showClearDataDialog() {
        val items = arrayOf("Browsing history", "Cache & site storage", "Cookies & saved logins")
        val checked = booleanArrayOf(true, true, false)
        MaterialAlertDialogBuilder(this)
            .setTitle("Delete browsing data")
            .setMultiChoiceItems(items, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Clear") { _, _ ->
                if (checked[0]) {
                    prefs.clearHistory()
                }
                if (checked[1]) {
                    WebStorage.getInstance().deleteAllData()
                    cacheDir.deleteRecursively()
                }
                if (checked[2]) {
                    CookieManager.getInstance().removeAllCookies(null)
                    CookieManager.getInstance().flush()
                }
                Toast.makeText(this, "Selected browsing data cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openDeveloperInstagram() {
        val instaUri = Uri.parse("https://www.instagram.com/subeesh.zero/")
        try {
            // Try opening directly in Instagram app if installed
            val instaIntent = Intent(Intent.ACTION_VIEW, instaUri).apply {
                `package` = "com.instagram.android"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(instaIntent)
            return
        } catch (_: Exception) {
        }
        // Fallback: open cleanly inside Zero Browser
        try {
            val browserIntent = Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = instaUri
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(browserIntent)
            finish()
        } catch (_: Exception) {
            Toast.makeText(this, "Instagram: @subeesh.zero", Toast.LENGTH_SHORT).show()
        }
    }
}
