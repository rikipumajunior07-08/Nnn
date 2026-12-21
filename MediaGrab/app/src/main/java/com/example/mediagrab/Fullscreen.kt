package com.example.mediagrab

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Video layar penuh dari halaman web. */
object Fullscreen {
    var active by mutableStateOf(false); private set
    private var activity: Activity? = null
    private var view: View? = null
    private var callback: WebChromeClient.CustomViewCallback? = null

    fun show(a: Activity, v: View, cb: WebChromeClient.CustomViewCallback) {
        if (active) { cb.onCustomViewHidden(); return }
        activity = a; view = v; callback = cb; active = true
        v.setBackgroundColor(Color.BLACK)
        (a.window.decorView as ViewGroup).addView(v, FrameLayout.LayoutParams(-1, -1))
        WindowCompat.getInsetsController(a.window, v).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        a.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun hide() {
        val a = activity ?: return
        val v = view ?: return
        val cb = callback
        activity = null; view = null; callback = null; active = false
        (a.window.decorView as ViewGroup).removeView(v)
        WindowCompat.getInsetsController(a.window, a.window.decorView).show(WindowInsetsCompat.Type.systemBars())
        a.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        a.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cb?.onCustomViewHidden()
    }
}
