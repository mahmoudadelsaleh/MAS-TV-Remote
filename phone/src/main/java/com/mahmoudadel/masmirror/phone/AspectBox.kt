package com.mahmoudadel.masmirror.phone

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** Keeps the video area at 16:9 whatever the phone orientation, so the TV picture never stretches. */
class AspectBox(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = (width * 9 / 16)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
    }
}
