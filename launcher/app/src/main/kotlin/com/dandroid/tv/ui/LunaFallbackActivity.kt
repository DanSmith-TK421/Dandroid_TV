package com.dandroid.tv.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.dandroid.tv.databinding.ActivityLunaFallbackBinding

/**
 * Full-screen hardware-accelerated WebView fallback for Amazon Luna (`https://luna.amazon.co.uk`)
 * used if the native Fire TV APK does not run on unrooted 32-bit Android TV 11.
 */
class LunaFallbackActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLunaFallbackBinding

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLunaFallbackBinding.inflate(layoutInflater)
        setContentView(binding.root)

        configureFullscreen()

        val webView = binding.lunaWebView
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                return request.url?.scheme != "https"
            }

            override fun onPageFinished(view: WebView, url: String) {
                binding.lunaProgressBar.visibility = View.GONE
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (newProgress >= 85) {
                    binding.lunaProgressBar.visibility = View.GONE
                }
            }
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (webView.canGoBack()) {
                        webView.goBack()
                    } else {
                        finish()
                    }
                }
            }
        )

        val targetUrl = sanitizeHttpsUrl(intent.getStringExtra(EXTRA_URL))
        webView.loadUrl(targetUrl)
        webView.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        binding.lunaWebView.onResume()
    }

    override fun onPause() {
        binding.lunaWebView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        binding.lunaWebView.apply {
            stopLoading()
            destroy()
        }
        super.onDestroy()
    }

    private fun configureFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, binding.root).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun sanitizeHttpsUrl(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        return if (trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            DEFAULT_LUNA_URL
        }
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val DEFAULT_LUNA_URL = "https://luna.amazon.co.uk"
    }
}
