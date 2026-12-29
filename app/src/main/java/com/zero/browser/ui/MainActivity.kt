package com.zero.browser.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.app.SearchManager
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import android.util.Patterns
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.net.http.SslError
import android.text.InputType
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.HttpAuthHandler
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.widget.EditText
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.zero.browser.R
import com.zero.browser.adblock.AdBlockManager
import com.zero.browser.adblock.NativeAdBlocker
import com.zero.browser.databinding.ActivityMainBinding
import com.zero.browser.databinding.BottomSheetPreviewPageBinding
import com.zero.browser.databinding.TopSheetSiteInfoBinding
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import com.zero.browser.databinding.BottomSheetAboutPageBinding
import com.zero.browser.databinding.BottomSheetDownloadConfirmBinding
import com.zero.browser.databinding.ItemSiteHistoryBinding
import com.zero.browser.model.HistoryEntry
import com.zero.browser.databinding.DialogContextMenuBinding
import com.zero.browser.databinding.ItemSuggestionBinding
import com.zero.browser.databinding.ItemTabCardBinding
import com.zero.browser.databinding.PopupOverflowMenuBinding
import com.zero.browser.download.DownloadEngine
import com.zero.browser.model.BrowserTab
import com.zero.browser.model.DownloadMode
import com.zero.browser.prefs.BrowserPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.zero.browser.translate.PageTranslator
import com.zero.browser.ui.views.ZeroWebView
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: BrowserPrefs

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTab: BrowserTab? = null
    private var isPageLoading = false
    private var lastAdBlockEnabled = false

    // Tab Switcher state
    private var switcherShowingIncognito = false
    private var switcherQuery = ""
    private val displayedSwitcherTabs = mutableListOf<BrowserTab>()
    private lateinit var tabGridAdapter: TabGridAdapter

    // Search Overlay state
    private lateinit var suggestionAdapter: SuggestionAdapter
    private val suggestionItems = mutableListOf<SuggestionItem>()
    private var clipboardDetectedValue: String? = null
    private var clipboardIsUrl: Boolean = false
    private var clipboardTextRevealed: Boolean = false

    // Preview Image Overlay state
    private var previewedImageUrl: String? = null
    private var previewedImageBitmap: Bitmap? = null

    // Fullscreen Video state
    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null

    // File chooser & site permissions
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var isUpdatingZoomSlider = false
    private val autoUpgradedHttpsHosts = java.util.Collections.synchronizedSet(HashSet<String>())
    private val translateJobs = HashMap<String, Job>()
    private val translateSessionTokens = HashMap<String, Long>()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var translateAutoHideRunnable: Runnable? = null
    private var pendingCameraCaptureUri: Uri? = null
    private var defaultMobileUa: String? = null
    private var defaultMobileUaMetadata: UserAgentMetadata? = null
    private val desktopScriptHandlers = HashMap<String, ScriptHandler>()
    private val zoomScriptHandlers = HashMap<String, ScriptHandler>()
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null

    private val installedBrowserPackages: Set<String> by lazy { discoverInstalledBrowserPackages() }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = fileChooserCallback
        fileChooserCallback = null
        val cameraUri = pendingCameraCaptureUri
        pendingCameraCaptureUri = null
        if (cb == null) return@registerForActivityResult

        if (result.resultCode != Activity.RESULT_OK) {
            cb.onReceiveValue(null)
            return@registerForActivityResult
        }

        val data = result.data
        val clip = data?.clipData
        val uris: Array<Uri>? = when {
            clip != null && clip.itemCount > 0 -> {
                Array(clip.itemCount) { i -> clip.getItemAt(i).uri }
            }
            data?.data != null -> arrayOf(data.data!!)
            cameraUri != null -> arrayOf(cameraUri)
            else -> WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
        }
        cb.onReceiveValue(uris)
    }

    private val urlPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val url = result.data?.getStringExtra(HistoryBookmarksActivity.RESULT_URL)
            if (!url.isNullOrBlank()) {
                loadInActiveTab(url)
            }
        }
    }

    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (!spoken.isNullOrBlank()) {
                closeSearchOverlay()
                loadInActiveTab(buildUrlOrSearch(spoken))
            }
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val siteRuntimePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val req = pendingWebPermissionRequest
        pendingWebPermissionRequest = null
        if (req != null) {
            val grantedResources = mutableListOf<String>()
            for (r in req.resources) {
                when (r) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> {
                        if (results[Manifest.permission.CAMERA] == true ||
                            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                        ) grantedResources.add(r)
                    }
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> {
                        if (results[Manifest.permission.RECORD_AUDIO] == true ||
                            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        ) grantedResources.add(r)
                    }
                    PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID -> grantedResources.add(r)
                }
            }
            if (grantedResources.isNotEmpty()) {
                val host = req.origin?.host?.lowercase().orEmpty()
                if (host.isNotBlank()) {
                    grantedResources.forEach { activeTab?.allowedSitePermissions?.add("$host:$it") }
                }
                req.grant(grantedResources.toTypedArray())
            } else {
                req.deny()
            }
        }

        val geoCb = pendingGeoCallback
        val geoOrigin = pendingGeoOrigin
        pendingGeoCallback = null
        pendingGeoOrigin = null
        if (geoCb != null && geoOrigin != null) {
            val ok = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            if (ok) {
                activeTab?.allowedGeoOrigins?.add(geoOrigin)
            }
            geoCb.invoke(geoOrigin, ok, false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = BrowserPrefs(this)
        lastAdBlockEnabled = prefs.adBlockEnabled

        EdgeToEdgeHelper.setup(
            activity = this,
            rootView = binding.rootContainer,
            topBarView = binding.toolbarWrapper,
            extraTopViews = listOf(binding.searchOverlay, binding.tabSwitcherOverlay, binding.previewTopBar)
        )

        setupToolbarAndGestures()
        setupSearchOverlay()
        setupTabSwitcher()
        setupImagePreviewOverlay()
        setupFindBar()
        setupZoomBar()
        setupTranslateBanner()
        setupSwipeRefresh()
        setupBackNavigation()

        requestNotificationPermissionIfNeeded()

        val incoming = extractIntentUrl(intent)
        wipeIncognitoProfileForce()
        restoreOrInitTabs(incoming)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val incoming = extractIntentUrl(intent)
        if (!incoming.isNullOrBlank()) {
            closeSearchOverlay()
            closeTabSwitcher()
            openNewTab(incoming, isIncognito = false)
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN && binding.zoomBarContainer.visibility == View.VISIBLE) {
            val rect = Rect()
            binding.zoomBarContainer.getGlobalVisibleRect(rect)
            if (!rect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                closeZoomBar()
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onPause() {
        super.onPause()
        // Auto-stop any active website Camera / Mic streams immediately when app goes to background or screen locks
        stopMediaStreamsInAllTabs()
        CookieManager.getInstance().flush()
        saveOpenSessionTabs()
        activeTab?.webView?.onPause()
    }

    override fun onStop() {
        super.onStop()
        stopMediaStreamsInAllTabs()
    }

    override fun onResume() {
        super.onResume()
        updateIncognitoWindowSecurity()
        activeTab?.webView?.onResume()
        // If user toggled AdBlocker ON <-> OFF inside Settings, reload cleanly so change applies immediately!
        val nowAdBlock = prefs.adBlockEnabled
        if (nowAdBlock != lastAdBlockEnabled) {
            lastAdBlockEnabled = nowAdBlock
            if (nowAdBlock) {
                AdBlockManager.ensureFiltersIfNeeded(this)
            }
            activeTab?.webView?.apply {
                clearCache(false)
                reload()
            }
        }
    }

    override fun onDestroy() {
        stopMediaStreamsInAllTabs()
        CookieManager.getInstance().flush()
        saveOpenSessionTabs()
        translateJobs.values.forEach { it.cancel() }
        translateJobs.clear()
        desktopScriptHandlers.clear()
        zoomScriptHandlers.clear()
        for (tab in tabs) {
            tab.webView?.apply {
                stopLoading()
                destroy()
            }
            tab.webView = null
            tab.thumbnail = null
        }
        wipeIncognitoProfileForce()
        super.onDestroy()
    }

    private fun restoreOrInitTabs(incomingUrl: String?) {
        val (savedList, savedIdx) = prefs.loadSessionTabs()
        if (savedList.isNotEmpty()) {
            for (s in savedList) {
                tabs.add(
                    BrowserTab(
                        id = UUID.randomUUID().toString(),
                        url = s.url,
                        title = s.title,
                        isIncognito = false,
                        desktopMode = s.desktopMode
                    )
                )
            }
            if (!incomingUrl.isNullOrBlank()) {
                openNewTab(incomingUrl, isIncognito = false)
            } else {
                val target = tabs[savedIdx.coerceIn(0, tabs.lastIndex)]
                switchToTab(target)
            }
        } else {
            openNewTab(incomingUrl ?: prefs.homeUrl, isIncognito = false)
        }
    }

    private fun saveOpenSessionTabs() {
        val normalTabs = tabs.filter { !it.isIncognito }
        val activeNormalIdx = normalTabs.indexOfFirst { it.id == activeTab?.id }.coerceAtLeast(0)
        prefs.saveSessionTabs(
            normalTabs.map { BrowserPrefs.SavedTab(it.url, it.title, it.desktopMode) },
            activeNormalIdx
        )
    }

    private fun extractIntentUrl(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_WEB_SEARCH -> {
                val q = intent.getStringExtra(SearchManager.QUERY)
                if (!q.isNullOrBlank()) buildUrlOrSearch(q) else null
            }
            else -> null
        }
    }

    // ==================== TOOLBAR & CHROME GESTURES (PULL-DOWN -> TAB SWITCHER, SWIPE -> SWITCH TAB) ====================

    @SuppressLint("ClickableViewAccessibility")
    private fun setupToolbarAndGestures() {
        binding.btnHome.setOnClickListener {
            loadInActiveTab(prefs.homeUrl)
        }

        binding.ivSiteIcon.setOnClickListener {
            showSiteInfoSheet()
        }

        val density = resources.displayMetrics.density
        val pullDownThreshold = 42f * density
        val swipeHorizontalThreshold = 54f * density
        val tapSlop = 12f * density

        var downX = 0f
        var downY = 0f
        var gestureConsumed = false

        binding.addressBarPill.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    gestureConsumed = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!gestureConsumed && dy > pullDownThreshold && abs(dy) > abs(dx) * 1.25f) {
                        gestureConsumed = true
                        openTabSwitcher()
                    } else if (!gestureConsumed && abs(dx) > swipeHorizontalThreshold && abs(dx) > abs(dy) * 1.4f) {
                        gestureConsumed = true
                        if (dx < 0) switchAdjacentTab(+1) else switchAdjacentTab(-1)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!gestureConsumed) {
                        val dx = abs(event.rawX - downX)
                        val dy = abs(event.rawY - downY)
                        if (dx < tapSlop && dy < tapSlop) {
                            v.performClick()
                            openSearchOverlay()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        binding.btnTabs.setOnClickListener {
            openTabSwitcher()
        }

        binding.btnMenu.setOnClickListener {
            showOverflowMenu(it)
        }
    }

    private fun switchAdjacentTab(delta: Int) {
        val current = activeTab ?: return
        val samePool = tabs.filter { it.isIncognito == current.isIncognito }
        if (samePool.size <= 1) return
        val idx = samePool.indexOfFirst { it.id == current.id }
        if (idx == -1) return
        val nextIdx = (idx + delta + samePool.size) % samePool.size
        captureTabThumbnail(current)
        switchToTab(samePool[nextIdx])
    }

    // ==================== SITE INFO BOTTOM SHEET (TUNE ICON) ====================

    private fun showSiteInfoSheet() {
        val tab = activeTab ?: return
        val host = runCatching { Uri.parse(tab.url).host }.getOrNull().orEmpty()

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val b = TopSheetSiteInfoBinding.inflate(LayoutInflater.from(this))
        dialog.setContentView(b.root)

        val topInset = ViewCompat.getRootWindowInsets(binding.rootContainer)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            ?.top ?: 0
        b.topSheetRoot.setPadding(
            b.topSheetRoot.paddingLeft,
            topInset,
            b.topSheetRoot.paddingRight,
            b.topSheetRoot.paddingBottom
        )

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.TOP)
            attributes?.windowAnimations = R.style.ZeroTopSheetAnimation
        }

        fun showMainLevel() {
            b.siteInfoSubContainer.visibility = View.GONE
            b.siteInfoMainView.visibility = View.VISIBLE
        }

        fun showSubLevel(title: String, targetView: View) {
            b.siteInfoMainView.visibility = View.GONE
            b.siteInfoSubContainer.visibility = View.VISIBLE
            b.tvSubTitle.text = title
            b.subViewSecurity.visibility = View.GONE
            b.subViewCookies.visibility = View.GONE
            b.subViewPermissions.visibility = View.GONE
            b.subViewHistory.visibility = View.GONE
            targetView.visibility = View.VISIBLE
        }

        b.btnSubBack.setOnClickListener { showMainLevel() }

        // Header & Main level summaries
        b.tvSiteHost.text = host.ifBlank { tab.url.ifBlank { "New Tab" } }
        val isHttps = tab.url.startsWith("https://")
        b.tvSiteSecurity.text = if (isHttps) "Connection is secure" else "Connection is not secure (HTTP)"
        b.ivSiteLock.setImageResource(if (isHttps) R.drawable.ic_lock else R.drawable.ic_info)

        val blocked3p = prefs.isThirdPartyCookiesBlockedForHost(host)
        b.tvSiteCookiesSub.text = if (blocked3p) "Third-party cookies blocked" else "Third-party cookies allowed"

        fun refreshPermsText() {
            val osGranted = mutableListOf<String>()
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) osGranted.add("Camera")
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) osGranted.add("Microphone")
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
            ) osGranted.add("Location")

            b.tvSitePermsSummary.text = if (osGranted.isEmpty()) {
                "Camera, Mic, Location • Asked when needed"
            } else {
                "OS allowed: ${osGranted.joinToString(", ")}"
            }

            val tabCount = tab.allowedSitePermissions.size + tab.allowedGeoOrigins.size
            b.tvSubPermsDetail.text = buildString {
                append("Android permissions: ")
                append(if (osGranted.isEmpty()) "None granted yet" else osGranted.joinToString(", "))
                append("\n\nActive tab grants (Session-Only): ")
                append(if (tabCount == 0) "None" else "$tabCount active — resets automatically when you close this tab or app.")
            }
        }
        refreshPermsText()

        // Ad Blocker per-site toggle
        val blocked = tab.blockedAdsCount.get()
        b.tvSiteBlockedCount.text = if (prefs.adBlockEnabled) {
            "$blocked ad(s) blocked on this page"
        } else {
            "Global Ad blocker is OFF"
        }
        val siteActive = prefs.adBlockEnabled && !prefs.isAdBlockPausedForHost(host)
        b.switchSiteAdBlock.isEnabled = prefs.adBlockEnabled && host.isNotBlank()
        b.switchSiteAdBlock.isChecked = siteActive
        b.switchSiteAdBlock.setOnCheckedChangeListener { _, isChecked ->
            prefs.setAdBlockPausedForHost(host, paused = !isChecked)
            tab.webView?.apply {
                clearCache(false)
                reload()
            }
        }

        // Last Visited text
        val lastTs = prefs.getLastVisitedForHost(host)
        b.tvSiteLastVisited.text = if (lastTs > 0L) {
            val diffHrs = (System.currentTimeMillis() - lastTs) / (1000L * 60L * 60L)
            when {
                diffHrs < 24L -> "Last visited today"
                diffHrs < 48L -> "Last visited yesterday"
                else -> "Last visited ${SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(lastTs))}"
            }
        } else {
            "Last visited today"
        }

        // ==================== SUB 1: SECURITY + CERTIFICATE DETAILS ====================
        b.rowSiteSecurity.setOnClickListener {
            b.ivSubSecurityIcon.setImageResource(if (isHttps) R.drawable.ic_lock else R.drawable.ic_info)
            b.tvSubSecurityTitle.text = if (isHttps) "Connection is secure" else "Connection is not secure"
            b.tvSubSecurityDesc.text = if (isHttps) {
                "Your information (for example, passwords or payment details) is private when it is sent to this site."
            } else {
                "You should not enter sensitive information on this site (for example, passwords or cards) because it is not encrypted."
            }
            showSubLevel("Security", b.subViewSecurity)
        }

        b.btnCertificateDetails.setOnClickListener {
            val cert = tab.webView?.certificate
            val msg = if (cert != null) {
                val fmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
                buildString {
                    append("Issued to:\n")
                    append(cert.issuedTo?.cName?.ifBlank { host } ?: host)
                    if (!cert.issuedTo?.oName.isNullOrBlank()) append("\nOrg: ${cert.issuedTo.oName}")
                    append("\n\nIssued by:\n")
                    append(cert.issuedBy?.cName?.ifBlank { "Unknown CA" } ?: "Unknown CA")
                    if (!cert.issuedBy?.oName.isNullOrBlank()) append("\nOrg: ${cert.issuedBy.oName}")
                    append("\n\nValidity:\n")
                    append("From: ${cert.validNotBeforeDate?.let { fmt.format(it) } ?: "N/A"}\n")
                    append("Until: ${cert.validNotAfterDate?.let { fmt.format(it) } ?: "N/A"}")
                }
            } else {
                "No SSL certificate available for this page."
            }
            MaterialAlertDialogBuilder(this)
                .setTitle("Certificate details")
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show()
        }

        // ==================== SUB 2: COOKIES AND SITE DATA ====================
        b.rowSiteCookies.setOnClickListener {
            val rawCookies = getCookieManagerForTab(tab).getCookie(tab.url).orEmpty()
            val cookieCount = if (rawCookies.isBlank()) 0 else rawCookies.split(";").count { it.isNotBlank() }
            b.tvCookiesStorageInfo.text = if (cookieCount > 0) {
                "$cookieCount cookie(s) & site data stored"
            } else {
                "No active cookies stored"
            }

            val is3pBlocked = prefs.isThirdPartyCookiesBlockedForHost(host)
            b.switchThirdPartyCookies.setOnCheckedChangeListener(null)
            b.switchThirdPartyCookies.isChecked = !is3pBlocked
            b.tvThirdPartyCookieState.text = if (is3pBlocked) "Blocked" else "Allowed"
            b.switchThirdPartyCookies.setOnCheckedChangeListener { _, isAllowed ->
                prefs.setThirdPartyCookiesBlockedForHost(host, blocked = !isAllowed)
                b.tvThirdPartyCookieState.text = if (isAllowed) "Allowed" else "Blocked"
                b.tvSiteCookiesSub.text = if (isAllowed) "Third-party cookies allowed" else "Third-party cookies blocked"
                tab.webView?.let { wv ->
                    getCookieManagerForTab(tab).setAcceptThirdPartyCookies(wv, isAllowed)
                    wv.reload()
                }
            }
            showSubLevel("Cookies and site data", b.subViewCookies)
        }

        b.btnTrashSiteData.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Delete site data?")
                .setMessage("Clear cookies and cached data for ${host.ifBlank { "this site" }}? You may be signed out.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Delete") { _, _ ->
                    val tabCm = getCookieManagerForTab(tab)
                    tabCm.removeSessionCookies(null)
                    tabCm.flush()
                    tab.webView?.clearCache(true)
                    b.tvCookiesStorageInfo.text = "No active cookies stored"
                    Toast.makeText(this, "Site data cleared", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    tab.webView?.reload()
                }
                .show()
        }

        // ==================== SUB 3: PERMISSIONS ====================
        b.rowSitePermissions.setOnClickListener {
            refreshPermsText()
            showSubLevel("Permissions", b.subViewPermissions)
        }

        b.btnResetTabPerms.setOnClickListener {
            tab.allowedSitePermissions.clear()
            tab.allowedGeoOrigins.clear()
            stopMediaStreamsInWebView(tab.webView)
            refreshPermsText()
            Toast.makeText(this, "Tab permissions reset", Toast.LENGTH_SHORT).show()
            tab.webView?.reload()
        }

        b.btnOpenOsPermSettings.setOnClickListener {
            dialog.dismiss()
            openAppPermissionSettings()
        }

        // ==================== SUB 4: SITE-SPECIFIC HISTORY ====================
        b.rowSiteLastVisited.setOnClickListener {
            val hostHistory = prefs.getHistoryForHost(host)
            b.tvSiteHistoryDateHeader.text = if (hostHistory.isNotEmpty()) {
                val latestDate = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(hostHistory.first().timestamp))
                "Recent visits on $host • $latestDate"
            } else {
                "Recent visits on $host"
            }
            b.rvSiteHistory.layoutManager = LinearLayoutManager(this)
            val histAdapter = SiteHistoryAdapter(
                items = hostHistory,
                onOpen = { entry ->
                    dialog.dismiss()
                    loadInActiveTab(entry.url)
                },
                onRemove = { entry ->
                    prefs.removeHistory(entry.url)
                    b.tvEmptySiteHistory.visibility = if (hostHistory.isEmpty()) View.VISIBLE else View.GONE
                }
            )
            b.rvSiteHistory.adapter = histAdapter
            b.tvEmptySiteHistory.visibility = if (hostHistory.isEmpty()) View.VISIBLE else View.GONE
            showSubLevel("History", b.subViewHistory)
        }

        // ==================== ROW 6: ABOUT THIS PAGE ====================
        b.rowSiteAbout.setOnClickListener {
            dialog.dismiss()
            showAboutPageBottomSheet(tab)
        }

        dialog.show()
    }

    private fun showAboutPageBottomSheet(tab: BrowserTab) {
        val sheet = BottomSheetDialog(this)
        val b = BottomSheetAboutPageBinding.inflate(LayoutInflater.from(this))
        sheet.setContentView(b.root)

        val url = tab.url
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        b.tvAboutTitle.text = tab.title.ifBlank { host.ifBlank { "Untitled Page" } }
        b.tvAboutUrl.text = url

        b.tvAboutSourceHost.text = host.ifBlank { "Local / Internal page" }
        b.tvAboutSourceDetail.text = if (url.startsWith("https://")) {
            "Served over an encrypted HTTPS connection from $host."
        } else {
            "Loaded over a standard unencrypted connection."
        }

        fun updateSaveChip() {
            val saved = prefs.isBookmarked(url)
            b.ivAboutSaveIcon.setImageResource(if (saved) R.drawable.ic_star_filled else R.drawable.ic_star_outline)
            b.tvAboutSaveLabel.text = if (saved) "Saved" else "Save"
        }
        updateSaveChip()

        b.chipAboutShare.setOnClickListener {
            if (url.isNotBlank()) {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, tab.title)
                    putExtra(Intent.EXTRA_TEXT, url)
                }
                startActivity(Intent.createChooser(share, "Share page"))
            }
        }
        b.chipAboutSave.setOnClickListener {
            if (url.isNotBlank()) {
                val added = prefs.toggleBookmark(tab.title, url)
                updateSaveChip()
                Toast.makeText(this, if (added) "Saved to bookmarks" else "Removed from bookmarks", Toast.LENGTH_SHORT).show()
            }
        }
        b.chipAboutCopy.setOnClickListener {
            if (url.isNotBlank()) {
                copyPlainText(url, "URL copied")
            }
        }
        b.btnAboutClose.setOnClickListener { sheet.dismiss() }
        sheet.show()
    }

    inner class SiteHistoryAdapter(
        private val items: MutableList<HistoryEntry>,
        private val onOpen: (HistoryEntry) -> Unit,
        private val onRemove: (HistoryEntry) -> Unit
    ) : RecyclerView.Adapter<SiteHistoryAdapter.VH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemSiteHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.b.tvSiteHistTitle.text = item.title.ifBlank { item.url }
            holder.b.tvSiteHistUrl.text = item.url.removePrefix("https://").removePrefix("http://")
            holder.b.root.setOnClickListener { onOpen(item) }
            holder.b.btnRemoveSiteHist.setOnClickListener {
                val idx = holder.bindingAdapterPosition
                if (idx in items.indices) {
                    val removed = items.removeAt(idx)
                    notifyItemRemoved(idx)
                    onRemove(removed)
                }
            }
        }

        override fun getItemCount(): Int = items.size

        inner class VH(val b: ItemSiteHistoryBinding) : RecyclerView.ViewHolder(b.root)
    }

    private fun openAppPermissionSettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            })
        } catch (_: Exception) {
        }
    }

    // ==================== CHROME-STYLE SEARCH / URL OVERLAY ====================

    private data class SuggestionItem(
        val title: String,
        val url: String,
        val isSearchQuery: Boolean = false
    )

    private fun setupSearchOverlay() {
        suggestionAdapter = SuggestionAdapter()
        binding.rvSuggestions.layoutManager = LinearLayoutManager(this)
        binding.rvSuggestions.adapter = suggestionAdapter

        binding.etSearchOverlay.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val text = s?.toString().orEmpty()
                val hasText = text.isNotEmpty()
                binding.btnClearOverlay.visibility = if (hasText) View.VISIBLE else View.GONE
                binding.btnVoiceSearch.visibility = if (hasText) View.GONE else View.VISIBLE
                refreshSuggestions(text)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.etSearchOverlay.setOnEditorActionListener { _, actionId, event ->
            val isGo = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isGo) {
                val input = binding.etSearchOverlay.text.toString().trim()
                if (input.isNotEmpty()) {
                    closeSearchOverlay()
                    loadInActiveTab(buildUrlOrSearch(input))
                }
                true
            } else {
                false
            }
        }

        binding.btnVoiceSearch.setOnClickListener {
            launchVoiceSearch()
        }

        binding.btnClearOverlay.setOnClickListener {
            binding.etSearchOverlay.setText("")
            binding.etSearchOverlay.requestFocus()
        }

        // Smart Clipboard Card ("Link you copied" OR "Text you copied")
        binding.copiedLinkCard.setOnClickListener {
            val valStr = clipboardDetectedValue
            if (!valStr.isNullOrBlank()) {
                closeSearchOverlay()
                val target = if (clipboardIsUrl) valStr else buildUrlOrSearch(valStr)
                loadInActiveTab(target)
            }
        }

        binding.btnToggleCopiedReveal.setOnClickListener {
            clipboardTextRevealed = !clipboardTextRevealed
            updateCopiedCardDisplay()
        }

        binding.currentPageInfo.setOnClickListener {
            closeSearchOverlay()
        }

        binding.btnOverlayShare.setOnClickListener {
            val url = activeTab?.url.orEmpty()
            if (url.isNotBlank()) {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, activeTab?.title.orEmpty())
                    putExtra(Intent.EXTRA_TEXT, url)
                }
                startActivity(Intent.createChooser(shareIntent, "Share link"))
            }
        }

        binding.btnOverlayCopy.setOnClickListener {
            val url = activeTab?.url.orEmpty()
            if (url.isNotBlank()) {
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("URL", url))
                Toast.makeText(this, "Link copied", Toast.LENGTH_SHORT).show()
                closeSearchOverlay()
            }
        }

        binding.btnOverlayEdit.setOnClickListener {
            val url = activeTab?.url.orEmpty()
            binding.etSearchOverlay.setText(url)
            binding.etSearchOverlay.setSelection(url.length)
            binding.etSearchOverlay.requestFocus()
            showKeyboard(binding.etSearchOverlay)
        }
    }

    private fun launchVoiceSearch() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to search")
            }
            voiceSearchLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Voice search not available on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openSearchOverlay() {
        val tab = activeTab
        val currentUrl = tab?.url.orEmpty()
        val currentTitle = tab?.title?.ifBlank { currentUrl } ?: "New Tab"

        binding.tvCurrentPageTitle.text = currentTitle
        binding.tvCurrentPageUrl.text = currentUrl
        binding.currentPageCard.visibility = if (currentUrl.isNotBlank()) View.VISIBLE else View.GONE

        // Smart Clipboard detection (supports both copied links & copied text like Chrome)
        detectClipboardItem(excludeUrl = currentUrl)
        updateCopiedCardDisplay()

        binding.etSearchOverlay.setText("")
        binding.btnClearOverlay.visibility = View.GONE
        binding.btnVoiceSearch.visibility = View.VISIBLE
        refreshSuggestions("")

        binding.searchOverlay.visibility = View.VISIBLE
        binding.searchOverlay.alpha = 0f
        binding.searchOverlay.animate().alpha(1f).setDuration(130).start()

        binding.etSearchOverlay.requestFocus()
        showKeyboard(binding.etSearchOverlay)
    }

    private fun detectClipboardItem(excludeUrl: String) {
        clipboardDetectedValue = null
        clipboardIsUrl = false
        clipboardTextRevealed = false
        try {
            val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            if (!cb.hasPrimaryClip()) return
            val text = cb.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim() ?: return
            if (text.isBlank() || text == excludeUrl || text.length > 240) return
            val isUrl = (text.startsWith("http://") || text.startsWith("https://")) && !text.contains(" ")
            clipboardDetectedValue = text
            clipboardIsUrl = isUrl
        } catch (_: Exception) {
        }
    }

    private fun updateCopiedCardDisplay() {
        val value = clipboardDetectedValue
        if (value.isNullOrBlank()) {
            binding.copiedLinkCard.visibility = View.GONE
            return
        }
        binding.copiedLinkCard.visibility = View.VISIBLE
        if (clipboardIsUrl) {
            binding.ivCopiedIcon.setImageResource(R.drawable.ic_link)
            binding.tvCopiedLabel.text = "Link you copied"
            binding.tvCopiedLinkUrl.text = value
            binding.tvCopiedLinkUrl.visibility = View.VISIBLE
            binding.btnToggleCopiedReveal.visibility = View.GONE
        } else {
            binding.ivCopiedIcon.setImageResource(R.drawable.ic_search)
            binding.tvCopiedLabel.text = "Text you copied"
            binding.btnToggleCopiedReveal.visibility = View.VISIBLE
            if (clipboardTextRevealed) {
                binding.tvCopiedLinkUrl.text = value
                binding.tvCopiedLinkUrl.visibility = View.VISIBLE
            } else {
                binding.tvCopiedLinkUrl.visibility = View.GONE
            }
        }
    }

    private fun closeSearchOverlay() {
        if (binding.searchOverlay.visibility != View.VISIBLE) return
        hideKeyboard()
        binding.etSearchOverlay.clearFocus()
        binding.searchOverlay.animate().alpha(0f).setDuration(100).withEndAction {
            binding.searchOverlay.visibility = View.GONE
            binding.searchOverlay.alpha = 1f
        }.start()
    }

    private fun refreshSuggestions(query: String) {
        val q = query.trim()
        suggestionItems.clear()

        if (q.isNotEmpty()) {
            suggestionItems.add(SuggestionItem(title = q, url = buildUrlOrSearch(q), isSearchQuery = true))
        }

        val seenUrls = HashSet<String>()
        for (h in prefs.getHistory()) {
            if (q.isEmpty() || h.title.contains(q, ignoreCase = true) || h.url.contains(q, ignoreCase = true)) {
                if (seenUrls.add(h.url)) {
                    suggestionItems.add(SuggestionItem(h.title, h.url, isSearchQuery = false))
                }
            }
            if (suggestionItems.size >= 10) break
        }

        if (suggestionItems.size < 10) {
            for (b in prefs.getBookmarks()) {
                if (q.isEmpty() || b.title.contains(q, ignoreCase = true) || b.url.contains(q, ignoreCase = true)) {
                    if (seenUrls.add(b.url)) {
                        suggestionItems.add(SuggestionItem(b.title, b.url, isSearchQuery = false))
                    }
                }
                if (suggestionItems.size >= 10) break
            }
        }
        suggestionAdapter.notifyDataSetChanged()
    }

    inner class SuggestionAdapter : RecyclerView.Adapter<SuggestionAdapter.VH>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemSuggestionBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = suggestionItems[position]
            holder.b.tvSuggestionTitle.text = item.title
            holder.b.tvSuggestionUrl.text = if (item.isSearchQuery) {
                "Search Google"
            } else {
                item.url.removePrefix("https://").removePrefix("http://")
            }
            holder.b.ivSuggestionIcon.setImageResource(
                if (item.isSearchQuery) R.drawable.ic_search else R.drawable.ic_history
            )
            holder.b.root.setOnClickListener {
                closeSearchOverlay()
                loadInActiveTab(item.url)
            }
            holder.b.btnInsertSuggestion.setOnClickListener {
                val fill = if (item.isSearchQuery) item.title else item.url
                binding.etSearchOverlay.setText(fill)
                binding.etSearchOverlay.setSelection(fill.length)
            }
        }

        override fun getItemCount(): Int = suggestionItems.size

        inner class VH(val b: ItemSuggestionBinding) : RecyclerView.ViewHolder(b.root)
    }

    // ==================== FULL-SCREEN CHROME TAB SWITCHER WITH LIVE THUMBNAILS & SWIPE-TO-CLOSE ====================

    private fun setupTabSwitcher() {
        tabGridAdapter = TabGridAdapter()
        binding.rvTabGrid.layoutManager = GridLayoutManager(this, 2)
        binding.rvTabGrid.adapter = tabGridAdapter

        // Swipe left or right on any tab card to close it smoothly with Undo!
        val swipeHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            0,
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val pos = vh.bindingAdapterPosition
                if (pos in displayedSwitcherTabs.indices) {
                    val closed = displayedSwitcherTabs[pos]
                    closeTabWithUndo(closed)
                }
            }
        })
        swipeHelper.attachToRecyclerView(binding.rvTabGrid)

        binding.btnSwitcherAddTab.setOnClickListener {
            closeTabSwitcher()
            openNewTab(prefs.homeUrl, isIncognito = switcherShowingIncognito)
        }

        binding.btnTabFilterNormal.setOnClickListener {
            switcherShowingIncognito = false
            refreshTabSwitcherGrid()
        }

        binding.btnTabFilterIncognito.setOnClickListener {
            switcherShowingIncognito = true
            refreshTabSwitcherGrid()
        }

        binding.btnSwitcherMore.setOnClickListener { anchor ->
            val popup = PopupMenu(this, anchor)
            popup.menu.add(0, 1, 0, if (switcherShowingIncognito) "Close all Incognito tabs" else "Close all tabs")
            popup.menu.add(0, 2, 1, getString(R.string.new_incognito_tab))
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        closeAllTabsInFilter(switcherShowingIncognito)
                        true
                    }
                    2 -> {
                        closeTabSwitcher()
                        openNewTab(prefs.homeUrl, isIncognito = true)
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }

        binding.etSearchTabs.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                switcherQuery = s?.toString()?.trim().orEmpty()
                refreshTabSwitcherGrid()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun openTabSwitcher() {
        activeTab?.let { captureTabThumbnail(it) }
        switcherShowingIncognito = activeTab?.isIncognito == true
        switcherQuery = ""
        binding.etSearchTabs.setText("")
        refreshTabSwitcherGrid()

        binding.tabSwitcherOverlay.visibility = View.VISIBLE
        updateIncognitoWindowSecurity()
        binding.tabSwitcherOverlay.alpha = 0f
        binding.tabSwitcherOverlay.scaleX = 0.96f
        binding.tabSwitcherOverlay.scaleY = 0.96f
        binding.tabSwitcherOverlay.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(170)
            .start()
    }

    private fun closeTabSwitcher() {
        if (binding.tabSwitcherOverlay.visibility != View.VISIBLE) return
        hideKeyboard()
        binding.tabSwitcherOverlay.animate()
            .alpha(0f)
            .scaleX(0.97f)
            .scaleY(0.97f)
            .setDuration(130)
            .withEndAction {
                binding.tabSwitcherOverlay.visibility = View.GONE
                binding.tabSwitcherOverlay.alpha = 1f
                binding.tabSwitcherOverlay.scaleX = 1f
                binding.tabSwitcherOverlay.scaleY = 1f
                updateIncognitoWindowSecurity()
            }
            .start()
    }

    private fun refreshTabSwitcherGrid() {
        updateIncognitoWindowSecurity()
        val normalCount = tabs.count { !it.isIncognito }
        val incogCount = tabs.count { it.isIncognito }
        binding.tvSwitcherNormalCount.text = "Tabs ($normalCount)"
        binding.tvSwitcherIncognitoCount.text = incogCount.toString()

        binding.btnTabFilterNormal.setBackgroundResource(
            if (!switcherShowingIncognito) R.drawable.bg_chip_pill_selected else R.drawable.bg_chip_pill
        )
        binding.btnTabFilterIncognito.setBackgroundResource(
            if (switcherShowingIncognito) R.drawable.bg_chip_pill_selected else R.drawable.bg_chip_pill
        )

        displayedSwitcherTabs.clear()
        displayedSwitcherTabs.addAll(
            tabs.filter { t ->
                t.isIncognito == switcherShowingIncognito &&
                    (switcherQuery.isEmpty() ||
                        t.title.contains(switcherQuery, ignoreCase = true) ||
                        t.url.contains(switcherQuery, ignoreCase = true))
            }
        )
        tabGridAdapter.notifyDataSetChanged()
        binding.tvEmptyTabs.visibility = if (displayedSwitcherTabs.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun captureTabThumbnail(tab: BrowserTab) {
        val wv = tab.webView ?: return
        if (wv.width <= 0 || wv.height <= 0) return
        try {
            val scale = 0.25f
            val bw = (wv.width * scale).toInt().coerceIn(120, 360)
            val bh = (wv.height * scale).toInt().coerceIn(160, 480)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            canvas.scale(bw.toFloat() / wv.width.toFloat(), bh.toFloat() / wv.height.toFloat())
            wv.draw(canvas)
            tab.thumbnail = bmp
        } catch (_: Throwable) {
        }
    }

    private fun closeTabWithUndo(tab: BrowserTab) {
        val savedUrl = tab.url
        val savedTitle = tab.title
        val savedIncog = tab.isIncognito
        val savedDesktop = tab.desktopMode

        closeTab(tab)
        refreshTabSwitcherGrid()

        Snackbar.make(binding.rootContainer, "Tab closed", Snackbar.LENGTH_LONG)
            .setAction("Undo") {
                val restored = BrowserTab(
                    id = UUID.randomUUID().toString(),
                    url = savedUrl,
                    title = savedTitle,
                    isIncognito = savedIncog,
                    desktopMode = savedDesktop
                )
                tabs.add(restored)
                updateTabCountBadge()
                if (binding.tabSwitcherOverlay.visibility == View.VISIBLE) {
                    refreshTabSwitcherGrid()
                } else {
                    switchToTab(restored)
                }
            }
            .show()
    }

    private fun closeAllTabsInFilter(incognitoOnly: Boolean) {
        val toClose = tabs.filter { it.isIncognito == incognitoOnly }
        for (t in toClose) {
            t.webView?.apply {
                stopLoading()
                destroy()
            }
            t.webView = null
            t.thumbnail = null
        }
        for (t in toClose) {
            translateJobs.remove(t.id)?.cancel()
            translateSessionTokens.remove(t.id)
            desktopScriptHandlers.remove(t.id)
            zoomScriptHandlers.remove(t.id)
        }
        tabs.removeAll(toClose)
        if (incognitoOnly) {
            cleanupIncognitoProfileIfEmpty()
        }
        if (tabs.isEmpty()) {
            closeTabSwitcher()
            openNewTab(prefs.homeUrl, isIncognito = false)
        } else {
            if (activeTab == null || tabs.none { it.id == activeTab?.id }) {
                switchToTab(tabs.last())
            }
            updateTabCountBadge()
            refreshTabSwitcherGrid()
        }
    }

    inner class TabGridAdapter : RecyclerView.Adapter<TabGridAdapter.VH>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemTabCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val tab = displayedSwitcherTabs[position]
            val isCurrent = tab.id == activeTab?.id
            holder.b.tabCardRoot.setBackgroundResource(
                if (isCurrent) R.drawable.bg_tab_card_active else R.drawable.bg_tab_card
            )
            holder.b.tvTabTitle.text = tab.title.ifBlank { "New Tab" }
            holder.b.tvTabUrl.text = tab.url.removePrefix("https://").removePrefix("http://").removePrefix("www.")
            holder.b.ivTabCardIcon.setImageResource(
                if (tab.isIncognito) R.drawable.ic_incognito else R.drawable.ic_globe
            )
            if (tab.thumbnail != null) {
                holder.b.ivTabThumbnail.setImageBitmap(tab.thumbnail)
            } else {
                holder.b.ivTabThumbnail.setImageDrawable(null)
            }

            holder.b.root.setOnClickListener {
                closeTabSwitcher()
                switchToTab(tab)
            }

            holder.b.btnCloseTab.setOnClickListener {
                closeTabWithUndo(tab)
            }
        }

        override fun getItemCount(): Int = displayedSwitcherTabs.size

        inner class VH(val b: ItemTabCardBinding) : RecyclerView.ViewHolder(b.root)
    }

    // ==================== FULLSCREEN ZOOMABLE IMAGE PREVIEW ====================

    private fun setupImagePreviewOverlay() {
        binding.btnCloseImagePreview.setOnClickListener { closeImagePreview() }
        binding.btnDownloadImagePreview.setOnClickListener {
            val url = previewedImageUrl ?: return@setOnClickListener
            downloadImageSmart(url)
        }
        binding.btnShareImagePreview.setOnClickListener {
            val url = previewedImageUrl ?: return@setOnClickListener
            shareOrCopyImage(url, copyToClipboard = false)
        }
    }

    private fun openImagePreview(imageUrl: String) {
        previewedImageUrl = imageUrl
        binding.ivPreviewZoomable.resetZoom()
        binding.ivPreviewZoomable.setImageDrawable(null)
        binding.imagePreviewOverlay.visibility = View.VISIBLE
        binding.imagePreviewOverlay.alpha = 0f
        binding.imagePreviewOverlay.animate().alpha(1f).setDuration(150).start()

        loadBitmapFromUrlOrData(imageUrl) { bmp ->
            if (bmp != null && previewedImageUrl == imageUrl) {
                previewedImageBitmap = bmp
                binding.ivPreviewZoomable.setImageBitmap(bmp)
            } else if (bmp == null && previewedImageUrl == imageUrl) {
                Toast.makeText(this, "Could not preview image", Toast.LENGTH_SHORT).show()
                closeImagePreview()
            }
        }
    }

    private fun closeImagePreview() {
        if (binding.imagePreviewOverlay.visibility != View.VISIBLE) return
        binding.imagePreviewOverlay.animate().alpha(0f).setDuration(120).withEndAction {
            binding.imagePreviewOverlay.visibility = View.GONE
            binding.imagePreviewOverlay.alpha = 1f
            binding.ivPreviewZoomable.setImageDrawable(null)
            previewedImageBitmap = null
            previewedImageUrl = null
        }.start()
    }

    // ==================== CHROME-STYLE LONG-PRESS CONTEXT MENU ====================

    private fun handleWebViewLongPress(wv: WebView): Boolean {
        val hit = wv.hitTestResult
        val type = hit.type
        val extra = hit.extra

        when (type) {
            WebView.HitTestResult.IMAGE_TYPE -> {
                if (!extra.isNullOrBlank()) {
                    showContextMenuDialog(imageUrl = extra, linkUrl = null, linkTitle = null)
                    return true
                }
            }
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                if (!extra.isNullOrBlank()) {
                    requestNodeHrefAndShowMenu(wv, fallbackImage = null, fallbackLink = extra)
                    return true
                }
            }
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                requestNodeHrefAndShowMenu(wv, fallbackImage = extra, fallbackLink = null)
                return true
            }
        }
        return false
    }

    private fun requestNodeHrefAndShowMenu(wv: WebView, fallbackImage: String?, fallbackLink: String?) {
        val handler = object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                val data = msg.data
                val linkUrl = data.getString("url")?.takeIf { it.isNotBlank() } ?: fallbackLink
                val title = data.getString("title")?.takeIf { it.isNotBlank() }
                val imgSrc = data.getString("src")?.takeIf { it.isNotBlank() } ?: fallbackImage
                if (!linkUrl.isNullOrBlank() || !imgSrc.isNullOrBlank()) {
                    showContextMenuDialog(imageUrl = imgSrc, linkUrl = linkUrl, linkTitle = title)
                }
            }
        }
        val msg = handler.obtainMessage()
        wv.requestFocusNodeHref(msg)
    }

    private fun showContextMenuDialog(imageUrl: String?, linkUrl: String?, linkTitle: String?) {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val b = DialogContextMenuBinding.inflate(LayoutInflater.from(this))
        dialog.setContentView(b.root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((resources.displayMetrics.widthPixels * 0.86f).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val headerTitle = when {
            !linkTitle.isNullOrBlank() -> linkTitle
            !linkUrl.isNullOrBlank() -> runCatching { Uri.parse(linkUrl).host }.getOrNull() ?: linkUrl
            else -> "Image"
        }
        val headerSub = linkUrl ?: imageUrl?.take(60).orEmpty()
        b.tvContextTitle.text = headerTitle
        b.tvContextSubtitle.text = headerSub.removePrefix("https://").removePrefix("http://")

        if (!imageUrl.isNullOrBlank()) {
            b.ivContextThumb.setImageResource(R.drawable.ic_image)
            loadBitmapFromUrlOrData(imageUrl) { bmp ->
                if (bmp != null && dialog.isShowing) {
                    b.ivContextThumb.setImageBitmap(bmp)
                }
            }
        } else {
            b.ivContextThumb.setImageResource(R.drawable.ic_globe)
        }

        fun addOption(label: String, action: () -> Unit) {
            val tv = TextView(this).apply {
                text = label
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                textSize = 15f
                val padH = (20 * resources.displayMetrics.density).toInt()
                val padV = (14 * resources.displayMetrics.density).toInt()
                setPadding(padH, padV, padH, padV)
                val outVal = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outVal, true)
                setBackgroundResource(outVal.resourceId)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    dialog.dismiss()
                    action()
                }
            }
            b.contextOptionsContainer.addView(tv)
        }

        // Link actions (Chrome order)
        if (!linkUrl.isNullOrBlank()) {
            addOption("Open in new tab") {
                openNewTab(linkUrl, isIncognito = false, parentId = activeTab?.id)
            }
            addOption("Open in Incognito tab") {
                openNewTab(linkUrl, isIncognito = true, parentId = activeTab?.id)
            }
            addOption("Preview page") {
                showPreviewPageBottomSheet(linkUrl)
            }
            addOption("Copy link address") {
                copyPlainText(linkUrl, "Link copied")
            }
            if (!linkTitle.isNullOrBlank()) {
                addOption("Copy link text") {
                    copyPlainText(linkTitle, "Link text copied")
                }
            }
            addOption("Download link") {
                startDirectDownload(linkUrl, contentDisposition = null, mimeType = null)
            }
            addOption("Add to bookmarks") {
                prefs.toggleBookmark(linkTitle ?: linkUrl, linkUrl)
                Toast.makeText(this, "Saved to bookmarks", Toast.LENGTH_SHORT).show()
            }
            addOption("Share link") {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, linkUrl)
                }
                startActivity(Intent.createChooser(share, "Share link"))
            }
        }

        // Image actions (Chrome order)
        if (!imageUrl.isNullOrBlank()) {
            if (!linkUrl.isNullOrBlank()) {
                val divider = View(this).apply {
                    setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.divider))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
                }
                b.contextOptionsContainer.addView(divider)
            }
            addOption("Open image in new tab") {
                openNewTab(imageUrl, isIncognito = activeTab?.isIncognito == true, parentId = activeTab?.id)
            }
            addOption("Preview image") {
                openImagePreview(imageUrl)
            }
            addOption("Copy image") {
                shareOrCopyImage(imageUrl, copyToClipboard = true)
            }
            addOption("Download image") {
                downloadImageSmart(imageUrl)
            }
            if (imageUrl.startsWith("http://") || imageUrl.startsWith("https://")) {
                addOption("Search image with Google Lens") {
                    val encoded = URLEncoder.encode(imageUrl, "UTF-8")
                    openNewTab("https://lens.google.com/uploadbyurl?url=$encoded", isIncognito = false, parentId = activeTab?.id)
                }
            }
            addOption("Share image") {
                shareOrCopyImage(imageUrl, copyToClipboard = false)
            }
        }

        dialog.show()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showPreviewPageBottomSheet(url: String) {
        val sheet = BottomSheetDialog(this)
        val b = BottomSheetPreviewPageBinding.inflate(LayoutInflater.from(this))
        sheet.setContentView(b.root)
        b.tvPreviewTitle.text = "Loading..."
        b.tvPreviewUrl.text = url.removePrefix("https://").removePrefix("http://")

        val miniWv = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                    b.tvPreviewTitle.text = view?.title?.ifBlank { "Preview" } ?: "Preview"
                    if (!loadedUrl.isNullOrBlank()) {
                        b.tvPreviewUrl.text = loadedUrl.removePrefix("https://").removePrefix("http://")
                    }
                }
            }
        }
        b.previewWebContainer.addView(
            miniWv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        miniWv.loadUrl(url)

        b.btnPreviewExpand.setOnClickListener {
            val target = miniWv.url ?: url
            sheet.dismiss()
            openNewTab(target, isIncognito = activeTab?.isIncognito == true, parentId = activeTab?.id)
        }
        b.btnPreviewClose.setOnClickListener { sheet.dismiss() }
        sheet.setOnDismissListener {
            miniWv.stopLoading()
            miniWv.destroy()
        }
        sheet.show()
    }

    private fun downloadImageSmart(imageUrl: String) {
        when {
            imageUrl.startsWith("data:", ignoreCase = true) -> {
                DownloadEngine.saveDataUriFileAsync(imageUrl, suggestedName = "image", mimeHint = "image/jpeg") { savedName ->
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            if (savedName != null) "Saved $savedName" else "Failed to save image",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            imageUrl.startsWith("blob:", ignoreCase = true) -> {
                downloadBlobFromWebView(activeTab?.webView, imageUrl, "image.jpg", "image/jpeg")
            }
            else -> {
                startDirectDownload(imageUrl, contentDisposition = null, mimeType = "image/jpeg")
            }
        }
    }

    private fun shareOrCopyImage(imageUrl: String, copyToClipboard: Boolean) {
        loadImageFileToCacheAsync(imageUrl) { file ->
            if (file == null) {
                Toast.makeText(this, "Could not load image", Toast.LENGTH_SHORT).show()
                return@loadImageFileToCacheAsync
            }
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            if (copyToClipboard) {
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newUri(contentResolver, "Image", uri))
                Toast.makeText(this, "Image copied", Toast.LENGTH_SHORT).show()
            } else {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "image/*"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(share, "Share image"))
            }
        }
    }

    private fun loadImageFileToCacheAsync(imageUrl: String, onDone: (File?) -> Unit) {
        val cookie = getCookieManagerForTab(activeTab).getCookie(imageUrl).orEmpty()
        val ref = activeTab?.url.orEmpty()
        lifecycleScope.launch(Dispatchers.IO) {
            val file = try {
                val outFile = File(cacheDir, "shared_img_${System.currentTimeMillis() % 10000}.jpg")
                if (imageUrl.startsWith("data:image", ignoreCase = true)) {
                    val comma = imageUrl.indexOf(',')
                    val bytes = Base64.decode(imageUrl.substring(comma + 1), Base64.DEFAULT)
                    outFile.writeBytes(bytes)
                } else {
                    val conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        instanceFollowRedirects = true
                        if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
                        if (ref.isNotBlank()) setRequestProperty("Referer", ref)
                    }
                    conn.inputStream.use { input ->
                        outFile.outputStream().use { out -> input.copyTo(out) }
                    }
                    conn.disconnect()
                }
                outFile
            } catch (_: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                onDone(file)
            }
        }
    }

    private fun loadBitmapFromUrlOrData(imageUrl: String, onDone: (Bitmap?) -> Unit) {
        val cookie = getCookieManagerForTab(activeTab).getCookie(imageUrl).orEmpty()
        val ref = activeTab?.url.orEmpty()
        lifecycleScope.launch(Dispatchers.IO) {
            val bmp = try {
                if (imageUrl.startsWith("data:image", ignoreCase = true)) {
                    val comma = imageUrl.indexOf(',')
                    val bytes = Base64.decode(imageUrl.substring(comma + 1), Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else {
                    val conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        instanceFollowRedirects = true
                        if (cookie.isNotBlank()) setRequestProperty("Cookie", cookie)
                        if (ref.isNotBlank()) setRequestProperty("Referer", ref)
                    }
                    val decoded = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                    conn.disconnect()
                    decoded
                }
            } catch (_: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                onDone(bmp)
            }
        }
    }

    private fun copyPlainText(text: String, toastMsg: String) {
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("ZeroBrowser", text))
        Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
    }

    // ==================== FIND IN PAGE, REFRESH & ROCK-SOLID BACK NAVIGATION ====================

    private fun setupFindBar() {
        binding.etFindQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                activeTab?.webView?.findAllAsync(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnFindPrev.setOnClickListener { activeTab?.webView?.findNext(false) }
        binding.btnFindNext.setOnClickListener { activeTab?.webView?.findNext(true) }
        binding.btnFindClose.setOnClickListener { closeFindBar() }
    }

    private fun openFindBar() {
        binding.findBar.visibility = View.VISIBLE
        binding.findBar.alpha = 0f
        binding.findBar.animate().alpha(1f).setDuration(140).start()
        binding.etFindQuery.requestFocus()
        showKeyboard(binding.etFindQuery)
        activeTab?.webView?.setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
            val shown = if (numberOfMatches == 0) 0 else activeMatchOrdinal + 1
            binding.tvFindCount.text = "$shown/$numberOfMatches"
        }
    }

    private fun closeFindBar() {
        activeTab?.webView?.clearMatches()
        binding.etFindQuery.setText("")
        binding.findBar.visibility = View.GONE
        hideKeyboard()
    }

    private fun setupZoomBar() {
        binding.sliderPageZoom.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || isUpdatingZoomSlider) return@addOnChangeListener
            val tab = activeTab ?: return@addOnChangeListener
            applyPageZoom(tab, value.toInt())
        }
        binding.btnZoomOut.setOnClickListener {
            val tab = activeTab ?: return@setOnClickListener
            applyPageZoom(tab, tab.pageZoomPercent - 10)
        }
        binding.btnZoomIn.setOnClickListener {
            val tab = activeTab ?: return@setOnClickListener
            applyPageZoom(tab, tab.pageZoomPercent + 10)
        }
        binding.btnZoomReset.setOnClickListener {
            val tab = activeTab ?: return@setOnClickListener
            applyPageZoom(tab, 100)
        }
    }

    private fun openZoomBar() {
        val tab = activeTab ?: return
        if (binding.findBar.visibility == View.VISIBLE) {
            closeFindBar()
        }
        updateZoomBarUi(tab.pageZoomPercent)
        binding.zoomBarContainer.visibility = View.VISIBLE
        binding.zoomBarContainer.alpha = 0f
        binding.zoomBarContainer.translationY = 24f
        binding.zoomBarContainer.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(150)
            .start()
    }

    private fun closeZoomBar() {
        if (binding.zoomBarContainer.visibility != View.VISIBLE) return
        binding.zoomBarContainer.animate().cancel()
        binding.zoomBarContainer.visibility = View.GONE
        binding.zoomBarContainer.alpha = 1f
        binding.zoomBarContainer.translationY = 0f
    }

    private fun updateZoomBarUi(percent: Int) {
        val snapped = (((percent.coerceIn(50, 300) + 2) / 5) * 5).coerceIn(50, 300)
        binding.tvZoomPercent.text = "$snapped %"
        isUpdatingZoomSlider = true
        binding.sliderPageZoom.value = snapped.toFloat()
        isUpdatingZoomSlider = false
        binding.btnZoomReset.alpha = if (snapped == 100) 0.45f else 1f
        binding.btnZoomReset.isEnabled = snapped != 100
        binding.btnZoomOut.alpha = if (snapped > 50) 1f else 0.35f
        binding.btnZoomOut.isEnabled = snapped > 50
        binding.btnZoomIn.alpha = if (snapped < 300) 1f else 0.35f
        binding.btnZoomIn.isEnabled = snapped < 300
    }

    private fun buildPageZoomScript(percent: Int): String {
        val p = percent.coerceIn(50, 300)
        return "(function(){try{if(window!==window.top)return;var p=$p;if(!window.__zbApplyZoom){window.__zbApplyZoom=function(pct){window.__zbZoomPct=pct;var css=(pct===100)?'':('html:not(:fullscreen){zoom:'+pct+'% !important;}');try{if(typeof CSSStyleSheet!=='undefined'&&'adoptedStyleSheets' in document){var sh=window.__zbZoomSheet;if(!sh){sh=new CSSStyleSheet();window.__zbZoomSheet=sh;}if(window.__zbZoomCss!==css){sh.replaceSync(css);window.__zbZoomCss=css;}var list=document.adoptedStyleSheets;var found=false;for(var i=0;i<list.length;i++){if(list[i]===sh){found=true;break;}}if(!found&&pct!==100){var arr=Array.prototype.slice.call(list);arr.push(sh);document.adoptedStyleSheets=arr;}}}catch(e1){}try{if(document.documentElement){var want=(pct===100)?'':(pct+'%');if(document.documentElement.style.zoom!==want){document.documentElement.style.zoom=want;}}}catch(e2){}};}window.__zbApplyZoom(p);if(!document.documentElement&&!window.__zbZoomObs){try{window.__zbZoomObs=new MutationObserver(function(){if(document.documentElement){window.__zbApplyZoom(window.__zbZoomPct);try{window.__zbZoomObs.disconnect();}catch(e){}window.__zbZoomObs=null;}});window.__zbZoomObs.observe(document,{childList:true});}catch(e3){}}if(!window.__zbZoomPs){window.__zbZoomPs=true;window.addEventListener('pageshow',function(){if(typeof window.__zbZoomPct==='number'){window.__zbApplyZoom(window.__zbZoomPct);}});}}catch(e){}})();"
    }

    private fun syncZoomDocumentStartScript(tab: BrowserTab, targetView: WebView? = tab.webView) {
        val wv = targetView ?: return
        runCatching { zoomScriptHandlers.remove(tab.id)?.remove() }
        if (tab.pageZoomPercent != 100 && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching {
                val handler = WebViewCompat.addDocumentStartJavaScript(
                    wv,
                    buildPageZoomScript(tab.pageZoomPercent),
                    setOf("*")
                )
                zoomScriptHandlers[tab.id] = handler
            }
        }
    }

    private fun applyPageZoom(tab: BrowserTab, requestedPercent: Int) {
        val snapped = (((requestedPercent.coerceIn(50, 300) + 2) / 5) * 5).coerceIn(50, 300)
        tab.pageZoomPercent = snapped
        val wv = tab.webView
        if (wv != null) {
            syncZoomDocumentStartScript(tab, wv)
            wv.evaluateJavascript(buildPageZoomScript(snapped), null)
        }
        if (tab.id == activeTab?.id) {
            updateZoomBarUi(snapped)
        }
    }

    private fun shareCurrentPage() {
        val tab = activeTab
        val liveUrl = tab?.webView?.url?.takeIf { it.isNotBlank() && !it.equals("about:blank", ignoreCase = true) }
            ?: tab?.url?.takeIf { it.isNotBlank() && !it.equals("about:blank", ignoreCase = true) }
            ?: ""
        if (liveUrl.isBlank()) {
            Toast.makeText(this, "Nothing to share", Toast.LENGTH_SHORT).show()
            return
        }
        val liveTitle = tab?.webView?.title?.takeIf { it.isNotBlank() }
            ?: tab?.title?.takeIf { it.isNotBlank() }
            ?: ""
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            if (liveTitle.isNotBlank()) {
                putExtra(Intent.EXTRA_SUBJECT, liveTitle)
            }
            putExtra(Intent.EXTRA_TEXT, liveUrl)
        }
        startActivity(Intent.createChooser(shareIntent, "Share"))
    }

    // ==================== CHROME-STYLE ON-DEMAND PAGE TRANSLATOR ====================

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTranslateBanner() {
        binding.btnTranslateSettings.setOnClickListener {
            cancelTranslateAutoHide()
            showTranslateLanguagePicker()
        }
        binding.btnTranslateUndo.setOnClickListener {
            val tab = activeTab ?: return@setOnClickListener
            undoPageTranslate(tab)
        }
        // Allow Chrome-like swipe-up on the banner to dismiss it without undoing translation
        var bannerDownY = 0f
        binding.translateBanner.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    bannerDownY = ev.rawY
                    cancelTranslateAutoHide()
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - bannerDownY
                    if (dy < 0f) {
                        v.translationY = dy
                    }
                    false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (v.translationY < -36f) {
                        hideTranslateBanner(animated = true)
                        true
                    } else {
                        v.animate().translationY(0f).setDuration(120).start()
                        if (activeTab?.isTranslated == true && activeTab?.isTranslating == false) {
                            scheduleTranslateAutoHide()
                        }
                        false
                    }
                }
                else -> false
            }
        }
    }

    private fun showTranslateBanner(
        title: String,
        subtitle: String,
        loading: Boolean,
        autoHide: Boolean = false
    ) {
        cancelTranslateAutoHide()
        binding.tvTranslateTitle.text = title
        binding.tvTranslateSubtitle.text = subtitle
        binding.progressTranslate.visibility = if (loading) View.VISIBLE else View.GONE
        binding.btnTranslateUndo.visibility = if (loading) View.GONE else View.VISIBLE

        if (binding.translateBanner.visibility != View.VISIBLE) {
            binding.translateBanner.visibility = View.VISIBLE
            binding.translateBanner.alpha = 0f
            binding.translateBanner.translationY = -28f
            binding.translateBanner.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(160)
                .start()
        } else {
            binding.translateBanner.translationY = 0f
            binding.translateBanner.alpha = 1f
        }
        if (autoHide) {
            scheduleTranslateAutoHide()
        }
    }

    private fun hideTranslateBanner(animated: Boolean = false) {
        cancelTranslateAutoHide()
        if (binding.translateBanner.visibility != View.VISIBLE) return
        binding.translateBanner.animate().cancel()
        if (animated) {
            binding.translateBanner.animate()
                .alpha(0f)
                .translationY(-36f)
                .setDuration(140)
                .withEndAction {
                    binding.translateBanner.visibility = View.GONE
                    binding.translateBanner.alpha = 1f
                    binding.translateBanner.translationY = 0f
                }
                .start()
        } else {
            binding.translateBanner.visibility = View.GONE
            binding.translateBanner.alpha = 1f
            binding.translateBanner.translationY = 0f
        }
    }

    private fun scheduleTranslateAutoHide() {
        cancelTranslateAutoHide()
        val r = Runnable { hideTranslateBanner(animated = true) }
        translateAutoHideRunnable = r
        uiHandler.postDelayed(r, 9500L)
    }

    private fun cancelTranslateAutoHide() {
        translateAutoHideRunnable?.let { uiHandler.removeCallbacks(it) }
        translateAutoHideRunnable = null
    }

    private fun onTranslateMenuClicked() {
        val tab = activeTab ?: return
        val wv = tab.webView
        val url = wv?.url ?: tab.url
        if (wv == null || !url.startsWith("http", ignoreCase = true)) {
            Toast.makeText(this, "Open a webpage to translate", Toast.LENGTH_SHORT).show()
            return
        }
        val preferredLang = prefs.translateTargetLang
        // If already translated into the current preferred language, re-show the banner so user can Undo or change language
        if (tab.isTranslated && !tab.isTranslating && tab.activeTranslatedLangCode.equals(preferredLang, ignoreCase = true)) {
            val srcLabel = PageTranslator.getLanguageDisplayName(tab.detectedSourceLangCode)
            val dstLabel = PageTranslator.getLanguageDisplayName(preferredLang)
            showTranslateBanner(
                title = getString(R.string.page_translated),
                subtitle = "$srcLabel to $dstLabel",
                loading = false,
                autoHide = true
            )
            return
        }
        startPageTranslation(tab, preferredLang)
    }

    private fun startPageTranslation(tab: BrowserTab, targetLangCode: String) {
        val wv = tab.webView ?: return
        translateJobs.remove(tab.id)?.cancel()

        val token = System.nanoTime()
        translateSessionTokens[tab.id] = token
        tab.isTranslating = true
        tab.activeTranslatedLangCode = targetLangCode

        val srcLabel = PageTranslator.getLanguageDisplayName(tab.detectedSourceLangCode)
        val dstLabel = PageTranslator.getLanguageDisplayName(targetLangCode)
        if (tab.id == activeTab?.id) {
            showTranslateBanner(
                title = getString(R.string.translating_page),
                subtitle = "$srcLabel to $dstLabel",
                loading = true,
                autoHide = false
            )
        }

        // Inject DOM translator helper + extract original text nodes cleanly in-place
        val safeTabId = JSONObject.quote(tab.id)
        val safeTarget = JSONObject.quote(targetLangCode)
        wv.evaluateJavascript(TRANSLATE_DOM_ENGINE_JS, null)
        wv.evaluateJavascript("window.__zbStartTranslate && window.__zbStartTranslate($safeTabId, $token, $safeTarget);", null)
    }

    private fun undoPageTranslate(tab: BrowserTab) {
        translateJobs.remove(tab.id)?.cancel()
        translateSessionTokens[tab.id] = System.nanoTime()
        tab.isTranslating = false
        tab.isTranslated = false
        tab.activeTranslatedLangCode = null
        tab.webView?.evaluateJavascript("window.__zbUndoTranslate && window.__zbUndoTranslate();", null)
        if (tab.id == activeTab?.id) {
            hideTranslateBanner(animated = true)
        }
    }

    private fun showTranslateLanguagePicker() {
        val currentCode = prefs.translateTargetLang
        val langs = PageTranslator.SUPPORTED_LANGUAGES
        val labels = langs.map { item ->
            if (item.name.equals(item.nativeName, ignoreCase = true)) {
                item.name
            } else {
                "${item.name} (${item.nativeName})"
            }
        }.toTypedArray()
        val checkedIndex = langs.indexOfFirst { it.code.equals(currentCode, ignoreCase = true) }.coerceAtLeast(0)

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.choose_language))
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val chosen = langs[which]
                // Persist permanently across app restarts (default English until user changes it)
                prefs.translateTargetLang = chosen.code
                dialog.dismiss()
                val tab = activeTab
                if (tab != null) {
                    startPageTranslation(tab, chosen.code)
                }
            }
            .setNegativeButton(getString(R.string.cancel)) { dialog, _ ->
                dialog.dismiss()
                if (activeTab?.isTranslated == true && activeTab?.isTranslating == false) {
                    scheduleTranslateAutoHide()
                }
            }
            .show()
    }

    private fun handleExtractedTranslationPayload(
        tabId: String,
        token: Long,
        targetLang: String,
        nodesJson: String,
        isMutationUpdate: Boolean
    ) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        if (translateSessionTokens[tabId] != token) return

        val items = ArrayList<PageTranslator.TextNodeItem>()
        try {
            val arr = JSONArray(nodesJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optInt("i", -1)
                val txt = obj.optString("t", "")
                if (id >= 0 && txt.isNotBlank()) {
                    items.add(PageTranslator.TextNodeItem(id, txt))
                }
            }
        } catch (_: Exception) {
        }

        if (items.isEmpty()) {
            if (!isMutationUpdate) {
                runOnUiThread {
                    if (translateSessionTokens[tabId] != token) return@runOnUiThread
                    tab.isTranslating = false
                    tab.isTranslated = true
                    val srcLabel = PageTranslator.getLanguageDisplayName(tab.detectedSourceLangCode)
                    val dstLabel = PageTranslator.getLanguageDisplayName(targetLang)
                    if (tab.id == activeTab?.id) {
                        showTranslateBanner(
                            title = getString(R.string.page_translated),
                            subtitle = "$srcLabel to $dstLabel",
                            loading = false,
                            autoHide = true
                        )
                    }
                }
            }
            return
        }

        val job = lifecycleScope.launch {
            var anyApplied = false
            val detectedCode = PageTranslator.translateNodesProgressive(items, targetLang) { batchResult ->
                if (translateSessionTokens[tabId] != token) return@translateNodesProgressive
                if (!batchResult.detectedSourceCode.isNullOrBlank()) {
                    tab.detectedSourceLangCode = batchResult.detectedSourceCode
                }
                val outArr = JSONArray()
                for ((nodeId, translated) in batchResult.items) {
                    outArr.put(JSONObject().apply {
                        put("i", nodeId)
                        put("t", translated)
                    })
                }
                anyApplied = true
                val encodedJson = JSONObject.quote(outArr.toString())
                withContext(Dispatchers.Main) {
                    if (translateSessionTokens[tabId] != token) return@withContext
                    tab.webView?.evaluateJavascript(
                        "window.__zbApplyTranslations && window.__zbApplyTranslations($encodedJson);",
                        null
                    )
                    if (!isMutationUpdate && tab.id == activeTab?.id && binding.translateBanner.visibility == View.VISIBLE) {
                        val srcLabel = PageTranslator.getLanguageDisplayName(tab.detectedSourceLangCode)
                        val dstLabel = PageTranslator.getLanguageDisplayName(targetLang)
                        binding.tvTranslateSubtitle.text = "$srcLabel to $dstLabel"
                    }
                }
            }

            if (translateSessionTokens[tabId] != token) return@launch
            if (!detectedCode.isNullOrBlank()) {
                tab.detectedSourceLangCode = detectedCode
            }

            if (!isMutationUpdate) {
                withContext(Dispatchers.Main) {
                    if (translateSessionTokens[tabId] != token) return@withContext
                    tab.isTranslating = false
                    if (anyApplied) {
                        tab.isTranslated = true
                        val srcLabel = PageTranslator.getLanguageDisplayName(tab.detectedSourceLangCode)
                        val dstLabel = PageTranslator.getLanguageDisplayName(targetLang)
                        if (tab.id == activeTab?.id) {
                            showTranslateBanner(
                                title = getString(R.string.page_translated),
                                subtitle = "$srcLabel to $dstLabel",
                                loading = false,
                                autoHide = true
                            )
                        }
                    } else {
                        tab.isTranslated = false
                        if (tab.id == activeTab?.id) {
                            hideTranslateBanner(animated = true)
                            Toast.makeText(
                                this@MainActivity,
                                "Translation failed • Check connection",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            }
        }
        if (!isMutationUpdate) {
            translateJobs[tabId] = job
        }
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.setColorSchemeColors(ContextCompat.getColor(this, R.color.accent_blue))
        binding.swipeRefresh.activeWebViewProvider = { activeTab?.webView as? ZeroWebView }
        binding.swipeRefresh.setOnRefreshListener {
            activeTab?.webView?.reload()
        }
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            val wv = activeTab?.webView
            if (wv is ZeroWebView) {
                wv.shouldBlockPullToRefresh()
            } else {
                wv != null && wv.scrollY > 0
            }
        }
    }

    /**
     * Permanently enabled Back Callback (NEVER sets isEnabled = false!)
     * Exact Chrome flow: Fullscreen -> ImagePreview -> TabSwitcher -> Search -> Find -> WebView Back -> Backup URL Stack -> Child-Tab Back-to-Parent -> Minimize cleanly.
     */
    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customFullscreenView != null) {
                    exitFullscreenVideo()
                    return
                }
                if (binding.imagePreviewOverlay.visibility == View.VISIBLE) {
                    closeImagePreview()
                    return
                }
                if (binding.tabSwitcherOverlay.visibility == View.VISIBLE) {
                    closeTabSwitcher()
                    return
                }
                if (binding.searchOverlay.visibility == View.VISIBLE) {
                    closeSearchOverlay()
                    return
                }
                if (binding.zoomBarContainer.visibility == View.VISIBLE) {
                    closeZoomBar()
                    return
                }
                if (binding.findBar.visibility == View.VISIBLE) {
                    closeFindBar()
                    return
                }

                val current = activeTab
                val wv = current?.webView
                if (wv != null && wv.canGoBack()) {
                    wv.goBack()
                    return
                }

                // Fallback against ad-redirect sites that overwrite WebView history
                if (current != null && current.urlBackStack.isNotEmpty()) {
                    val prevUrl = current.urlBackStack.removeLast()
                    if (prevUrl.isNotBlank() && prevUrl != current.url) {
                        current.url = prevUrl
                        wv?.loadUrl(prevUrl)
                        displayCleanUrl(prevUrl)
                        return
                    }
                }

                // Exact Chrome Child-Tab Back: closes child tab (5 -> 4) & returns immediately to Parent Tab at exact scroll!
                if (current != null && current.parentTabId != null) {
                    val parent = tabs.firstOrNull { it.id == current.parentTabId }
                    closeTab(current, preferredNextTab = parent)
                    return
                }

                if (tabs.size > 1 && current != null) {
                    closeTab(current)
                    return
                }

                // Minimize cleanly without disabling Back callback on Android 12-16!
                moveTaskToBack(true)
            }
        })
    }

    // ==================== OVERFLOW MENU ====================

    private fun showOverflowMenu(anchor: View) {
        val menuBinding = PopupOverflowMenuBinding.inflate(LayoutInflater.from(this))
        val menuWidthPx = (236 * resources.displayMetrics.density).toInt()
        val popup = PopupWindow(
            menuBinding.root,
            menuWidthPx,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 16f
            animationStyle = R.style.ZeroPopupAnimation
        }

        val tab = activeTab
        val wv = tab?.webView

        val canBack = wv?.canGoBack() == true || (tab?.urlBackStack?.isNotEmpty() == true)
        val canForward = wv?.canGoForward() == true
        menuBinding.menuBack.alpha = if (canBack) 1f else 0.35f
        menuBinding.menuBack.isEnabled = canBack
        menuBinding.menuForward.alpha = if (canForward) 1f else 0.35f
        menuBinding.menuForward.isEnabled = canForward

        val currentUrl = tab?.url.orEmpty()
        val bookmarked = prefs.isBookmarked(currentUrl)
        menuBinding.menuBookmark.setImageResource(
            if (bookmarked) R.drawable.ic_star_filled else R.drawable.ic_star_outline
        )

        val adBlockOn = prefs.adBlockEnabled
        menuBinding.menuAdBlock.setColorFilter(
            ContextCompat.getColor(this, if (adBlockOn) R.color.accent_blue else R.color.icon_tint)
        )
        if (adBlockOn) {
            val blocked = tab?.blockedAdsCount?.get() ?: 0
            menuBinding.tvMenuAdBlockStat.text = "Ad blocker ON • $blocked blocked (${NativeAdBlocker.ruleCount()} rules)"
            menuBinding.tvMenuAdBlockStat.visibility = View.VISIBLE
        } else {
            menuBinding.tvMenuAdBlockStat.visibility = View.GONE
        }

        menuBinding.menuReload.setImageResource(if (isPageLoading) R.drawable.ic_close else R.drawable.ic_refresh)
        menuBinding.cbDesktopSite.isChecked = tab?.desktopMode == true

        menuBinding.menuBack.setOnClickListener {
            if (wv?.canGoBack() == true) {
                wv.goBack()
            } else if (tab != null && tab.urlBackStack.isNotEmpty()) {
                val prev = tab.urlBackStack.removeLast()
                tab.url = prev
                wv?.loadUrl(prev)
            }
            popup.dismiss()
        }
        menuBinding.menuForward.setOnClickListener {
            wv?.goForward()
            popup.dismiss()
        }
        menuBinding.menuBookmark.setOnClickListener {
            if (currentUrl.isNotBlank()) {
                val added = prefs.toggleBookmark(tab?.title.orEmpty(), currentUrl)
                Toast.makeText(this, if (added) "Bookmark saved" else "Bookmark removed", Toast.LENGTH_SHORT).show()
            }
            popup.dismiss()
        }
        menuBinding.menuAdBlock.setOnClickListener {
            val newState = !prefs.adBlockEnabled
            prefs.adBlockEnabled = newState
            lastAdBlockEnabled = newState
            if (newState) {
                AdBlockManager.ensureFiltersIfNeeded(this)
            }
            Toast.makeText(
                this,
                if (newState) "Ad blocker ON (${NativeAdBlocker.ruleCount()} rules)" else "Ad blocker OFF",
                Toast.LENGTH_SHORT
            ).show()
            popup.dismiss()
            tab?.blockedAdsCount?.set(0)
            wv?.apply {
                clearCache(false)
                reload()
            }
        }
        menuBinding.menuReload.setOnClickListener {
            if (isPageLoading) wv?.stopLoading() else wv?.reload()
            popup.dismiss()
        }

        menuBinding.itemNewTab.setOnClickListener {
            popup.dismiss()
            openNewTab(prefs.homeUrl, isIncognito = false)
        }
        menuBinding.itemIncognito.setOnClickListener {
            popup.dismiss()
            openNewTab(prefs.homeUrl, isIncognito = true)
        }
        menuBinding.itemHistory.setOnClickListener {
            popup.dismiss()
            urlPickerLauncher.launch(
                Intent(this, HistoryBookmarksActivity::class.java)
                    .putExtra(HistoryBookmarksActivity.EXTRA_BOOKMARKS, false)
            )
        }
        menuBinding.itemDownloads.setOnClickListener {
            popup.dismiss()
            startActivity(Intent(this, DownloadsActivity::class.java))
        }
        menuBinding.itemBookmarks.setOnClickListener {
            popup.dismiss()
            urlPickerLauncher.launch(
                Intent(this, HistoryBookmarksActivity::class.java)
                    .putExtra(HistoryBookmarksActivity.EXTRA_BOOKMARKS, true)
            )
        }
        menuBinding.itemZoom.setOnClickListener {
            popup.dismiss()
            openZoomBar()
        }
        menuBinding.itemShare.setOnClickListener {
            popup.dismiss()
            shareCurrentPage()
        }
        menuBinding.itemDesktop.setOnClickListener {
            if (tab != null) {
                toggleDesktopMode(tab)
            }
            popup.dismiss()
        }
        menuBinding.itemFindInPage.setOnClickListener {
            popup.dismiss()
            openFindBar()
        }
        menuBinding.itemTranslate.setOnClickListener {
            popup.dismiss()
            onTranslateMenuClicked()
        }
        menuBinding.itemSettings.setOnClickListener {
            popup.dismiss()
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        val rightMarginPx = (6 * resources.displayMetrics.density).toInt()
        val offsetX = -(menuWidthPx - anchor.width + rightMarginPx)
        val offsetY = (-40 * resources.displayMetrics.density).toInt()
        popup.showAsDropDown(anchor, offsetX, offsetY, Gravity.START)
    }

    // ==================== TAB LIFECYCLE & SMART FREEZING ====================

    private fun openNewTab(url: String, isIncognito: Boolean, parentId: String? = null, autoLoad: Boolean = true): BrowserTab {
        activeTab?.let { captureTabThumbnail(it) }
        val tab = BrowserTab(
            id = UUID.randomUUID().toString(),
            url = url,
            title = if (isIncognito) "Incognito" else "New Tab",
            isIncognito = isIncognito,
            parentTabId = parentId
        )
        tabs.add(tab)
        switchToTab(tab, animateSlideUp = parentId != null)
        if (autoLoad && url.isNotBlank()) {
            tab.webView?.loadUrl(url)
        }
        enforceSmartTabFreezing()
        return tab
    }

    private fun switchToTab(tab: BrowserTab, animateSlideUp: Boolean = false) {
        activeTab?.webView?.let { oldWv ->
            stopMediaStreamsInWebView(oldWv)
            oldWv.onPause()
        }

        activeTab = tab
        tab.lastActiveTime = System.currentTimeMillis()

        val wasNewOrHibernated = (tab.webView == null)
        if (tab.webView == null) {
            tab.webView = createConfiguredWebView(tab)
            tab.isHibernated = false
            if (tab.url.isNotBlank()) {
                tab.webView?.loadUrl(tab.url)
            }
        }

        val wv = tab.webView!!
        binding.webViewContainer.removeAllViews()
        (wv.parent as? ViewGroup)?.removeView(wv)
        binding.webViewContainer.addView(
            wv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        if (animateSlideUp) {
            wv.translationY = 48f
            wv.alpha = 0.85f
            wv.animate().translationY(0f).alpha(1f).setDuration(160).start()
        } else if (wasNewOrHibernated) {
            wv.alpha = 0.92f
            wv.animate().alpha(1f).setDuration(110).start()
        }
        wv.onResume()

        closeZoomBar()
        hideTranslateBanner(animated = false)
        if (tab.isTranslating) {
            val srcLabel = PageTranslator.getLanguageDisplayName(tab.detectedSourceLangCode)
            val dstLabel = PageTranslator.getLanguageDisplayName(tab.activeTranslatedLangCode ?: prefs.translateTargetLang)
            showTranslateBanner(getString(R.string.translating_page), "$srcLabel to $dstLabel", loading = true, autoHide = false)
        }
        updateTabCountBadge()
        displayCleanUrl(tab.url)
        updateSiteIndicator(tab)
        updateIncognitoWindowSecurity()
        enforceSmartTabFreezing()
    }

    private fun enforceSmartTabFreezing() {
        val maxLiveTabs = 5
        val parentOfActive = activeTab?.parentTabId
        val liveTabs = tabs.filter {
            it.webView != null && it.id != activeTab?.id && it.id != parentOfActive
        }.sortedBy { it.lastActiveTime }
        val totalLive = tabs.count { it.webView != null }
        val excess = totalLive - maxLiveTabs
        if (excess > 0) {
            for (i in 0 until excess.coerceAtMost(liveTabs.size)) {
                val victim = liveTabs[i]
                captureTabThumbnail(victim)
                victim.webView?.apply {
                    stopLoading()
                    onPause()
                    destroy()
                }
                desktopScriptHandlers.remove(victim.id)
                zoomScriptHandlers.remove(victim.id)
                victim.webView = null
                victim.isHibernated = true
            }
        }
    }

    private fun closeTab(tab: BrowserTab, preferredNextTab: BrowserTab? = null) {
        val idx = tabs.indexOfFirst { it.id == tab.id }
        if (idx == -1) return
        tab.webView?.apply {
            stopMediaStreamsInWebView(this)
            stopLoading()
            destroy()
        }
        translateJobs.remove(tab.id)?.cancel()
        translateSessionTokens.remove(tab.id)
        desktopScriptHandlers.remove(tab.id)
        zoomScriptHandlers.remove(tab.id)
        tab.webView = null
        tab.thumbnail = null
        tabs.removeAt(idx)
        if (tab.isIncognito) {
            cleanupIncognitoProfileIfEmpty()
        }

        if (tabs.isEmpty()) {
            openNewTab(prefs.homeUrl, isIncognito = false)
        } else if (activeTab?.id == tab.id) {
            val next = if (preferredNextTab != null && tabs.any { it.id == preferredNextTab.id }) {
                preferredNextTab
            } else {
                tabs[idx.coerceAtMost(tabs.lastIndex)]
            }
            switchToTab(next)
        } else {
            updateTabCountBadge()
        }
    }

    private fun updateTabCountBadge() {
        val sameModeCount = tabs.count { it.isIncognito == (activeTab?.isIncognito == true) }
        val displayCount = if (sameModeCount > 0) sameModeCount else tabs.size
        binding.tvTabCount.text = if (displayCount > 99) ":D" else displayCount.toString()
        binding.tvTabCount.animate().scaleX(1.12f).scaleY(1.12f).setDuration(80).withEndAction {
            binding.tvTabCount.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
        }.start()
    }

    private fun loadInActiveTab(url: String) {
        val tab = activeTab ?: return
        if (tab.url.startsWith("http") && tab.url != url) {
            pushBackupUrl(tab, tab.url)
        }
        showPendingNavigation(tab, url)
        tab.webView?.loadUrl(url)
    }

    private fun pushBackupUrl(tab: BrowserTab, url: String) {
        if (url.isBlank() || !url.startsWith("http")) return
        if (tab.urlBackStack.lastOrNull() != url) {
            tab.urlBackStack.addLast(url)
            if (tab.urlBackStack.size > 20) tab.urlBackStack.removeFirst()
        }
    }

    /**
     * Chrome-like Instant URL Bar Feedback: shows the tapped URL & progress bar immediately
     * without waiting for DNS/server response.
     */
    private fun showPendingNavigation(tab: BrowserTab, targetUrl: String) {
        if (!targetUrl.startsWith("http://", ignoreCase = true) && !targetUrl.startsWith("https://", ignoreCase = true)) {
            return
        }
        tab.url = targetUrl
        if (tab.id == activeTab?.id) {
            isPageLoading = true
            binding.pageProgress.visibility = View.VISIBLE
            if (binding.pageProgress.progress < 15) {
                binding.pageProgress.setProgressCompat(15, true)
            }
            displayCleanUrl(targetUrl)
            updateSiteIndicator(tab)
        }
    }

    private fun displayCleanUrl(url: String) {
        if (url.isBlank()) {
            binding.tvUrlDisplay.text = getString(R.string.search_or_url_hint)
            return
        }
        val formatted = try {
            val uri = Uri.parse(url)
            val host = uri.host?.removePrefix("www.") ?: ""
            val path = uri.path?.takeIf { it != "/" && it.isNotBlank() }.orEmpty()
            if (host.isNotBlank()) "$host$path" else url.removePrefix("https://").removePrefix("http://")
        } catch (_: Exception) {
            url.removePrefix("https://").removePrefix("http://")
        }
        binding.tvUrlDisplay.text = formatted
    }

    private fun updateSiteIndicator(tab: BrowserTab) {
        val icon = when {
            tab.isIncognito -> R.drawable.ic_incognito
            tab.url.startsWith("https://") -> R.drawable.ic_tune
            else -> R.drawable.ic_globe
        }
        binding.ivSiteIcon.setImageResource(icon)
    }

    // ==================== HIGH-SPEED WEBVIEW ENGINE ====================

    private fun isAdBlockActiveForHost(host: String?): Boolean {
        return prefs.adBlockEnabled && !prefs.isAdBlockPausedForHost(host)
    }

    private fun startDirectDownload(url: String, contentDisposition: String?, mimeType: String?) {
        requestNotificationPermissionIfNeeded()

        // 1. Handle blob: URLs (online-camera.com, AI tools, WhatsApp Web, audio/video recorders) via Raw Blob Map + Chunked Bridge!
        if (url.startsWith("blob:", ignoreCase = true)) {
            val candidate = DownloadEngine.resolveCandidateFileName(url, contentDisposition, mimeType)
            downloadBlobFromWebView(activeTab?.webView, url, candidate, mimeType)
            return
        }

        // 2. Handle data: / Base64 URI downloads natively for ANY format (image, video, audio, pdf, zip, etc.)
        if (url.startsWith("data:", ignoreCase = true)) {
            val candidate = DownloadEngine.resolveCandidateFileName(url, contentDisposition, mimeType)
            DownloadEngine.saveDataUriFileAsync(url, suggestedName = candidate, mimeHint = mimeType) { savedName ->
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (savedName != null) "Saved $savedName" else "Failed to save file",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            return
        }

        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            Toast.makeText(this, "Unsupported download link", Toast.LENGTH_SHORT).show()
            return
        }

        val ua = activeTab?.webView?.settings?.userAgentString ?: WebSettings.getDefaultUserAgent(this)
        val cookies = getCookieManagerForTab(activeTab).getCookie(url).orEmpty()
        val referer = activeTab?.url.orEmpty()
        val candidateName = DownloadEngine.resolveCandidateFileName(url, contentDisposition, mimeType)

        fun launchTask(finalFileName: String, chosenMode: DownloadMode) {
            val cleanName = finalFileName.trim().ifBlank { candidateName }
            val task = DownloadEngine.enqueue(
                url = url,
                userAgent = ua,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                cookies = cookies,
                referer = referer,
                preferredFileName = cleanName,
                modeOverride = chosenMode
            )
            if (task != null) {
                Toast.makeText(this, "Downloading ${task.fileName}", Toast.LENGTH_SHORT).show()
            }
        }

        if (prefs.askBeforeDownload) {
            showDownloadConfirmSheet(
                url = url,
                candidateName = candidateName,
                mimeType = mimeType,
                onConfirm = { chosenName, chosenMode ->
                    launchTask(chosenName, chosenMode)
                }
            )
        } else if (DownloadEngine.fileAlreadyExists(candidateName)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.download_again_title))
                .setMessage("Do you want to download $candidateName again?")
                .setNegativeButton(getString(R.string.cancel), null)
                .setPositiveButton(getString(R.string.download_again_action)) { _, _ ->
                    launchTask(candidateName, prefs.downloadMode)
                }
                .show()
        } else {
            launchTask(candidateName, prefs.downloadMode)
        }
    }

    private fun showDownloadConfirmSheet(
        url: String,
        candidateName: String,
        mimeType: String?,
        onConfirm: (fileName: String, mode: DownloadMode) -> Unit
    ) {
        val sheet = BottomSheetDialog(this)
        val b = BottomSheetDownloadConfirmBinding.inflate(LayoutInflater.from(this))
        sheet.setContentView(b.root)

        val host = runCatching { Uri.parse(url).host?.removePrefix("www.") }.getOrNull().orEmpty()
        val alreadyExists = DownloadEngine.fileAlreadyExists(candidateName)
        val resolvedMime = DownloadEngine.resolveAccurateMime(candidateName, mimeType)

        b.tvConfirmTitle.text = if (alreadyExists) getString(R.string.download_again_title) else "Download file"
        b.tvConfirmSourceHost.text = host.ifBlank { "Direct download" }
        b.tvDuplicateWarning.visibility = if (alreadyExists) View.VISIBLE else View.GONE
        b.btnConfirmStart.text = if (alreadyExists) getString(R.string.download_again_action) else getString(R.string.download_action)

        val lowerName = candidateName.lowercase()
        val iconRes = when {
            resolvedMime.startsWith("video/") || lowerName.endsWith(".mp4") || lowerName.endsWith(".mkv") || lowerName.endsWith(".webm") -> R.drawable.ic_video
            resolvedMime.startsWith("image/") || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".png") || lowerName.endsWith(".webp") -> R.drawable.ic_image
            resolvedMime.startsWith("audio/") || lowerName.endsWith(".mp3") || lowerName.endsWith(".m4a") || lowerName.endsWith(".wav") -> R.drawable.ic_audio
            else -> R.drawable.ic_file
        }
        b.ivConfirmFileIcon.setImageResource(iconRes)

        b.etConfirmFileName.setText(candidateName)
        b.etConfirmFileName.setSelection(candidateName.length)

        var selectedMode = prefs.downloadMode
        val initialBtnId = when (selectedMode) {
            DownloadMode.FAST -> R.id.btnConfirmFast
            DownloadMode.MAX -> R.id.btnConfirmMax
            DownloadMode.NORMAL -> R.id.btnConfirmNormal
        }
        b.toggleConfirmSpeed.check(initialBtnId)
        b.tvConfirmSpeedHint.text = selectedMode.label

        b.toggleConfirmSpeed.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            selectedMode = when (checkedId) {
                R.id.btnConfirmFast -> DownloadMode.FAST
                R.id.btnConfirmMax -> DownloadMode.MAX
                else -> DownloadMode.NORMAL
            }
            b.tvConfirmSpeedHint.text = selectedMode.label
        }

        b.btnConfirmCancel.setOnClickListener { sheet.dismiss() }
        b.btnConfirmStart.setOnClickListener {
            val entered = b.etConfirmFileName.text?.toString()?.trim().orEmpty().ifBlank { candidateName }
            sheet.dismiss()
            onConfirm(entered, selectedMode)
        }

        sheet.show()
    }

    private fun downloadBlobFromWebView(wv: WebView?, blobUrl: String, suggestedName: String, mimeType: String?) {
        if (wv == null) {
            Toast.makeText(this, "Unable to save file", Toast.LENGTH_SHORT).show()
            return
        }
        val safeUrl = blobUrl.replace("\\", "\\\\").replace("'", "\\'")
        val safeName = suggestedName.replace("\\", "\\\\").replace("'", "\\'")
        val safeMime = mimeType.orEmpty().replace("\\", "\\\\").replace("'", "\\'")
        // Ensure hook exists, then read raw Blob (from __zbBlobMap -> fetch -> XHR) and stream in 256KB Base64 chunks!
        wv.evaluateJavascript(BLOB_DOWNLOAD_HOOK_JS, null)
        val invokeJs = "if(window.__zbDownloadBlob){window.__zbDownloadBlob('$safeUrl','$safeName','$safeMime');}"
        wv.evaluateJavascript(invokeJs, null)
    }

    inner class ScrollGuardBridge(private val webView: ZeroWebView) {
        @JavascriptInterface
        fun onPageOverscrollPolicy(blocked: Boolean) {
            webView.pagePullBlocked = blocked
        }

        @JavascriptInterface
        fun onTouchGuard(blocked: Boolean, inSubframe: Boolean) {
            if (blocked) {
                webView.domPullBlocked = true
            }
            if (inSubframe) {
                webView.touchInSubframe = true
            }
        }

        @JavascriptInterface
        fun onTouchPrevented() {
            webView.jsPreventedTouchMove = true
        }
    }

    inner class TranslateBridge {
        @JavascriptInterface
        fun onExtractedNodes(tabId: String, tokenStr: String, targetLang: String, nodesJson: String, isMutation: Boolean) {
            val token = tokenStr.toLongOrNull() ?: return
            handleExtractedTranslationPayload(tabId, token, targetLang, nodesJson, isMutation)
        }
    }

    inner class BlobBridge {
        @JavascriptInterface
        fun onBlobChunkStart(transferId: String, suggestedName: String, mimeType: String) {
            DownloadEngine.beginChunkedLocalSave(transferId, suggestedName, mimeType)
        }

        @JavascriptInterface
        fun onBlobChunk(transferId: String, base64Chunk: String) {
            DownloadEngine.appendChunkedLocalSave(transferId, base64Chunk)
        }

        @JavascriptInterface
        fun onBlobChunkEnd(transferId: String) {
            DownloadEngine.finishChunkedLocalSave(transferId) { savedName ->
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        if (savedName != null) "Saved $savedName" else "Failed to save file",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        @JavascriptInterface
        fun onBlobChunkError(transferId: String) {
            DownloadEngine.cancelChunkedLocalSave(transferId)
            runOnUiThread {
                Toast.makeText(this@MainActivity, "Could not save file from page", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun onBlobData(dataUrl: String, suggestedName: String, mimeType: String) {
            DownloadEngine.saveDataUriFileAsync(dataUrl, suggestedName = suggestedName, mimeHint = mimeType) { savedName ->
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        if (savedName != null) "Saved $savedName" else "Failed to save file",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        @JavascriptInterface
        fun onBlobError() {
            runOnUiThread {
                Toast.makeText(this@MainActivity, "Could not save file from page", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun getCookieManagerForTab(tab: BrowserTab?): CookieManager {
        if (tab?.isIncognito == true && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching {
                val wv = tab.webView
                if (wv != null) {
                    return WebViewCompat.getProfile(wv).cookieManager
                }
                return ProfileStore.getInstance().getOrCreateProfile(INCOGNITO_PROFILE_NAME).cookieManager
            }
        }
        return CookieManager.getInstance()
    }

    private fun cleanupIncognitoProfileIfEmpty() {
        if (tabs.any { it.isIncognito }) return
        wipeIncognitoProfileForce()
    }

    private fun wipeIncognitoProfileForce() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching {
                val store = ProfileStore.getInstance()
                store.getProfile(INCOGNITO_PROFILE_NAME)?.let { prof ->
                    prof.cookieManager.removeAllCookies(null)
                    prof.cookieManager.flush()
                    prof.webStorage.deleteAllData()
                }
                store.deleteProfile(INCOGNITO_PROFILE_NAME)
            }
        }
    }

    private fun createConfiguredWebView(tab: BrowserTab): WebView {
        val wv = ZeroWebView(this)
        // True Chromium Multi-Profile Incognito Isolation (must be set before any settings/cookies/navigation!)
        if (tab.isIncognito && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching {
                WebViewCompat.setProfile(wv, INCOGNITO_PROFILE_NAME)
            }
        }
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        wv.addJavascriptInterface(BlobBridge(), "ZeroBlobBridge")
        wv.addJavascriptInterface(ScrollGuardBridge(wv), "ZeroScrollBridge")
        wv.addJavascriptInterface(TranslateBridge(), "ZeroTranslateBridge")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching {
                WebViewCompat.addDocumentStartJavaScript(wv, BLOB_DOWNLOAD_HOOK_JS, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(wv, MEDIA_TRACK_TRACKER_JS, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(wv, SCROLL_GUARD_JS, setOf("*"))
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            wv.importantForAutofill = if (tab.isIncognito) {
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            } else {
                View.IMPORTANT_FOR_AUTOFILL_YES
            }
        }

        // Always keep cookies & storage enabled inside the tab's own profile (matches Chrome Incognito!)
        // Prevents Google SafeSearch/Dark Mode/Login from resetting and never affects Normal tabs.
        val cm = if (tab.isIncognito && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching { WebViewCompat.getProfile(wv).cookieManager }.getOrElse { CookieManager.getInstance() }
        } else {
            CookieManager.getInstance()
        }
        cm.setAcceptCookie(true)
        val initHost = runCatching { Uri.parse(tab.url).host }.getOrNull()
        cm.setAcceptThirdPartyCookies(wv, !prefs.isThirdPartyCookiesBlockedForHost(initHost))

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            // Enable true Chrome Child Tabs (target="_blank" / window.open)
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            setGeolocationEnabled(true)

            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, false)
            }
        }

        applyDesktopMode(tab, wv)
        syncZoomDocumentStartScript(tab, wv)

        wv.setOnLongClickListener {
            handleWebViewLongPress(wv)
        }

        wv.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            val currentLoaded = wv.url
            if (!currentLoaded.isNullOrBlank() && currentLoaded != url && tab.url == url) {
                tab.url = currentLoaded
                if (tab.id == activeTab?.id) {
                    isPageLoading = false
                    binding.pageProgress.visibility = View.GONE
                    displayCleanUrl(currentLoaded)
                    updateSiteIndicator(tab)
                }
            }
            startDirectDownload(url, contentDisposition, mimeType)
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (request == null) return null
                val reqUrl = request.url?.toString() ?: return null
                if (request.isForMainFrame) {
                    if (reqUrl.startsWith("http://", ignoreCase = true) || reqUrl.startsWith("https://", ignoreCase = true)) {
                        runOnUiThread {
                            if (tab.url != reqUrl) {
                                showPendingNavigation(tab, reqUrl)
                            }
                        }
                    }
                    return null
                }

                val pageHost = runCatching { Uri.parse(tab.url).host }.getOrNull()
                if (!isAdBlockActiveForHost(pageHost)) return null

                if (NativeAdBlocker.shouldBlock(reqUrl, pageHost)) {
                    tab.blockedAdsCount.incrementAndGet()
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        200,
                        "OK",
                        mapOf("Cache-Control" to "no-store, no-cache, must-revalidate"),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val urlStr = uri.toString()
                val scheme = uri.scheme?.lowercase().orEmpty()
                val pageHost = runCatching { Uri.parse(tab.url).host }.getOrNull()

                // 1. Handle http / https links
                if (scheme == "http" || scheme == "https") {
                    // Block ad-network click-hijack redirects (e.g. pyppo.com/afu.php) when AdBlock is ON
                    if (isAdBlockActiveForHost(pageHost) && NativeAdBlocker.shouldBlock(urlStr, pageHost)) {
                        tab.blockedAdsCount.incrementAndGet()
                        // If a popup child tab's very first URL was blocked, close the empty tab automatically
                        if (tab.parentTabId != null && tab.url.isBlank()) {
                            val parent = tabs.firstOrNull { it.id == tab.parentTabId }
                            runOnUiThread { closeTab(tab, preferredNextTab = parent) }
                        }
                        return true
                    }

                    // Automatic Native App Detection (YouTube, Telegram, Instagram, etc.) — NEVER redirects to Chrome!
                    val targetHost = uri.host?.lowercase().orEmpty()
                    val isDifferentHost = targetHost.isNotBlank() && !targetHost.equals(pageHost, ignoreCase = true)
                    if (prefs.openLinksInApps && request.hasGesture() && isDifferentHost) {
                        if (tryOpenInNativeNonBrowserApp(uri)) {
                            return true
                        }
                    }

                    // Keep inside Zero Browser + push safe backup URL + instant address bar update
                    if (request.isForMainFrame) {
                        if (tab.url.startsWith("http") && tab.url != urlStr) {
                            pushBackupUrl(tab, tab.url)
                        }
                        showPendingNavigation(tab, urlStr)
                    }
                    return false
                }

                if (scheme == "data") {
                    val lowerData = urlStr.lowercase()
                    val isHtmlOrTextView = lowerData.startsWith("data:text/html") || lowerData.startsWith("data:text/plain")
                    if (!isHtmlOrTextView) {
                        startDirectDownload(urlStr, contentDisposition = null, mimeType = null)
                        return true
                    }
                    return false
                }

                if (scheme == "about" || scheme == "blob") {
                    return false
                }

                // 2. Handle intent:// links — BLOCK browser-hijack intents targeting Chrome/Opera/Brave!
                if (scheme == "intent") {
                    return handleIntentSchemeSafely(urlStr, view, pageHost, tab)
                }

                // 3. Direct app schemes: tel:, mailto:, sms:, upi:, tg://, whatsapp://, geo:, market://
                val directAction = when (scheme) {
                    "tel" -> Intent.ACTION_DIAL
                    "mailto", "sms", "smsto", "mms", "mmsto" -> Intent.ACTION_SENDTO
                    else -> Intent.ACTION_VIEW
                }
                return try {
                    val external = Intent(directAction, uri).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(external)
                    true
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    } catch (_: Exception) {
                        Toast.makeText(this@MainActivity, "No app found to open this link", Toast.LENGTH_SHORT).show()
                        true
                    }
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                val u = url.orEmpty()
                if (u.startsWith("http") && tab.url.startsWith("http") && tab.url != u) {
                    pushBackupUrl(tab, tab.url)
                }
                tab.url = u
                tab.blockedAdsCount.set(0)
                (view as? ZeroWebView)?.resetPullToRefreshPageState()
                // Reset translation state cleanly when navigating to a new page
                translateJobs.remove(tab.id)?.cancel()
                translateSessionTokens[tab.id] = System.nanoTime()
                tab.isTranslating = false
                tab.isTranslated = false
                tab.detectedSourceLangCode = null
                tab.activeTranslatedLangCode = null
                if (tab.id == activeTab?.id) {
                    hideTranslateBanner(animated = false)
                }
                if (view != null) {
                    val host = runCatching { Uri.parse(u).host }.getOrNull()
                    getCookieManagerForTab(tab).setAcceptThirdPartyCookies(view, !prefs.isThirdPartyCookiesBlockedForHost(host))
                }
                if (tab.id == activeTab?.id) {
                    isPageLoading = true
                    binding.pageProgress.visibility = View.VISIBLE
                    displayCleanUrl(u)
                    updateSiteIndicator(tab)
                }
                if (view != null) {
                    // Stop any leftover Camera/Mic stream from the previous page immediately upon navigating
                    stopMediaStreamsInWebView(view)
                    view.evaluateJavascript(MEDIA_TRACK_TRACKER_JS, null)
                    view.evaluateJavascript(BLOB_DOWNLOAD_HOOK_JS, null)
                    view.evaluateJavascript(SCROLL_GUARD_JS, null)
                    if (prefs.blockSiteNotifications) {
                        view.evaluateJavascript(BLOCK_SITE_NOTIFICATIONS_JS, null)
                    }
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (view != null) {
                    if (tab.pageZoomPercent != 100) {
                        view.evaluateJavascript(buildPageZoomScript(tab.pageZoomPercent), null)
                    } else {
                        view.evaluateJavascript(
                            "if(window.__zbApplyZoom&&window.__zbZoomPct&&window.__zbZoomPct!==100){window.__zbApplyZoom(100);}",
                            null
                        )
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val u = url.orEmpty()
                if (u.startsWith("https://", ignoreCase = true)) {
                    runCatching { Uri.parse(u).host?.lowercase() }.getOrNull()?.let {
                        autoUpgradedHttpsHosts.remove(it)
                    }
                }
                tab.url = u
                tab.title = view?.title?.takeIf { it.isNotBlank() } ?: tab.title
                if (!tab.isIncognito && u.startsWith("http")) {
                    prefs.addHistory(tab.title, u)
                    CookieManager.getInstance().flush()
                }
                if (view != null) {
                    view.evaluateJavascript(MEDIA_TRACK_TRACKER_JS, null)
                    view.evaluateJavascript(BLOB_DOWNLOAD_HOOK_JS, null)
                    if (prefs.blockSiteNotifications) {
                        view.evaluateJavascript(BLOCK_SITE_NOTIFICATIONS_JS, null)
                    }
                    // Fallback Desktop Viewport injection only on legacy WebViews without DOCUMENT_START_SCRIPT
                    if (tab.desktopMode && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        view.evaluateJavascript(DESKTOP_VIEWPORT_DOC_START_JS, null)
                    }
                    // Idempotent safety-net for per-tab Chrome-style Page Zoom (0ms no-op when document-start already applied)
                    if (tab.pageZoomPercent != 100) {
                        view.evaluateJavascript(buildPageZoomScript(tab.pageZoomPercent), null)
                    }
                    // Cosmetic Ad Hiding ONLY when AdBlocker is ON for this host
                    val host = runCatching { Uri.parse(u).host }.getOrNull()
                    if (isAdBlockActiveForHost(host)) {
                        view.evaluateJavascript(AdBlockManager.COSMETIC_AD_HIDE_JS, null)
                    }
                }
                if (tab.id == activeTab?.id) {
                    isPageLoading = false
                    binding.swipeRefresh.isRefreshing = false
                    binding.pageProgress.animate().alpha(0f).setDuration(180).withEndAction {
                        binding.pageProgress.visibility = View.GONE
                        binding.pageProgress.alpha = 1f
                        binding.pageProgress.progress = 0
                    }.start()
                    displayCleanUrl(u)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true && view != null) {
                    val code = error?.errorCode ?: 0
                    val failedUrl = request.url?.toString().orEmpty()
                    // Seamless Auto HTTPS-to-HTTP Fallback for bare domains/IPs that only serve HTTP
                    if (failedUrl.startsWith("https://", ignoreCase = true) &&
                        (code == ERROR_CONNECT || code == ERROR_FAILED_SSL_HANDSHAKE || code == ERROR_TIMEOUT || code == ERROR_IO)
                    ) {
                        val host = runCatching { Uri.parse(failedUrl).host?.lowercase() }.getOrNull()
                        if (!host.isNullOrBlank() && autoUpgradedHttpsHosts.remove(host)) {
                            val httpUrl = "http://" + failedUrl.substring(8)
                            showPendingNavigation(tab, httpUrl)
                            view.loadUrl(httpUrl)
                            return
                        }
                    }
                    if (code == ERROR_HOST_LOOKUP || code == ERROR_CONNECT || code == ERROR_TIMEOUT) {
                        val html = buildOfflineErrorHtml(failedUrl)
                        view.loadDataWithBaseURL(failedUrl, html, "text/html", "utf-8", failedUrl)
                    }
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                val u = url.orEmpty()
                if (u.isBlank() || u.equals("about:blank", ignoreCase = true)) return
                val urlChanged = (tab.url != u)
                tab.url = u
                val liveTitle = view?.title?.takeIf { it.isNotBlank() }
                if (liveTitle != null) {
                    tab.title = liveTitle
                }
                if (urlChanged && !isReload && !tab.isIncognito && u.startsWith("http")) {
                    prefs.addHistory(tab.title, u)
                }
                if (view != null && tab.pageZoomPercent != 100) {
                    view.evaluateJavascript(buildPageZoomScript(tab.pageZoomPercent), null)
                }
                if (tab.id == activeTab?.id) {
                    displayCleanUrl(u)
                    updateSiteIndicator(tab)
                }
            }

            override fun onReceivedHttpAuthRequest(
                view: WebView?,
                handler: HttpAuthHandler?,
                host: String?,
                realm: String?
            ) {
                if (handler == null || isFinishing || isDestroyed) {
                    handler?.cancel()
                    return
                }
                val padH = (20 * resources.displayMetrics.density).toInt()
                val padV = (8 * resources.displayMetrics.density).toInt()
                val container = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(padH, padV, padH, padV)
                }
                val etUser = EditText(this@MainActivity).apply {
                    hint = "Username"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                    setSingleLine(true)
                }
                val etPass = EditText(this@MainActivity).apply {
                    hint = "Password"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    setSingleLine(true)
                }
                container.addView(etUser)
                container.addView(etPass)

                var handled = false
                val subtitle = buildString {
                    append(host?.ifBlank { "This server" } ?: "This server")
                    if (!realm.isNullOrBlank()) append(" • $realm")
                }
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Sign in")
                    .setMessage(subtitle)
                    .setView(container)
                    .setPositiveButton("Sign in") { _, _ ->
                        if (!handled) {
                            handled = true
                            handler.proceed(etUser.text.toString(), etPass.text.toString())
                        }
                    }
                    .setNegativeButton(getString(R.string.cancel)) { _, _ ->
                        if (!handled) {
                            handled = true
                            handler.cancel()
                        }
                    }
                    .setOnCancelListener {
                        if (!handled) {
                            handled = true
                            handler.cancel()
                        }
                    }
                    .show()
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                if (handler == null || isFinishing || isDestroyed) {
                    handler?.cancel()
                    return
                }
                val errUrl = error?.url.orEmpty()
                val errHost = runCatching { Uri.parse(errUrl).host?.lowercase() }.getOrNull()
                val pageHost = runCatching { Uri.parse(view?.url ?: tab.url).host?.lowercase() }.getOrNull()
                // Silently block broken third-party subresource certs without interrupting user
                if (!errHost.isNullOrBlank() && !pageHost.isNullOrBlank() && errHost != pageHost) {
                    handler.cancel()
                    return
                }
                // Auto HTTPS-to-HTTP Fallback if the user typed a bare domain that doesn't have a valid HTTPS setup
                if (errUrl.startsWith("https://", ignoreCase = true) &&
                    !errHost.isNullOrBlank() &&
                    autoUpgradedHttpsHosts.remove(errHost)
                ) {
                    handler.cancel()
                    val httpUrl = "http://" + errUrl.substring(8)
                    showPendingNavigation(tab, httpUrl)
                    view?.loadUrl(httpUrl)
                    return
                }
                val reason = when (error?.primaryError) {
                    SslError.SSL_EXPIRED -> "The security certificate has expired."
                    SslError.SSL_IDMISMATCH -> "The certificate does not match the site address."
                    SslError.SSL_UNTRUSTED -> "The certificate authority is not trusted."
                    SslError.SSL_NOTYETVALID -> "The certificate is not yet valid."
                    else -> "The site's security certificate is invalid."
                }
                var handled = false
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Your connection is not private")
                    .setMessage("${errHost ?: "This site"} cannot be verified.\n\n$reason")
                    .setNegativeButton("Back to safety") { _, _ ->
                        if (!handled) {
                            handled = true
                            handler.cancel()
                        }
                    }
                    .setPositiveButton("Proceed anyway") { _, _ ->
                        if (!handled) {
                            handled = true
                            handler.proceed()
                        }
                    }
                    .setOnCancelListener {
                        if (!handled) {
                            handled = true
                            handler.cancel()
                        }
                    }
                    .show()
            }

            override fun onFormResubmission(view: WebView?, dontResend: Message?, resend: Message?) {
                if (isFinishing || isDestroyed) {
                    dontResend?.sendToTarget()
                    return
                }
                var handled = false
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Confirm form resubmission")
                    .setMessage("The page you're looking for used information that you entered. Returning to this page might cause any action you took to be repeated. Do you want to continue?")
                    .setPositiveButton("Continue") { _, _ ->
                        if (!handled) {
                            handled = true
                            resend?.sendToTarget()
                        }
                    }
                    .setNegativeButton(getString(R.string.cancel)) { _, _ ->
                        if (!handled) {
                            handled = true
                            dontResend?.sendToTarget()
                        }
                    }
                    .setOnCancelListener {
                        if (!handled) {
                            handled = true
                            dontResend?.sendToTarget()
                        }
                    }
                    .show()
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                // Recover gracefully without crashing the entire browser!
                tab.webView?.destroy()
                tab.webView = null
                if (tab.id == activeTab?.id) {
                    Toast.makeText(this@MainActivity, "Tab reloaded after low memory", Toast.LENGTH_SHORT).show()
                    switchToTab(tab)
                }
                return true
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (tab.id == activeTab?.id) {
                    if (newProgress in 1..99) {
                        binding.pageProgress.visibility = View.VISIBLE
                        binding.pageProgress.setProgressCompat(newProgress, true)
                    } else if (newProgress >= 100) {
                        binding.pageProgress.setProgressCompat(100, true)
                        binding.swipeRefresh.isRefreshing = false
                    }
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    tab.title = title
                }
            }

            // True Chrome Child-Tab Creation (target="_blank" / window.open)
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                if (resultMsg == null) return false
                // Block uninvited background ad popups when AdBlocker is ON,
                // while still permitting legitimate async OAuth/payment popups (Google, Razorpay, Stripe, etc.)
                val host = runCatching { Uri.parse(tab.url).host?.lowercase() }.getOrNull()
                val isTrustedPopupHost = host != null && TRUSTED_POPUP_SUFFIXES.any {
                    host == it || host.endsWith(".$it")
                }
                if (!isUserGesture && !isTrustedPopupHost && isAdBlockActiveForHost(host)) {
                    tab.blockedAdsCount.incrementAndGet()
                    return false
                }

                val childTab = openNewTab(
                    url = "",
                    isIncognito = tab.isIncognito,
                    parentId = tab.id,
                    autoLoad = false
                )
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                transport.webView = childTab.webView
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                val match = tabs.firstOrNull { it.webView == window } ?: return
                val parent = match.parentTabId?.let { pid -> tabs.firstOrNull { it.id == pid } }
                closeTab(match, preferredNextTab = parent)
            }

            // Website Camera / Microphone / Protected Media permissions with Auto-Ask + Settings fallback
            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                runOnUiThread {
                    val needsCam = request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                    val needsMic = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                    if (!needsCam && !needsMic) {
                        val mediaOnly = request.resources.filter {
                            it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                        }.toTypedArray()
                        if (mediaOnly.isNotEmpty()) request.grant(mediaOnly) else request.deny()
                        return@runOnUiThread
                    }

                    val host = request.origin?.host ?: "This website"
                    val hostLower = host.lowercase()
                    val camOsOk = !needsCam || ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                    val micOsOk = !needsMic || ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    val allAlreadyAllowedInTab = request.resources.all { r ->
                        r == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID ||
                            tab.allowedSitePermissions.contains("$hostLower:$r")
                    }
                    if (allAlreadyAllowedInTab && camOsOk && micOsOk) {
                        request.grant(request.resources)
                        return@runOnUiThread
                    }

                    val what = listOfNotNull(
                        if (needsCam) "Camera" else null,
                        if (needsMic) "Microphone" else null
                    ).joinToString(" & ")

                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("Allow $what?")
                        .setMessage("$host wants to use your $what. Access stops automatically when you leave this page or close Zero Browser.")
                        .setNegativeButton("Block") { _, _ -> request.deny() }
                        .setPositiveButton("Allow") { _, _ ->
                            val neededPerms = mutableListOf<String>()
                            var permanentlyDenied = false

                            if (needsCam && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                                neededPerms.add(Manifest.permission.CAMERA)
                                if (prefs.hasAskedPermission(Manifest.permission.CAMERA) &&
                                    !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                                ) {
                                    permanentlyDenied = true
                                }
                            }
                            if (needsMic && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                neededPerms.add(Manifest.permission.RECORD_AUDIO)
                                if (prefs.hasAskedPermission(Manifest.permission.RECORD_AUDIO) &&
                                    !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                                ) {
                                    permanentlyDenied = true
                                }
                            }

                            if (neededPerms.isEmpty()) {
                                request.resources.forEach { tab.allowedSitePermissions.add("$hostLower:$it") }
                                request.grant(request.resources)
                            } else if (permanentlyDenied) {
                                request.deny()
                                MaterialAlertDialogBuilder(this@MainActivity)
                                    .setTitle("$what permission required")
                                    .setMessage("Please enable $what for Zero Browser in Android App Settings, then tap Retry.")
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Open Settings") { _, _ ->
                                        openAppPermissionSettings()
                                    }
                                    .show()
                            } else {
                                neededPerms.forEach { prefs.markPermissionAsked(it) }
                                pendingWebPermissionRequest = request
                                siteRuntimePermLauncher.launch(neededPerms.toTypedArray())
                            }
                        }
                        .setOnCancelListener { request.deny() }
                        .show()
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: GeolocationPermissions.Callback?
            ) {
                if (origin == null || callback == null) return
                val geoOsOk = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                if (tab.allowedGeoOrigins.contains(origin) && geoOsOk) {
                    callback.invoke(origin, true, false)
                    return
                }
                val host = runCatching { Uri.parse(origin).host }.getOrNull() ?: origin
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("Allow location access?")
                    .setMessage("$host wants to know your location.")
                    .setNegativeButton("Block") { _, _ -> callback.invoke(origin, false, false) }
                    .setPositiveButton("Allow") { _, _ ->
                        val granted = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.ACCESS_FINE_LOCATION
                        ) == PackageManager.PERMISSION_GRANTED ||
                            ContextCompat.checkSelfPermission(
                                this@MainActivity,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            ) == PackageManager.PERMISSION_GRANTED

                        if (granted) {
                            tab.allowedGeoOrigins.add(origin)
                            callback.invoke(origin, true, false)
                        } else if (prefs.hasAskedPermission(Manifest.permission.ACCESS_FINE_LOCATION) &&
                            !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)
                        ) {
                            callback.invoke(origin, false, false)
                            MaterialAlertDialogBuilder(this@MainActivity)
                                .setTitle("Location permission required")
                                .setMessage("Enable Location for Zero Browser in Android App Settings to share your location with this site.")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Open Settings") { _, _ -> openAppPermissionSettings() }
                                .show()
                        } else {
                            prefs.markPermissionAsked(Manifest.permission.ACCESS_FINE_LOCATION)
                            pendingGeoOrigin = origin
                            pendingGeoCallback = callback
                            siteRuntimePermLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        }
                    }
                    .setOnCancelListener { callback.invoke(origin, false, false) }
                    .show()
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                pendingCameraCaptureUri = null
                return try {
                    val allowMulti = fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                    val rawAccepts = fileChooserParams?.acceptTypes
                        ?.flatMap { it.split(",") }
                        ?.map { it.trim().lowercase() }
                        ?.filter { it.isNotBlank() }
                        .orEmpty()

                    val resolvedMimes = LinkedHashSet<String>()
                    var allowAll = rawAccepts.isEmpty()
                    for (token in rawAccepts) {
                        when {
                            token == "*/*" || token == "*" -> allowAll = true
                            token.contains("/") -> resolvedMimes.add(token)
                            token.startsWith(".") -> {
                                val ext = token.removePrefix(".")
                                val mapped = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                                    ?: when (ext) {
                                        "pdf" -> "application/pdf"
                                        "mp3" -> "audio/mpeg"
                                        "wav" -> "audio/wav"
                                        "m4a", "aac" -> "audio/mp4"
                                        "ogg" -> "audio/ogg"
                                        "mp4" -> "video/mp4"
                                        "mkv" -> "video/x-matroska"
                                        "webm" -> "video/webm"
                                        "zip" -> "application/zip"
                                        "apk" -> "application/vnd.android.package-archive"
                                        "txt" -> "text/plain"
                                        "csv" -> "text/csv"
                                        "json" -> "application/json"
                                        "webp" -> "image/webp"
                                        "svg" -> "image/svg+xml"
                                        else -> null
                                    }
                                if (mapped != null) resolvedMimes.add(mapped) else allowAll = true
                            }
                            else -> allowAll = true
                        }
                    }

                    val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        if (allowAll || resolvedMimes.isEmpty()) {
                            type = "*/*"
                        } else if (resolvedMimes.size == 1) {
                            type = resolvedMimes.first()
                        } else {
                            type = "*/*"
                            putExtra(Intent.EXTRA_MIME_TYPES, resolvedMimes.toTypedArray())
                        }
                        if (allowMulti) {
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        }
                    }

                    val acceptsImage = allowAll || resolvedMimes.isEmpty() || resolvedMimes.any { it.startsWith("image/") || it == "*/*" }
                    val extraIntents = mutableListOf<Intent>()

                    if (acceptsImage && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        runCatching {
                            val photoFile = File(cacheDir, "upload_cam_${System.currentTimeMillis()}.jpg")
                            val photoUri = FileProvider.getUriForFile(this@MainActivity, "${packageName}.fileprovider", photoFile)
                            pendingCameraCaptureUri = photoUri
                            val camIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                                putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            extraIntents.add(camIntent)
                        }
                    }

                    val launchIntent = if (extraIntents.isNotEmpty()) {
                        Intent.createChooser(contentIntent, "Choose file").apply {
                            putExtra(Intent.EXTRA_INITIAL_INTENTS, extraIntents.toTypedArray())
                        }
                    } else {
                        contentIntent
                    }
                    fileChooserLauncher.launch(launchIntent)
                    true
                } catch (_: Exception) {
                    fileChooserCallback = null
                    pendingCameraCaptureUri = null
                    false
                }
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                if (customFullscreenView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customFullscreenView = view
                customFullscreenCallback = callback
                binding.fullscreenContainer.addView(view)
                binding.fullscreenContainer.visibility = View.VISIBLE
                setSystemBarsHidden(true)

                // Smart Fullscreen Orientation: Portrait videos stay Portrait, Landscape videos lock steadily to Landscape (no sensor spin!)
                if (prefs.fullscreenAutoRotate) {
                    applySmartFullscreenOrientation(tab.webView)
                }
            }

            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                if (result == null || isFinishing || isDestroyed) {
                    result?.cancel()
                    return true
                }
                val host = runCatching { Uri.parse(url.orEmpty()).host }.getOrNull().orEmpty()
                val title = if (host.isNotBlank()) "$host says" else "This page says"
                var handled = false
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(title)
                    .setMessage(message.orEmpty())
                    .setPositiveButton("OK") { _, _ ->
                        if (!handled) {
                            handled = true
                            result.confirm()
                        }
                    }
                    .setOnCancelListener {
                        if (!handled) {
                            handled = true
                            result.cancel()
                        }
                    }
                    .show()
                return true
            }

            override fun onJsConfirm(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                if (result == null || isFinishing || isDestroyed) {
                    result?.cancel()
                    return true
                }
                val host = runCatching { Uri.parse(url.orEmpty()).host }.getOrNull().orEmpty()
                val title = if (host.isNotBlank()) "$host says" else "Confirm"
                var handled = false
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(title)
                    .setMessage(message.orEmpty())
                    .setPositiveButton("OK") { _, _ ->
                        if (!handled) {
                            handled = true
                            result.confirm()
                        }
                    }
                    .setNegativeButton(getString(R.string.cancel)) { _, _ ->
                        if (!handled) {
                            handled = true
                            result.cancel()
                        }
                    }
                    .setOnCancelListener {
                        if (!handled) {
                            handled = true
                            result.cancel()
                        }
                    }
                    .show()
                return true
            }

            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult?
            ): Boolean {
                if (result == null || isFinishing || isDestroyed) {
                    result?.cancel()
                    return true
                }
                val host = runCatching { Uri.parse(url.orEmpty()).host }.getOrNull().orEmpty()
                val title = if (host.isNotBlank()) "$host says" else "Prompt"
                val padH = (20 * resources.displayMetrics.density).toInt()
                val padV = (8 * resources.displayMetrics.density).toInt()
                val container = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(padH, padV, padH, padV)
                }
                val etInput = EditText(this@MainActivity).apply {
                    setText(defaultValue.orEmpty())
                    setSelection(text.length)
                }
                container.addView(etInput)

                var handled = false
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle(title)
                    .setMessage(message.orEmpty())
                    .setView(container)
                    .setPositiveButton("OK") { _, _ ->
                        if (!handled) {
                            handled = true
                            result.confirm(etInput.text.toString())
                        }
                    }
                    .setNegativeButton(getString(R.string.cancel)) { _, _ ->
                        if (!handled) {
                            handled = true
                            result.cancel()
                        }
                    }
                    .setOnCancelListener {
                        if (!handled) {
                            handled = true
                            result.cancel()
                        }
                    }
                    .show()
                return true
            }

            override fun onHideCustomView() {
                exitFullscreenVideo()
            }
        }

        return wv
    }

    // ==================== SMART BROWSER-HIJACK PROTECTION & NATIVE APP DETECTION ====================

    private fun discoverInstalledBrowserPackages(): Set<String> {
        val set = HashSet<String>()
        // Always include well-known browser packages
        set.addAll(
            listOf(
                "com.android.chrome",
                "com.chrome.beta",
                "com.chrome.dev",
                "com.chrome.canary",
                "com.opera.browser",
                "com.opera.mini.native",
                "com.brave.browser",
                "org.mozilla.firefox",
                "com.microsoft.emmx",
                "com.sec.android.app.sbrowser",
                "com.vivo.browser",
                "com.mi.globalbrowser",
                "com.UCMobile.intl",
                "com.duckduckgo.mobile.android",
                packageName
            )
        )
        try {
            val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(
                    probe,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(probe, PackageManager.MATCH_ALL)
            }
            for (ri in resolved) {
                ri.activityInfo?.packageName?.let { set.add(it) }
            }
        } catch (_: Exception) {
        }
        return set
    }

    private fun handleIntentSchemeSafely(
        intentUrl: String,
        view: WebView?,
        pageHost: String?,
        tab: BrowserTab
    ): Boolean {
        return try {
            val parsed = Intent.parseUri(intentUrl, Intent.URI_INTENT_SCHEME)
            val targetPkg = parsed.`package`
            val fallbackUrl = parsed.getStringExtra("browser_fallback_url")

            // CRITICAL FIX: Block ads & websites from force-redirecting to Chrome or ANY other browser!
            if (targetPkg != null && targetPkg in installedBrowserPackages) {
                val webTarget = fallbackUrl ?: parsed.dataString?.takeIf {
                    it.startsWith("http://") || it.startsWith("https://")
                }
                if (!webTarget.isNullOrBlank()) {
                    if (isAdBlockActiveForHost(pageHost) && NativeAdBlocker.shouldBlock(webTarget, pageHost)) {
                        tab.blockedAdsCount.incrementAndGet()
                        return true
                    }
                    view?.loadUrl(webTarget)
                }
                return true
            }

            // Legitimate non-browser native app intent (Telegram, YouTube, UPI, Play Store, etc.)
            if (prefs.openLinksInApps) {
                val info = packageManager.resolveActivity(parsed, PackageManager.MATCH_DEFAULT_ONLY)
                val resolvedPkg = info?.activityInfo?.packageName
                if (resolvedPkg != null && resolvedPkg !in installedBrowserPackages) {
                    parsed.addCategory(Intent.CATEGORY_BROWSABLE)
                    parsed.component = null
                    parsed.selector = null
                    startActivity(parsed)
                    return true
                }
            }

            // Fallback inside Zero Browser if native app not installed
            if (!fallbackUrl.isNullOrBlank()) {
                if (isAdBlockActiveForHost(pageHost) && NativeAdBlocker.shouldBlock(fallbackUrl, pageHost)) {
                    tab.blockedAdsCount.incrementAndGet()
                    return true
                }
                view?.loadUrl(fallbackUrl)
            }
            true
        } catch (_: Exception) {
            true
        }
    }

    private fun tryOpenInNativeNonBrowserApp(uri: Uri): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return try {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER
                }
                startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: Exception) {
                false
            }
        }

        // Android 8 - 10 safe non-browser lookup
        return try {
            val probe = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
            @Suppress("DEPRECATION")
            val handlers = packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
            val nativeHandler = handlers.firstOrNull {
                val pkg = it.activityInfo?.packageName
                pkg != null && pkg !in installedBrowserPackages
            } ?: return false
            probe.`package` = nativeHandler.activityInfo.packageName
            probe.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(probe)
            true
        } catch (_: Exception) {
            false
        }
    }

    // ==================== DESKTOP MODE CENTER-FIT & FULLSCREEN ====================

    private fun getMobileUserAgent(): String {
        val cached = defaultMobileUa
        if (!cached.isNullOrBlank()) return cached
        val raw = WebSettings.getDefaultUserAgent(this)
        // Strip Android WebView "; wv" and "Version/X.Y" tokens so Google Sign-In OAuth never returns 403 disallowed_useragent
        val cleaned = raw
            .replace(Regex(";\\s*wv(?=\\))"), "")
            .replace(Regex("\\bVersion/[\\d.]+\\s*"), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
        defaultMobileUa = cleaned
        return cleaned
    }

    private fun buildDesktopUserAgent(): String {
        val mobileUa = getMobileUserAgent()
        val chromeToken = Regex("Chrome/[\\d.]+").find(mobileUa)?.value ?: "Chrome/131.0.0.0"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chromeToken Safari/537.36"
    }

    private fun applyDesktopMode(tab: BrowserTab, targetView: WebView? = tab.webView) {
        val wv = targetView ?: return
        val settings = wv.settings

        // Capture pristine Mobile User-Agent Client Hints once before any desktop override
        if (defaultMobileUaMetadata == null && WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            runCatching {
                defaultMobileUaMetadata = WebSettingsCompat.getUserAgentMetadata(settings)
            }
        }

        // Always keep natural Chromium scaling (setInitialScale(0)) so zoom/pan never locks or clips!
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.textZoom = 100
        wv.setInitialScale(0)

        // Remove any previous document-start desktop viewport hook for this tab
        runCatching { desktopScriptHandlers.remove(tab.id)?.remove() }

        if (tab.desktopMode) {
            settings.userAgentString = buildDesktopUserAgent()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                runCatching {
                    val base = defaultMobileUaMetadata ?: WebSettingsCompat.getUserAgentMetadata(settings)
                    val desktopMeta = UserAgentMetadata.Builder(base)
                        .setMobile(false)
                        .setPlatform("Linux")
                        .setPlatformVersion("")
                        .setArchitecture("x86")
                        .setModel("")
                        .build()
                    WebSettingsCompat.setUserAgentMetadata(settings, desktopMeta)
                }
            }
            // Inject Chrome-exact 980px Desktop Viewport at document-start BEFORE first layout
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                runCatching {
                    val handler = WebViewCompat.addDocumentStartJavaScript(
                        wv,
                        DESKTOP_VIEWPORT_DOC_START_JS,
                        setOf("*")
                    )
                    desktopScriptHandlers[tab.id] = handler
                }
            }
        } else {
            settings.userAgentString = getMobileUserAgent()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                runCatching {
                    val base = defaultMobileUaMetadata
                    if (base != null) {
                        WebSettingsCompat.setUserAgentMetadata(settings, base)
                    } else {
                        val mobileMeta = UserAgentMetadata.Builder()
                            .setMobile(true)
                            .setPlatform("Android")
                            .build()
                        WebSettingsCompat.setUserAgentMetadata(settings, mobileMeta)
                    }
                }
            }
        }
    }

    private fun resolveUrlForDesktopToggle(rawUrl: String, toDesktop: Boolean): String {
        if (!rawUrl.startsWith("http://", ignoreCase = true) && !rawUrl.startsWith("https://", ignoreCase = true)) {
            return rawUrl
        }
        return try {
            val uri = Uri.parse(rawUrl)
            val host = uri.host?.lowercase() ?: return rawUrl
            val newHost = if (toDesktop) {
                when {
                    host == "m.youtube.com" -> "www.youtube.com"
                    host == "m.facebook.com" || host == "mbasic.facebook.com" -> "www.facebook.com"
                    host == "mobile.twitter.com" || host == "mobile.x.com" -> "x.com"
                    host.endsWith(".m.wikipedia.org") -> host.replace(".m.wikipedia.org", ".wikipedia.org")
                    host.startsWith("m.") && host.count { it == '.' } >= 2 -> host.removePrefix("m.")
                    host.startsWith("mobile.") && host.count { it == '.' } >= 2 -> host.removePrefix("mobile.")
                    else -> host
                }
            } else {
                when {
                    host == "www.youtube.com" || host == "youtube.com" -> "m.youtube.com"
                    host == "www.facebook.com" || host == "facebook.com" -> "m.facebook.com"
                    host.endsWith(".wikipedia.org") && !host.endsWith(".m.wikipedia.org") -> {
                        val lang = host.substringBefore(".wikipedia.org")
                        if (lang.isNotBlank() && !lang.contains('.') && lang != "www") "$lang.m.wikipedia.org" else host
                    }
                    else -> host
                }
            }

            val authority = if (uri.port != -1) "$newHost:${uri.port}" else newHost
            val builder = uri.buildUpon().authority(authority)

            // Strip sticky mobile/desktop query flags (e.g. YouTube app=desktop / persist_app=1)
            val queryNames = runCatching { uri.queryParameterNames }.getOrDefault(emptySet())
            if (queryNames.any { it.equals("app", true) || it.equals("persist_app", true) }) {
                builder.clearQuery()
                for (name in queryNames) {
                    if (name.equals("app", true) || name.equals("persist_app", true)) continue
                    for (v in uri.getQueryParameters(name)) {
                        builder.appendQueryParameter(name, v)
                    }
                }
            }
            builder.build().toString()
        } catch (_: Exception) {
            rawUrl
        }
    }

    private fun toggleDesktopMode(tab: BrowserTab) {
        tab.desktopMode = !tab.desktopMode
        applyDesktopMode(tab)
        val wv = tab.webView ?: return
        val current = wv.url?.takeIf { it.startsWith("http", ignoreCase = true) }
            ?: tab.url.takeIf { it.startsWith("http", ignoreCase = true) }
        wv.stopLoading()
        wv.clearCache(false) // Clear RAM cache so server re-renders clean Desktop/Mobile HTML
        wv.scrollTo(0, 0)
        if (!current.isNullOrBlank()) {
            val targetUrl = resolveUrlForDesktopToggle(current, tab.desktopMode)
            showPendingNavigation(tab, targetUrl)
            wv.loadUrl(targetUrl, mapOf("Cache-Control" to "no-cache"))
        } else {
            wv.reload()
        }
    }

    private fun applySmartFullscreenOrientation(wv: WebView?) {
        if (wv == null) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            return
        }
        wv.evaluateJavascript(DETECT_FULLSCREEN_VIDEO_ORIENTATION_JS) { raw ->
            if (customFullscreenView == null) return@evaluateJavascript
            val mode = raw?.trim()?.trim('"')?.lowercase().orEmpty()
            requestedOrientation = if (mode == "portrait") {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
        }
    }

    private fun exitFullscreenVideo() {
        customFullscreenView?.let { binding.fullscreenContainer.removeView(it) }
        customFullscreenView = null
        binding.fullscreenContainer.visibility = View.GONE
        customFullscreenCallback?.onCustomViewHidden()
        customFullscreenCallback = null
        setSystemBarsHidden(false)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    private fun setSystemBarsHidden(hidden: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.insetsController ?: return
            if (hidden) {
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            }
        }
    }

    private fun buildOfflineErrorHtml(url: String): String {
        val safeUrl = url.replace("<", "&lt;").replace(">", "&gt;")
        return """
            <!DOCTYPE html>
            <html>
            <head>
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
            body{font-family:sans-serif;background:#1B1C1E;color:#E3E3E3;display:flex;align-items:center;justify-content:center;min-height:85vh;margin:0;padding:24px;box-sizing:border-box}
            @media(prefers-color-scheme:light){body{background:#FFFFFF;color:#1F1F1F}button{background:#0B57D0;color:#FFF}}
            .card{max-width:340px;text-align:center}
            h2{font-size:20px;margin:0 0 8px}
            p{font-size:13.5px;opacity:0.75;word-break:break-all;margin:0 0 20px}
            button{background:#A8C7FA;color:#062E6F;border:none;border-radius:20px;padding:10px 26px;font-size:14px;font-weight:600}
            </style>
            </head>
            <body>
            <div class="card">
                <h2>No internet connection</h2>
                <p>Could not load $safeUrl</p>
                <button onclick="location.reload()">Try again</button>
            </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun updateIncognitoWindowSecurity() {
        val inIncognitoView = if (binding.tabSwitcherOverlay.visibility == View.VISIBLE) {
            switcherShowingIncognito
        } else {
            activeTab?.isIncognito == true
        }
        if (inIncognitoView) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun isLocalOrPrivateHost(host: String): Boolean {
        val h = host.lowercase().trim()
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".internal")) return true
        if (h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.")) return true
        val m172 = Regex("^172\\.(\\d{1,3})\\.\\d{1,3}\\.\\d{1,3}$").matchEntire(h)
        if (m172 != null) {
            val second = m172.groupValues[1].toIntOrNull() ?: -1
            if (second in 16..31) return true
        }
        return false
    }

    private fun buildUrlOrSearch(input: String): String {
        val trimmed = input.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        if (!trimmed.contains(" ")) {
            val hostCandidate = trimmed.substringBefore("/").substringBefore("?").substringBefore("#")
            val hostOnly = hostCandidate.substringBefore(":")
            // Direct http:// for localhost, router IPs (192.168.x.x), LAN hosts, or host:port local dev servers
            if (isLocalOrPrivateHost(hostOnly)) {
                return "http://$trimmed"
            }
            if (Patterns.WEB_URL.matcher(trimmed).matches()) {
                val upgraded = "https://$trimmed"
                val parsedHost = runCatching { Uri.parse(upgraded).host?.lowercase() }.getOrNull()
                if (!parsedHost.isNullOrBlank()) {
                    if (autoUpgradedHttpsHosts.size > 32) autoUpgradedHttpsHosts.clear()
                    autoUpgradedHttpsHosts.add(parsedHost)
                }
                return upgraded
            }
        }
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        return "https://www.google.com/search?q=$encoded"
    }

    private fun showKeyboard(target: View) {
        target.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        currentFocus?.let { imm.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    private fun stopMediaStreamsInWebView(wv: WebView?) {
        if (wv == null) return
        try {
            wv.evaluateJavascript(STOP_MEDIA_STREAMS_JS, null)
        } catch (_: Exception) {
        }
    }

    private fun stopMediaStreamsInAllTabs() {
        for (t in tabs) {
            stopMediaStreamsInWebView(t.webView)
        }
    }

    companion object {
        private const val INCOGNITO_PROFILE_NAME = "zero_incognito_profile"
        private val TRUSTED_POPUP_SUFFIXES = listOf(
            "google.com",
            "googleapis.com",
            "firebaseapp.com",
            "github.com",
            "microsoftonline.com",
            "apple.com",
            "auth0.com",
            "razorpay.com",
            "stripe.com",
            "paypal.com",
            "paytm.com",
            "phonepe.com",
            "cashfree.com",
            "billdesk.com"
        )

        private const val BLOCK_SITE_NOTIFICATIONS_JS =
            "(function(){try{if(window.Notification){Object.defineProperty(window.Notification,'permission',{get:function(){return 'denied';}});window.Notification.requestPermission=function(){return Promise.resolve('denied');};}}catch(e){}})();"

        private const val BLOB_DOWNLOAD_HOOK_JS =
            "(function(){try{if(window.__zbBlobHooked)return;window.__zbBlobHooked=true;window.__zbBlobMap=Object.create(null);window.__zbBlobOrder=[];window.__zbBlobNames=Object.create(null);if(window.URL&&URL.createObjectURL){var origCreate=URL.createObjectURL.bind(URL);URL.createObjectURL=function(obj){var u=origCreate(obj);try{if(obj instanceof Blob){window.__zbBlobMap[u]=obj;window.__zbBlobOrder.push(u);if(window.__zbBlobOrder.length>25){var old=window.__zbBlobOrder.shift();delete window.__zbBlobMap[old];delete window.__zbBlobNames[old];}}}catch(e){}return u;};}if(window.URL&&URL.revokeObjectURL){var origRevoke=URL.revokeObjectURL.bind(URL);URL.revokeObjectURL=function(u){setTimeout(function(){try{origRevoke(u);}catch(e){}},20000);};}window.__zbStreamDataUrlToBridge=function(dataUrl,name,mimeHint){try{if(!window.ZeroBlobBridge||!dataUrl)return false;var comma=dataUrl.indexOf(',');if(comma<0)return false;var hdr=dataUrl.substring(0,comma);var isB64=hdr.toLowerCase().indexOf(';base64')!==-1;var m=hdr.replace(/^data:/i,'').split(';')[0]||mimeHint||'application/octet-stream';if(!isB64){window.ZeroBlobBridge.onBlobData(dataUrl,name||'download',m);return true;}var payload=dataUrl.substring(comma+1).replace(/\\s+/g,'');var tid='t'+Date.now()+'_'+Math.floor(Math.random()*100000);window.ZeroBlobBridge.onBlobChunkStart(tid,name||'download',m);var step=262144;for(var i=0;i<payload.length;i+=step){window.ZeroBlobBridge.onBlobChunk(tid,payload.substring(i,i+step));}window.ZeroBlobBridge.onBlobChunkEnd(tid);return true;}catch(e){return false;}};function recordAnchor(a){try{if(!a||!a.href)return;var h=a.href;var dl=a.getAttribute('download');if((h.indexOf('blob:')===0||h.indexOf('data:')===0)&&dl&&dl.trim()){window.__zbBlobNames[h]=dl.trim();}}catch(e){}}if(window.HTMLAnchorElement&&HTMLAnchorElement.prototype.click){var origClick=HTMLAnchorElement.prototype.click;HTMLAnchorElement.prototype.click=function(){recordAnchor(this);try{var h=this.href||'';if(h.indexOf('data:')===0&&this.hasAttribute('download')&&window.ZeroBlobBridge){var nm=this.getAttribute('download')||'download';if(window.__zbStreamDataUrlToBridge(h,nm,''))return;}}catch(e){}return origClick.apply(this,arguments);};}document.addEventListener('click',function(ev){try{var el=ev.target;while(el&&el.tagName!=='A'){el=el.parentElement;}if(!el)return;recordAnchor(el);var h=el.href||'';if(h.indexOf('data:')===0&&el.hasAttribute('download')&&window.ZeroBlobBridge){var nm=el.getAttribute('download')||'download';if(window.__zbStreamDataUrlToBridge(h,nm,'')){ev.preventDefault();ev.stopPropagation();}}}catch(e){}},true);window.__zbDownloadBlob=function(blobUrl,fallbackName,fallbackMime){var finalName=(window.__zbBlobNames&&window.__zbBlobNames[blobUrl])||fallbackName||'download';function sendBlob(b){try{var reader=new FileReader();reader.onloadend=function(){if(reader.result){var ok=window.__zbStreamDataUrlToBridge(reader.result,finalName,(b&&b.type)||fallbackMime||'');if(!ok&&window.ZeroBlobBridge)window.ZeroBlobBridge.onBlobError();}else if(window.ZeroBlobBridge){window.ZeroBlobBridge.onBlobError();}};reader.onerror=function(){if(window.ZeroBlobBridge)window.ZeroBlobBridge.onBlobError();};reader.readAsDataURL(b);}catch(e){if(window.ZeroBlobBridge)window.ZeroBlobBridge.onBlobError();}}var cached=window.__zbBlobMap&&window.__zbBlobMap[blobUrl];if(cached instanceof Blob){sendBlob(cached);return;}fetch(blobUrl).then(function(r){if(!r.ok)throw new Error('fetch');return r.blob();}).then(sendBlob).catch(function(){try{var xhr=new XMLHttpRequest();xhr.open('GET',blobUrl,true);xhr.responseType='blob';xhr.onload=function(){if(xhr.response instanceof Blob){sendBlob(xhr.response);}else if(window.ZeroBlobBridge){window.ZeroBlobBridge.onBlobError();}};xhr.onerror=function(){if(window.ZeroBlobBridge)window.ZeroBlobBridge.onBlobError();};xhr.send();}catch(e){if(window.ZeroBlobBridge)window.ZeroBlobBridge.onBlobError();}});};}catch(e){}})();"

        private const val MEDIA_TRACK_TRACKER_JS =
            "(function(){try{if(window.__zbMediaHooked)return;window.__zbMediaHooked=true;window.__zbStreams=[];if(navigator.mediaDevices&&navigator.mediaDevices.getUserMedia){var orig=navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);navigator.mediaDevices.getUserMedia=function(c){return orig(c).then(function(s){window.__zbStreams.push(s);return s;});};}}catch(e){}})();"

        private const val STOP_MEDIA_STREAMS_JS =
            "(function(){try{if(window.__zbStreams&&window.__zbStreams.length){window.__zbStreams.forEach(function(s){try{s.getTracks().forEach(function(t){t.stop();});}catch(e){}});window.__zbStreams=[];}document.querySelectorAll('video,audio').forEach(function(el){try{if(el.srcObject&&el.srcObject.getTracks){el.srcObject.getTracks().forEach(function(t){t.stop();});el.srcObject=null;}}catch(e){}});}catch(e){}})();"

        // 5-Layer Real-Chrome Pull-to-Refresh DOM/CSS/Iframe/App-Shell/PreventDefault Guard
        private const val SCROLL_GUARD_JS =
            "(function(){try{if(window.__zbScrollGuardInit)return;window.__zbScrollGuardInit=true;function isScrollableOverflow(v){return v==='auto'||v==='scroll'||v==='overlay';}function evalPagePolicy(){try{if(window!==window.top||!window.ZeroScrollBridge)return;var r=document.scrollingElement||document.documentElement;var rs=r?getComputedStyle(r):null;var bs=document.body?getComputedStyle(document.body):null;var obBlocked=(rs&&(rs.overscrollBehaviorY==='none'||rs.overscrollBehaviorY==='contain'))||(bs&&(bs.overscrollBehaviorY==='none'||bs.overscrollBehaviorY==='contain'));var fixedShell=!!(rs&&bs&&rs.overflowY==='hidden'&&bs.overflowY==='hidden');window.ZeroScrollBridge.onPageOverscrollPolicy(!!(obBlocked||fixedShell));}catch(e){}}function checkBlocked(target){try{if(window!==window.top)return {b:true,f:true};var root=document.scrollingElement||document.documentElement;var rootStyle=root?getComputedStyle(root):null;var bodyStyle=document.body?getComputedStyle(document.body):null;if(rootStyle&&(rootStyle.overscrollBehaviorY==='none'||rootStyle.overscrollBehaviorY==='contain'))return {b:true,f:false};if(bodyStyle&&(bodyStyle.overscrollBehaviorY==='none'||bodyStyle.overscrollBehaviorY==='contain'))return {b:true,f:false};var rootCanScroll=root&&(root.scrollHeight>window.innerHeight+2)&&(!rootStyle||rootStyle.overflowY!=='hidden')&&(!bodyStyle||bodyStyle.overflowY!=='hidden');if(root&&root.scrollTop>1)return {b:true,f:false};var el=target&&target.nodeType===1?target:(target&&target.parentElement);var guard=0;while(el&&el!==document.documentElement&&guard<32){guard++;var tag=el.tagName;if(tag==='IFRAME'||tag==='TEXTAREA'||tag==='SELECT')return {b:true,f:tag==='IFRAME'};var st=getComputedStyle(el);if(st.overscrollBehaviorY==='none'||st.overscrollBehaviorY==='contain')return {b:true,f:false};if(st.touchAction==='none'||st.touchAction==='pan-x')return {b:true,f:false};if(el!==root&&el!==document.body){var canY=isScrollableOverflow(st.overflowY)&&(el.scrollHeight>el.clientHeight+2);if(canY){if(el.scrollTop>0)return {b:true,f:false};if(!rootCanScroll||st.position==='fixed'||st.position==='absolute')return {b:true,f:false};}}el=el.parentElement;}if(!rootCanScroll&&rootStyle&&rootStyle.overflowY==='hidden'&&bodyStyle&&bodyStyle.overflowY==='hidden')return {b:true,f:false};return {b:false,f:false};}catch(e){return {b:false,f:false};}}document.addEventListener('DOMContentLoaded',evalPagePolicy,{once:true});window.addEventListener('load',evalPagePolicy,{once:true});setTimeout(evalPagePolicy,350);document.addEventListener('touchstart',function(ev){try{if(!window.ZeroScrollBridge)return;if(ev.touches&&ev.touches.length>1){window.ZeroScrollBridge.onTouchGuard(true,false);return;}var r=checkBlocked(ev.target);if(r.b||r.f)window.ZeroScrollBridge.onTouchGuard(r.b,r.f);}catch(e){}},{capture:true,passive:true});document.addEventListener('touchmove',function(ev){try{if(ev.defaultPrevented&&window.ZeroScrollBridge){window.ZeroScrollBridge.onTouchPrevented();}}catch(e){}},{capture:false,passive:true});}catch(e){}})();"

        // Chrome-style In-Place DOM Page Translator (preserves pristine original text for instant 0ms Undo & clean re-translation)
        private const val TRANSLATE_DOM_ENGINE_JS =
            "(function(){try{if(window.__zbTrEngineReady)return;window.__zbTrEngineReady=true;var SKIP={SCRIPT:1,STYLE:1,NOSCRIPT:1,TEXTAREA:1,INPUT:1,SELECT:1,OPTION:1,CODE:1,PRE:1,SVG:1,MATH:1,KBD:1,SAMP:1,VAR:1,IFRAME:1};window.__zbTrNodes=[];window.__zbTrOrig=[];window.__zbTrIdMap=new WeakMap();window.__zbTrOrigTitle=document.title;window.__zbTrActive=false;window.__zbTrObs=null;window.__zbTrTabId='';window.__zbTrToken='';window.__zbTrLang='en';function shouldSkip(node){var p=node.parentElement;if(!p)return true;var g=0;while(p&&g<20){g++;if(SKIP[p.tagName])return true;if(p.getAttribute&&(p.getAttribute('translate')==='no'||p.getAttribute('contenteditable')==='true'))return true;if(p.classList&&p.classList.contains('notranslate'))return true;p=p.parentElement;}var s=node.nodeValue;if(!s)return true;var t=s.trim();if(t.length<2)return true;if(/^[\\d\\s\\p{P}\\p{S}]+\$/u.test(t))return true;return false;}function collect(rootEl,onlyNew){var out=[];if(!rootEl)return out;var tw=document.createTreeWalker(rootEl,NodeFilter.SHOW_TEXT,null,false);var n;while((n=tw.nextNode())){if(shouldSkip(n))continue;var id=window.__zbTrIdMap.get(n);if(id===undefined){id=window.__zbTrNodes.length;window.__zbTrIdMap.set(n,id);window.__zbTrNodes.push(n);window.__zbTrOrig.push(n.nodeValue);out.push({i:id,t:n.nodeValue.trim()});}else if(!onlyNew){out.push({i:id,t:window.__zbTrOrig[id].trim()});}if(out.length>=450)break;}return out;}window.__zbStartTranslate=function(tabId,token,lang){try{if(window.__zbTrObs){try{window.__zbTrObs.disconnect();}catch(e){}window.__zbTrObs=null;}window.__zbTrTabId=tabId;window.__zbTrToken=String(token);window.__zbTrLang=lang;window.__zbTrActive=true;var list=collect(document.body,false);if(window.ZeroTranslateBridge){window.ZeroTranslateBridge.onExtractedNodes(tabId,String(token),lang,JSON.stringify(list),false);}var timer=null;window.__zbTrObs=new MutationObserver(function(){if(!window.__zbTrActive)return;if(timer)clearTimeout(timer);timer=setTimeout(function(){if(!window.__zbTrActive)return;var newly=collect(document.body,true);if(newly.length>0&&window.ZeroTranslateBridge){window.ZeroTranslateBridge.onExtractedNodes(window.__zbTrTabId,window.__zbTrToken,window.__zbTrLang,JSON.stringify(newly),true);}},600);});if(document.body){window.__zbTrObs.observe(document.body,{childList:true,subtree:true});}}catch(e){}};window.__zbApplyTranslations=function(jsonStr){try{if(!window.__zbTrActive)return;var arr=JSON.parse(jsonStr);for(var k=0;k<arr.length;k++){var item=arr[k];var n=window.__zbTrNodes[item.i];var orig=window.__zbTrOrig[item.i];if(!n||orig===undefined)continue;var lead=(orig.match(/^\\s*/)||{0:''})[0];var trail=(orig.match(/\\s*\$/)||{0:''})[0];n.nodeValue=lead+item.t+trail;}}catch(e){}};window.__zbUndoTranslate=function(){try{window.__zbTrActive=false;if(window.__zbTrObs){try{window.__zbTrObs.disconnect();}catch(e){}window.__zbTrObs=null;}for(var i=0;i<window.__zbTrNodes.length;i++){var n=window.__zbTrNodes[i];var orig=window.__zbTrOrig[i];if(n&&orig!==undefined){n.nodeValue=orig;}}document.title=window.__zbTrOrigTitle;}catch(e){}};}catch(e){}})();"

        private const val DETECT_FULLSCREEN_VIDEO_ORIENTATION_JS =
            "(function(){try{function checkDoc(doc){var best=null;var fs=doc.fullscreenElement||doc.webkitFullscreenElement;if(fs){if(fs.tagName==='VIDEO'&&fs.videoWidth>0&&fs.videoHeight>0)return fs.videoHeight>fs.videoWidth?'portrait':'landscape';var fsv=fs.querySelector&&fs.querySelector('video');if(fsv&&fsv.videoWidth>0&&fsv.videoHeight>0)return fsv.videoHeight>fsv.videoWidth?'portrait':'landscape';}var vids=doc.querySelectorAll('video');for(var i=0;i<vids.length;i++){var v=vids[i];if(v.videoWidth>0&&v.videoHeight>0){if(!v.paused&&!v.ended)return v.videoHeight>v.videoWidth?'portrait':'landscape';if(!best||(v.videoWidth*v.videoHeight)>(best.videoWidth*best.videoHeight))best=v;}}if(best)return best.videoHeight>best.videoWidth?'portrait':'landscape';var frames=doc.querySelectorAll('iframe');for(var j=0;j<frames.length;j++){try{var fd=frames[j].contentDocument;if(fd){var r=checkDoc(fd);if(r)return r;}}catch(e){}}return null;}return checkDoc(document)||'unknown';}catch(e){return 'unknown';}})();"

        private const val DESKTOP_VIEWPORT_DOC_START_JS =
            "(function(){try{if(window.__zbDesktopVpInit)return;window.__zbDesktopVpInit=true;var VP='width=980, user-scalable=yes';function applyVp(){try{var h=document.head||document.documentElement;if(!h)return;var ms=document.querySelectorAll('meta[name=\"viewport\"]');if(ms.length===0){var m=document.createElement('meta');m.name='viewport';m.content=VP;h.appendChild(m);}else{for(var i=0;i<ms.length;i++){if(ms[i].getAttribute('content')!==VP){ms[i].setAttribute('content',VP);}}}}catch(e){}}applyVp();var obs=new MutationObserver(function(){applyVp();});if(document.documentElement){obs.observe(document.documentElement,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});}document.addEventListener('DOMContentLoaded',applyVp,{once:true});window.addEventListener('load',function(){applyVp();setTimeout(function(){try{obs.disconnect();}catch(e){}},2000);},{once:true});}catch(e){}})();"
    }
}
