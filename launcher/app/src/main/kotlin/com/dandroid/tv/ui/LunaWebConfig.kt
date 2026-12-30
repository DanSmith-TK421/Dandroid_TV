package com.dandroid.tv.ui

import android.net.Uri
import android.view.InputDevice
import android.view.KeyEvent
import kotlin.math.roundToInt

/**
 * Display modes supported by [LunaFallbackActivity].
 *
 * Amazon Luna serves different experiences and performs server-side client validation based on
 * User-Agent, UA Client Hints, URL query params, and cached `localStorage` flags:
 * - [LG_SMART_TV]: webOS TV living-room 10-ft UI (`smart_tv_web` with complete LG metadata).
 * - [DESKTOP_CHROME]: standard full-featured desktop browser experience (Windows 11 Chrome).
 * - [SAMSUNG_SMART_TV]: Tizen Smart TV User-Agent.
 * - [DESKTOP_LINUX]: X11 Linux Desktop Chrome User-Agent.
 */
enum class LunaDisplayMode(val prefKey: String, val label: String) {
    LG_SMART_TV("lg_smart_tv", "Smart TV 10-ft UI (Recommended)"),
    DESKTOP_CHROME("desktop_chrome", "Desktop Chrome"),
    SAMSUNG_SMART_TV("samsung_smart_tv", "Samsung Smart TV (Tizen)"),
    DESKTOP_LINUX("desktop_linux", "Desktop Linux Chrome");

    companion object {
        fun fromPrefKey(raw: String?): LunaDisplayMode {
            if (raw.isNullOrBlank()) return LG_SMART_TV
            return entries.firstOrNull { it.prefKey == raw } ?: LG_SMART_TV
        }
    }
}

/** Pure helper utilities for configuring the Amazon Luna WebView, scaling, security, and input. */
object LunaWebConfig {

    data class JsKeySpec(val key: String, val code: String, val jsKeyCode: Int)

    const val DEFAULT_LUNA_URL = "https://luna.amazon.co.uk"
    const val DESKTOP_VIEWPORT_WIDTH = 1920
    const val FALLBACK_CHROME_MAJOR = "134"

    const val LG_DEVICE_MODEL = "OLED55C44LA"
    const val LG_OS_VERSION = "24.0.0"
    const val LG_SOFTWARE_VERSION = "23.20.40"

    private val CHROME_MAJOR_REGEX = Regex("""Chrome/(\d+)""")

    private val TRUSTED_HOST_SUFFIXES = listOf(
        "amazon.co.uk",
        "amazon.com",
        "amazon.de",
        "amazon.fr",
        "amazon.es",
        "amazon.it",
        "amazon.ca",
        "amazon.nl",
        "amazon.pl",
        "amazon.se",
        "amazon.com.be",
        "cloudfront.net",
        "a2z.com"
    )

    val DOCUMENT_START_ORIGIN_RULES: Set<String> = setOf(
        "https://*.amazon.co.uk",
        "https://*.amazon.com",
        "https://*.amazon.de",
        "https://*.amazon.fr",
        "https://*.amazon.es",
        "https://*.amazon.it",
        "https://*.amazon.ca",
        "https://*.amazon.nl",
        "https://*.amazon.pl",
        "https://*.amazon.se",
        "https://*.amazon.com.be"
    )

    private val LG_QUERY_PARAM_KEYS = setOf(
        "isLGTV",
        "deviceModel",
        "deviceOSVersion",
        "deviceSoftwareVersion",
        "deviceSerial"
    )

    private const val LUNA_HOST_PREFIX = "luna.amazon."

    const val DIAGNOSTIC_JS =
        "(function(){try{return JSON.stringify({" +
            "innerWidth:window.innerWidth," +
            "innerHeight:window.innerHeight," +
            "screenWidth:window.screen?window.screen.width:0," +
            "screenHeight:window.screen?window.screen.height:0," +
            "dpr:window.devicePixelRatio||1," +
            "title:document.title||''," +
            "href:window.location?window.location.href:''," +
            "gamepadsApi:typeof navigator.getGamepads==='function'," +
            "gamepads:(navigator.getGamepads?Array.from(navigator.getGamepads()).filter(Boolean).map(function(g){return {id:g.id,mapping:g.mapping,axes:g.axes?g.axes.length:0,buttons:g.buttons?g.buttons.length:0};}):[])," +
            "platform:navigator.platform||''," +
            "maxTouchPoints:navigator.maxTouchPoints," +
            "lgFlag:window.localStorage?window.localStorage.getItem('com.amazon.luna.is.lg.tv'):null," +
            "lgModel:window.localStorage?window.localStorage.getItem('com.amazon.luna.device.model'):null," +
            "lgOs:window.localStorage?window.localStorage.getItem('com.amazon.luna.device.os.version'):null," +
            "uaHintsCached:window.localStorage?window.localStorage.getItem('com.amazon.tempo.uaParserHelper.uaHintsData'):null," +
            "brands:navigator.userAgentData?navigator.userAgentData.brands:null," +
            "ua:navigator.userAgent||''" +
            "});}catch(e){return JSON.stringify({error:String(e)});}})();"

