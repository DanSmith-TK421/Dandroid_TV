package com.dandroid.tv.remote

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.dandroid.tv.R
import com.dandroid.tv.ui.MainActivity
import java.util.EnumMap

enum class ShortcutAction {
    NONE,
    LAUNCH_TIVIMATE,
    TOGGLE_SIDEBAR
}

/**
 * Resolves spare TCL RC833 remote keys and intent actions into TiviMate and floating Quick Sidebar
 * navigation commands with a 500 ms debounce against duplicate triggers.
 */
object RemoteShortcutDispatcher {

    const val KEYCODE_TCL_TKEY = 4020
    const val KEYCODE_TCL_DASHBOARD = 4137
    const val TIVIMATE_PACKAGE = "ar.tvplayer.tv"
    const val ACTION_TCL_TKEY = "com.tcl.partnercustomizer.tkey"

    private const val DEBOUNCE_MS = 500L
    private val lock = Any()
    private val lastDispatchMs = EnumMap<ShortcutAction, Long>(ShortcutAction::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Suppress("UNUSED_PARAMETER")
    fun resolveAction(keyCode: Int, scanCode: Int = 0): ShortcutAction = when (keyCode) {
        KEYCODE_TCL_TKEY -> ShortcutAction.LAUNCH_TIVIMATE
        KEYCODE_TCL_DASHBOARD -> ShortcutAction.TOGGLE_SIDEBAR
        else -> ShortcutAction.NONE
    }

    fun shouldDispatch(action: ShortcutAction, nowMs: Long): Boolean {
        if (action == ShortcutAction.NONE) return false
        synchronized(lock) {
            val previous = lastDispatchMs[action]
            if (previous != null && nowMs - previous < DEBOUNCE_MS) {
                return false
            }
            lastDispatchMs[action] = nowMs
            return true
        }
    }

    internal fun resetDebounceForTest() {
        synchronized(lock) {
            lastDispatchMs.clear()
        }
    }

    fun openMainActivityAction(context: Context, action: String) {
        val appContext = context.applicationContext ?: context
        val intent = Intent(appContext, MainActivity::class.java)
            .setAction(action)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        appContext.startActivity(intent)
    }

    fun dispatch(
        context: Context,
        action: ShortcutAction,
        nowMs: Long = SystemClock.elapsedRealtime()
    ): Boolean {
        if (!shouldDispatch(action, nowMs)) return false
        val appContext = context.applicationContext ?: context
        return when (action) {
            ShortcutAction.LAUNCH_TIVIMATE -> {
                val pm = appContext.packageManager
                val launchIntent = pm.getLeanbackLaunchIntentForPackage(TIVIMATE_PACKAGE)
                    ?: pm.getLaunchIntentForPackage(TIVIMATE_PACKAGE)
                if (launchIntent != null) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    appContext.startActivity(launchIntent)
                    true
                } else {
                    mainHandler.post {
                        Toast.makeText(
                            appContext,
                            R.string.remote_shortcut_tivimate_missing,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    false
                }
            }

            ShortcutAction.TOGGLE_SIDEBAR -> {
                openMainActivityAction(appContext, MainActivity.ACTION_OPEN_SIDEBAR)
                true
            }

            ShortcutAction.NONE -> false
        }
    }
}
