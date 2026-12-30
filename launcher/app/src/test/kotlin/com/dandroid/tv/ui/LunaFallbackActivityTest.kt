package com.dandroid.tv.ui

import android.content.Intent
import android.net.Uri
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.dandroid.tv.R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class LunaFallbackActivityTest {

    // ── LunaWebConfig unit tests ─────────────────────────────────────────

    @Test
    fun extractChromeMajorVersion_parsesStandardUaAndFallsBack() {
        val sampleUa = "Mozilla/5.0 (Linux; Android 11; Smart TV Pro; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/158.0.8127.46 Safari/537.36"
        assertEquals("158", LunaWebConfig.extractChromeMajorVersion(sampleUa))
        assertEquals(LunaWebConfig.FALLBACK_CHROME_MAJOR, LunaWebConfig.extractChromeMajorVersion(null))
        assertEquals(LunaWebConfig.FALLBACK_CHROME_MAJOR, LunaWebConfig.extractChromeMajorVersion("Mozilla/5.0"))
    }

    @Test
    fun userAgentFor_omitsWvTokenAndUsesModernChromeAcrossLgAndDesktopModes() {
        for (mode in LunaDisplayMode.entries) {
            val ua = LunaWebConfig.userAgentFor(mode, "158")
            assertFalse("UA for $mode must not contain '; wv'", ua.contains("; wv"))
            assertFalse("UA for $mode must not contain ' wv)'", ua.contains(" wv)"))
        }
        assertTrue(LunaWebConfig.userAgentFor(LunaDisplayMode.DESKTOP_CHROME, "158").contains("Windows NT 10.0"))
        assertTrue(LunaWebConfig.userAgentFor(LunaDisplayMode.DESKTOP_CHROME, "158").contains("Chrome/158.0.0.0"))
        val lgUa = LunaWebConfig.userAgentFor(LunaDisplayMode.LG_SMART_TV, "158")
        assertTrue(lgUa.contains("Web0S"))
        assertTrue("LG UA should use modern Chromium version", lgUa.contains("Chrome/158.0.0.0"))
        assertFalse("LG UA must not hardcode outdated Chrome/108", lgUa.contains("Chrome/108"))
        assertTrue(LunaWebConfig.userAgentFor(LunaDisplayMode.SAMSUNG_SMART_TV, "158").contains("Tizen"))
        assertTrue(LunaWebConfig.userAgentFor(LunaDisplayMode.DESKTOP_LINUX, "158").contains("X11; Linux"))
    }

    @Test
    fun buildLaunchUrl_sanitizesSchemesManagesLgParamsAndStripsOnNonLgModes() {
        assertEquals(
            LunaWebConfig.DEFAULT_LUNA_URL,
            LunaWebConfig.buildLaunchUrl("javascript:alert(1)", LunaDisplayMode.DESKTOP_CHROME)
        )
        assertEquals(
            LunaWebConfig.DEFAULT_LUNA_URL,
            LunaWebConfig.buildLaunchUrl("http://luna.amazon.co.uk", LunaDisplayMode.DESKTOP_CHROME)
        )
        assertEquals(
            "https://luna.amazon.co.uk",
            LunaWebConfig.buildLaunchUrl("https://luna.amazon.co.uk", LunaDisplayMode.DESKTOP_CHROME)
        )

        val lgUrl = Uri.parse(
            LunaWebConfig.buildLaunchUrl("https://luna.amazon.co.uk", LunaDisplayMode.LG_SMART_TV, "uuid-123")
        )
        assertEquals("true", lgUrl.getQueryParameter("isLGTV"))
        assertEquals(LunaWebConfig.LG_DEVICE_MODEL, lgUrl.getQueryParameter("deviceModel"))
        assertEquals(LunaWebConfig.LG_OS_VERSION, lgUrl.getQueryParameter("deviceOSVersion"))
        assertEquals(LunaWebConfig.LG_SOFTWARE_VERSION, lgUrl.getQueryParameter("deviceSoftwareVersion"))
        assertEquals("uuid-123", lgUrl.getQueryParameter("deviceSerial"))

        val stripped = LunaWebConfig.buildLaunchUrl(
            "https://luna.amazon.co.uk?isLGTV=true&deviceModel=X&deviceOSVersion=1&deviceSoftwareVersion=2&deviceSerial=s&keep=yes",
            LunaDisplayMode.DESKTOP_CHROME
        )
        val strippedUri = Uri.parse(stripped)
        assertNull(strippedUri.getQueryParameter("isLGTV"))
        assertNull(strippedUri.getQueryParameter("deviceModel"))
        assertNull(strippedUri.getQueryParameter("deviceOSVersion"))
        assertNull(strippedUri.getQueryParameter("deviceSoftwareVersion"))
        assertNull(strippedUri.getQueryParameter("deviceSerial"))
        assertEquals("yes", strippedUri.getQueryParameter("keep"))

        assertEquals(
            "https://www.amazon.co.uk/ap/signin",
            LunaWebConfig.buildLaunchUrl("https://www.amazon.co.uk/ap/signin", LunaDisplayMode.LG_SMART_TV, "uuid-123")
        )
    }

    @Test
    fun buildDocumentStartJs_syncsLocalStorageAndSpoofsNavigatorPlatform() {
        val lgJs = LunaWebConfig.buildDocumentStartJs(LunaDisplayMode.LG_SMART_TV, deviceSerial = "abc-123")
        assertTrue(lgJs.contains("ls.setItem('com.amazon.luna.is.lg.tv','true')"))
        assertTrue(lgJs.contains("ls.setItem('com.amazon.luna.device.model','${LunaWebConfig.LG_DEVICE_MODEL}')"))
        assertTrue(lgJs.contains("ls.setItem('com.amazon.luna.device.os.version','${LunaWebConfig.LG_OS_VERSION}')"))
        assertTrue(lgJs.contains("ls.setItem('com.amazon.luna.device.software.version','${LunaWebConfig.LG_SOFTWARE_VERSION}')"))
        assertTrue(lgJs.contains("ls.setItem('com.amazon.luna.device.serial','abc-123')"))
        assertTrue(lgJs.contains("ls.removeItem('com.amazon.tempo.uaParserHelper.uaHintsData')"))
        assertTrue(lgJs.contains("return 'Linux x86_64'"))
        assertTrue(lgJs.contains("maxTouchPoints"))
        assertTrue(lgJs.contains("__dandroidGamepadPatched"))
        assertTrue(lgJs.contains("mapping:'standard'"))
        assertTrue(lgJs.contains("Array.prototype.slice.call(g.axes,0,4)"))

        val vpJs = LunaWebConfig.buildViewportAndFullscreenJs()
        assertTrue(vpJs.contains("__dandroidGamepadPatched"))

        val desktopJs = LunaWebConfig.buildDocumentStartJs(LunaDisplayMode.DESKTOP_CHROME)
        assertTrue(desktopJs.contains("ls.removeItem('com.amazon.luna.is.lg.tv')"))
        assertTrue(desktopJs.contains("ls.removeItem('com.amazon.luna.device.model')"))
        assertTrue(desktopJs.contains("ls.removeItem('com.amazon.luna.device.os.version')"))
        assertTrue(desktopJs.contains("ls.removeItem('com.amazon.luna.device.software.version')"))
        assertTrue(desktopJs.contains("ls.removeItem('com.amazon.luna.device.serial')"))
        assertTrue(desktopJs.contains("ls.removeItem('com.amazon.tempo.uaParserHelper.uaHintsData')"))
        assertTrue(desktopJs.contains("return 'Win32'"))
    }

    @Test
    fun dpadAndBackJsHelpers_mapKeysAndBuildExpectedKeyboardEvents() {
        assertEquals(LunaWebConfig.JsKeySpec("ArrowUp", "ArrowUp", 38), LunaWebConfig.dpadKeyToJsSpec(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(LunaWebConfig.JsKeySpec("ArrowDown", "ArrowDown", 40), LunaWebConfig.dpadKeyToJsSpec(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(LunaWebConfig.JsKeySpec("ArrowLeft", "ArrowLeft", 37), LunaWebConfig.dpadKeyToJsSpec(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(LunaWebConfig.JsKeySpec("ArrowRight", "ArrowRight", 39), LunaWebConfig.dpadKeyToJsSpec(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(LunaWebConfig.JsKeySpec("Enter", "Enter", 13), LunaWebConfig.dpadKeyToJsSpec(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(LunaWebConfig.JsKeySpec("Enter", "Enter", 13), LunaWebConfig.dpadKeyToJsSpec(KeyEvent.KEYCODE_ENTER))
        assertEquals(LunaWebConfig.JsKeySpec("Enter", "NumpadEnter", 13), LunaWebConfig.dpadKeyToJsSpec(KeyEvent.KEYCODE_NUMPAD_ENTER))
        assertNull(LunaWebConfig.dpadKeyToJsSpec(KeyEvent.KEYCODE_VOLUME_UP))

        val downJs = LunaWebConfig.buildDispatchKeyEventJs(LunaWebConfig.JsKeySpec("ArrowDown", "ArrowDown", 40), isKeyDown = true)
        assertTrue(downJs.contains("new KeyboardEvent('keydown'"))
        assertTrue(downJs.contains("key:'ArrowDown'"))
        assertTrue(downJs.contains("keyCode:40"))
        assertTrue(downJs.contains("which:40"))
        assertTrue(downJs.contains("bubbles:true"))

        val enterJs = LunaWebConfig.buildDispatchKeyEventJs(LunaWebConfig.JsKeySpec("Enter", "Enter", 13), isKeyDown = true)
        assertTrue(enterJs.contains("target.click()"))

        val backJs = LunaWebConfig.buildDispatchBackJs()
        assertTrue(backJs.contains("key:'Escape'"))
        assertTrue(backJs.contains("keyCode:27"))
        assertTrue(backJs.contains("keydown"))
        assertTrue(backJs.contains("keyup"))
    }

    @Test
    fun computeInitialScalePercent_scales1080pAnd4kAndSkips720p() {
        assertEquals(100, LunaWebConfig.computeInitialScalePercent(1920))
        assertEquals(200, LunaWebConfig.computeInitialScalePercent(3840))
        assertEquals(0, LunaWebConfig.computeInitialScalePercent(1280))
        assertEquals(0, LunaWebConfig.computeInitialScalePercent(0))
    }

    @Test
    fun isTrustedAmazonOrigin_acceptsAmazonCloudFrontAndA2zAndRejectsSpoofs() {
        assertTrue(LunaWebConfig.isTrustedAmazonOrigin(Uri.parse("https://luna.amazon.co.uk")))
        assertTrue(LunaWebConfig.isTrustedAmazonOrigin(Uri.parse("https://luna.amazon.com/game/123")))
        assertTrue(LunaWebConfig.isTrustedAmazonOrigin(Uri.parse("https://d123.cloudfront.net")))
        assertTrue(LunaWebConfig.isTrustedAmazonOrigin(Uri.parse("https://www.amazon.de")))
        assertTrue(LunaWebConfig.isTrustedAmazonOrigin(Uri.parse("https://proxy-prod.tempo.digital.a2z.com")))

        assertFalse(LunaWebConfig.isTrustedAmazonOrigin(Uri.parse("http://luna.amazon.co.uk")))
        assertFalse(LunaWebConfig.isTrustedAmazonOrigin(Uri.parse("https://amazon.co.uk.evil.com")))
        assertFalse(LunaWebConfig.isTrustedAmazonOrigin(Uri.parse("https://evilamazon.com")))
        assertFalse(LunaWebConfig.isTrustedAmazonOrigin(Uri.parse("https://a2z.com.evil.com")))
        assertFalse(LunaWebConfig.isTrustedAmazonOrigin(null))
    }

    // ── LunaFallbackActivity Robolectric tests ───────────────────────────

    @Test
    fun onCreate_configuresSmartTvUaScalingLgParamsAndKeepScreenOn() {
        val controller = Robolectric.buildActivity(LunaFallbackActivity::class.java).setup()
        val activity = controller.get()
        val webView = activity.findViewById<WebView>(R.id.lunaWebView)
        val settings = webView.settings

        assertTrue(
            "Expected FLAG_KEEP_SCREEN_ON",
            (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        )
        assertTrue(settings.javaScriptEnabled)
        assertTrue(settings.domStorageEnabled)
        assertFalse(settings.mediaPlaybackRequiresUserGesture)
        assertTrue(settings.useWideViewPort)
        assertEquals(100, settings.textZoom)
        assertFalse(settings.supportZoom())
        assertTrue(settings.userAgentString.contains("Web0S"))
        assertFalse(settings.userAgentString.contains("; wv"))
        assertFalse(settings.userAgentString.contains("Chrome/108"))

        val loadedUri = Uri.parse(shadowOf(webView).lastLoadedUrl)
        assertEquals("https", loadedUri.scheme)
        assertEquals("luna.amazon.co.uk", loadedUri.host)
        assertEquals("true", loadedUri.getQueryParameter("isLGTV"))
        assertEquals(LunaWebConfig.LG_DEVICE_MODEL, loadedUri.getQueryParameter("deviceModel"))
        assertEquals(LunaWebConfig.LG_OS_VERSION, loadedUri.getQueryParameter("deviceOSVersion"))
        assertEquals(LunaWebConfig.LG_SOFTWARE_VERSION, loadedUri.getQueryParameter("deviceSoftwareVersion"))
        assertFalse(loadedUri.getQueryParameter("deviceSerial").isNullOrBlank())
    }

    @Test
    fun permissionRequest_grantsProtectedMediaForAmazonAndDeniesUntrusted() {
        val activity = Robolectric.buildActivity(LunaFallbackActivity::class.java).setup().get()
        val chromeClient = shadowOf(activity.findViewById<WebView>(R.id.lunaWebView)).webChromeClient
        assertNotNull(chromeClient)

        val trustedReq = FakePermissionRequest(
            requestOrigin = Uri.parse("https://luna.amazon.co.uk"),
            requestedResources = arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)
        )
        chromeClient.onPermissionRequest(trustedReq)
        assertArrayEquals(
            arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID),
            trustedReq.grantedResources
        )
        assertFalse(trustedReq.denied)

        val untrustedReq = FakePermissionRequest(
            requestOrigin = Uri.parse("https://evil.example.com"),
            requestedResources = arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)
        )
        chromeClient.onPermissionRequest(untrustedReq)
        assertTrue(untrustedReq.denied)
        assertNull(untrustedReq.grantedResources)
    }

    @Test
    fun customViewAndBackKey_exitFullscreenBeforeFinishingActivity() {
        val activity = Robolectric.buildActivity(LunaFallbackActivity::class.java).setup().get()
        val webView = activity.findViewById<WebView>(R.id.lunaWebView)
        val fullscreenContainer = activity.findViewById<FrameLayout>(R.id.lunaFullscreenContainer)
        val chromeClient = shadowOf(webView).webChromeClient

        var hiddenCount = 0
        val fakeVideoView = View(activity)
        val callback = WebChromeClient.CustomViewCallback { hiddenCount++ }

        chromeClient.onShowCustomView(fakeVideoView, callback)
        assertEquals(View.VISIBLE, fullscreenContainer.visibility)
        assertEquals(View.GONE, webView.visibility)
        assertEquals(1, fullscreenContainer.childCount)

        val backDown = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        val backUp = KeyEvent.changeFlags(
            KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK),
            KeyEvent.FLAG_TRACKING
        )
        assertTrue(activity.onKeyDown(KeyEvent.KEYCODE_BACK, backDown))
        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_BACK, backUp))

        assertEquals(1, hiddenCount)
        assertEquals(View.GONE, fullscreenContainer.visibility)
        assertEquals(View.VISIBLE, webView.visibility)
        assertFalse("First Back should exit fullscreen, not finish Activity", activity.isFinishing)

        // Second Back dispatches Escape to Luna; if Luna handles it, Activity stays open.
        assertTrue(activity.onKeyDown(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        val secondBackUp = KeyEvent.changeFlags(
            KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK),
            KeyEvent.FLAG_TRACKING
        )
        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_BACK, secondBackUp))
        assertTrue(shadowOf(webView).lastEvaluatedJavascript.contains("Escape"))
        shadowOf(webView).lastEvaluatedJavascriptCallback.onReceiveValue("\"handled\"")
        assertFalse("Handled Escape must keep Luna open", activity.isFinishing)

        // Third Back when Luna returns unhandled with no history finishes Activity.
        assertTrue(activity.onKeyDown(KeyEvent.KEYCODE_BACK, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        val thirdBackUp = KeyEvent.changeFlags(
            KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK),
            KeyEvent.FLAG_TRACKING
        )
        assertTrue(activity.onKeyUp(KeyEvent.KEYCODE_BACK, thirdBackUp))
        shadowOf(webView).lastEvaluatedJavascriptCallback.onReceiveValue("\"unhandled\"")
        assertTrue(activity.isFinishing)
    }

    @Test
    fun gamepadButtonB_isConsumedWithoutFinishingActivity() {
        val activity = Robolectric.buildActivity(LunaFallbackActivity::class.java).setup().get()
        val down = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_B, 0, 0, 0, 0, 0, InputDevice.SOURCE_GAMEPAD)
        val up = KeyEvent(0L, 0L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_B, 0, 0, 0, 0, 0, InputDevice.SOURCE_GAMEPAD)

        assertTrue(activity.dispatchKeyEvent(down))
        assertTrue(activity.dispatchKeyEvent(up))
        assertFalse("Gamepad B button must never exit Luna", activity.isFinishing)
    }

    @Test
    fun tvRemoteDpad_isConsumedInLunaAndPassedThroughOnErrorOverlay() {
        val activity = Robolectric.buildActivity(LunaFallbackActivity::class.java).setup().get()
        val downKey = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
        val rightKey = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)
        val webView = activity.findViewById<WebView>(R.id.lunaWebView)

        assertTrue(activity.dispatchKeyEvent(downKey))
        assertTrue(activity.dispatchKeyEvent(rightKey))
        val lastJs = shadowOf(webView).lastEvaluatedJavascript
        assertNotNull("Expected JS keyboard dispatch for TV remote D-pad", lastJs)
        assertTrue(lastJs.contains("ArrowRight"))

        // When the error overlay is visible, D-pad keys must not be swallowed so focus moves between buttons.
        activity.showErrorOverlay("net::ERR_INTERNET_DISCONNECTED")
        val retryBtn = activity.findViewById<View>(R.id.lunaRetryButton)
        retryBtn.requestFocus()
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(
            "D-pad must not inject JS while error overlay is showing",
            lastJs,
            shadowOf(webView).lastEvaluatedJavascript
        )
    }

    @Test
    fun menuKey_opensOptionsDialog() {
        val activity = Robolectric.buildActivity(LunaFallbackActivity::class.java).setup().get()
        val consumed = activity.onKeyDown(KeyEvent.KEYCODE_MENU, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU))
        assertTrue(consumed)
        assertNotNull("Expected Luna Options dialog", ShadowAlertDialog.getLatestDialog())
        assertTrue(ShadowAlertDialog.getLatestDialog().isShowing)
    }

    @Test
    fun mainFrameError_showsErrorOverlay() {
        val context = RuntimeEnvironment.getApplication()
        val activity = Robolectric.buildActivity(
            LunaFallbackActivity::class.java,
            Intent(context, LunaFallbackActivity::class.java)
        ).setup().get()
        val webView = activity.findViewById<WebView>(R.id.lunaWebView)
        val errorOverlay = activity.findViewById<LinearLayout>(R.id.lunaErrorOverlay)
        val errorMessage = activity.findViewById<TextView>(R.id.lunaErrorMessage)

        activity.showErrorOverlay("net::ERR_NAME_NOT_RESOLVED")
        assertEquals(View.VISIBLE, errorOverlay.visibility)
        assertEquals(View.GONE, webView.visibility)
        assertEquals("net::ERR_NAME_NOT_RESOLVED", errorMessage.text.toString())
    }

    private class FakePermissionRequest(
        private val requestOrigin: Uri,
        private val requestedResources: Array<String>
    ) : PermissionRequest() {
        var grantedResources: Array<String>? = null
        var denied: Boolean = false

        override fun getOrigin(): Uri = requestOrigin
        override fun getResources(): Array<String> = requestedResources
        override fun grant(resources: Array<String>) {
            grantedResources = resources
        }

        override fun deny() {
            denied = true
        }
    }
}
