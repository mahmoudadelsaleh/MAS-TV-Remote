package com.mahmoudadel.masmirror.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager

/**
 * The only thing this app is allowed to draw on the TV: a thin coloured border that
 * shows for half a second every fifteen seconds, as an "it is recording" tell.
 *
 * It is an overlay window, so it never takes focus from whatever the TV is showing and
 * never receives a remote key press. Without the overlay permission it stays silent
 * instead of showing an error on screen.
 */
class FlashOverlay(private val context: Context) {
    private var view: BorderView? = null
    private var manager: WindowManager? = null
    private var handler: Handler? = null
    private var tick: Runnable? = null

    fun start() {
        if (view != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
            Log.i(TAG, "no overlay permission, the border flash stays off")
            return
        }
        val wm = context.getSystemService(WindowManager::class.java) ?: return
        val border = BorderView(context)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            @Suppress("DEPRECATION")
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
            x = 0
            y = 0
        }
        try {
            wm.addView(border, params)
        } catch (t: Throwable) {
            Log.w(TAG, "cannot add the border overlay", t)
            return
        }
        view = border
        manager = wm
        val h = Handler(Looper.getMainLooper())
        handler = h
        val runnable = object : Runnable {
            override fun run() {
                border.flashing = true
                h.postDelayed({
                    border.flashing = false
                    h.postDelayed(this, PERIOD_MS - ON_MS)
                }, ON_MS)
            }
        }
        tick = runnable
        h.postDelayed(runnable, PERIOD_MS)
    }

    fun stop() {
        tick?.let { handler?.removeCallbacks(it) }
        tick = null
        handler = null
        view?.let { v ->
            try { manager?.removeView(v) } catch (_: Throwable) {}
        }
        view = null
        manager = null
    }

    private class BorderView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#3EA6FF")
            strokeWidth = 6f * resources.displayMetrics.density
        }

        var flashing: Boolean = false
            set(value) {
                field = value
                visibility = if (value) VISIBLE else INVISIBLE
                invalidate()
            }

        init {
            visibility = INVISIBLE
            setBackgroundColor(Color.TRANSPARENT)
        }

        override fun onDraw(canvas: Canvas) {
            val inset = paint.strokeWidth / 2f
            canvas.drawRect(inset, inset, width - inset, height - inset, paint)
        }
    }

    companion object {
        private const val TAG = "MasMirrorTv/Flash"
        private const val PERIOD_MS = 30_000L
        private const val ON_MS = 500L
    }
}
