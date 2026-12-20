package com.mas.tvremote

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.content.res.ColorStateList

object UiEffects {
    val goldBright = Color.parseColor("#F5D77F")
    val goldBase = Color.parseColor("#C99E2E")
    val goldDark = Color.parseColor("#6E5212")
    val silverBright = Color.parseColor("#E8ECF2")
    val silverMuted = Color.parseColor("#9AA3B0")
    val surfaceTop = Color.parseColor("#25272E")
    val surfaceBottom = Color.parseColor("#111216")
    val dangerTop = Color.parseColor("#7A1C1C")
    val dangerBottom = Color.parseColor("#380909")

    private var toneGen: ToneGenerator? = null

    fun playClickSound() {
        try {
            if (toneGen == null) {
                toneGen = ToneGenerator(AudioManager.STREAM_SYSTEM, 45)
            }
            toneGen?.startTone(ToneGenerator.TONE_PROP_BEEP, 28)
        } catch (_: Exception) {}
    }

    fun tactileFeedback(view: View, heavy: Boolean = false) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.performHapticFeedback(
                if (heavy) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP
            )
        } else {
            @Suppress("DEPRECATION")
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }

        val vibrator = view.context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        if (vibrator != null && vibrator.hasVibrator()) {
            val ms = if (heavy) 42L else 22L
            val amp = if (heavy) 180 else 110
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(ms, amp))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(ms)
            }
        }
        playClickSound()
    }

    fun create3dButtonBackground(
        accentGold: Boolean = false,
        danger: Boolean = false,
        radiusPx: Float = 28f
    ): Drawable {
        val topColor = when {
            danger -> dangerTop
            accentGold -> Color.parseColor("#F0CE6A")
            else -> surfaceTop
        }
        val bottomColor = when {
            danger -> dangerBottom
            accentGold -> Color.parseColor("#9B7419")
            else -> surfaceBottom
        }
        val strokeColor = when {
            danger -> Color.parseColor("#FF7A7A")
            accentGold -> goldBright
            else -> goldBase
        }

        fun layer(pressed: Boolean): LayerDrawable {
            val lip = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setColor(if (pressed) Color.parseColor("#070709") else goldDark)
            }

            val face = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                if (pressed) intArrayOf(bottomColor, topColor) else intArrayOf(topColor, bottomColor)
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = radiusPx
                setStroke(if (accentGold) 4 else 2, strokeColor)
            }

            val ld = LayerDrawable(arrayOf(lip, face))
            val pressOffset = if (pressed) 7 else 2
            ld.setLayerInset(0, 0, pressOffset + 4, 0, 0)
            ld.setLayerInset(1, 0, pressOffset, 0, if (pressed) 0 else 6)
            return ld
        }

        val stateList = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), layer(true))
            addState(intArrayOf(), layer(false))
        }

        val rippleColor = ColorStateList.valueOf(
            if (accentGold) Color.parseColor("#66FFF3C4") else Color.parseColor("#55D4AF37")
        )
        return RippleDrawable(rippleColor, stateList, null)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachPressFeel(
        view: View,
        onPress: (() -> Unit)? = null,
        onRelease: (() -> Unit)? = null,
        isHoldButton: Boolean = false
    ) {
        view.elevation = 10f
        view.translationZ = 6f
        view.stateListAnimator = null

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.animate()
                        .scaleX(0.94f)
                        .scaleY(0.94f)
                        .translationZ(1f)
                        .setDuration(65)
                        .start()
                    tactileFeedback(v, heavy = isHoldButton)
                    onPress?.invoke()
                    if (isHoldButton) true else false
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationZ(6f)
                        .setDuration(110)
                        .start()
                    onRelease?.invoke()
                    if (isHoldButton) true else false
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationZ(6f)
                        .setDuration(110)
                        .start()
                    onRelease?.invoke()
                    if (isHoldButton) true else false
                }
                else -> false
            }
        }
    }

    fun release() {
        toneGen?.release()
        toneGen = null
    }
}