    /** Extracts the major Chrome version from a WebView default User-Agent string. */
    fun extractChromeMajorVersion(defaultUserAgent: String?): String {
        if (defaultUserAgent.isNullOrBlank()) return FALLBACK_CHROME_MAJOR
        return CHROME_MAJOR_REGEX.find(defaultUserAgent)?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
            ?: FALLBACK_CHROME_MAJOR
    }

    /** Returns a clean non-`wv` User-Agent string for the requested [LunaDisplayMode]. */
    fun userAgentFor(mode: LunaDisplayMode, chromeMajor: String): String {
        val major = chromeMajor.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: FALLBACK_CHROME_MAJOR
        return when (mode) {
            LunaDisplayMode.DESKTOP_CHROME ->
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
            LunaDisplayMode.LG_SMART_TV ->
                "Mozilla/5.0 (Web0S; Linux/SmartTV) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36 WebAppManager"
            LunaDisplayMode.SAMSUNG_SMART_TV ->
                "Mozilla/5.0 (SMART-TV; Linux; Tizen 7.0) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) 94.0.4606.31/7.0 TV Safari/537.36"
            LunaDisplayMode.DESKTOP_LINUX ->
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
        }
    }

    /**
     * Sanitizes [rawUrl] to HTTPS (defaulting to [DEFAULT_LUNA_URL]).
     *
     * For [LunaDisplayMode.LG_SMART_TV] on `luna.amazon.*` hosts, appends any missing LG Smart TV
     * metadata params (`isLGTV`, `deviceModel`, `deviceOSVersion`, `deviceSoftwareVersion`, and
     * optional `deviceSerial`). For non-LG modes, strips those params so switching modes never
     * leaks stale LG metadata.
     */
    fun buildLaunchUrl(
        rawUrl: String?,
        mode: LunaDisplayMode,
        deviceSerial: String? = null
    ): String {
        val trimmed = rawUrl?.trim().orEmpty()
        val baseUrl = if (trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            DEFAULT_LUNA_URL
        }

        val uri = runCatching { Uri.parse(baseUrl) }.getOrNull() ?: return baseUrl
        val host = uri.host?.lowercase().orEmpty()
        if (!host.startsWith(LUNA_HOST_PREFIX)) {
            return baseUrl
        }

        if (mode == LunaDisplayMode.LG_SMART_TV) {
            val builder = uri.buildUpon()
            val desired = linkedMapOf(
                "isLGTV" to "true",
                "deviceModel" to LG_DEVICE_MODEL,
                "deviceOSVersion" to LG_OS_VERSION,
                "deviceSoftwareVersion" to LG_SOFTWARE_VERSION
            )
            val cleanSerial = deviceSerial?.trim().orEmpty()
            if (cleanSerial.isNotEmpty()) {
                desired["deviceSerial"] = cleanSerial
            }
            var changed = false
            for ((key, value) in desired) {
                if (uri.getQueryParameter(key).isNullOrBlank()) {
                    builder.appendQueryParameter(key, value)
                    changed = true
                }
            }
            return if (changed) builder.build().toString() else baseUrl
        }

        val queryNames = runCatching { uri.queryParameterNames }.getOrNull().orEmpty()
        if (queryNames.none { it in LG_QUERY_PARAM_KEYS }) {
            return baseUrl
        }
        val builder = uri.buildUpon().clearQuery()
        for (name in queryNames) {
            if (name !in LG_QUERY_PARAM_KEYS) {
                for (value in uri.getQueryParameters(name)) {
                    builder.appendQueryParameter(name, value)
                }
            }
        }
        return builder.build().toString()
    }

    /**
     * Computes `WebView.setInitialScale` percent so high-DPI 1080p/4K TVs render at a
     * crisp [targetViewportWidthPx] CSS layout width instead of collapsing to ~960px.
     */
    fun computeInitialScalePercent(
        screenWidthPx: Int,
        targetViewportWidthPx: Int = DESKTOP_VIEWPORT_WIDTH
    ): Int {
        if (screenWidthPx <= 0 || targetViewportWidthPx <= 0) return 0
        if (screenWidthPx < targetViewportWidthPx) return 0
        return (100f * screenWidthPx / targetViewportWidthPx).roundToInt()
    }

