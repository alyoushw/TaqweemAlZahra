package com.alzahra.taqweem

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.webkit.WebView
import android.widget.CheckBox
import android.widget.SeekBar
import android.widget.Switch

/**
 * Android TV / remote-control support. On a TV every button, row and switch can be reached with the arrow
 * keys, and the one that has the cursor gets a yellow frame (same look as the owner's Watch Hub app).
 * On a phone nothing changes.
 */
object TvFocus {
    const val FRAME = 0xFFFFC94D.toInt()
    private var tv: Boolean? = null

    fun isTv(ctx: Context): Boolean = tv ?: run {
        val pm = ctx.packageManager
        val mode = ctx.getSystemService(UiModeManager::class.java)?.currentModeType
        (mode == Configuration.UI_MODE_TYPE_TELEVISION || pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)).also { tv = it }
    }

    private fun ring(ctx: Context): StateListDrawable {
        val d = ctx.resources.displayMetrics.density
        val frame = GradientDrawable().apply {
            setColor(Color.TRANSPARENT); setStroke((4 * d).toInt(), FRAME); cornerRadius = 14 * d
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), frame)
            addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
        }
    }

    /** Makes everything clickable in this window reachable with the remote. Safe to call many times. */
    fun attach(window: Window) {
        val ctx = window.context
        if (!isTv(ctx)) return
        val decor = window.peekDecorView() ?: return
        if (decor.getTag(R.id.tv_attached) != null) return
        decor.setTag(R.id.tv_attached, true)
        val run = Runnable { decorate(decor, ctx) }
        decor.viewTreeObserver.addOnGlobalLayoutListener { decor.removeCallbacks(run); decor.post(run) }
        decor.post {
            decorate(decor, ctx)
            if (decor.findFocus() == null) decor.requestFocus()
        }
    }

    private fun decorate(v: View, ctx: Context) {
        if (v is WebView) return
        if (v.getTag(R.id.tv_decorated) == null &&
            (v.hasOnClickListeners() || v is SeekBar || v is Switch || v is CheckBox)) {
            v.isFocusable = true
            v.isFocusableInTouchMode = false
            v.foreground = ring(ctx)
            v.setTag(R.id.tv_decorated, true)
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) decorate(v.getChildAt(i), ctx)
    }
}
