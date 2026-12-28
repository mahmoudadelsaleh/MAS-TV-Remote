package com.mahmoudadel.masmirror.phone

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader

/** The About photo as a circular avatar, centre-cropped. */
object Avatar {

    fun circular(context: Context, resourceId: Int, sizePx: Int): Bitmap? {
        val source = try {
            BitmapFactory.decodeResource(context.resources, resourceId)
        } catch (t: Throwable) {
            null
        } ?: return null
        val size = if (sizePx < 1) 1 else sizePx
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val area = RectF(0f, 0f, size.toFloat(), size.toFloat())
        canvas.drawARGB(0, 0, 0, 0)
        paint.color = -0x1
        canvas.drawOval(area, paint)

        val scale = size.toFloat() / minOf(source.width, source.height)
        val matrix = Matrix()
        matrix.setScale(scale, scale)
        matrix.postTranslate(-(source.width * scale - size) / 2f, -(source.height * scale - size) / 2f)
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawOval(area, paint)
        return output
    }
}