    /** Allows only `https:` and `about:` navigation targets inside the Luna WebView. */
    fun isAllowedNavigationUrl(uri: Uri?): Boolean {
        val scheme = uri?.scheme?.lowercase() ?: return false
        return scheme == "https" || scheme == "about"
    }

    /**
     * Returns true strictly for HTTPS origins matching trusted Amazon, CloudFront, or A2Z domains,
     * rejecting suffix-spoofed hosts such as `amazon.co.uk.evil.com`.
     */
    fun isTrustedAmazonOrigin(uri: Uri?): Boolean {
        if (uri == null) return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "https") return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host.isEmpty()) return false
        return TRUSTED_HOST_SUFFIXES.any { suffix ->
            host == suffix || host.endsWith(".$suffix")
        }
    }

    /** Returns true when [keyCode] belongs to a hardware gamepad button. */
    fun isGamepadButtonKey(keyCode: Int): Boolean = KeyEvent.isGamepadButton(keyCode)

    /** Returns true when an input event source represents a gamepad or analog joystick. */
    fun isGamepadOrJoystickSource(source: Int): Boolean {
        val isGamepad = (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        val isJoystick = (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        return isGamepad || isJoystick
    }

    /** Maps TV remote D-pad and Enter keys to DOM KeyboardEvent specs for Luna's 10-ft UI. */
    fun dpadKeyToJsSpec(keyCode: Int): JsKeySpec? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> JsKeySpec("ArrowUp", "ArrowUp", 38)
        KeyEvent.KEYCODE_DPAD_DOWN -> JsKeySpec("ArrowDown", "ArrowDown", 40)
        KeyEvent.KEYCODE_DPAD_LEFT -> JsKeySpec("ArrowLeft", "ArrowLeft", 37)
        KeyEvent.KEYCODE_DPAD_RIGHT -> JsKeySpec("ArrowRight", "ArrowRight", 39)
        KeyEvent.KEYCODE_DPAD_CENTER -> JsKeySpec("Enter", "Enter", 13)
        KeyEvent.KEYCODE_ENTER -> JsKeySpec("Enter", "Enter", 13)
        KeyEvent.KEYCODE_NUMPAD_ENTER -> JsKeySpec("Enter", "NumpadEnter", 13)
        else -> null
    }

    /** Builds JS that dispatches a synthetic DOM `KeyboardEvent` on the focused element. */
    fun buildDispatchKeyEventJs(
        spec: JsKeySpec,
        isKeyDown: Boolean,
        isRepeat: Boolean = false
    ): String {
        val eventType = if (isKeyDown) "keydown" else "keyup"
        val key = escapeJsSingleQuoted(spec.key)
        val code = escapeJsSingleQuoted(spec.code)
        val jsKeyCode = spec.jsKeyCode
        val repeatStr = if (isRepeat) "true" else "false"
        val enterClick = if (isKeyDown && jsKeyCode == 13) {
            "if(notCancelled&&target&&typeof target.click==='function'&&target!==document.body&&target!==document.documentElement){target.click();}"
        } else {
            ""
        }
        return "(function(){try{" +
            "var ev=new KeyboardEvent('$eventType',{key:'$key',code:'$code',keyCode:$jsKeyCode,which:$jsKeyCode,repeat:$repeatStr,bubbles:true,cancelable:true});" +
            "if(!ev.keyCode){Object.defineProperty(ev,'keyCode',{get:function(){return $jsKeyCode;}});}" +
            "if(!ev.which){Object.defineProperty(ev,'which',{get:function(){return $jsKeyCode;}});}" +
            "var target=document.activeElement||document.body||window;" +
            "var notCancelled=target.dispatchEvent(ev);" +
            enterClick +
            "return ev.defaultPrevented?'handled':'unhandled';" +
            "}catch(e){return 'unhandled';}})();"
    }

    /** Builds JS that dispatches an `Escape` keydown/keyup pair so Luna can handle Back in-app. */
    fun buildDispatchBackJs(): String {
        return "(function(){try{" +
            "var makeEv=function(type){" +
            "var ev=new KeyboardEvent(type,{key:'Escape',code:'Escape',keyCode:27,which:27,bubbles:true,cancelable:true});" +
            "if(!ev.keyCode){Object.defineProperty(ev,'keyCode',{get:function(){return 27;}});}" +
            "if(!ev.which){Object.defineProperty(ev,'which',{get:function(){return 27;}});}" +
            "return ev;};" +
            "var target=document.activeElement||document.body||window;" +
            "var downEv=makeEv('keydown');" +
            "target.dispatchEvent(downEv);" +
            "target.dispatchEvent(makeEv('keyup'));" +
            "return downEv.defaultPrevented?'handled':'unhandled';" +
            "}catch(e){return 'unhandled';}})();"
    }

    /**
     * Builds idempotent JS that clears stale cached UA Client Hints and synchronizes LG Smart TV
     * `localStorage` keys to match [mode] without touching Amazon auth cookies.
     */
    fun buildStorageSyncJs(mode: LunaDisplayMode, deviceSerial: String? = null): String {
        val body = buildStorageSyncStatements(mode, deviceSerial)
        return "(function(){try{$body}catch(e){}})();"
    }

    /**
     * Builds the document-start script injected before any Amazon Luna `<script>` runs:
     * 1. Clears stale `uaHintsData` / `isWindows11` cache and syncs LG `localStorage` flags to [mode].
     * 2. Spoofs `navigator.platform` and `navigator.maxTouchPoints` so `armv7l`/touch never leak.
     * 3. Patches the HTML5 Fullscreen API, normalizes `navigator.getGamepads()`, and pins viewport.
     */
    fun buildDocumentStartJs(
        mode: LunaDisplayMode,
        targetViewportWidthPx: Int = DESKTOP_VIEWPORT_WIDTH,
        forceViewport: Boolean = true,
        deviceSerial: String? = null
    ): String {
        val spoofedPlatform = if (mode == LunaDisplayMode.DESKTOP_CHROME) "Win32" else "Linux x86_64"
        val storageStatements = buildStorageSyncStatements(mode, deviceSerial)
        val viewportBody = buildViewportApplyStatements(targetViewportWidthPx, forceViewport)
        val viewportRunner = if (forceViewport) {
            "var applyVp=function(){try{$viewportBody}catch(e){}};" +
                "if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',applyVp,{once:true});}else{applyVp();}"
        } else {
            ""
        }
        return "(function(){try{" +
            storageStatements +
            "Object.defineProperty(navigator,'platform',{configurable:true,get:function(){return '$spoofedPlatform';}});" +
            "Object.defineProperty(navigator,'maxTouchPoints',{configurable:true,get:function(){return 0;}});" +
            buildFullscreenPatchStatements() +
            buildGamepadNormalizeStatements() +
            viewportRunner +
            "}catch(e){}})();"
    }

    /**
     * Builds idempotent JS that optionally pins `<meta name="viewport">` to
     * [targetViewportWidthPx], spoofs the HTML5 Fullscreen API, and normalizes
     * `navigator.getGamepads()` so Luna accepts 4-axis+ Android Bluetooth controllers.
     */
    fun buildViewportAndFullscreenJs(
        targetViewportWidthPx: Int = DESKTOP_VIEWPORT_WIDTH,
        forceViewport: Boolean = true
    ): String {
        return "(function(){try{" +
            buildViewportApplyStatements(targetViewportWidthPx, forceViewport) +
            buildFullscreenPatchStatements() +
            buildGamepadNormalizeStatements() +
            "}catch(e){}})();"
    }

    private fun buildStorageSyncStatements(mode: LunaDisplayMode, deviceSerial: String?): String {
        val common = "var ls=window.localStorage;" +
            "if(ls){" +
            "ls.removeItem('com.amazon.tempo.uaParserHelper.uaHintsData');" +
            "ls.removeItem('com.amazon.tempo.uaParserHelper.isWindows11');"
        return if (mode == LunaDisplayMode.LG_SMART_TV) {
            val cleanSerial = escapeJsSingleQuoted(deviceSerial?.trim().orEmpty())
            val serialStmt = if (cleanSerial.isNotEmpty()) {
                "ls.setItem('com.amazon.luna.device.serial','$cleanSerial');"
            } else {
                ""
            }
            common +
                "ls.setItem('com.amazon.luna.is.lg.tv','true');" +
                "ls.setItem('com.amazon.luna.device.model','$LG_DEVICE_MODEL');" +
                "ls.setItem('com.amazon.luna.device.os.version','$LG_OS_VERSION');" +
                "ls.setItem('com.amazon.luna.device.software.version','$LG_SOFTWARE_VERSION');" +
                serialStmt +
                "}"
        } else {
            common +
                "ls.removeItem('com.amazon.luna.is.lg.tv');" +
                "ls.removeItem('com.amazon.luna.device.model');" +
                "ls.removeItem('com.amazon.luna.device.os.version');" +
                "ls.removeItem('com.amazon.luna.device.software.version');" +
                "ls.removeItem('com.amazon.luna.device.serial');" +
                "}"
        }
    }

    private fun buildViewportApplyStatements(
        targetViewportWidthPx: Int,
        forceViewport: Boolean
    ): String {
        if (!forceViewport) return ""
        return "var vp=document.querySelector('meta[name=\"viewport\"]');" +
            "if(!vp){vp=document.createElement('meta');vp.setAttribute('name','viewport');" +
            "(document.head||document.documentElement).appendChild(vp);}" +
            "vp.setAttribute('content','width=$targetViewportWidthPx, initial-scale=1.0, maximum-scale=1.0, user-scalable=no');"
    }

    private fun buildFullscreenPatchStatements(): String {
        return "if(!window.__dandroidLunaFullscreenPatched){" +
            "window.__dandroidLunaFullscreenPatched=true;" +
            "Object.defineProperty(document,'fullscreenElement',{configurable:true,get:function(){return document.documentElement;}});" +
            "Object.defineProperty(document,'webkitFullscreenElement',{configurable:true,get:function(){return document.documentElement;}});" +
            "Object.defineProperty(document,'webkitIsFullScreen',{configurable:true,get:function(){return true;}});" +
            "Document.prototype.exitFullscreen=function(){return Promise.resolve();};" +
            "Document.prototype.webkitExitFullscreen=function(){};" +
            "Element.prototype.requestFullscreen=function(){return Promise.resolve();};" +
            "Element.prototype.webkitRequestFullscreen=function(){};" +
            "}"
    }

    private fun buildGamepadNormalizeStatements(): String {
        return "if(typeof navigator.getGamepads==='function'&&!navigator.__dandroidGamepadPatched){" +
            "navigator.__dandroidGamepadPatched=true;" +
            "var __origGetGamepads=navigator.getGamepads.bind(navigator);" +
            "var __loggedPads={};" +
            "var __logPad=function(prefix,g){try{" +
            "var k=prefix+':'+g.index+':'+(g.id||'');" +
            "if(__loggedPads[k])return;" +
            "__loggedPads[k]=true;" +
            "console.warn(prefix+' id='+(g.id||'')+' mapping='+(g.mapping||'')+' axes='+(g.axes?g.axes.length:0)+' buttons='+(g.buttons?g.buttons.length:0));" +
            "}catch(e){}};" +
            "var __normPad=function(g){" +
            "if(!g||/uinput-fpc/i.test(g.id||''))return null;" +
            "__logPad('[DandroidGamepad]',g);" +
            "if(!g.axes||g.axes.length===0||!g.buttons||g.buttons.length===0)return g;" +
            "if(g.mapping==='standard'&&g.axes.length===4)return g;" +
            "var axes=Array.prototype.slice.call(g.axes,0,4);" +
            "while(axes.length<4){axes.push(0);}" +
            "var buttons=[];" +
            "for(var i=0;i<g.buttons.length;i++){" +
            "var b=g.buttons[i];" +
            "buttons.push({pressed:!!(b&&b.pressed),touched:!!(b&&b.touched),value:(b&&typeof b.value==='number')?b.value:((b&&b.pressed)?1:0)});" +
            "}" +
            "var id=g.id||'Controller';" +
            "if(!/STANDARD GAMEPAD/i.test(id)){id='STANDARD GAMEPAD '+id;}" +
            "return {index:g.index,id:id,connected:g.connected,timestamp:g.timestamp,mapping:'standard',axes:axes,buttons:buttons,hapticActuators:g.hapticActuators,vibrationActuator:g.vibrationActuator};" +
            "};" +
            "var __wrappedGetGamepads=function(){" +
            "var raw=__origGetGamepads()||[];" +
            "var out=[];" +
            "for(var i=0;i<raw.length;i++){out.push(__normPad(raw[i]));}" +
            "return out;};" +
            "try{Object.defineProperty(navigator,'getGamepads',{configurable:true,value:__wrappedGetGamepads});}" +
            "catch(e){try{Navigator.prototype.getGamepads=__wrappedGetGamepads;}catch(e2){}}" +
            "window.addEventListener('gamepadconnected',function(e){" +
            "var g=e&&e.gamepad;" +
            "if(g){__logPad('[DandroidGamepad:connected]',g);}" +
            "});" +
            "}"
    }

    private fun escapeJsSingleQuoted(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'")
}
