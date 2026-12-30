package com.dandroid.tv.ui

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.dandroid.tv.R
import com.dandroid.tv.data.ThemeStore
import com.dandroid.tv.databinding.ActivityLunaFallbackBinding
import java.util.UUID

/**
 * Full-screen hardware-accelerated WebView runner for Amazon Luna (`https://luna.amazon.co.uk`)
 * tuned for 1080p/4K high-DPI Android TV panels, Widevine DRM playback, anti-WebView-detection,
 * authentic UA/Client Hints metadata, HTML5 fullscreen custom views, and connected gamepads.
 */
class LunaFallbackActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLunaFallbackBinding
    private lateinit var prefs: SharedPreferences

    private var chromeMajorVersion: String = LunaWebConfig.FALLBACK_CHROME_MAJOR
    private var deviceSerial: String = ""
    private var currentMode: LunaDisplayMode = LunaDisplayMode.LG_SMART_TV
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var activeDialog: AlertDialog? = null
    private var activeDocStartScript: ScriptHandler? = null
    private var clearHistoryOnLoad: Boolean = false
    private var baseRequestedUrl: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityLunaFallbackBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = getSharedPreferences(PREFS_LUNA, MODE_PRIVATE)
        currentMode = LunaDisplayMode.fromPrefKey(prefs.getString(KEY_DISPLAY_MODE, null))
        deviceSerial = getOrCreateDeviceSerial()
        chromeMajorVersion = LunaWebConfig.extractChromeMajorVersion(
            runCatching { WebSettings.getDefaultUserAgent(this) }.getOrNull()
        )
        baseRequestedUrl = intent.getStringExtra(EXTRA_URL)

        configureFullscreen()
        configureErrorOverlay()
        configureWebView()
        configureBackDispatcher()

        loadLuna(currentMode)
    }

    override fun onResume() {
        super.onResume()
        binding.lunaWebView.onResume()
        configureFullscreen()
    }

    override fun onPause() {
        binding.lunaWebView.onPause()
        runCatching { CookieManager.getInstance().flush() }
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            configureFullscreen()
        }
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        runCatching { activeDocStartScript?.remove() }
        activeDocStartScript = null
        hideCustomView()
        binding.lunaWebView.apply {
            stopLoading()
            (parent as? ViewGroup)?.removeView(this)
            destroy()
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (activeDialog?.isShowing == true || binding.lunaErrorOverlay.visibility == View.VISIBLE) {
            return super.dispatchKeyEvent(event)
        }
        // Forward hardware gamepad buttons directly to WebView and consume them so Android
        // never converts an unhandled KEYCODE_BUTTON_B / Circle into a synthetic KEYCODE_BACK.
        if (LunaWebConfig.isGamepadButtonKey(event.keyCode)) {
            binding.lunaWebView.dispatchKeyEvent(event)
            return true
        }
        // Bridge TV remote D-pad / Enter keys directly into DOM KeyboardEvents because Android TV
        // WebView swallows arrow keys instead of forwarding them to Luna's window keydown listener.
        if (customView == null && !LunaWebConfig.isGamepadOrJoystickSource(event.source)) {
            val spec = LunaWebConfig.dpadKeyToJsSpec(event.keyCode)
            if (spec != null) {
                if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
                    val js = LunaWebConfig.buildDispatchKeyEventJs(
                        spec = spec,
                        isKeyDown = event.action == KeyEvent.ACTION_DOWN,
                        isRepeat = event.repeatCount > 0
                    )
                    runCatching { binding.lunaWebView.evaluateJavascript(js, null) }
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (activeDialog?.isShowing != true &&
            binding.lunaErrorOverlay.visibility != View.VISIBLE &&
            LunaWebConfig.isGamepadOrJoystickSource(event.source)
        ) {
            binding.lunaWebView.dispatchGenericMotionEvent(event)
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU && customView == null) {
            showOptionsDialog()
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            event.startTracking()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && customView == null) {
            showOptionsDialog()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event.isTracking && !event.isCanceled) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun getOrCreateDeviceSerial(): String {
        val existing = prefs.getString(KEY_DEVICE_SERIAL, null)?.trim()
        if (!existing.isNullOrEmpty()) return existing
        val generated = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_SERIAL, generated).apply()
        return generated
    }

    private fun configureErrorOverlay() {
        binding.lunaRetryButton.setOnClickListener {
            hideErrorOverlay()
            binding.lunaProgressBar.visibility = View.VISIBLE
            binding.lunaWebView.reload()
            refocusWebView()
        }
        binding.lunaModeButton.setOnClickListener {
            showDisplayModeDialog()
        }
        binding.lunaExitButton.setOnClickListener {
            finish()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        val webView = binding.lunaWebView
        // Activity already uses android:hardwareAccelerated="true"; avoid forcing LAYER_TYPE_HARDWARE
        // on WebView which allocates an extra 1080p GPU FBO on 2 GB RAM TVs.
        runCatching {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            offscreenPreRaster = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
        }

        applyDisplayMode(currentMode)

        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(webView.settings, emptySet())
            }
        }
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
                WebSettingsCompat.setSafeBrowsingEnabled(webView.settings, false)
            }
        }

        runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)
        }

        webView.webViewClient = LunaWebViewClient()
        webView.webChromeClient = LunaWebChromeClient()
        webView.requestFocus()
    }

    private fun applyDisplayMode(mode: LunaDisplayMode) {
        val webView = binding.lunaWebView
        val settings = webView.settings
        val screenWidthPx = resources.displayMetrics.widthPixels
        val initialScale = LunaWebConfig.computeInitialScalePercent(
            screenWidthPx = screenWidthPx,
            targetViewportWidthPx = LunaWebConfig.DESKTOP_VIEWPORT_WIDTH
        )
        val forceViewport = screenWidthPx >= LunaWebConfig.DESKTOP_VIEWPORT_WIDTH

        settings.userAgentString = LunaWebConfig.userAgentFor(mode, chromeMajorVersion)
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = (initialScale == 0)
        webView.setInitialScale(initialScale)

        applyUserAgentMetadata(settings, mode)
        registerDocumentStartScript(webView, mode, forceViewport)
    }

    private fun registerDocumentStartScript(
        webView: WebView,
        mode: LunaDisplayMode,
        forceViewport: Boolean
    ) {
        runCatching { activeDocStartScript?.remove() }
        activeDocStartScript = null
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
            val script = LunaWebConfig.buildDocumentStartJs(
                mode = mode,
                targetViewportWidthPx = LunaWebConfig.DESKTOP_VIEWPORT_WIDTH,
                forceViewport = forceViewport,
                deviceSerial = deviceSerial
            )
            activeDocStartScript = WebViewCompat.addDocumentStartJavaScript(
                webView,
                script,
                LunaWebConfig.DOCUMENT_START_ORIGIN_RULES
            )
        }.onFailure { err ->
            Log.w(TAG, "Failed to register document-start script: ${err.message}")
        }
    }

    private fun applyUserAgentMetadata(settings: WebSettings, mode: LunaDisplayMode) {
        runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
            val major = when (mode) {
                LunaDisplayMode.SAMSUNG_SMART_TV -> "94"
                LunaDisplayMode.LG_SMART_TV,
                LunaDisplayMode.DESKTOP_CHROME,
                LunaDisplayMode.DESKTOP_LINUX -> chromeMajorVersion
            }
            val fullVersion = "$major.0.0.0"
            val brands = listOf(
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Google Chrome")
                    .setMajorVersion(major)
                    .setFullVersion(fullVersion)
                    .build(),
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Chromium")
                    .setMajorVersion(major)
                    .setFullVersion(fullVersion)
                    .build(),
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Not)A;Brand")
                    .setMajorVersion("99")
                    .setFullVersion("99.0.0.0")
                    .build()
            )
            val builder = UserAgentMetadata.Builder()
                .setBrandVersionList(brands)
                .setFullVersion(fullVersion)
                .setMobile(false)
                .setBitness(64)
                .setWow64(false)

            when (mode) {
                LunaDisplayMode.DESKTOP_CHROME -> {
                    builder
                        .setPlatform("Windows")
                        .setPlatformVersion("15.0.0")
                        .setArchitecture("x86")
                        .setModel("")
                }
                LunaDisplayMode.LG_SMART_TV -> {
                    builder
                        .setPlatform("Linux")
                        .setPlatformVersion(LunaWebConfig.LG_OS_VERSION)
                        .setArchitecture("arm")
                        .setModel(LunaWebConfig.LG_DEVICE_MODEL)
                }
                LunaDisplayMode.DESKTOP_LINUX,
                LunaDisplayMode.SAMSUNG_SMART_TV -> {
                    builder
                        .setPlatform("Linux")
                        .setPlatformVersion("6.5.0")
                        .setArchitecture("x86")
                        .setModel("")
                }
            }
            WebSettingsCompat.setUserAgentMetadata(settings, builder.build())
        }
    }

    private fun loadLuna(mode: LunaDisplayMode) {
        hideErrorOverlay()
        binding.lunaProgressBar.visibility = View.VISIBLE
        val targetUrl = LunaWebConfig.buildLaunchUrl(baseRequestedUrl, mode, deviceSerial)
        Log.i(
            TAG,
            "Loading Luna mode=${mode.prefKey} url=$targetUrl screen=${resources.displayMetrics.widthPixels}x${resources.displayMetrics.heightPixels} dpi=${resources.displayMetrics.densityDpi}"
        )
        binding.lunaWebView.loadUrl(targetUrl)
        refocusWebView()
    }

    private fun configureBackDispatcher() {
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (customView != null) {
                        hideCustomView()
                        return
                    }
                    val fallback = {
                        if (!isFinishing && !isDestroyed) {
                            if (binding.lunaWebView.canGoBack()) {
                                binding.lunaWebView.goBack()
                            } else {
                                finish()
                            }
                        }
                    }
                    runCatching {
                        binding.lunaWebView.evaluateJavascript(LunaWebConfig.buildDispatchBackJs()) { result ->
                            if (result?.trim()?.trim('"') != "handled") {
                                fallback()
                            }
                        }
                    }.onFailure {
                        fallback()
                    }
                }
            }
        )
    }

    private fun showOptionsDialog() {
        if (isFinishing || isDestroyed) return
        activeDialog?.dismiss()
        val items = arrayOf(
            getString(R.string.luna_option_display_mode_fmt, currentMode.label),
            getString(R.string.luna_option_reload),
            getString(R.string.luna_option_clear_session),
            getString(R.string.luna_option_exit)
        )
        activeDialog = AlertDialog.Builder(this, ThemeStore.resolveDialogTheme(this))
            .setTitle(R.string.luna_options_title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showDisplayModeDialog()
                    1 -> {
                        hideErrorOverlay()
                        binding.lunaProgressBar.visibility = View.VISIBLE
                        binding.lunaWebView.reload()
                    }
                    2 -> clearSessionAndReload()
                    3 -> finish()
                }
            }
            .setOnDismissListener { refocusWebView() }
            .show()
    }

    private fun showDisplayModeDialog() {
        if (isFinishing || isDestroyed) return
        activeDialog?.dismiss()
        val modes = LunaDisplayMode.entries
        val labels = modes.map { it.label }.toTypedArray()
        val currentIndex = modes.indexOf(currentMode).coerceAtLeast(0)
        activeDialog = AlertDialog.Builder(this, ThemeStore.resolveDialogTheme(this))
            .setTitle(R.string.luna_display_mode_title)
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                dialog.dismiss()
                val chosen = modes[which]
                if (chosen != currentMode || binding.lunaErrorOverlay.visibility == View.VISIBLE) {
                    currentMode = chosen
                    prefs.edit().putString(KEY_DISPLAY_MODE, chosen.prefKey).apply()
                    applyDisplayMode(chosen)
                    clearHistoryOnLoad = true
                    val syncJs = LunaWebConfig.buildStorageSyncJs(chosen, deviceSerial)
                    runCatching {
                        binding.lunaWebView.evaluateJavascript(syncJs) {
                            if (!isFinishing && !isDestroyed) {
                                loadLuna(chosen)
                            }
                        }
                    }.onFailure {
                        loadLuna(chosen)
                    }
                }
            }
            .setOnDismissListener { refocusWebView() }
            .show()
    }

    private fun clearSessionAndReload() {
        runCatching {
            val cookieManager = CookieManager.getInstance()
            cookieManager.removeAllCookies(null)
            cookieManager.flush()
        }
        runCatching {
            WebStorage.getInstance().deleteAllData()
        }
        binding.lunaWebView.clearCache(true)
        clearHistoryOnLoad = true
        Toast.makeText(this, R.string.luna_session_cleared, Toast.LENGTH_SHORT).show()
        loadLuna(currentMode)
    }

    private fun injectViewportAndFullscreen(view: WebView) {
        val forceViewport = resources.displayMetrics.widthPixels >= LunaWebConfig.DESKTOP_VIEWPORT_WIDTH
        val js = LunaWebConfig.buildViewportAndFullscreenJs(
            targetViewportWidthPx = LunaWebConfig.DESKTOP_VIEWPORT_WIDTH,
            forceViewport = forceViewport
        )
        runCatching { view.evaluateJavascript(js, null) }
    }

    internal fun showErrorOverlay(message: String?) {
        binding.lunaProgressBar.visibility = View.GONE
        binding.lunaWebView.visibility = View.GONE
        binding.lunaErrorMessage.text = message?.takeIf { it.isNotBlank() }
            ?: getString(R.string.luna_error_default)
        binding.lunaErrorOverlay.visibility = View.VISIBLE
        binding.lunaRetryButton.requestFocus()
    }

    private fun hideErrorOverlay() {
        binding.lunaErrorOverlay.visibility = View.GONE
        if (customView == null) {
            binding.lunaWebView.visibility = View.VISIBLE
        }
    }

    private fun showCustomViewInternal(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            callback.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = callback
        binding.lunaWebView.visibility = View.GONE
        binding.lunaFullscreenContainer.apply {
            removeAllViews()
            addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            visibility = View.VISIBLE
        }
        configureFullscreen()
    }

    private fun hideCustomView() {
        if (customView == null) return
        binding.lunaFullscreenContainer.apply {
            removeAllViews()
            visibility = View.GONE
        }
        customView = null
        binding.lunaWebView.visibility = View.VISIBLE
        val callback = customViewCallback
        customViewCallback = null
        callback?.onCustomViewHidden()
        configureFullscreen()
        refocusWebView()
    }

    private fun refocusWebView() {
        if (!isFinishing && !isDestroyed && binding.lunaErrorOverlay.visibility != View.VISIBLE) {
            binding.lunaWebView.requestFocus()
        }
    }

    private fun configureFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private inner class LunaWebViewClient : WebViewClient() {

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            return !LunaWebConfig.isAllowedNavigationUrl(request.url)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            injectViewportAndFullscreen(view)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (clearHistoryOnLoad) {
                clearHistoryOnLoad = false
                view.clearHistory()
            }
            binding.lunaProgressBar.visibility = View.GONE
            if (binding.lunaErrorOverlay.visibility != View.VISIBLE) {
                hideErrorOverlay()
            }
            injectViewportAndFullscreen(view)
            runCatching {
                view.evaluateJavascript(LunaWebConfig.DIAGNOSTIC_JS) { result ->
                    Log.i(TAG, "[LunaDiag] $result")
                }
            }
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (request.isForMainFrame) {
                val desc = runCatching { error.description?.toString() }.getOrNull()
                Log.w(TAG, "Main frame load error: $desc url=${request.url}")
                showErrorOverlay(desc)
            }
        }
    }

    private inner class LunaWebChromeClient : WebChromeClient() {

        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (newProgress >= 85) {
                binding.lunaProgressBar.visibility = View.GONE
            }
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            if (!LunaWebConfig.isTrustedAmazonOrigin(request.origin)) {
                Log.w(TAG, "Denied WebView permission request from untrusted origin=${request.origin}")
                runOnUiThread { request.deny() }
                return
            }
            val granted = request.resources.filter { it in ALLOWED_WEB_RESOURCES }.toTypedArray()
            if (granted.isEmpty()) {
                runOnUiThread { request.deny() }
                return
            }
            Log.i(TAG, "Granting WebView permissions ${granted.joinToString()} for ${request.origin}")
            runOnUiThread { request.grant(granted) }
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            showCustomViewInternal(view, callback)
        }

        override fun onHideCustomView() {
            hideCustomView()
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            val level = consoleMessage.messageLevel()
            if (level == ConsoleMessage.MessageLevel.ERROR || level == ConsoleMessage.MessageLevel.WARNING) {
                Log.d(
                    TAG,
                    "[LunaConsole:$level] ${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                )
            }
            return true
        }
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val DEFAULT_LUNA_URL = LunaWebConfig.DEFAULT_LUNA_URL

        internal const val PREFS_LUNA = "dandroid_luna_prefs"
        internal const val KEY_DISPLAY_MODE = "display_mode"
        internal const val KEY_DEVICE_SERIAL = "lg_device_serial"

        private const val TAG = "LunaWebView"

        private val ALLOWED_WEB_RESOURCES = setOf(
            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID,
            PermissionRequest.RESOURCE_MIDI_SYSEX,
            PermissionRequest.RESOURCE_AUDIO_CAPTURE
        )
    }
}
